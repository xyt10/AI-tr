import { randomBytes } from 'node:crypto';

export interface Config {
  env: 'development' | 'production' | 'test';
  port: number;
  host: string;
  /** 服务前面有几层反向代理；0 表示直接对外。 */
  trustProxy: number;
  databasePath: string;

  jwtSecret: string;
  accessTtlSeconds: number;
  refreshTtlDays: number;
  /** 刚被换掉的刷新令牌在这段时间内再次出现时仍然接受；0 表示不留宽限。 */
  refreshGraceSeconds: number;

  openaiApiKey: string | null;
  openaiBaseUrl: string;
  openaiWsUrl: string;
  translateModel: string;
  transcribeModel: string;

  appleBundleId: string | null;
  appleJwksUrl: string;

  dailyLimitSeconds: number;
  /** 所有用户加起来每天的上限；0 表示不设上限。 */
  globalDailyLimitSeconds: number;
  /** 设置后，新账号注册必须提供这个邀请码。 */
  inviteCode: string | null;
  /** 是否允许 App 直连 OpenAI。直连的用量服务器无法核实，默认关闭。 */
  directRoute: boolean;
  /** 中转每隔这么久探测一次客户端是否还在；0 表示不探测。 */
  relayHeartbeatSeconds: number;

  smtpUrl: string | null;
  mailFrom: string;
}

/** 输出语言，取自 gpt-realtime-translate 文档列出的 13 种。 */
export const OUTPUT_LANGUAGES = [
  'zh', 'en', 'ja', 'ko', 'es', 'pt', 'fr', 'de', 'ru', 'it', 'hi', 'id', 'vi',
] as const;
export type OutputLanguage = (typeof OUTPUT_LANGUAGES)[number];

function nonEmpty(value: string | undefined): string | null {
  const trimmed = value?.trim();
  return trimmed ? trimmed : null;
}

function seconds(value: string | undefined, fallback: number): number {
  const parsed = Number.parseFloat(value ?? '');
  return Number.isFinite(parsed) && parsed >= 0 ? parsed : fallback;
}

function int(value: string | undefined, fallback: number): number {
  const parsed = Number.parseInt(value ?? '', 10);
  return Number.isFinite(parsed) ? parsed : fallback;
}

/**
 * 只信任紧挨着本服务的那几层代理写入的地址。
 * 不能无条件信任整个 X-Forwarded-For：最左边的值是客户端自己填的，
 * 信了它，任何人都可以每次请求换一个假 IP 来绕过限流。
 */
function proxyHops(value: string | undefined): number {
  if (value === 'true') return 1;
  return Math.max(0, int(value, 0));
}

/** 数据库文件的位置。单独拿出来是因为命令行工具只需要它，不需要其余那些必填项。 */
export function databasePath(source: Record<string, string | undefined> = process.env): string {
  return nonEmpty(source.DATABASE_PATH) ?? './data/yisheng.db';
}

export function loadConfig(source: Record<string, string | undefined> = process.env): Config {
  const rawEnv = source.NODE_ENV;
  const env: Config['env'] =
    rawEnv === 'production' ? 'production' : rawEnv === 'test' ? 'test' : 'development';

  let jwtSecret = nonEmpty(source.JWT_SECRET);
  if (!jwtSecret) {
    if (env === 'production') {
      throw new Error('JWT_SECRET 未设置。生产环境必须提供至少 32 个字符的随机密钥。');
    }
    jwtSecret = randomBytes(48).toString('base64url');
    console.warn('[config] JWT_SECRET 未设置，已生成临时密钥：重启后所有登录都会失效。');
  }
  if (jwtSecret.length < 32) {
    throw new Error('JWT_SECRET 太短，至少需要 32 个字符。');
  }

  const openaiApiKey = nonEmpty(source.OPENAI_API_KEY);
  if (!openaiApiKey && env !== 'test') {
    console.warn('[config] OPENAI_API_KEY 未设置，传译相关接口将返回 503。');
  }

  const { smtpUrl, mailFrom } = mailSettings(source, env);

  return {
    env,
    port: int(source.PORT, 8787),
    host: nonEmpty(source.HOST) ?? '0.0.0.0',
    trustProxy: proxyHops(source.TRUST_PROXY),
    databasePath: databasePath(source),

    jwtSecret,
    accessTtlSeconds: int(source.ACCESS_TTL_SECONDS, 15 * 60),
    refreshTtlDays: int(source.REFRESH_TTL_DAYS, 60),
    refreshGraceSeconds: seconds(source.REFRESH_GRACE_SECONDS, 60),

    openaiApiKey,
    openaiBaseUrl: (nonEmpty(source.OPENAI_BASE_URL) ?? 'https://api.openai.com').replace(/\/+$/, ''),
    openaiWsUrl: (nonEmpty(source.OPENAI_WS_URL) ?? 'wss://api.openai.com').replace(/\/+$/, ''),
    translateModel: nonEmpty(source.TRANSLATE_MODEL) ?? 'gpt-realtime-translate',
    transcribeModel: nonEmpty(source.TRANSCRIBE_MODEL) ?? 'gpt-realtime-whisper',

    appleBundleId: nonEmpty(source.APPLE_BUNDLE_ID),
    appleJwksUrl: nonEmpty(source.APPLE_JWKS_URL) ?? 'https://appleid.apple.com/auth/keys',

    dailyLimitSeconds: Math.max(0, int(source.DAILY_MINUTES_LIMIT, 60)) * 60,
    globalDailyLimitSeconds: Math.max(0, int(source.GLOBAL_DAILY_MINUTES_LIMIT, 600)) * 60,
    inviteCode: nonEmpty(source.INVITE_CODE),
    directRoute: source.DIRECT_ROUTE === 'true',
    relayHeartbeatSeconds: seconds(source.RELAY_HEARTBEAT_SECONDS, 25),

    smtpUrl,
    mailFrom,
  };
}

const PLACEHOLDER_MAIL_FROM = '译声 <no-reply@example.com>';

/**
 * 发信配置。生产环境缺了它就拒绝启动：
 * 没有 SMTP 时验证码只会写进服务器日志，用户收不到，能看日志的人却看得到。
 */
function mailSettings(
  source: Record<string, string | undefined>,
  env: Config['env'],
): Pick<Config, 'smtpUrl' | 'mailFrom'> {
  const smtpUrl = nonEmpty(source.SMTP_URL);
  if (smtpUrl) {
    // 地址写错时在启动阶段就报出来，而不是等到第一个用户找回密码时才发现。
    const protocol = URL.canParse(smtpUrl) ? new URL(smtpUrl).protocol : null;
    if (protocol !== 'smtp:' && protocol !== 'smtps:') {
      throw new Error('SMTP_URL 格式不对，应形如 smtps://用户名:密码@smtp.example.com:465。');
    }
  }

  const mailFrom = nonEmpty(source.MAIL_FROM);
  if (env === 'production') {
    if (!smtpUrl) {
      throw new Error('SMTP_URL 未设置。生产环境必须配置发信服务，否则用户收不到找回密码的验证码。');
    }
    // example.com 是示例里的占位域名，用它发信会被收件方拒收。
    if (!mailFrom || /@example\.com(?![\w.-])/i.test(mailFrom)) {
      throw new Error('MAIL_FROM 未设置或仍是示例值。生产环境必须填你自己域名下的发件地址。');
    }
  }

  return { smtpUrl, mailFrom: mailFrom ?? PLACEHOLDER_MAIL_FROM };
}
