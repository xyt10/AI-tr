import type { FastifyRequest } from 'fastify';
import type { AppleVerifier } from './auth/apple.ts';
import type { TokenService } from './auth/tokens.ts';
import type { Config } from './config.ts';
import type { DB } from './db.ts';
import { unauthorized } from './errors.ts';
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
  };
}

/** 从 `Authorization: Bearer <access token>` 取出并校验用户，返回用户 id。 */
export async function requireUser(ctx: AppContext, request: FastifyRequest): Promise<string> {
  const header = request.headers.authorization;
  if (!header?.startsWith('Bearer ')) throw unauthorized();

  const userId = await ctx.tokens.verifyAccess(header.slice('Bearer '.length).trim());
  const exists = ctx.db.prepare('SELECT 1 FROM users WHERE id = ?').get(userId);
  if (!exists) throw unauthorized('账号不存在');
  return userId;
}
