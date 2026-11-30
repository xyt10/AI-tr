import { randomInt, randomUUID, timingSafeEqual } from 'node:crypto';
import type { FastifyInstance } from 'fastify';
import { z } from 'zod';
import type { AppContext } from '../context.ts';
import { requireUser } from '../context.ts';
import { HttpError } from '../errors.ts';
import { burnPasswordCheck, hashPassword, verifyPassword } from './password.ts';
import { sha256 } from './tokens.ts';

const email = z.string().trim().toLowerCase().pipe(z.email('邮箱格式不正确').max(254));
const password = z.string().min(8, '密码至少 8 位').max(128, '密码过长');

const inviteCode = z.string().trim().max(128).optional();
const credentials = z.object({ email, password, inviteCode });
const loginBody = z.object({ email, password: z.string().min(1).max(128) });
const appleBody = z.object({
  identityToken: z.string().min(1).max(8192),
  nonce: z.string().min(8).max(256),
  displayName: z.string().trim().max(80).optional(),
  inviteCode,
});
const refreshBody = z.object({ refreshToken: z.string().min(1).max(512) });
const forgotBody = z.object({ email });
const resetBody = z.object({ email, code: z.string().regex(/^\d{6}$/, '验证码为 6 位数字'), password });

const RESET_TTL_MS = 15 * 60 * 1000;
/** 单个验证码最多试错几次。 */
const RESET_MAX_ATTEMPTS = 5;
/**
 * 按账号、在 24 小时内的总量限制。只限单个验证码不够：
 * 重新申请一个就能把次数清零，攻击者可以无限猜下去。
 */
const RESET_WINDOW_MS = 24 * 60 * 60 * 1000;
const RESET_MAX_CODES = 5;
const RESET_MAX_FAILURES = 10;

interface UserRow {
  id: string;
  email: string | null;
  password_hash: string | null;
  apple_sub: string | null;
  display_name: string | null;
  created_at: number;
  disabled_at: number | null;
}

function publicUser(row: UserRow) {
  return {
    id: row.id,
    email: row.email,
    displayName: row.display_name,
    hasPassword: row.password_hash !== null,
    appleLinked: row.apple_sub !== null,
    createdAt: new Date(row.created_at).toISOString(),
  };
}

export function registerAuthRoutes(app: FastifyInstance, ctx: AppContext): void {
  const { db, tokens } = ctx;

  const userByEmail = db.prepare('SELECT * FROM users WHERE email = ?');
  const userById = db.prepare('SELECT * FROM users WHERE id = ?');
  const userByApple = db.prepare('SELECT * FROM users WHERE apple_sub = ?');
  const insertUser = db.prepare(
    `INSERT INTO users (id, email, password_hash, apple_sub, display_name, created_at)
     VALUES (?, ?, ?, ?, ?, ?)`,
  );

  // 登录类接口单独收紧限流，防止撞库和验证码爆破。
  const strict = { config: { rateLimit: { max: 10, timeWindow: '1 minute' } } };

  /** 设置了邀请码时，创建新账号必须带上正确的邀请码。 */
  function requireInvite(provided: string | undefined): void {
    if (!ctx.config.inviteCode) return;
    if (!provided) throw new HttpError(403, 'invite_required', '注册需要邀请码');
    // 比较哈希而不是原文：长度固定，耗时不随猜对了几位而变化。
    const matches = timingSafeEqual(
      Buffer.from(sha256(provided), 'hex'),
      Buffer.from(sha256(ctx.config.inviteCode), 'hex'),
    );
    if (!matches) throw new HttpError(403, 'invite_invalid', '邀请码不正确');
  }

  /** 这个账号 24 小时内申请过几个验证码、总共输错过几次。 */
  const resetActivity = db.prepare(
    `SELECT COUNT(*) AS codes, COALESCE(SUM(attempts), 0) AS failures
     FROM password_resets WHERE user_id = ? AND expires_at > ?`,
  );
  function recentResets(userId: string): { codes: number; failures: number } {
    // 验证码的签发时间 = 过期时间 - 有效期。
    const since = Date.now() - RESET_WINDOW_MS + RESET_TTL_MS;
    return resetActivity.get(userId, since) as { codes: number; failures: number };
  }

  async function session(user: UserRow) {
    // 所有登录方式（密码、Apple、重置密码）最后都走这里，被封禁的账号一律拿不到令牌。
    // 走到这一步的人已经证明了身份，所以可以明说原因。
    if (user.disabled_at !== null) {
      throw new HttpError(403, 'account_disabled', '账号已被停用，如有疑问请联系管理员');
    }
    return { user: publicUser(user), ...(await tokens.issuePair(user.id)) };
  }

  app.post('/auth/register', strict, async (request, reply) => {
    const body = credentials.parse(request.body);
    // 先验邀请码：没有邀请码的人连“这个邮箱是否已注册”也问不出来。
    requireInvite(body.inviteCode);
    if (userByEmail.get(body.email)) {
      throw new HttpError(409, 'email_taken', '该邮箱已注册，请直接登录');
    }

    const id = randomUUID();
    const passwordHash = await hashPassword(body.password);
    try {
      insertUser.run(id, body.email, passwordHash, null, null, Date.now());
    } catch (error) {
      // 算密码哈希的这段时间里，另一个请求抢先用同一个邮箱注册成功了。
      if (error instanceof Error && error.message.includes('UNIQUE constraint failed')) {
        throw new HttpError(409, 'email_taken', '该邮箱已注册，请直接登录');
      }
      throw error;
    }
    reply.code(201);
    return session(userById.get(id) as unknown as UserRow);
  });

  app.post('/auth/login', strict, async (request) => {
    const body = loginBody.parse(request.body);
    const user = userByEmail.get(body.email) as UserRow | undefined;

    if (!user?.password_hash) {
      await burnPasswordCheck(body.password);
      throw new HttpError(401, 'invalid_credentials', '邮箱或密码不正确');
    }
    if (!(await verifyPassword(user.password_hash, body.password))) {
      throw new HttpError(401, 'invalid_credentials', '邮箱或密码不正确');
    }
    return session(user);
  });

  app.post('/auth/apple', strict, async (request) => {
    const body = appleBody.parse(request.body);
    const identity = await ctx.verifyApple(body.identityToken, body.nonce);

    let user = userByApple.get(identity.sub) as UserRow | undefined;
    if (!user) {
      requireInvite(body.inviteCode);
      // 邮箱已被密码账号占用时不自动合并：密码账号的邮箱未经验证，
      // 自动合并会让抢注者接管真正邮箱主人的 Apple 登录。
      const emailFree = identity.email !== null && !userByEmail.get(identity.email);
      const id = randomUUID();
      insertUser.run(
        id,
        emailFree ? identity.email : null,
        null,
        identity.sub,
        body.displayName || null,
        Date.now(),
      );
      user = userById.get(id) as unknown as UserRow;
    }
    return session(user);
  });

  app.post('/auth/refresh', async (request) => {
    const body = refreshBody.parse(request.body);
    return tokens.rotate(body.refreshToken);
  });

  app.post('/auth/logout', async (request, reply) => {
    const body = refreshBody.parse(request.body);
    tokens.revoke(body.refreshToken);
    reply.code(204);
  });

  app.post('/auth/forgot', strict, async (request, reply) => {
    const body = forgotBody.parse(request.body);
    const user = userByEmail.get(body.email) as UserRow | undefined;

    // 无论邮箱是否存在都返回成功，避免泄露注册情况。
    const now = Date.now();
    db.prepare('DELETE FROM password_resets WHERE expires_at < ?').run(now - RESET_WINDOW_MS);

    const recent = user ? recentResets(user.id) : null;
    if (user && recent && recent.codes < RESET_MAX_CODES && recent.failures < RESET_MAX_FAILURES) {
      const code = String(randomInt(0, 1_000_000)).padStart(6, '0');
      // 旧验证码作废但保留记录：它们的试错次数要继续计入总量。
      db.prepare('UPDATE password_resets SET used_at = ? WHERE user_id = ? AND used_at IS NULL').run(
        now,
        user.id,
      );
      db.prepare(
        'INSERT INTO password_resets (id, user_id, code_hash, expires_at) VALUES (?, ?, ?, ?)',
      ).run(randomUUID(), user.id, sha256(`${user.id}:${code}`), Date.now() + RESET_TTL_MS);

      // 不等发信完成就返回：否则“邮箱存在时慢、不存在时快”，从响应时间就能探出谁注册过。
      void ctx.mailer.sendPasswordResetCode(body.email, code).catch((error: unknown) => {
        request.log.error({ err: error }, '发送重置邮件失败');
      });
    }
    reply.code(204);
  });

  app.post('/auth/reset', strict, async (request) => {
    const body = resetBody.parse(request.body);
    const invalid = new HttpError(400, 'invalid_code', '验证码不正确或已过期');

    const user = userByEmail.get(body.email) as UserRow | undefined;
    if (!user) throw invalid;

    const reset = db
      .prepare(
        'SELECT id, code_hash, expires_at, attempts FROM password_resets WHERE user_id = ? AND used_at IS NULL',
      )
      .get(user.id) as
      | { id: string; code_hash: string; expires_at: number; attempts: number }
      | undefined;
    if (!reset || reset.expires_at < Date.now() || reset.attempts >= RESET_MAX_ATTEMPTS) throw invalid;
    if (recentResets(user.id).failures >= RESET_MAX_FAILURES) throw invalid;

    if (reset.code_hash !== sha256(`${user.id}:${body.code}`)) {
      db.prepare('UPDATE password_resets SET attempts = attempts + 1 WHERE id = ?').run(reset.id);
      throw invalid;
    }

    db.prepare('UPDATE password_resets SET used_at = ? WHERE id = ?').run(Date.now(), reset.id);
    db.prepare('UPDATE users SET password_hash = ? WHERE id = ?').run(
      await hashPassword(body.password),
      user.id,
    );
    // 改密后踢掉所有旧设备，再给当前设备发新令牌。
    tokens.revokeAllForUser(user.id);
    return session(userById.get(user.id) as unknown as UserRow);
  });

  app.get('/me', async (request) => {
    const userId = await requireUser(ctx, request);
    return {
      user: publicUser(userById.get(userId) as unknown as UserRow),
      usage: {
        usedSeconds: ctx.usage.usedSeconds(userId),
        limitSeconds: ctx.usage.limitSeconds(userId),
      },
    };
  });

  app.delete('/me', async (request, reply) => {
    const userId = await requireUser(ctx, request);
    // 先断开这个账号正在进行的传译：会话结算用量时账号必须还在。
    ctx.relays.closeUser(userId);
    // 外键 ON DELETE CASCADE 会一并清掉令牌、用量等所有关联数据。
    db.prepare('DELETE FROM users WHERE id = ?').run(userId);
    reply.code(204);
  });
}
