import type { Config } from './config.ts';

export interface Mailer {
  sendPasswordResetCode(to: string, code: string): Promise<void>;
}

export function createMailer(config: Config, log: (message: string) => void = console.log): Mailer {
  if (!config.smtpUrl) {
    return {
      async sendPasswordResetCode(to, code) {
        // 仅开发用途：没有配置 SMTP 时把验证码写进日志。生产环境走不到这里，config.ts 会拒绝启动。
        log(`[mail] 未配置 SMTP_URL，${to} 的重置验证码：${code}`);
      },
    };
  }

  const smtpUrl = config.smtpUrl;
  return {
    async sendPasswordResetCode(to, code) {
      const { createTransport } = await import('nodemailer');
      const transport = createTransport(smtpUrl);
      await transport.sendMail({
        from: config.mailFrom,
        to,
        subject: `译声验证码：${code}`,
        text: `你正在重置译声的登录密码。\n\n验证码：${code}\n\n15 分钟内有效。如果不是你本人操作，请忽略这封邮件。`,
      });
    },
  };
}
