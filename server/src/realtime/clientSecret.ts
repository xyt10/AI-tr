import { randomUUID } from 'node:crypto';
import type { FastifyInstance } from 'fastify';
import { z } from 'zod';
import { OUTPUT_LANGUAGES } from '../config.ts';
import type { AppContext } from '../context.ts';
import { requireUser } from '../context.ts';
import { HttpError, quotaError } from '../errors.ts';
import { safetyIdentifier, sessionConfig, translationWsUrl } from './session.ts';

const mintBody = z.object({ language: z.enum(OUTPUT_LANGUAGES) });
const usageBody = z.object({ mintId: z.uuid(), seconds: z.number().min(0).max(24 * 60 * 60) });

/**
 * OpenAI 的两份文档对返回体的描述不一致（`value` 与 `session.client_secret`），
 * 这里把见过的形态都兼容掉。
 */
export function extractClientSecret(json: unknown): { value: string; expiresAt: number | null } | null {
  const root = (json ?? {}) as Record<string, any>;
  const candidates = [root, root.client_secret, root.session?.client_secret];

  for (const candidate of candidates) {
    if (typeof candidate === 'string' && candidate) {
      return { value: candidate, expiresAt: numberOrNull(root.expires_at) };
    }
    if (candidate && typeof candidate.value === 'string' && candidate.value) {
      return {
        value: candidate.value,
        expiresAt: numberOrNull(candidate.expires_at) ?? numberOrNull(root.expires_at),
      };
    }
  }
  return null;
}

function numberOrNull(value: unknown): number | null {
  return typeof value === 'number' && Number.isFinite(value) ? value : null;
}

export function registerClientSecretRoutes(app: FastifyInstance, ctx: AppContext): void {
  const { config, db, usage } = ctx;

  /** 直连路线：给已登录用户签发一个只能开翻译会话的短期令牌。 */
  app.post(
    '/realtime/client-secret',
    { config: { rateLimit: { max: 20, timeWindow: '1 minute' } } },
    async (request) => {
      const userId = await requireUser(ctx, request);
      const body = mintBody.parse(request.body);

      // 直连时音频不经过服务器：用了多久只能听客户端自己报，改过的客户端可以少报甚至不报，
      // 服务器既核实不了也掐不断这条连接。所以默认关闭，只在信得过所有账号时才打开。
      if (!config.directRoute) {
        throw new HttpError(403, 'direct_disabled', '服务器未开启直连线路，请在设置里把线路改为“自动”或“中转”');
      }
      if (!config.openaiApiKey) {
        throw new HttpError(503, 'openai_not_configured', '服务器尚未配置 OpenAI 密钥');
      }
      const exhausted = usage.exhausted(userId);
      if (exhausted) throw quotaError(exhausted);

      const session = sessionConfig(config, body.language);
      let response: Response;
      try {
        response = await fetch(`${config.openaiBaseUrl}/v1/realtime/translations/client_secrets`, {
          method: 'POST',
          headers: {
            Authorization: `Bearer ${config.openaiApiKey}`,
            'Content-Type': 'application/json',
            'OpenAI-Safety-Identifier': safetyIdentifier(userId),
          },
          body: JSON.stringify({ session }),
          signal: AbortSignal.timeout(10_000),
        });
      } catch (error) {
        request.log.error({ err: error }, '请求 OpenAI 签发令牌失败');
        throw new HttpError(502, 'upstream_unreachable', '暂时连不上翻译服务，请稍后再试');
      }

      if (!response.ok) {
        request.log.error(
          { status: response.status, body: (await response.text()).slice(0, 500) },
          'OpenAI 拒绝签发令牌',
        );
        throw new HttpError(502, 'upstream_error', '翻译服务暂时不可用，请稍后再试');
      }

      const secret = extractClientSecret(await response.json());
      if (!secret) {
        request.log.error('OpenAI 返回体中找不到 client secret');
        throw new HttpError(502, 'upstream_error', '翻译服务暂时不可用，请稍后再试');
      }

      const mintId = randomUUID();
      db.prepare('INSERT INTO mints (id, user_id, created_at) VALUES (?, ?, ?)').run(
        mintId,
        userId,
        Date.now(),
      );

      return {
        mintId,
        clientSecret: secret.value,
        expiresAt: secret.expiresAt,
        url: translationWsUrl(config),
        // 直连时 App 连上后原样作为 session.update 发出，与中转路线由服务器代发的配置保持一致。
        session,
        remainingSeconds: usage.remainingSeconds(userId),
      };
    },
  );

  /**
   * 直连会话结束后由客户端回报时长。服务器看不到直连的音频流，
   * 只能把回报值钳制在“签发至今”的真实时间之内，且每个令牌只记一次。
   * 这只防得住多报，防不住少报——见上面关于直连开关的说明。
   */
  app.post('/realtime/usage', async (request, reply) => {
    const userId = await requireUser(ctx, request);
    const body = usageBody.parse(request.body);

    const mint = db
      .prepare('SELECT created_at, reported_seconds FROM mints WHERE id = ? AND user_id = ?')
      .get(body.mintId, userId) as { created_at: number; reported_seconds: number | null } | undefined;

    if (mint && mint.reported_seconds === null) {
      const elapsed = Math.ceil((Date.now() - mint.created_at) / 1000);
      const seconds = Math.min(Math.round(body.seconds), elapsed);
      db.prepare('UPDATE mints SET reported_seconds = ? WHERE id = ?').run(seconds, body.mintId);
      usage.addSeconds(userId, seconds);
    }
    reply.code(204);
  });
}
