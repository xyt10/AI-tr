import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { loadConfig } from '../src/config.ts';

describe('发信配置', () => {
  const production = {
    NODE_ENV: 'production',
    JWT_SECRET: 'test-secret-test-secret-test-secret-test',
    OPENAI_API_KEY: 'sk-test',
  };
  const mail = { SMTP_URL: 'smtps://user:pass@smtp.yourdomain.com:465', MAIL_FROM: '译声 <no-reply@yourdomain.com>' };

  it('生产环境没有 SMTP_URL 时拒绝启动', () => {
    assert.throws(() => loadConfig({ ...production, MAIL_FROM: mail.MAIL_FROM }), /SMTP_URL 未设置/);
    assert.throws(() => loadConfig({ ...production, ...mail, SMTP_URL: '  ' }), /SMTP_URL 未设置/);
  });

  it('生产环境的发件人不能缺，也不能是示例值', () => {
    assert.throws(() => loadConfig({ ...production, SMTP_URL: mail.SMTP_URL }), /MAIL_FROM/);
    assert.throws(
      () => loadConfig({ ...production, ...mail, MAIL_FROM: '译声 <no-reply@example.com>' }),
      /MAIL_FROM/,
    );
  });

  it('两项都填好时生产环境正常启动', () => {
    const config = loadConfig({ ...production, ...mail });
    assert.equal(config.smtpUrl, mail.SMTP_URL);
    assert.equal(config.mailFrom, mail.MAIL_FROM);
  });

  it('开发环境可以不配置发信', () => {
    const config = loadConfig({ ...production, NODE_ENV: 'development' });
    assert.equal(config.smtpUrl, null);
  });

  it('SMTP_URL 写错时任何环境都报错', () => {
    for (const env of ['production', 'development']) {
      assert.throws(
        () => loadConfig({ ...production, ...mail, NODE_ENV: env, SMTP_URL: 'smtp.yourdomain.com:465' }),
        /SMTP_URL 格式不对/,
      );
      assert.throws(
        () => loadConfig({ ...production, ...mail, NODE_ENV: env, SMTP_URL: 'https://smtp.yourdomain.com' }),
        /SMTP_URL 格式不对/,
      );
    }
  });
});

describe('额度配置', () => {
  it('负数的每日额度按 0 处理，而不是变成负的剩余时长', () => {
    const config = loadConfig({
      NODE_ENV: 'test',
      JWT_SECRET: 'test-secret-test-secret-test-secret-test',
      DAILY_MINUTES_LIMIT: '-5',
      GLOBAL_DAILY_MINUTES_LIMIT: '-5',
    });
    assert.equal(config.dailyLimitSeconds, 0);
    assert.equal(config.globalDailyLimitSeconds, 0);
  });
});
