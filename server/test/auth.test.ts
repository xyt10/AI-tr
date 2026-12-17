import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { afterEach, beforeEach, describe, test } from 'node:test';
import { SignJWT, createLocalJWKSet, exportJWK, generateKeyPair } from 'jose';
import { createAppleVerifier } from '../src/auth/apple.ts';
import { loadConfig } from '../src/config.ts';
import { bearer, createTestApp, register } from './helpers.ts';
import type { TestApp } from './helpers.ts';

let t: TestApp;
beforeEach(async () => {
  t = await createTestApp();
});
afterEach(() => t.close());

const post = (url: string, payload: unknown, headers: Record<string, string> = {}) =>
  t.app.inject({ method: 'POST', url, payload: payload as object, headers });

describe('邮箱注册与登录', () => {
  test('两个请求同时注册同一个邮箱：一个成功，另一个得到“已注册”', async () => {
    const attempt = () => post('/auth/register', { email: 'race@example.com', password: 'correct-horse' });
    const statuses = (await Promise.all([attempt(), attempt()])).map((r) => r.statusCode).sort();
    assert.deepEqual(statuses, [201, 409]);
  });

  test('注册返回用户和令牌，令牌可访问 /me', async () => {
    const session = await register(t.app, 'A@Example.com');
    assert.equal(session.user.email, 'a@example.com');

    const me = await t.app.inject({ method: 'GET', url: '/me', headers: bearer(session.accessToken) });
    assert.equal(me.statusCode, 200);
    assert.equal(me.json().user.id, session.user.id);
    assert.deepEqual(me.json().usage, { usedSeconds: 0, limitSeconds: 3600 });
  });

  test('密码不落库明文', async () => {
    await register(t.app);
    const row = t.db.prepare('SELECT password_hash FROM users').get() as { password_hash: string };
    assert.match(row.password_hash, /^\$argon2id\$/);
  });

  test('重复邮箱（忽略大小写）返回 409', async () => {
    await register(t.app, 'dup@example.com');
    const again = await post('/auth/register', { email: 'DUP@example.com', password: 'another-pass' });
    assert.equal(again.statusCode, 409);
    assert.equal(again.json().error.code, 'email_taken');
  });

  test('邮箱格式错误或密码太短返回 400', async () => {
    assert.equal((await post('/auth/register', { email: 'nope', password: 'long-enough' })).statusCode, 400);
    const short = await post('/auth/register', { email: 'a@b.co', password: 'short' });
    assert.equal(short.statusCode, 400);
    assert.equal(short.json().error.message, '密码至少 8 位');
  });

  test('密码正确可登录；密码错误和未注册邮箱返回同样的 401', async () => {
    await register(t.app, 'me@example.com', 'correct-horse');

    const ok = await post('/auth/login', { email: 'me@example.com', password: 'correct-horse' });
    assert.equal(ok.statusCode, 200);
    assert.ok(ok.json().accessToken);

    const wrong = await post('/auth/login', { email: 'me@example.com', password: 'wrong-password' });
    const unknown = await post('/auth/login', { email: 'ghost@example.com', password: 'wrong-password' });
    assert.equal(wrong.statusCode, 401);
    assert.deepEqual(wrong.json(), unknown.json());
  });

  test('没有令牌或令牌无效时 /me 返回 401', async () => {
    assert.equal((await t.app.inject({ method: 'GET', url: '/me' })).statusCode, 401);
    const bad = await t.app.inject({ method: 'GET', url: '/me', headers: bearer('garbage') });
    assert.equal(bad.statusCode, 401);
  });

  test('同一账号 1 分钟内登录超过 10 次被限流，换 IP 也不行', async () => {
    let last = 0;
    for (let i = 0; i < 11; i++) {
      const response = await t.app.inject({
        method: 'POST',
        url: '/auth/login',
        payload: { email: 'X@example.com ', password: 'whatever-1' },
        remoteAddress: `198.51.100.${i + 1}`,
      });
      last = response.statusCode;
    }
    assert.equal(last, 429);
  });

  test('同一 IP 登录不同账号：上限放宽到 30 次，共用出口 IP 的用户不会互相挤掉', async () => {
    const codes: number[] = [];
    for (let i = 0; i < 31; i++) {
      codes.push((await post('/auth/login', { email: `user${i}@example.com`, password: 'whatever-1' })).statusCode);
    }
    assert.ok(codes.slice(0, 30).every((code) => code === 401), codes.join(','));
    assert.equal(codes[30], 429);
  });

  test('在反向代理之后，伪造 X-Forwarded-For 不能绕过限流', async () => {
    const proxied = await createTestApp({ TRUST_PROXY: 'true' });
    let last = 0;
    for (let i = 0; i < 31; i++) {
      const response = await proxied.app.inject({
        method: 'POST',
        url: '/auth/login',
        // 左边是客户端每次伪造的地址，右边是代理追加的真实地址。
        // 每次换一个邮箱，避开按账号的限流，只看按 IP 的那一层。
        headers: { 'x-forwarded-for': `10.9.${i}.1, 203.0.113.7` },
        payload: { email: `x${i}@example.com`, password: 'whatever-1' },
      });
      last = response.statusCode;
    }
    await proxied.close();
    assert.equal(last, 429);
  });
});

describe('刷新令牌', () => {
  test('换发的响应丢失后，短时间内用旧令牌再刷新一次仍然成功', async () => {
    const session = await register(t.app);

    // 第一次刷新：服务器已处理，但假设响应没有送到手机。
    assert.equal((await post('/auth/refresh', { refreshToken: session.refreshToken })).statusCode, 200);

    const retry = await post('/auth/refresh', { refreshToken: session.refreshToken });
    assert.equal(retry.statusCode, 200);
    const me = await t.app.inject({ method: 'GET', url: '/me', headers: bearer(retry.json().accessToken) });
    assert.equal(me.statusCode, 200);
    assert.equal((await post('/auth/refresh', { refreshToken: retry.json().refreshToken })).statusCode, 200);
  });

  test('宽限期内用旧令牌补发时，上一次换出来的令牌随之作废：每条链只有一个有效令牌', async () => {
    const session = await register(t.app);
    const lost = (await post('/auth/refresh', { refreshToken: session.refreshToken })).json().refreshToken;
    const retry = await post('/auth/refresh', { refreshToken: session.refreshToken });
    assert.equal(retry.statusCode, 200);
    const again = await post('/auth/refresh', { refreshToken: session.refreshToken });
    assert.equal(again.statusCode, 200);

    // 这两次补发都没有留下第二个有效分支：后来的把前面的替换掉了。
    const live = t.db
      .prepare('SELECT COUNT(*) AS n FROM refresh_tokens WHERE user_id = ? AND revoked_at IS NULL')
      .get(session.user.id) as { n: number };
    assert.equal(live.n, 1);
    assert.notEqual(lost, again.json().refreshToken);
  });

  test('重置密码后，旧设备手里还没过期的 access token 立刻失效', async () => {
    const session = await register(t.app, 'old@example.com');
    // JWT 的签发时间只精确到秒：等到下一秒，确保旧令牌和重置后的新令牌不在同一秒。
    await new Promise((resolve) => setTimeout(resolve, 1100));
    await post('/auth/forgot', { email: 'old@example.com' });
    const code = t.mailbox.get('old@example.com')!;
    const reset = await post('/auth/reset', { email: 'old@example.com', code, password: 'brand-new-pass' });
    assert.equal(reset.statusCode, 200);

    const stale = await t.app.inject({ method: 'GET', url: '/me', headers: bearer(session.accessToken) });
    assert.equal(stale.statusCode, 401);
    const fresh = await t.app.inject({ method: 'GET', url: '/me', headers: bearer(reset.json().accessToken) });
    assert.equal(fresh.statusCode, 200);
  });

  test('宽限期内的旧令牌在退出登录后不再有效', async () => {
    const session = await register(t.app);
    const rotated = (await post('/auth/refresh', { refreshToken: session.refreshToken })).json().refreshToken;
    assert.equal((await post('/auth/logout', { refreshToken: rotated })).statusCode, 204);

    assert.equal((await post('/auth/refresh', { refreshToken: session.refreshToken })).statusCode, 401);
  });

  test('过了宽限期：刷新后旧令牌作废；旧令牌被重放时整条链作废', async () => {
    await t.close();
    t = await createTestApp({ REFRESH_GRACE_SECONDS: '0' });
    const session = await register(t.app);
    // 宽限期为 0 时，换发与重放之间至少要隔 1 毫秒才算“过期”。
    await new Promise((resolve) => setTimeout(resolve, 5));

    const first = await post('/auth/refresh', { refreshToken: session.refreshToken });
    assert.equal(first.statusCode, 200);
    const rotated = first.json().refreshToken as string;
    assert.notEqual(rotated, session.refreshToken);

    await new Promise((resolve) => setTimeout(resolve, 5));
    const replay = await post('/auth/refresh', { refreshToken: session.refreshToken });
    assert.equal(replay.statusCode, 401);

    const afterReplay = await post('/auth/refresh', { refreshToken: rotated });
    assert.equal(afterReplay.statusCode, 401);
  });

  test('退出登录后刷新令牌失效', async () => {
    const session = await register(t.app);
    assert.equal((await post('/auth/logout', { refreshToken: session.refreshToken })).statusCode, 204);
    assert.equal((await post('/auth/refresh', { refreshToken: session.refreshToken })).statusCode, 401);
  });
});

describe('找回密码', () => {
  test('不等发信完成就返回，响应时间不随邮箱是否注册而变化', async () => {
    await t.close();
    let sent = 0;
    t = await createTestApp({}, {
      mailer: {
        // 永远发不完的邮件：接口如果等它，这个测试会卡到超时。
        sendPasswordResetCode: () => {
          sent += 1;
          return new Promise(() => {});
        },
      },
    });
    await register(t.app, 'slow@example.com');

    assert.equal((await post('/auth/forgot', { email: 'slow@example.com' })).statusCode, 204);
    assert.equal(sent, 1);
  });

  test('发信失败不影响接口返回，也不会让进程崩溃', async () => {
    await t.close();
    t = await createTestApp({}, {
      mailer: { sendPasswordResetCode: () => Promise.reject(new Error('smtp down')) },
    });
    await register(t.app, 'bounce@example.com');

    assert.equal((await post('/auth/forgot', { email: 'bounce@example.com' })).statusCode, 204);
    await new Promise((resolve) => setTimeout(resolve, 20));
  });

  test('验证码正确可重置密码，并踢掉旧设备', async () => {
    const session = await register(t.app, 'reset@example.com', 'old-password');

    assert.equal((await post('/auth/forgot', { email: 'reset@example.com' })).statusCode, 204);
    const code = t.mailbox.get('reset@example.com');
    assert.match(code ?? '', /^\d{6}$/);

    const reset = await post('/auth/reset', { email: 'reset@example.com', code, password: 'new-password' });
    assert.equal(reset.statusCode, 200);
    assert.ok(reset.json().accessToken);

    assert.equal((await post('/auth/refresh', { refreshToken: session.refreshToken })).statusCode, 401);
    assert.equal(
      (await post('/auth/login', { email: 'reset@example.com', password: 'old-password' })).statusCode,
      401,
    );
    assert.equal(
      (await post('/auth/login', { email: 'reset@example.com', password: 'new-password' })).statusCode,
      200,
    );

    const reuse = await post('/auth/reset', { email: 'reset@example.com', code, password: 'third-password' });
    assert.equal(reuse.statusCode, 400);
  });

  test('未注册邮箱同样返回 204 且不发信', async () => {
    assert.equal((await post('/auth/forgot', { email: 'ghost@example.com' })).statusCode, 204);
    assert.equal(t.mailbox.size, 0);
  });

  test('验证码错 5 次后即使输对也失效', async () => {
    await register(t.app, 'brute@example.com');
    await post('/auth/forgot', { email: 'brute@example.com' });
    const code = t.mailbox.get('brute@example.com')!;
    const wrong = code === '000000' ? '111111' : '000000';

    for (let i = 0; i < 5; i++) {
      const attempt = await post('/auth/reset', { email: 'brute@example.com', code: wrong, password: 'new-password' });
      assert.equal(attempt.statusCode, 400);
    }
    const correct = await post('/auth/reset', { email: 'brute@example.com', code, password: 'new-password' });
    assert.equal(correct.statusCode, 400);
  });
});

describe('找回密码的总量限制', () => {
  // 每次请求换一个来源地址，绕开按 IP 的限流，单独验证按账号的限制。
  let from = 0;
  const anywhere = (url: string, payload: unknown) =>
    t.app.inject({ method: 'POST', url, payload: payload as object, remoteAddress: `198.51.100.${++from}` });
  const wrongCode = (code: string) => (code === '000000' ? '111111' : '000000');

  test('重新申请验证码不会把试错次数清零', async () => {
    const email = 'target@example.com';
    await register(t.app, email);

    for (let round = 0; round < 2; round++) {
      await anywhere('/auth/forgot', { email });
      const code = t.mailbox.get(email)!;
      for (let i = 0; i < 5; i++) {
        await anywhere('/auth/reset', { email, code: wrongCode(code), password: 'new-password' });
      }
    }

    // 已经错了 10 次：不再发新验证码，手里这个正确的也不能用了。
    const lastCode = t.mailbox.get(email)!;
    t.mailbox.clear();
    assert.equal((await anywhere('/auth/forgot', { email })).statusCode, 204);
    assert.equal(t.mailbox.size, 0);
    const reset = await anywhere('/auth/reset', { email, code: lastCode, password: 'new-password' });
    assert.equal(reset.statusCode, 400);
  });

  test('同一账号 24 小时内最多发 5 个验证码，且只有最新的一个有效', async () => {
    const email = 'flood@example.com';
    await register(t.app, email);

    const codes: string[] = [];
    for (let i = 0; i < 5; i++) {
      await anywhere('/auth/forgot', { email });
      codes.push(t.mailbox.get(email)!);
    }
    t.mailbox.clear();
    assert.equal((await anywhere('/auth/forgot', { email })).statusCode, 204);
    assert.equal(t.mailbox.size, 0);

    if (codes[0] !== codes[4]) {
      const stale = await anywhere('/auth/reset', { email, code: codes[0], password: 'new-password' });
      assert.equal(stale.statusCode, 400);
    }
    const latest = await anywhere('/auth/reset', { email, code: codes[4], password: 'new-password' });
    assert.equal(latest.statusCode, 200);
  });
});

describe('邀请码', () => {
  test('设置邀请码后，没有或填错邀请码都不能注册，也探测不出邮箱是否已注册', async () => {
    const invited = await createTestApp({ INVITE_CODE: 'open-sesame' });
    const signUp = (email: string, inviteCode?: string) =>
      invited.app.inject({
        method: 'POST',
        url: '/auth/register',
        payload: { email, password: 'correct-horse', inviteCode },
      });

    const ok = await signUp('first@example.com', 'open-sesame');
    assert.equal(ok.statusCode, 201);

    const missing = await signUp('second@example.com');
    assert.equal(missing.statusCode, 403);
    assert.equal(missing.json().error.code, 'invite_required');

    const wrong = await signUp('second@example.com', 'open-says-me');
    assert.equal(wrong.statusCode, 403);
    assert.equal(wrong.json().error.code, 'invite_invalid');

    // 已注册的邮箱在没有邀请码时得到的回答和未注册的一样。
    const taken = await signUp('first@example.com');
    assert.equal(taken.statusCode, 403);

    const count = invited.db.prepare('SELECT COUNT(*) AS n FROM users').get() as { n: number };
    assert.equal(count.n, 1);
    await invited.close();
  });
});

describe('注销账号', () => {
  test('删除后令牌失效，关联数据一并清除', async () => {
    const session = await register(t.app);
    const deleted = await t.app.inject({ method: 'DELETE', url: '/me', headers: bearer(session.accessToken) });
    assert.equal(deleted.statusCode, 204);

    const me = await t.app.inject({ method: 'GET', url: '/me', headers: bearer(session.accessToken) });
    assert.equal(me.statusCode, 401);
    const tokens = t.db.prepare('SELECT COUNT(*) AS n FROM refresh_tokens').get() as { n: number };
    assert.equal(tokens.n, 0);
  });
});

describe('Apple 登录', () => {
  const BUNDLE_ID = 'com.example.yisheng';
  const RAW_NONCE = 'raw-nonce-0123456789';
  const hashedNonce = createHash('sha256').update(RAW_NONCE).digest('hex');

  async function setup(env: Record<string, string> = {}) {
    const { publicKey, privateKey } = await generateKeyPair('RS256');
    const jwk = { ...(await exportJWK(publicKey)), kid: 'test-key', alg: 'RS256', use: 'sig' };
    const config = loadConfig({
      NODE_ENV: 'test',
      JWT_SECRET: 'test-secret-test-secret-test-secret-test',
      APPLE_BUNDLE_ID: BUNDLE_ID,
    });
    const verifyApple = createAppleVerifier(config, createLocalJWKSet({ keys: [jwk] }));
    const apple = await createTestApp({ APPLE_BUNDLE_ID: BUNDLE_ID, ...env }, { verifyApple });

    const identityToken = (claims: Record<string, unknown> = {}, audience = BUNDLE_ID) =>
      new SignJWT({ nonce: hashedNonce, email: 'Apple@Example.com', ...claims })
        .setProtectedHeader({ alg: 'RS256', kid: 'test-key' })
        .setIssuer('https://appleid.apple.com')
        .setAudience(audience)
        .setSubject('apple-user-001')
        .setIssuedAt()
        .setExpirationTime('5m')
        .sign(privateKey);

    return { apple, identityToken };
  }

  test('首次登录建号，再次登录回到同一账号', async () => {
    const { apple, identityToken } = await setup();
    try {
      const first = await apple.app.inject({
        method: 'POST',
        url: '/auth/apple',
        payload: { identityToken: await identityToken(), nonce: RAW_NONCE, displayName: '小明' },
      });
      assert.equal(first.statusCode, 200);
      assert.equal(first.json().user.email, 'apple@example.com');
      assert.equal(first.json().user.appleLinked, true);
      assert.equal(first.json().user.displayName, '小明');

      const second = await apple.app.inject({
        method: 'POST',
        url: '/auth/apple',
        payload: { identityToken: await identityToken(), nonce: RAW_NONCE },
      });
      assert.equal(second.json().user.id, first.json().user.id);
    } finally {
      await apple.close();
    }
  });

  test('设置邀请码后，首次用 Apple 登录也要邀请码；已有账号再次登录不需要', async () => {
    const { apple, identityToken } = await setup({ INVITE_CODE: 'open-sesame' });
    const signIn = async (inviteCode?: string) =>
      apple.app.inject({
        method: 'POST',
        url: '/auth/apple',
        payload: { identityToken: await identityToken(), nonce: RAW_NONCE, inviteCode },
      });
    try {
      const refused = await signIn();
      assert.equal(refused.statusCode, 403);
      assert.equal(refused.json().error.code, 'invite_required');

      assert.equal((await signIn('open-sesame')).statusCode, 200);
      assert.equal((await signIn()).statusCode, 200);
    } finally {
      await apple.close();
    }
  });

  test('邮箱已被密码账号占用时另建账号，不合并', async () => {
    const { apple, identityToken } = await setup();
    try {
      const existing = await register(apple.app, 'apple@example.com');
      const response = await apple.app.inject({
        method: 'POST',
        url: '/auth/apple',
        payload: { identityToken: await identityToken(), nonce: RAW_NONCE },
      });
      assert.equal(response.statusCode, 200);
      assert.notEqual(response.json().user.id, existing.user.id);
      assert.equal(response.json().user.email, null);
    } finally {
      await apple.close();
    }
  });

  test('aud 不是本 App 或 nonce 不匹配时拒绝', async () => {
    const { apple, identityToken } = await setup();
    try {
      const wrongAudience = await apple.app.inject({
        method: 'POST',
        url: '/auth/apple',
        payload: { identityToken: await identityToken({}, 'com.evil.app'), nonce: RAW_NONCE },
      });
      assert.equal(wrongAudience.statusCode, 401);

      const wrongNonce = await apple.app.inject({
        method: 'POST',
        url: '/auth/apple',
        payload: { identityToken: await identityToken(), nonce: 'a-different-nonce' },
      });
      assert.equal(wrongNonce.statusCode, 401);
    } finally {
      await apple.close();
    }
  });

  test('服务器未配置 Bundle ID 时返回 503', async () => {
    const response = await post('/auth/apple', { identityToken: 'anything', nonce: RAW_NONCE });
    assert.equal(response.statusCode, 503);
    assert.equal(response.json().error.code, 'apple_not_configured');
  });
});
