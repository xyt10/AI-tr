import { createHash, randomBytes, randomUUID } from 'node:crypto';
import { SignJWT, jwtVerify } from 'jose';
import type { Config } from '../config.ts';
import type { DB } from '../db.ts';
import { unauthorized } from '../errors.ts';

const ISSUER = 'yisheng';

export interface TokenPair {
  accessToken: string;
  refreshToken: string;
  /** access token 的有效秒数 */
  expiresIn: number;
}

export interface TokenService {
  issuePair(userId: string): Promise<TokenPair>;
  verifyAccess(token: string): Promise<string>;
  rotate(refreshToken: string): Promise<TokenPair>;
  revoke(refreshToken: string): void;
  revokeAllForUser(userId: string): void;
}

export function sha256(value: string): string {
  return createHash('sha256').update(value).digest('hex');
}

interface RefreshRow {
  id: string;
  user_id: string;
  family_id: string;
  expires_at: number;
  revoked_at: number | null;
  replaced_at: number | null;
}

export function createTokenService(db: DB, config: Config): TokenService {
  const key = new TextEncoder().encode(config.jwtSecret);

  const insert = db.prepare(
    `INSERT INTO refresh_tokens (id, user_id, family_id, token_hash, expires_at, created_at)
     VALUES (?, ?, ?, ?, ?, ?)`,
  );
  const findByHash = db.prepare(
    'SELECT id, user_id, family_id, expires_at, revoked_at, replaced_at FROM refresh_tokens WHERE token_hash = ?',
  );
  const revokeById = db.prepare(
    'UPDATE refresh_tokens SET revoked_at = ? WHERE id = ? AND revoked_at IS NULL',
  );
  const replaceById = db.prepare(
    'UPDATE refresh_tokens SET revoked_at = ?, replaced_at = ? WHERE id = ? AND revoked_at IS NULL',
  );
  /** 这条链上有没有被主动作废的令牌（退出登录、改密码、发现重放）。 */
  const familyRevoked = db.prepare(
    'SELECT 1 FROM refresh_tokens WHERE family_id = ? AND revoked_at IS NOT NULL AND replaced_at IS NULL LIMIT 1',
  );
  const revokeFamily = db.prepare(
    'UPDATE refresh_tokens SET revoked_at = ? WHERE family_id = ? AND revoked_at IS NULL',
  );
  const revokeUser = db.prepare(
    'UPDATE refresh_tokens SET revoked_at = ? WHERE user_id = ? AND revoked_at IS NULL',
  );
  const purgeExpired = db.prepare('DELETE FROM refresh_tokens WHERE expires_at < ?');

  function signAccess(userId: string): Promise<string> {
    return new SignJWT({})
      .setProtectedHeader({ alg: 'HS256' })
      .setIssuer(ISSUER)
      .setSubject(userId)
      .setIssuedAt()
      .setExpirationTime(`${config.accessTtlSeconds}s`)
      .sign(key);
  }

  function issueRefresh(userId: string, familyId: string): string {
    const raw = randomBytes(32).toString('base64url');
    const now = Date.now();
    const expiresAt = now + config.refreshTtlDays * 24 * 60 * 60 * 1000;
    insert.run(randomUUID(), userId, familyId, sha256(raw), expiresAt, now);
    return raw;
  }

  async function pair(userId: string, familyId: string): Promise<TokenPair> {
    return {
      accessToken: await signAccess(userId),
      refreshToken: issueRefresh(userId, familyId),
      expiresIn: config.accessTtlSeconds,
    };
  }

  return {
    issuePair(userId) {
      purgeExpired.run(Date.now());
      return pair(userId, randomUUID());
    },

    async verifyAccess(token) {
      try {
        const { payload } = await jwtVerify(token, key, { issuer: ISSUER, algorithms: ['HS256'] });
        if (!payload.sub) throw new Error('missing sub');
        return payload.sub;
      } catch {
        throw unauthorized('登录已过期，请重新登录');
      }
    },

    async rotate(refreshToken) {
      const row = findByHash.get(sha256(refreshToken)) as RefreshRow | undefined;
      if (!row) throw unauthorized('登录已失效，请重新登录');

      const now = Date.now();
      if (row.revoked_at !== null) {
        // 刚换发过又马上拿旧令牌来：多半是上一次的响应没送到手机（超时、切换网络），
        // 手机手里仍是旧令牌。这时再发一对，而不是把用户踢下线。
        const justReplaced =
          row.replaced_at !== null && now - row.replaced_at <= config.refreshGraceSeconds * 1000;
        if (justReplaced && row.expires_at >= now && !familyRevoked.get(row.family_id)) {
          return pair(row.user_id, row.family_id);
        }
        // 过了宽限期的旧令牌再次出现，说明它可能被窃取：整条链全部作废。
        revokeFamily.run(now, row.family_id);
        throw unauthorized('登录已失效，请重新登录');
      }
      if (row.expires_at < now) throw unauthorized('登录已过期，请重新登录');

      replaceById.run(now, now, row.id);
      return pair(row.user_id, row.family_id);
    },

    revoke(refreshToken) {
      const row = findByHash.get(sha256(refreshToken)) as RefreshRow | undefined;
      if (row) revokeById.run(Date.now(), row.id);
    },

    revokeAllForUser(userId) {
      revokeUser.run(Date.now(), userId);
    },
  };
}
