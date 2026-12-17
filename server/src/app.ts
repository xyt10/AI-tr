import rateLimit from '@fastify/rate-limit';
import websocket from '@fastify/websocket';
import Fastify from 'fastify';
import type { FastifyInstance, FastifyReply } from 'fastify';
import { ZodError } from 'zod';
import { registerAdminRoutes } from './admin/routes.ts';
import { createAppleVerifier } from './auth/apple.ts';
import type { AppleVerifier } from './auth/apple.ts';
import { registerAuthRoutes } from './auth/routes.ts';
import { createTokenService } from './auth/tokens.ts';
import type { Config } from './config.ts';
import { createRelayRegistry } from './context.ts';
import type { AppContext } from './context.ts';
import type { DB } from './db.ts';
import { HttpError } from './errors.ts';
import { createMailer } from './mail.ts';
import type { Mailer } from './mail.ts';
import { registerClientSecretRoutes } from './realtime/clientSecret.ts';
import { registerRelayRoute } from './realtime/relay.ts';
import { createUsageService } from './usage.ts';

export interface AppOptions {
  config: Config;
  db: DB;
  /** 测试时可替换 */
  verifyApple?: AppleVerifier;
  mailer?: Mailer;
}

export async function buildApp(options: AppOptions): Promise<FastifyInstance> {
  const { config, db } = options;

  const app = Fastify({
    logger: config.env === 'test' ? false : { level: 'info' },
    // 只信任离本服务最近的这几跳代理；配置为 0 时谁也不信。
    trustProxy: (_address: string, hop: number) => hop < config.trustProxy,
    bodyLimit: 64 * 1024,
  });

  const ctx: AppContext = {
    config,
    db,
    tokens: createTokenService(db, config),
    usage: createUsageService(db, config),
    mailer: options.mailer ?? createMailer(config),
    verifyApple: options.verifyApple ?? createAppleVerifier(config),
    relays: createRelayRegistry(),
  };

  /**
   * 错误码同时放进响应头 `X-Error-Code`：WebSocket 握手失败时，
   * App 的 WebSocket 库只拿得到状态码和响应头、读不到响应体，
   * 而同是 429 的“额度用完”和“请求太频繁”必须区分开（前者不该重试，后者稍后重试即可）。
   */
  function sendError(reply: FastifyReply, status: number, code: string, message: string) {
    return reply.code(status).header('X-Error-Code', code).send({ error: { code, message } });
  }

  app.setErrorHandler((error: unknown, request, reply) => {
    if (error instanceof HttpError) {
      return sendError(reply, error.status, error.code, error.message);
    }
    if (error instanceof ZodError) {
      return sendError(reply, 400, 'invalid_request', error.issues[0]?.message ?? '请求参数不正确');
    }

    const status = (error as { statusCode?: number }).statusCode;
    if (status === 429) {
      return sendError(reply, 429, 'rate_limited', '操作太频繁，请稍后再试');
    }
    if (typeof status === 'number' && status >= 400 && status < 500) {
      return sendError(reply, status, 'invalid_request', '请求参数不正确');
    }

    request.log.error({ err: error }, '未处理的错误');
    return sendError(reply, 500, 'internal', '服务器开小差了，请稍后再试');
  });

  await app.register(rateLimit, { max: 120, timeWindow: '1 minute' });
  // 一个 200ms 的 24kHz PCM16 音频块 base64 后约 13KB，256KB 上限绰绰有余。
  await app.register(websocket, { options: { maxPayload: 256 * 1024 } });

  app.get('/health', async () => ({ ok: true }));

  registerAuthRoutes(app, ctx);
  registerClientSecretRoutes(app, ctx);
  registerRelayRoute(app, ctx);
  registerAdminRoutes(app, ctx);

  return app;
}
