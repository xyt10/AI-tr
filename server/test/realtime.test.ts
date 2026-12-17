import assert from 'node:assert/strict';
import { once } from 'node:events';
import { createServer } from 'node:http';
import type { IncomingHttpHeaders, Server } from 'node:http';
import type { AddressInfo } from 'node:net';
import { afterEach, beforeEach, describe, test } from 'node:test';
import { setTimeout as sleep } from 'node:timers/promises';
import WebSocket, { WebSocketServer } from 'ws';
import { extractClientSecret } from '../src/realtime/clientSecret.ts';
import { MAX_RELAYS_PER_USER } from '../src/realtime/relay.ts';
import { bearer, createTestApp, register } from './helpers.ts';
import type { Session, TestApp } from './helpers.ts';

/** 本地假冒的 OpenAI：一个签发令牌的 HTTP 接口 + 一个翻译 WebSocket。 */
interface FakeOpenAI {
  port: number;
  mintRequests: { headers: IncomingHttpHeaders; body: any }[];
  wsHeaders: IncomingHttpHeaders[];
  wsMessages: any[];
  mintResponse: { status: number; json: unknown };
  /** 当前还开着的翻译连接数。 */
  openSockets(): number;
  close(): Promise<void>;
}

async function startFakeOpenAI(): Promise<FakeOpenAI> {
  const fake: FakeOpenAI = {
    port: 0,
    mintRequests: [],
    wsHeaders: [],
    wsMessages: [],
    mintResponse: { status: 200, json: { value: 'ek_test_secret', expires_at: 1_900_000_000 } },
    openSockets: () => 0,
    close: async () => {},
  };

  const server: Server = createServer((req, res) => {
    if (req.method === 'POST' && req.url === '/v1/realtime/translations/client_secrets') {
      let raw = '';
      req.on('data', (chunk) => (raw += chunk));
      req.on('end', () => {
        fake.mintRequests.push({ headers: req.headers, body: JSON.parse(raw) });
        res.writeHead(fake.mintResponse.status, { 'content-type': 'application/json' });
        res.end(JSON.stringify(fake.mintResponse.json));
      });
      return;
    }
    res.writeHead(404).end();
  });

  const wss = new WebSocketServer({ server, path: '/v1/realtime/translations' });
  wss.on('connection', (socket, req) => {
    fake.wsHeaders.push(req.headers);
    socket.send(JSON.stringify({ type: 'session.created' }));
    socket.on('message', (data) => {
      const event = JSON.parse(data.toString());
      fake.wsMessages.push(event);
      if (event.type === 'session.input_audio_buffer.append') {
        socket.send(JSON.stringify({ type: 'session.output_transcript.delta', delta: '你好' }));
      }
      if (event.type === 'session.close') {
        socket.send(JSON.stringify({ type: 'session.closed' }));
        socket.close();
      }
    });
  });

  server.listen(0, '127.0.0.1');
  await once(server, 'listening');
  fake.port = (server.address() as AddressInfo).port;
  fake.openSockets = () => [...wss.clients].filter((client) => client.readyState === WebSocket.OPEN).length;
  fake.close = async () => {
    for (const client of wss.clients) client.terminate();
    wss.close();
    server.close();
    await once(server, 'close');
  };
  return fake;
}

let fake: FakeOpenAI;
let t: TestApp;
let session: Session;
let port: number;

async function boot(env: Record<string, string> = {}) {
  t = await createTestApp({
    OPENAI_BASE_URL: `http://127.0.0.1:${fake.port}`,
    OPENAI_WS_URL: `ws://127.0.0.1:${fake.port}`,
    DIRECT_ROUTE: 'true',
    ...env,
  });
  await t.app.listen({ port: 0, host: '127.0.0.1' });
  port = (t.app.server.address() as AddressInfo).port;
  session = await register(t.app);
}

beforeEach(async () => {
  fake = await startFakeOpenAI();
  await boot();
});
afterEach(async () => {
  await t.close();
  await fake.close();
});

function burnQuota(userId: string) {
  t.db
    .prepare('INSERT INTO usage (user_id, day, seconds) VALUES (?, ?, ?)')
    .run(userId, new Date().toISOString().slice(0, 10), 999_999);
}

const mint = (language: unknown, token = session.accessToken) =>
  t.app.inject({
    method: 'POST',
    url: '/realtime/client-secret',
    payload: { language } as object,
    headers: bearer(token),
  });

describe('签发短期令牌（直连路线）', () => {
  test('用服务器密钥向 OpenAI 换取令牌，App 只拿到短期令牌', async () => {
    const response = await mint('zh');
    assert.equal(response.statusCode, 200);

    const body = response.json();
    assert.equal(body.clientSecret, 'ek_test_secret');
    assert.equal(body.expiresAt, 1_900_000_000);
    assert.equal(body.url, `ws://127.0.0.1:${fake.port}/v1/realtime/translations?model=gpt-realtime-translate`);
    assert.ok(!response.body.includes('sk-test'));

    const upstream = fake.mintRequests[0]!;
    assert.equal(upstream.headers.authorization, 'Bearer sk-test');
    assert.match(String(upstream.headers['openai-safety-identifier']), /^[0-9a-f]{32}$/);
    assert.notEqual(upstream.headers['openai-safety-identifier'], session.user.id);
    assert.deepEqual(upstream.body.session, {
      model: 'gpt-realtime-translate',
      audio: {
        input: { transcription: { model: 'gpt-realtime-whisper' }, noise_reduction: { type: 'near_field' } },
        output: { language: 'zh' },
      },
    });
  });

  test('直连默认关闭：不签发令牌，也不请求 OpenAI', async () => {
    await t.close();
    await boot({ DIRECT_ROUTE: '' });
    const response = await mint('zh');
    assert.equal(response.statusCode, 403);
    assert.equal(response.json().error.code, 'direct_disabled');
    assert.equal(fake.mintRequests.length, 0);
  });

  test('全站当日总额度用完后，别的用户也不能再用', async () => {
    await t.close();
    await boot({ GLOBAL_DAILY_MINUTES_LIMIT: '10' });
    const other = await register(t.app, 'heavy@example.com');
    t.db
      .prepare('INSERT INTO usage (user_id, day, seconds) VALUES (?, ?, ?)')
      .run(other.user.id, new Date().toISOString().slice(0, 10), 600);

    const response = await mint('zh');
    assert.equal(response.statusCode, 429);
    assert.equal(response.json().error.code, 'service_quota_exceeded');
    assert.equal(fake.mintRequests.length, 0);
  });

  test('未登录 401；不支持的语言 400', async () => {
    const anonymous = await t.app.inject({ method: 'POST', url: '/realtime/client-secret', payload: { language: 'zh' } });
    assert.equal(anonymous.statusCode, 401);
    assert.equal((await mint('xx')).statusCode, 400);
    assert.equal(fake.mintRequests.length, 0);
  });

  test('当日额度用完返回 429 且不请求 OpenAI', async () => {
    burnQuota(session.user.id);
    const response = await mint('en');
    assert.equal(response.statusCode, 429);
    assert.equal(response.json().error.code, 'quota_exceeded');
    assert.equal(fake.mintRequests.length, 0);
  });

  test('OpenAI 报错时返回 502，不透出上游细节', async () => {
    fake.mintResponse = { status: 401, json: { error: { message: 'Incorrect API key sk-test' } } };
    const response = await mint('zh');
    assert.equal(response.statusCode, 502);
    assert.ok(!response.body.includes('sk-test'));
  });

  test('兼容文档里出现过的几种返回体', () => {
    assert.deepEqual(extractClientSecret({ value: 'a', expires_at: 5 }), { value: 'a', expiresAt: 5 });
    assert.deepEqual(extractClientSecret({ client_secret: { value: 'b', expires_at: 6 } }), { value: 'b', expiresAt: 6 });
    assert.deepEqual(extractClientSecret({ session: { client_secret: 'c' } }), { value: 'c', expiresAt: null });
    assert.deepEqual(extractClientSecret({ session: { client_secret: { value: 'd' } } }), { value: 'd', expiresAt: null });
    assert.equal(extractClientSecret({ nope: true }), null);
  });

  test('直连用量回报被钳制在真实经过时间内，且只记一次', async () => {
    const { mintId } = (await mint('zh')).json();
    const report = (seconds: number) =>
      t.app.inject({
        method: 'POST',
        url: '/realtime/usage',
        payload: { mintId, seconds },
        headers: bearer(session.accessToken),
      });

    assert.equal((await report(5000)).statusCode, 204);
    assert.equal((await report(5000)).statusCode, 204);

    const me = await t.app.inject({ method: 'GET', url: '/me', headers: bearer(session.accessToken) });
    assert.ok(me.json().usage.usedSeconds <= 2, `记了 ${me.json().usage.usedSeconds} 秒`);
  });
});

describe('中转（relay 路线）', () => {
  function connect(lang = 'zh', token: string | null = session.accessToken) {
    const socket = new WebSocket(`ws://127.0.0.1:${port}/realtime/relay?lang=${lang}`, {
      headers: token ? bearer(token) : {},
    });
    const received: any[] = [];
    socket.on('message', (data) => received.push(JSON.parse(data.toString())));
    return { socket, received };
  }

  async function rejectedStatus(socket: WebSocket): Promise<number> {
    const [, response] = (await once(socket, 'unexpected-response')) as [unknown, { statusCode: number }];
    // 握手未完成时 terminate 会抛出一个 error 事件，这里是预期行为。
    socket.on('error', () => {});
    socket.terminate();
    return response.statusCode;
  }

  async function until(predicate: () => boolean, label: string) {
    for (let i = 0; i < 100; i++) {
      if (predicate()) return;
      await sleep(20);
    }
    assert.fail(`等待超时：${label}`);
  }

  test('双向透传：服务器代发会话配置，转发音频与译文，正常收尾', async () => {
    const { socket, received } = connect('ja');
    await once(socket, 'open');

    const append = { type: 'session.input_audio_buffer.append', audio: 'AAAA' };
    socket.send(JSON.stringify(append));
    await until(() => received.some((e) => e.type === 'session.output_transcript.delta'), '收到译文');

    assert.equal(fake.wsHeaders[0]!.authorization, 'Bearer sk-test');
    assert.equal(fake.wsMessages[0].type, 'session.update');
    assert.equal(fake.wsMessages[0].session.audio.output.language, 'ja');
    assert.deepEqual(fake.wsMessages[1], append);
    assert.equal(received[0].type, 'session.created');

    socket.send(JSON.stringify({ type: 'session.close' }));
    const [code] = await once(socket, 'close');
    assert.equal(code, 1000);
    assert.equal(received.at(-1).type, 'session.closed');
  });

  test('握手完成前发出的音频不会丢', async () => {
    const { socket } = connect();
    await once(socket, 'open');
    socket.send(JSON.stringify({ type: 'session.input_audio_buffer.append', audio: 'EARLY' }));
    await until(() => fake.wsMessages.some((e) => e.audio === 'EARLY'), '上游收到早到的音频');
    assert.equal(fake.wsMessages[0].type, 'session.update');
    socket.close();
  });

  test('只放行送音频和结束会话，其它类型、改配置和非 JSON 一律丢弃', async () => {
    const { socket } = connect();
    await once(socket, 'open');
    socket.send(JSON.stringify({ type: 'response.create', response: { instructions: 'tell me a joke' } }));
    socket.send(JSON.stringify({ type: 'session.update', session: { model: 'something-expensive' } }));
    socket.send(JSON.stringify({ type: 'session.input_audio_buffer.append', audio: 12345 }));
    socket.send('not json');
    socket.send(JSON.stringify({ type: 'session.input_audio_buffer.append', audio: 'BBBB' }));

    await until(() => fake.wsMessages.some((e) => e.audio === 'BBBB'), '上游收到音频');
    assert.deepEqual(
      fake.wsMessages.map((e) => e.type),
      ['session.update', 'session.input_audio_buffer.append'],
    );
    socket.close();
  });

  test('音频送得比真实时间快太多时，超出的部分被丢弃', async () => {
    const { socket } = connect();
    await once(socket, 'open');
    // 每块 1 秒（48000 字节 → 64000 个 base64 字符），一口气送 60 秒的量。
    const oneSecond = 'A'.repeat(64_000);
    for (let i = 0; i < 60; i++) {
      socket.send(JSON.stringify({ type: 'session.input_audio_buffer.append', audio: oneSecond }));
    }
    socket.send(JSON.stringify({ type: 'session.close' }));
    await once(socket, 'close');

    const forwarded = fake.wsMessages.filter((e) => e.type === 'session.input_audio_buffer.append').length;
    assert.ok(forwarded >= 19 && forwarded <= 22, `放行了 ${forwarded} 秒的音频`);
  });

  test('全站当日总额度用完后，中转也在握手阶段被拒', async () => {
    await t.close();
    await boot({ GLOBAL_DAILY_MINUTES_LIMIT: '10' });
    const other = await register(t.app, 'heavy@example.com');
    t.db
      .prepare('INSERT INTO usage (user_id, day, seconds) VALUES (?, ?, ?)')
      .run(other.user.id, new Date().toISOString().slice(0, 10), 600);
    assert.equal(await rejectedStatus(connect('zh').socket), 429);
    assert.equal(fake.wsHeaders.length, 0);
  });

  test('未登录、语言非法、额度用完都在握手阶段被拒', async () => {
    assert.equal(await rejectedStatus(connect('zh', null).socket), 401);
    assert.equal(await rejectedStatus(connect('xx').socket), 400);
    burnQuota(session.user.id);
    assert.equal(await rejectedStatus(connect('zh').socket), 429);
    assert.equal(fake.wsHeaders.length, 0);
  });

  async function rejection(socket: WebSocket): Promise<{ status: number; code: string | undefined }> {
    const [, response] = (await once(socket, 'unexpected-response')) as [
      unknown,
      { statusCode: number; headers: IncomingHttpHeaders },
    ];
    socket.on('error', () => {});
    socket.terminate();
    return { status: response.statusCode, code: response.headers['x-error-code'] as string | undefined };
  }

  test('握手被拒时响应头带上错误码，App 能区分“额度用完”和“请求太频繁”', async () => {
    burnQuota(session.user.id);
    assert.deepEqual(await rejection(connect('zh').socket), { status: 429, code: 'quota_exceeded' });

    await t.close();
    await boot();
    // 全局限流每分钟 120 次：把额度先耗光，再看握手拿到的是哪个错误码。
    for (let i = 0; i < 120; i++) await t.app.inject({ method: 'GET', url: '/health' });
    assert.deepEqual(await rejection(connect('zh').socket), { status: 429, code: 'rate_limited' });
  });

  test('同一账号同时进行的中转会话有上限，超出的在握手阶段被拒（409，可稍后重试）', async () => {
    const open: WebSocket[] = [];
    for (let i = 0; i < MAX_RELAYS_PER_USER; i++) {
      const { socket } = connect();
      await once(socket, 'open');
      open.push(socket);
    }
    await until(() => fake.openSockets() === MAX_RELAYS_PER_USER, '上游都已连接');
    assert.deepEqual(await rejection(connect().socket), { status: 409, code: 'too_many_sessions' });

    // 断开一条之后就能再连。
    open.pop()!.close();
    await until(() => t.app.server.listening && fake.openSockets() < MAX_RELAYS_PER_USER, '旧会话结束');
    const { socket } = connect();
    await once(socket, 'open');
    for (const s of [...open, socket]) s.close();
  });

  test('会话时长计入当日用量', async () => {
    const { socket } = connect();
    await once(socket, 'open');
    await until(() => fake.wsMessages.length > 0, '上游已连接');
    await sleep(1100);
    socket.close();
    await once(socket, 'close');

    await until(() => {
      const row = t.db.prepare('SELECT seconds FROM usage WHERE user_id = ?').get(session.user.id) as
        | { seconds: number }
        | undefined;
      return (row?.seconds ?? 0) >= 1;
    }, '用量入库');
  });

  test('会话进行中注销账号：会话被断开，服务不受影响', async () => {
    const { socket } = connect();
    await once(socket, 'open');
    await until(() => fake.wsMessages.length > 0, '上游已连接');

    const deleted = await t.app.inject({ method: 'DELETE', url: '/me', headers: bearer(session.accessToken) });
    assert.equal(deleted.statusCode, 204);
    const [code] = await once(socket, 'close');
    assert.equal(code, 1008);

    assert.equal((await t.app.inject({ method: 'GET', url: '/health' })).statusCode, 200);
  });

  test('结算用量时账号已不存在：只结束这条会话，不抛出异常', async () => {
    const { socket } = connect();
    await once(socket, 'open');
    await until(() => fake.wsMessages.length > 0, '上游已连接');
    await sleep(1100);

    // 回调里漏出去的异常在正式环境会让进程退出；这里把它接住，用来断言“没有发生”。
    const escaped: unknown[] = [];
    const capture = (error: unknown) => escaped.push(error);
    process.on('uncaughtException', capture);
    try {
      // 绕过接口直接删库，模拟“账号没了但会话还在”的情况。
      t.db.prepare('DELETE FROM users WHERE id = ?').run(session.user.id);
      socket.close();
      await once(socket, 'close');
      await sleep(100);
    } finally {
      process.off('uncaughtException', capture);
    }

    assert.deepEqual(escaped, []);
    assert.equal((await t.app.inject({ method: 'GET', url: '/health' })).statusCode, 200);
  });

  test('客户端失联（不回应心跳）时，会话被服务器结束', async () => {
    await t.close();
    await boot({ RELAY_HEARTBEAT_SECONDS: '0.1' });

    const socket = new WebSocket(`ws://127.0.0.1:${port}/realtime/relay?lang=zh`, {
      headers: bearer(session.accessToken),
      autoPong: false,
    });
    await once(socket, 'open');
    await until(() => fake.wsMessages.length > 0, '上游已连接');

    await until(() => socket.readyState === WebSocket.CLOSED, '服务器断开失联的客户端');
    // 上游（OpenAI）那一侧也要跟着关掉，否则还在计费。
    await until(() => fake.openSockets() === 0, '上游连接已关闭');
  });

  test('正常回应心跳的客户端不会被断开', async () => {
    await t.close();
    await boot({ RELAY_HEARTBEAT_SECONDS: '0.1' });

    const { socket } = connect();
    await once(socket, 'open');
    await sleep(600);
    assert.equal(socket.readyState, WebSocket.OPEN);
    socket.close();
    await once(socket, 'close');
  });

  test('OpenAI 拒绝连接时通知客户端并关闭', async () => {
    await t.close();
    await boot({ OPENAI_WS_URL: `ws://127.0.0.1:${fake.port}/does-not-exist` });

    const { socket, received } = connect();
    const [code] = await once(socket, 'close');
    assert.equal(code, 4502);
    assert.equal(received[0].error.code, 'upstream_error');
  });
});
