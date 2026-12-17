import type { FastifyInstance, FastifyRequest } from 'fastify';
import WebSocket from 'ws';
import { z } from 'zod';
import { OUTPUT_LANGUAGES } from '../config.ts';
import type { OutputLanguage } from '../config.ts';
import type { AppContext } from '../context.ts';
import { requireUser } from '../context.ts';
import { HttpError, quotaError } from '../errors.ts';
import { safetyIdentifier, sessionConfig, translationWsUrl } from './session.ts';

const query = z.object({ lang: z.enum(OUTPUT_LANGUAGES) });

/**
 * 中转只放行送音频和结束会话这两种上行事件，避免被当成通用 OpenAI 代理。
 * 会话配置（模型、目标语言）由服务器自己发，不接受客户端的 `session.update`。
 */
const APPEND_EVENT = 'session.input_audio_buffer.append';
const ALLOWED_CLIENT_EVENTS = new Set([APPEND_EVENT, 'session.close']);

const MAX_PENDING = 100;
/**
 * 每个用户同时最多几条中转会话。额度每 10 秒才核一次，不限并发的话，
 * 同时开 N 条就能多用 N × 10 秒。对话模式两个方向各一条，再给断线重连时
 * 服务器还没察觉旧连接已断的那一小会儿留一条余量。
 */
export const MAX_RELAYS_PER_USER = 3;
const ACCOUNTING_INTERVAL_MS = 10_000;

/** 音频是 24kHz 单声道 16 位 PCM：每秒 48000 字节。 */
const PCM_BYTES_PER_SECOND = 48_000;
/**
 * 用量按连接时长计。为了让“连接时长”等于“送进去的音频时长”，
 * 上行音频不能跑在真实时间前面太多：允许先攒下这么多秒（重连时 App 会补发缓冲的音频），超出的丢弃。
 */
const AUDIO_BURST_SECONDS = 20;

/** 应用层关闭码（4000-4999 为私有区间） */
export const CLOSE_QUOTA = 4008;
export const CLOSE_UPSTREAM = 4502;
export const CLOSE_TOO_MANY = 4009;

interface RelayRequest extends FastifyRequest {
  relay?: { userId: string; language: OutputLanguage };
}

function errorEvent(code: string, message: string): string {
  return JSON.stringify({ type: 'error', error: { code, message } });
}

/**
 * 中转路线：App ⇄ 本服务 ⇄ OpenAI。
 * 协议与直连完全一致（透明转发 JSON 文本帧），区别只是鉴权换成 App 自己的登录令牌，
 * 并且服务器能精确计量时长。
 */
export function registerRelayRoute(app: FastifyInstance, ctx: AppContext): void {
  const { config, usage, relays } = ctx;

  app.get(
    '/realtime/relay',
    {
      websocket: true,
      // 鉴权和额度检查都放在升级握手之前，失败时直接返回普通 HTTP 错误。
      preValidation: async (request: RelayRequest) => {
        const userId = await requireUser(ctx, request);
        const { lang } = query.parse(request.query);

        if (!config.openaiApiKey) {
          throw new HttpError(503, 'openai_not_configured', '服务器尚未配置 OpenAI 密钥');
        }
        const exhausted = usage.exhausted(userId);
        if (exhausted) throw quotaError(exhausted);
        if ((relays.counts().get(userId) ?? 0) >= MAX_RELAYS_PER_USER) {
          // 不用 429：App 把握手 429 当成额度用完，不再重试；这里过一会儿旧连接断开后就能连上。
          throw new HttpError(409, 'too_many_sessions', '同时进行的传译太多，请稍后再试');
        }
        request.relay = { userId, language: lang };
      },
    },
    (client, request: RelayRequest) => {
      const { userId, language } = request.relay!;
      const log = request.log;

      // 握手前已经查过一次，但并发的几次握手可能同时通过：真正登记之前再查一遍。
      // 用普通关闭码而不发 error 事件，App 会把它当作断线，稍后重连。
      if ((relays.counts().get(userId) ?? 0) >= MAX_RELAYS_PER_USER) {
        client.close(CLOSE_TOO_MANY, 'too many sessions');
        return;
      }

      const upstream = new WebSocket(translationWsUrl(config), {
        headers: {
          Authorization: `Bearer ${config.openaiApiKey}`,
          'OpenAI-Safety-Identifier': safetyIdentifier(userId),
        },
        handshakeTimeout: 10_000,
      });

      const pending: string[] = [];
      const connectedAt = Date.now();
      /** 已放行的上行音频总时长。 */
      let audioSeconds = 0;
      let startedAt = 0;
      let accountedSeconds = 0;
      let timer: NodeJS.Timeout | null = null;
      let finished = false;
      /** 最近一次从客户端收到任何东西（音频、心跳）的时刻。 */
      let lastSeen = Date.now();

      /**
       * 把自上次结算以来的时长记到用户头上。
       * 这里跑在定时器和 WebSocket 回调里，抛出去的异常没人接，会让整个进程退出，所以必须自己兜住。
       */
      function settle(): boolean {
        if (!startedAt) return true;
        const elapsed = Math.floor((Date.now() - startedAt) / 1000);
        const delta = elapsed - accountedSeconds;
        accountedSeconds = elapsed;
        try {
          usage.addSeconds(userId, delta);
          return true;
        } catch (error) {
          log.error({ err: error }, '记录用量失败');
          return false;
        }
      }

      function finish(clientCode: number, reason: string): void {
        if (finished) return;
        finished = true;
        if (timer) clearInterval(timer);
        if (heartbeat) clearInterval(heartbeat);
        unregister();
        settle();

        if (client.readyState === WebSocket.OPEN) client.close(clientCode, reason);
        if (upstream.readyState === WebSocket.OPEN || upstream.readyState === WebSocket.CONNECTING) {
          upstream.close();
        }
      }

      const unregister = relays.add(userId, () => finish(1008, 'account closed'));

      // 手机突然断网时不会有关闭帧，连接看上去一直“开着”。不探测的话这条会话会一直计时扣额度。
      const heartbeatMs = config.relayHeartbeatSeconds * 1000;
      const heartbeat =
        heartbeatMs > 0
          ? setInterval(() => {
              if (Date.now() - lastSeen > heartbeatMs * 2) {
                log.info('客户端失联，结束中转会话');
                client.terminate();
                finish(1001, 'client timeout');
                return;
              }
              if (client.readyState === WebSocket.OPEN) client.ping();
            }, heartbeatMs)
          : null;
      const seen = (): void => {
        lastSeen = Date.now();
      };
      client.on('pong', seen);
      client.on('ping', seen);

      upstream.on('open', () => {
        upstream.send(JSON.stringify({ type: 'session.update', session: sessionConfig(config, language) }));
        for (const message of pending) upstream.send(message);
        pending.length = 0;

        startedAt = Date.now();
        timer = setInterval(() => {
          if (!settle()) {
            finish(1011, 'accounting failed');
            return;
          }
          const exhausted = usage.exhausted(userId);
          if (exhausted && client.readyState === WebSocket.OPEN) {
            const error = quotaError(exhausted);
            client.send(errorEvent(error.code, error.message));
            finish(CLOSE_QUOTA, 'quota exceeded');
          }
        }, ACCOUNTING_INTERVAL_MS);
      });

      upstream.on('message', (data, isBinary) => {
        if (client.readyState !== WebSocket.OPEN) return;
        client.send(isBinary ? data : data.toString());
      });

      upstream.on('unexpected-response', (_req, response) => {
        log.error({ status: response.statusCode }, 'OpenAI 拒绝了翻译会话');
        if (client.readyState === WebSocket.OPEN) {
          client.send(errorEvent('upstream_error', '翻译服务暂时不可用，请稍后再试'));
        }
        finish(CLOSE_UPSTREAM, 'upstream rejected');
      });

      upstream.on('error', (error) => {
        log.error({ err: error }, '与 OpenAI 的连接出错');
        if (client.readyState === WebSocket.OPEN) {
          client.send(errorEvent('upstream_error', '翻译服务连接中断'));
        }
        finish(CLOSE_UPSTREAM, 'upstream error');
      });

      upstream.on('close', () => finish(1000, 'upstream closed'));

      client.on('message', (data, isBinary) => {
        seen();
        if (isBinary) return;
        const text = data.toString();

        let event: { type?: unknown; audio?: unknown };
        try {
          event = JSON.parse(text) as { type?: unknown; audio?: unknown };
        } catch {
          return;
        }
        const type = event?.type;
        if (typeof type !== 'string' || !ALLOWED_CLIENT_EVENTS.has(type)) return;

        if (type === APPEND_EVENT) {
          if (typeof event.audio !== 'string') return;
          // base64 每 4 个字符是 3 个字节。
          const seconds = (event.audio.length * 3) / 4 / PCM_BYTES_PER_SECOND;
          const allowed = (Date.now() - connectedAt) / 1000 + AUDIO_BURST_SECONDS;
          if (audioSeconds + seconds > allowed) return;
          audioSeconds += seconds;
        }

        if (upstream.readyState === WebSocket.OPEN) {
          upstream.send(text);
        } else if (upstream.readyState === WebSocket.CONNECTING && pending.length < MAX_PENDING) {
          pending.push(text);
        }
      });

      client.on('close', () => finish(1000, 'client closed'));
      client.on('error', () => finish(1011, 'client error'));
    },
  );
}
