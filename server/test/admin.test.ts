import assert from 'node:assert/strict';
import { once } from 'node:events';
import { mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { execFileSync } from 'node:child_process';
import type { AddressInfo } from 'node:net';
import { test } from 'node:test';
import { WebSocket, WebSocketServer } from 'ws';
import { DatabaseSync } from 'node:sqlite';
import { openDatabase } from '../src/db.ts';
import { usageDay } from '../src/usage.ts';
import { bearer, createTestApp, register } from './helpers.ts';
import type { Session, TestApp } from './helpers.ts';

const PASSWORD = 'correct-horse';

/** 注册一个账号并直接在库里设成管理员（正式环境里这一步由命令行工具完成）。 */
async function registerAdmin(t: TestApp, email = 'admin@example.com'): Promise<Session> {
  const session = await register(t.app, email, PASSWORD);
  t.db.prepare('UPDATE users SET is_admin = 1 WHERE id = ?').run(session.user.id);
  return session;
}

function addUsage(t: TestApp, userId: string, seconds: number, daysAgo = 0): void {
  t.db.prepare('INSERT INTO usage (user_id, day, seconds) VALUES (?, ?, ?)').run(userId, usageDay(daysAgo), seconds);
}

test('管理接口：没登录是 401，普通用户是 403', async () => {
  const t = await createTestApp();
  const user = await register(t.app);

  const paths = [
    ['GET', '/admin/api/overview'],
    ['GET', '/admin/api/users'],
    ['GET', `/admin/api/users/${user.user.id}`],
    ['PATCH', `/admin/api/users/${user.user.id}`],
    ['DELETE', `/admin/api/users/${user.user.id}`],
  ] as const;
  for (const [method, url] of paths) {
    const anonymous = await t.app.inject({ method, url, payload: method === 'PATCH' ? { disabled: true } : undefined });
    assert.equal(anonymous.statusCode, 401, `${method} ${url} 未登录`);

    const forbidden = await t.app.inject({
      method,
      url,
      headers: bearer(user.accessToken),
      payload: method === 'PATCH' ? { disabled: true } : undefined,
    });
    assert.equal(forbidden.statusCode, 403, `${method} ${url} 普通用户`);
    assert.equal(forbidden.json().error.code, 'forbidden');
  }

  // 被拒绝的请求什么都没改。
  const row = t.db.prepare('SELECT disabled_at FROM users WHERE id = ?').get(user.user.id) as { disabled_at: null };
  assert.equal(row.disabled_at, null);
  await t.close();
});

test('注册和修改资料的接口都不能把自己变成管理员', async () => {
  const t = await createTestApp();
  const response = await t.app.inject({
    method: 'POST',
    url: '/auth/register',
    payload: { email: 'sneaky@example.com', password: PASSWORD, isAdmin: true, is_admin: 1 },
  });
  assert.equal(response.statusCode, 201);
  const overview = await t.app.inject({
    method: 'GET',
    url: '/admin/api/overview',
    headers: bearer(response.json().accessToken),
  });
  assert.equal(overview.statusCode, 403);
  await t.close();
});

test('概览：用户数、今日用量、30 天每日用量', async () => {
  const t = await createTestApp({ DAILY_MINUTES_LIMIT: '60', GLOBAL_DAILY_MINUTES_LIMIT: '600' });
  const admin = await registerAdmin(t);
  const alice = await register(t.app, 'alice@example.com');
  const bob = await register(t.app, 'bob@example.com');
  addUsage(t, alice.user.id, 600);
  addUsage(t, bob.user.id, 300);
  addUsage(t, alice.user.id, 120, 3);
  addUsage(t, alice.user.id, 999, 45); // 超出 30 天，不计入
  t.db.prepare('UPDATE users SET disabled_at = ? WHERE id = ?').run(Date.now(), bob.user.id);

  const response = await t.app.inject({ method: 'GET', url: '/admin/api/overview', headers: bearer(admin.accessToken) });
  assert.equal(response.statusCode, 200);
  assert.equal(response.headers['cache-control'], 'no-store');

  const body = response.json();
  assert.equal(body.admin.email, 'admin@example.com');
  assert.equal(body.day, usageDay());
  assert.deepEqual(body.users, { total: 3, disabled: 1, newToday: 3, activeToday: 2 });
  assert.deepEqual(body.usage, { todaySeconds: 900, globalLimitSeconds: 36_000, defaultLimitSeconds: 3600 });
  assert.deepEqual(body.sessions, { active: 0, users: 0 });

  assert.equal(body.days.length, 30);
  assert.equal(body.days[0].day, usageDay(29));
  assert.deepEqual(body.days[29], { day: usageDay(), seconds: 900, users: 2 });
  assert.deepEqual(body.days[26], { day: usageDay(3), seconds: 120, users: 1 });
  assert.deepEqual(body.days[28], { day: usageDay(1), seconds: 0, users: 0 });
  await t.close();
});

test('用户列表：搜索、筛选、排序、分页', async () => {
  const t = await createTestApp();
  const admin = await registerAdmin(t);
  const alice = await register(t.app, 'alice@example.com');
  const bob = await register(t.app, 'bob@example.com');
  const percent = await register(t.app, 'a_b@example.com');
  t.db.prepare("UPDATE users SET display_name = '50%off' WHERE id = ?").run(percent.user.id);
  addUsage(t, alice.user.id, 100);
  addUsage(t, bob.user.id, 500);
  addUsage(t, alice.user.id, 5000, 2);
  t.db.prepare('UPDATE users SET disabled_at = ? WHERE id = ?').run(Date.now(), bob.user.id);
  t.db.prepare('UPDATE users SET daily_limit_seconds = 7200 WHERE id = ?').run(alice.user.id);

  const list = async (query: string) => {
    const response = await t.app.inject({ method: 'GET', url: `/admin/api/users?${query}`, headers: bearer(admin.accessToken) });
    assert.equal(response.statusCode, 200, response.body);
    return response.json() as { total: number; users: Record<string, any>[] };
  };
  const emails = (page: { users: Record<string, any>[] }) => page.users.map((user) => user.email);

  const all = await list('');
  assert.equal(all.total, 4);

  const found = await list('q=ALICE');
  assert.deepEqual(emails(found), ['alice@example.com']);
  assert.deepEqual(
    {
      todaySeconds: found.users[0]!.todaySeconds,
      monthSeconds: found.users[0]!.monthSeconds,
      limitSeconds: found.users[0]!.limitSeconds,
      customLimitSeconds: found.users[0]!.customLimitSeconds,
      lastActiveDay: found.users[0]!.lastActiveDay,
      isAdmin: found.users[0]!.isAdmin,
      disabledAt: found.users[0]!.disabledAt,
    },
    {
      todaySeconds: 100,
      monthSeconds: 5100,
      limitSeconds: 7200,
      customLimitSeconds: 7200,
      lastActiveDay: usageDay(),
      isAdmin: false,
      disabledAt: null,
    },
  );
  // 列表里不能带出密码哈希之类的东西。
  assert.ok(!JSON.stringify(found).includes('argon2'));
  assert.ok(!('passwordHash' in found.users[0]!) && !('password_hash' in found.users[0]!));

  // % 和 _ 是普通字符，不是通配符。
  assert.deepEqual(emails(await list(`q=${encodeURIComponent('%')}`)), ['a_b@example.com']);
  assert.deepEqual(emails(await list('q=_')), ['a_b@example.com']);
  assert.deepEqual(emails(await list(`q=${percent.user.id}`)), ['a_b@example.com']);

  assert.deepEqual(emails(await list('status=disabled')), ['bob@example.com']);
  assert.deepEqual(emails(await list('sort=today')).slice(0, 2), ['bob@example.com', 'alice@example.com']);
  assert.deepEqual(emails(await list('sort=month')).slice(0, 2), ['alice@example.com', 'bob@example.com']);
  assert.deepEqual(emails(await list('sort=email')), [
    'a_b@example.com',
    'admin@example.com',
    'alice@example.com',
    'bob@example.com',
  ]);

  const second = await list('sort=email&limit=2&offset=2');
  assert.equal(second.total, 4);
  assert.deepEqual(emails(second), ['alice@example.com', 'bob@example.com']);

  // 排序字段只接受固定的几个值。
  const bad = await t.app.inject({
    method: 'GET',
    url: `/admin/api/users?sort=${encodeURIComponent('email; DROP TABLE users')}`,
    headers: bearer(admin.accessToken),
  });
  assert.equal(bad.statusCode, 400);
  await t.close();
});

test('封禁：令牌立刻失效、不能再登录和换令牌；解封后恢复', async () => {
  const t = await createTestApp();
  const admin = await registerAdmin(t);
  const user = await register(t.app, 'user@example.com', PASSWORD);

  const banned = await t.app.inject({
    method: 'PATCH',
    url: `/admin/api/users/${user.user.id}`,
    headers: bearer(admin.accessToken),
    payload: { disabled: true },
  });
  assert.equal(banned.statusCode, 200, banned.body);
  assert.ok(banned.json().user.disabledAt);

  // 还没过期的登录令牌也不能用了。返回 401，App 才会走“换令牌 → 失败 → 回到登录页”。
  const me = await t.app.inject({ method: 'GET', url: '/me', headers: bearer(user.accessToken) });
  assert.equal(me.statusCode, 401);

  const refresh = await t.app.inject({ method: 'POST', url: '/auth/refresh', payload: { refreshToken: user.refreshToken } });
  assert.equal(refresh.statusCode, 401);

  const login = await t.app.inject({ method: 'POST', url: '/auth/login', payload: { email: 'user@example.com', password: PASSWORD } });
  assert.equal(login.statusCode, 403);
  assert.equal(login.json().error.code, 'account_disabled');

  // 密码不对的人问不出这个账号是否被封。
  const wrong = await t.app.inject({ method: 'POST', url: '/auth/login', payload: { email: 'user@example.com', password: 'wrong-password' } });
  assert.equal(wrong.statusCode, 401);
  assert.equal(wrong.json().error.code, 'invalid_credentials');

  // 被封的邮箱也不能重新注册一个号绕过去。
  const again = await t.app.inject({ method: 'POST', url: '/auth/register', payload: { email: 'user@example.com', password: PASSWORD } });
  assert.equal(again.statusCode, 409);

  // 找回密码不给被封的账号发验证码，但照样返回成功，外人看不出它被封了。
  const forgot = await t.app.inject({ method: 'POST', url: '/auth/forgot', payload: { email: 'user@example.com' } });
  assert.equal(forgot.statusCode, 204);
  assert.equal(t.mailbox.get('user@example.com'), undefined);

  const unbanned = await t.app.inject({
    method: 'PATCH',
    url: `/admin/api/users/${user.user.id}`,
    headers: bearer(admin.accessToken),
    payload: { disabled: false },
  });
  assert.equal(unbanned.json().user.disabledAt, null);

  const back = await t.app.inject({ method: 'POST', url: '/auth/login', payload: { email: 'user@example.com', password: PASSWORD } });
  assert.equal(back.statusCode, 200, back.body);
  await t.close();
});

test('封禁前申请的验证码，封禁后不能用来改密码', async () => {
  const t = await createTestApp();
  const admin = await registerAdmin(t);
  const user = await register(t.app, 'user@example.com', PASSWORD);

  await t.app.inject({ method: 'POST', url: '/auth/forgot', payload: { email: 'user@example.com' } });
  const code = t.mailbox.get('user@example.com');
  assert.ok(code);

  await t.app.inject({
    method: 'PATCH',
    url: `/admin/api/users/${user.user.id}`,
    headers: bearer(admin.accessToken),
    payload: { disabled: true },
  });
  const reset = await t.app.inject({ method: 'POST', url: '/auth/reset', payload: { email: 'user@example.com', code, password: 'another-password' } });
  assert.equal(reset.statusCode, 403);
  assert.equal(reset.json().error.code, 'account_disabled');

  // 密码没有被改掉：解封后旧密码照样能登录，新密码不行。
  await t.app.inject({
    method: 'PATCH',
    url: `/admin/api/users/${user.user.id}`,
    headers: bearer(admin.accessToken),
    payload: { disabled: false },
  });
  const login = (password: string) =>
    t.app.inject({ method: 'POST', url: '/auth/login', payload: { email: 'user@example.com', password } });
  assert.equal((await login('another-password')).statusCode, 401);
  assert.equal((await login(PASSWORD)).statusCode, 200);
  await t.close();
});

test('Apple 登录的账号被封后同样登不进来', async () => {
  const t = await createTestApp(
    { APPLE_BUNDLE_ID: 'com.example.yisheng' },
    { verifyApple: async () => ({ sub: 'apple-sub-1', email: null }) },
  );
  const payload = { identityToken: 'token', nonce: 'nonce-nonce' };
  const first = await t.app.inject({ method: 'POST', url: '/auth/apple', payload });
  assert.equal(first.statusCode, 200, first.body);
  t.db.prepare('UPDATE users SET disabled_at = ? WHERE id = ?').run(Date.now(), first.json().user.id);

  const second = await t.app.inject({ method: 'POST', url: '/auth/apple', payload });
  assert.equal(second.statusCode, 403);
  assert.equal(second.json().error.code, 'account_disabled');
  await t.close();
});

test('单独额度：覆盖默认值，/me 和额度检查都按它算；设为 null 恢复默认', async () => {
  const t = await createTestApp({ DAILY_MINUTES_LIMIT: '60' });
  const admin = await registerAdmin(t);
  const user = await register(t.app, 'user@example.com');
  addUsage(t, user.user.id, 3600); // 默认额度刚好用完

  const patch = (payload: unknown) =>
    t.app.inject({ method: 'PATCH', url: `/admin/api/users/${user.user.id}`, headers: bearer(admin.accessToken), payload: payload as object });
  const relay = () => t.app.inject({ method: 'GET', url: '/realtime/relay?lang=zh', headers: bearer(user.accessToken) });

  // 不是 WebSocket 握手的请求过了额度检查后会得到 404；被额度挡住则是 429。
  assert.equal((await relay()).statusCode, 429);

  const raised = await patch({ dailyLimitMinutes: 120 });
  assert.equal(raised.statusCode, 200, raised.body);
  assert.equal(raised.json().user.limitSeconds, 7200);
  assert.equal(raised.json().user.customLimitSeconds, 7200);
  assert.notEqual((await relay()).statusCode, 429);

  const me = await t.app.inject({ method: 'GET', url: '/me', headers: bearer(user.accessToken) });
  assert.deepEqual(me.json().usage, { usedSeconds: 3600, limitSeconds: 7200 });

  // 0 是合法值：完全不给用。
  assert.equal((await patch({ dailyLimitMinutes: 0 })).json().user.limitSeconds, 0);
  assert.equal((await relay()).statusCode, 429);

  const reset = await patch({ dailyLimitMinutes: null });
  assert.equal(reset.json().user.customLimitSeconds, null);
  assert.equal(reset.json().user.limitSeconds, 3600);

  for (const bad of [{ dailyLimitMinutes: -1 }, { dailyLimitMinutes: 1441 }, { dailyLimitMinutes: 1.5 }, { dailyLimitMinutes: '60' }, {}]) {
    assert.equal((await patch(bad)).statusCode, 400, JSON.stringify(bad));
  }
  await t.close();
});

test('单独调高的额度越不过全站上限', async () => {
  const t = await createTestApp({ DAILY_MINUTES_LIMIT: '60', GLOBAL_DAILY_MINUTES_LIMIT: '10' });
  const admin = await registerAdmin(t);
  const user = await register(t.app, 'user@example.com');
  await t.app.inject({
    method: 'PATCH',
    url: `/admin/api/users/${user.user.id}`,
    headers: bearer(admin.accessToken),
    payload: { dailyLimitMinutes: 1440 },
  });
  addUsage(t, admin.user.id, 600); // 别人已经把全站额度用完

  const relay = await t.app.inject({ method: 'GET', url: '/realtime/relay?lang=zh', headers: bearer(user.accessToken) });
  assert.equal(relay.statusCode, 429);
  assert.equal(relay.json().error.code, 'service_quota_exceeded');
  await t.close();
});

test('删除用户：数据一并清掉，令牌失效，邮箱可以重新注册', async () => {
  const t = await createTestApp();
  const admin = await registerAdmin(t);
  const user = await register(t.app, 'user@example.com');
  addUsage(t, user.user.id, 60);

  const removed = await t.app.inject({ method: 'DELETE', url: `/admin/api/users/${user.user.id}`, headers: bearer(admin.accessToken) });
  assert.equal(removed.statusCode, 204);

  const count = (table: string) =>
    (t.db.prepare(`SELECT COUNT(*) AS n FROM ${table} WHERE user_id = ?`).get(user.user.id) as { n: number }).n;
  assert.equal(count('usage'), 0);
  assert.equal(count('refresh_tokens'), 0);

  assert.equal((await t.app.inject({ method: 'GET', url: '/me', headers: bearer(user.accessToken) })).statusCode, 401);
  const detail = await t.app.inject({ method: 'GET', url: `/admin/api/users/${user.user.id}`, headers: bearer(admin.accessToken) });
  assert.equal(detail.statusCode, 404);
  const again = await t.app.inject({ method: 'DELETE', url: `/admin/api/users/${user.user.id}`, headers: bearer(admin.accessToken) });
  assert.equal(again.statusCode, 404);

  await register(t.app, 'user@example.com');
  await t.close();
});

test('管理员账号不能被封禁或删除，包括自己', async () => {
  const t = await createTestApp();
  const admin = await registerAdmin(t);
  const other = await registerAdmin(t, 'other-admin@example.com');

  for (const target of [admin.user.id, other.user.id]) {
    const ban = await t.app.inject({ method: 'PATCH', url: `/admin/api/users/${target}`, headers: bearer(admin.accessToken), payload: { disabled: true } });
    assert.equal(ban.statusCode, 400);
    assert.equal(ban.json().error.code, 'target_is_admin');
    const remove = await t.app.inject({ method: 'DELETE', url: `/admin/api/users/${target}`, headers: bearer(admin.accessToken) });
    assert.equal(remove.statusCode, 400);
  }
  assert.equal((await t.app.inject({ method: 'GET', url: '/me', headers: bearer(other.accessToken) })).statusCode, 200);

  // 额度可以给管理员（包括自己）调。
  const limit = await t.app.inject({ method: 'PATCH', url: `/admin/api/users/${admin.user.id}`, headers: bearer(admin.accessToken), payload: { dailyLimitMinutes: 300 } });
  assert.equal(limit.statusCode, 200);
  await t.close();
});

test('被取消管理员身份后，手里的令牌立刻不能再调管理接口', async () => {
  const t = await createTestApp();
  const admin = await registerAdmin(t);
  t.db.prepare('UPDATE users SET is_admin = 0 WHERE id = ?').run(admin.user.id);
  const response = await t.app.inject({ method: 'GET', url: '/admin/api/overview', headers: bearer(admin.accessToken) });
  assert.equal(response.statusCode, 403);
  await t.close();
});

test('封禁和删除会立刻断开对方正在进行的传译，概览里能看到在线会话', async () => {
  // 一个什么都不做的假 OpenAI：只要能连上、保持连接就够了。
  const upstream = new WebSocketServer({ port: 0, host: '127.0.0.1' });
  await once(upstream, 'listening');
  const upstreamPort = (upstream.address() as AddressInfo).port;

  const t = await createTestApp({ OPENAI_WS_URL: `ws://127.0.0.1:${upstreamPort}` });
  await t.app.listen({ port: 0, host: '127.0.0.1' });
  const port = (t.app.server.address() as AddressInfo).port;
  const admin = await registerAdmin(t);

  async function connect(session: Session): Promise<WebSocket> {
    const connected = once(upstream, 'connection');
    const socket = new WebSocket(`ws://127.0.0.1:${port}/realtime/relay?lang=zh`, { headers: bearer(session.accessToken) });
    await Promise.all([once(socket, 'open'), connected]);
    return socket;
  }

  for (const action of ['ban', 'delete'] as const) {
    const user = await register(t.app, `${action}@example.com`);
    const socket = await connect(user);
    const closed = once(socket, 'close') as Promise<[number, Buffer]>;

    const overview = await t.app.inject({ method: 'GET', url: '/admin/api/overview', headers: bearer(admin.accessToken) });
    assert.deepEqual(overview.json().sessions, { active: 1, users: 1 });
    const detail = await t.app.inject({ method: 'GET', url: `/admin/api/users/${user.user.id}`, headers: bearer(admin.accessToken) });
    assert.equal(detail.json().user.online, 1);

    const response = await t.app.inject(
      action === 'ban'
        ? { method: 'PATCH', url: `/admin/api/users/${user.user.id}`, headers: bearer(admin.accessToken), payload: { disabled: true } }
        : { method: 'DELETE', url: `/admin/api/users/${user.user.id}`, headers: bearer(admin.accessToken) },
    );
    assert.ok(response.statusCode < 300, response.body);

    const [code] = await closed;
    assert.equal(code, 1008, action);

    const after = await t.app.inject({ method: 'GET', url: '/admin/api/overview', headers: bearer(admin.accessToken) });
    assert.deepEqual(after.json().sessions, { active: 0, users: 0 });

    // 被封的人重连会在握手阶段就被拒绝。
    if (action === 'ban') {
      const retry = new WebSocket(`ws://127.0.0.1:${port}/realtime/relay?lang=zh`, { headers: bearer(user.accessToken) });
      // 握手被拒后 ws 还会补发一个 error 事件，接住它。
      retry.on('error', () => {});
      const [, rejected] = (await once(retry, 'unexpected-response')) as [unknown, { statusCode: number }];
      assert.equal(rejected.statusCode, 401);
      retry.terminate();
    }
  }

  await t.close();
  await new Promise((resolve) => upstream.close(resolve));
});

test('管理页面：三个文件都能取到，带内容安全策略，页面里没有内联脚本', async () => {
  const t = await createTestApp();
  for (const [url, type] of [
    ['/admin', 'text/html'],
    ['/admin/', 'text/html'],
    ['/admin/app.css', 'text/css'],
    ['/admin/app.js', 'text/javascript'],
  ] as const) {
    const response = await t.app.inject({ method: 'GET', url });
    assert.equal(response.statusCode, 200, url);
    assert.ok(String(response.headers['content-type']).startsWith(type), url);
    const policy = String(response.headers['content-security-policy']);
    assert.ok(policy.includes("script-src 'self'") && policy.includes("default-src 'none'"), url);
    assert.ok(!policy.includes('unsafe-inline'));
    assert.equal(response.headers['x-content-type-options'], 'nosniff');
    assert.equal(response.headers['x-frame-options'], 'DENY');
  }

  // 策略禁止内联脚本和内联样式，页面里一旦写了就会悄悄失效，所以在这里拦住。
  const html = (await t.app.inject({ method: 'GET', url: '/admin' })).body;
  assert.ok(!/<script(?![^>]*\bsrc=)/i.test(html), '不能有内联脚本');
  assert.ok(!/\sstyle=|<style/i.test(html), '不能有内联样式');
  assert.ok(!/\son\w+=/i.test(html), '不能有内联事件');
  const script = (await t.app.inject({ method: 'GET', url: '/admin/app.js' })).body;
  assert.ok(!/innerHTML|outerHTML|insertAdjacentHTML|document\.write/.test(script), '脚本不能拼 HTML');

  assert.equal((await t.app.inject({ method: 'GET', url: '/admin/../config.ts' })).statusCode, 404);
  assert.equal((await t.app.inject({ method: 'GET', url: '/admin/cli.ts' })).statusCode, 404);
  await t.close();
});

test('旧版本的数据库会自动补上新增的列，原有数据不动', () => {
  const dir = mkdtempSync(join(tmpdir(), 'yisheng-migrate-'));
  const path = join(dir, 'old.db');
  try {
    const old = new DatabaseSync(path);
    old.exec(`
      CREATE TABLE users (
        id TEXT PRIMARY KEY, email TEXT UNIQUE COLLATE NOCASE, password_hash TEXT,
        apple_sub TEXT UNIQUE, display_name TEXT, created_at INTEGER NOT NULL
      );
      INSERT INTO users (id, email, created_at) VALUES ('u1', 'old@example.com', 1);
    `);
    old.close();

    const db = openDatabase(path);
    const row = db.prepare('SELECT * FROM users WHERE id = ?').get('u1') as Record<string, unknown>;
    assert.equal(row.email, 'old@example.com');
    assert.equal(row.disabled_at, null);
    assert.equal(row.daily_limit_seconds, null);
    assert.equal(row.is_admin, 0);
    db.close();
    // 再开一次不会重复加列而报错。
    openDatabase(path).close();
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});

test('命令行：授予、列出、取消管理员；账号不存在时报错', () => {
  const dir = mkdtempSync(join(tmpdir(), 'yisheng-cli-'));
  const path = join(dir, 'cli.db');
  const run = (...args: string[]) =>
    execFileSync(process.execPath, ['src/admin/cli.ts', ...args], {
      env: { ...process.env, DATABASE_PATH: path },
      encoding: 'utf8',
      stdio: ['ignore', 'pipe', 'pipe'],
    });
  const isAdmin = (db: DatabaseSync) =>
    (db.prepare("SELECT is_admin FROM users WHERE id = 'u1'").get() as { is_admin: number }).is_admin;

  try {
    const db = openDatabase(path);
    db.prepare('INSERT INTO users (id, email, password_hash, created_at) VALUES (?, ?, ?, ?)').run('u1', 'boss@example.com', 'hash', 1);

    assert.match(run('list'), /还没有管理员/);
    assert.throws(() => run('grant', 'nobody@example.com'), /没有找到/);
    assert.throws(() => run('promote', 'boss@example.com'), /用法/);
    assert.equal(isAdmin(db), 0);

    // 邮箱大小写不敏感。
    assert.match(run('grant', 'Boss@Example.com'), /现在是管理员了/);
    assert.equal(isAdmin(db), 1);
    assert.match(run('list'), /boss@example\.com/);

    assert.match(run('revoke', 'boss@example.com'), /不再是管理员/);
    assert.equal(isAdmin(db), 0);
    db.close();
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});
