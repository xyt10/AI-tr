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
  // 只建一次：nodemailer 的 transport 可以复用，没必要每封信都重新创建。
  let transport: Promise<import('nodemailer').Transporter> | null = null;
  return {
    async sendPasswordResetCode(to, code) {
      transport ??= import('nodemailer')
        .then(({ createTransport }) => createTransport(smtpUrl))
        .catch((error: unknown) => {
          transport = null; // 下次再试，而不是永远卡在这次失败上
          throw error;
        });
      await (await transport).sendMail({
        from: config.mailFrom,
        to,
        subject: `译声验证码：${code}`,
        text: `你正在重置译声的登录密码。\n\n验证码：${code}\n\n15 分钟内有效。如果不是你本人操作，请忽略这封邮件。`,
      });
    },
  };
}
