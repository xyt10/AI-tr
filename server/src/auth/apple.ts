import { createRemoteJWKSet, jwtVerify } from 'jose';
import type { JWTVerifyGetKey } from 'jose';
import type { Config } from '../config.ts';
import { HttpError } from '../errors.ts';
import { sha256 } from './tokens.ts';

export interface AppleIdentity {
  sub: string;
  email: string | null;
}

export type AppleVerifier = (identityToken: string, rawNonce: string) => Promise<AppleIdentity>;

/**
 * 校验 Sign in with Apple 返回的 identityToken。
 * App 端把 SHA256(rawNonce) 交给 Apple，Apple 原样写进 token 的 nonce 字段；
 * 这里用客户端上送的 rawNonce 重新计算并比对，防止 token 被重放。
 */
export function createAppleVerifier(config: Config, jwks?: JWTVerifyGetKey): AppleVerifier {
  let keySet = jwks;

  return async (identityToken, rawNonce) => {
    if (!config.appleBundleId) {
      throw new HttpError(503, 'apple_not_configured', '服务器尚未配置 Apple 登录');
    }
    keySet ??= createRemoteJWKSet(new URL(config.appleJwksUrl));

    let payload;
    try {
      ({ payload } = await jwtVerify(identityToken, keySet, {
        issuer: 'https://appleid.apple.com',
        audience: config.appleBundleId,
      }));
    } catch {
      throw new HttpError(401, 'apple_token_invalid', 'Apple 登录校验失败，请重试');
    }

    if (!payload.sub || payload.nonce !== sha256(rawNonce)) {
      throw new HttpError(401, 'apple_token_invalid', 'Apple 登录校验失败，请重试');
    }

    const email = typeof payload.email === 'string' ? payload.email.toLowerCase() : null;
    return { sub: payload.sub, email };
  };
}
