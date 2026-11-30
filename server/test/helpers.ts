import type { FastifyInstance } from 'fastify';
import { buildApp } from '../src/app.ts';
import type { AppleVerifier } from '../src/auth/apple.ts';
import { loadConfig } from '../src/config.ts';
import type { Mailer } from '../src/mail.ts';
import type { Config } from '../src/config.ts';
import { openDatabase } from '../src/db.ts';
import type { DB } from '../src/db.ts';

export interface TestApp {
  app: FastifyInstance;
  db: DB;
  config: Config;
  /** 找回密码时“发出”的验证码，按邮箱记录 */
  mailbox: Map<string, string>;
  close(): Promise<void>;
}

export async function createTestApp(
  env: Record<string, string> = {},
  overrides: { verifyApple?: AppleVerifier; mailer?: Mailer } = {},
): Promise<TestApp> {
  const config = loadConfig({
    NODE_ENV: 'test',
    JWT_SECRET: 'test-secret-test-secret-test-secret-test',
    OPENAI_API_KEY: 'sk-test',
    ...env,
  });
  const db = openDatabase(':memory:');
  const mailbox = new Map<string, string>();

  const app = await buildApp({
    config,
    db,
    verifyApple: overrides.verifyApple,
    mailer: overrides.mailer ?? {
      async sendPasswordResetCode(to, code) {
        mailbox.set(to, code);
      },
    },
  });

  return {
    app,
    db,
    config,
    mailbox,
    async close() {
      await app.close();
      db.close();
    },
  };
}

export interface Session {
  accessToken: string;
  refreshToken: string;
  user: { id: string; email: string | null };
}

export async function register(
  app: FastifyInstance,
  email = 'user@example.com',
  password = 'correct-horse',
): Promise<Session> {
  const response = await app.inject({ method: 'POST', url: '/auth/register', payload: { email, password } });
  if (response.statusCode !== 201) throw new Error(`register failed: ${response.body}`);
  return response.json() as Session;
}

export const bearer = (token: string) => ({ authorization: `Bearer ${token}` });
