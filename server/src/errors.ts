/** 会被统一错误处理器转成 `{ error: { code, message } }` 的业务错误。 */
export class HttpError extends Error {
  readonly status: number;
  readonly code: string;

  constructor(status: number, code: string, message: string) {
    super(message);
    this.status = status;
    this.code = code;
  }
}

/** 额度用完：`reason` 来自 `UsageService.exhausted`。 */
export function quotaError(reason: 'user' | 'global'): HttpError {
  return reason === 'user'
    ? new HttpError(429, 'quota_exceeded', '今日传译时长已用完，明天再来吧')
    : new HttpError(429, 'service_quota_exceeded', '今日服务的总额度已用完，明天再来吧');
}

export const unauthorized = (message = '请先登录') => new HttpError(401, 'unauthorized', message);
