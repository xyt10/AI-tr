import type { FastifyRequest } from 'fastify';
import type { AppleVerifier } from './auth/apple.ts';
import type { TokenService } from './auth/tokens.ts';
import type { Config } from './config.ts';
import type { DB } from './db.ts';
import { HttpError, unauthorized } from './errors.ts';
import type { Mailer } from './mail.ts';
import type { UsageService } from './usage.ts';

export interface AppContext {
  config: Config;
  db: DB;
  tokens: TokenService;
  usage: UsageService;
  mailer: Mailer;
  verifyApple: AppleVerifier;
  relays: RelayRegistry;
}

/** 正在进行的中转会话，按用户登记，用来在账号被注销时把它们断开。 */
export interface RelayRegistry {
  /** 登记一条会话，返回注销登记的函数。 */
  add(userId: string, close: () => void): () => void;
  closeUser(userId: string): void;
  /** 每个用户当前有几条会话在进行；没有会话的用户不在其中。 */
  counts(): Map<string, number>;
}

export function createRelayRegistry(): RelayRegistry {
  const sessions = new Map<string, Set<() => void>>();
  return {
    add(userId, close) {
      const set = sessions.get(userId) ?? new Set();
      sessions.set(userId, set);
      set.add(close);
      return () => {
        set.delete(close);
        if (set.size === 0 && sessions.get(userId) === set) sessions.delete(userId);
      };
    },
    closeUser(userId) {
      for (const close of [...(sessions.get(userId) ?? [])]) close();
    },
    counts() {
      return new Map([...sessions].map(([userId, set]) => [userId, set.size]));
    },
  };
}

/** 从 `Authorization: Bearer <access token>` 取出并校验用户，返回用户 id。 */
export async function requireUser(ctx: AppContext, request: FastifyRequest): Promise<string> {
  const header = request.headers.authorization;
  if (!header?.startsWith('Bearer ')) throw unauthorized();

  const { userId, issuedAt } = await ctx.tokens.verifyAccess(header.slice('Bearer '.length).trim());
  const user = ctx.db
    .prepare('SELECT disabled_at, tokens_valid_after FROM users WHERE id = ?')
    .get(userId) as { disabled_at: number | null; tokens_valid_after: number | null } | undefined;
  if (!user) throw unauthorized('账号不存在');
  // JWT 里的签发时间只精确到秒，所以按秒比较：同一秒内改密码后新发的令牌不能被误杀。
  if (user.tokens_valid_after !== null && issuedAt < Math.floor(user.tokens_valid_after / 1000) * 1000) {
    throw unauthorized('登录已失效，请重新登录');
  }
  // 封禁要立刻生效，不能等登录令牌自己过期。返回 401 而不是 403：
  // App 收到 401 会去换新令牌，而封禁时令牌已全部作废，于是 App 自动退回登录页。
  if (user.disabled_at !== null) throw unauthorized('账号已被停用');
  return userId;
}

/** 同 `requireUser`，并且要求是管理员。 */
export async function requireAdmin(ctx: AppContext, request: FastifyRequest): Promise<string> {
  const userId = await requireUser(ctx, request);
  const user = ctx.db.prepare('SELECT is_admin FROM users WHERE id = ?').get(userId) as
    | { is_admin: number }
    | undefined;
  if (!user?.is_admin) throw new HttpError(403, 'forbidden', '此账号没有管理员权限');
  return userId;
}
