/**
 * 协议探测：用真实的 OpenAI 密钥把一段录音送进 gpt-realtime-translate，
 * 核对 App 依赖的几处文档未说清的细节。会产生极少量费用（约 $0.034/分钟）。
 *
 * 准备一段 24kHz 单声道 16 位的英文 WAV（macOS 自带工具即可）：
 *   say -o scripts/sample.aiff "Good morning everyone, thank you for joining today's meeting."
 *   afconvert -f WAVE -d LEI16@24000 -c 1 scripts/sample.aiff scripts/sample.wav
 *
 * 运行（读取 .env 里的 OPENAI_API_KEY）：
 *   npm run probe -- scripts/sample.wav zh
 *
 * 输出：
 *   1. 签发短期令牌的返回体结构（不打印令牌本身）
 *   2. 用服务器密钥走 WebSocket 的完整一轮：事件类型统计、原文/译文、译音存为 scripts/out.wav
 *   3. 短期令牌能否直接用于 WebSocket（决定 App 的“直连”路线是否可用 WebSocket）
 *   4. 会话中途用 session.update 切换目标语言是否被接受
 */
import { readFileSync, writeFileSync } from 'node:fs';
import { setTimeout as sleep } from 'node:timers/promises';
import WebSocket from 'ws';
import { loadConfig } from '../src/config.ts';
import type { OutputLanguage } from '../src/config.ts';
import { extractClientSecret } from '../src/realtime/clientSecret.ts';
import { sessionConfig, translationWsUrl } from '../src/realtime/session.ts';

const [wavPath = 'scripts/sample.wav', language = 'zh'] = process.argv.slice(2);
const config = loadConfig();
if (!config.openaiApiKey) {
  console.error('请先在 server/.env 里填写 OPENAI_API_KEY');
  process.exit(1);
}

const SAMPLE_RATE = 24_000;
const CHUNK_SAMPLES = 4_800; // 200ms

function readPcm(path: string): Buffer {
  const file = readFileSync(path);
  if (file.toString('ascii', 0, 4) !== 'RIFF' || file.toString('ascii', 8, 12) !== 'WAVE') {
    throw new Error(`${path} 不是 WAV 文件`);
  }
  let offset = 12;
  let pcm: Buffer | null = null;
  while (offset + 8 <= file.length) {
    const id = file.toString('ascii', offset, offset + 4);
    const size = file.readUInt32LE(offset + 4);
    const body = offset + 8;
    if (id === 'fmt ') {
      const format = file.readUInt16LE(body);
      const channels = file.readUInt16LE(body + 2);
      const rate = file.readUInt32LE(body + 4);
      const bits = file.readUInt16LE(body + 14);
      if (format !== 1 || channels !== 1 || rate !== SAMPLE_RATE || bits !== 16) {
        throw new Error(`需要 24kHz 单声道 16 位 PCM，实际是 ${rate}Hz / ${channels} 声道 / ${bits} 位`);
      }
    } else if (id === 'data') {
      pcm = file.subarray(body, body + size);
    }
    offset = body + size + (size % 2);
  }
  if (!pcm) throw new Error('WAV 里没有 data 块');
  return pcm;
}

function writeWav(path: string, pcm: Buffer): void {
  const header = Buffer.alloc(44);
  header.write('RIFF', 0, 'ascii');
  header.writeUInt32LE(36 + pcm.length, 4);
  header.write('WAVEfmt ', 8, 'ascii');
  header.writeUInt32LE(16, 16);
  header.writeUInt16LE(1, 20);
  header.writeUInt16LE(1, 22);
  header.writeUInt32LE(SAMPLE_RATE, 24);
  header.writeUInt32LE(SAMPLE_RATE * 2, 28);
  header.writeUInt16LE(2, 32);
  header.writeUInt16LE(16, 34);
  header.write('data', 36, 'ascii');
  header.writeUInt32LE(pcm.length, 40);
  writeFileSync(path, Buffer.concat([header, pcm]));
}

/** 只描述结构，字符串值一律打码，避免把令牌打进终端。 */
function shape(value: unknown): unknown {
  if (Array.isArray(value)) return value.map(shape);
  if (value && typeof value === 'object') {
    return Object.fromEntries(Object.entries(value).map(([key, inner]) => [key, shape(inner)]));
  }
  return typeof value === 'string' ? `<string:${value.length}>` : value;
}

async function mintSecret(): Promise<string | null> {
  console.log('\n[1] 签发短期令牌');
  const response = await fetch(`${config.openaiBaseUrl}/v1/realtime/translations/client_secrets`, {
    method: 'POST',
    headers: { Authorization: `Bearer ${config.openaiApiKey}`, 'Content-Type': 'application/json' },
    body: JSON.stringify({ session: sessionConfig(config, language as OutputLanguage) }),
  });
  const json = await response.json();
  console.log(`    HTTP ${response.status}，返回体结构：`, JSON.stringify(shape(json)));
  const secret = extractClientSecret(json);
  console.log(`    服务器代码${secret ? '能' : '不能'}从中取出令牌，过期时间字段：${secret?.expiresAt ?? '无'}`);
  return secret?.value ?? null;
}

interface RunResult {
  opened: boolean;
  counts: Map<string, number>;
  source: string;
  translated: string;
  audio: Buffer;
  firstAudioMs: number | null;
  errors: string[];
}

async function run(token: string, pcm: Buffer | null, switchTo?: string): Promise<RunResult> {
  const result: RunResult = {
    opened: false,
    counts: new Map(),
    source: '',
    translated: '',
    audio: Buffer.alloc(0),
    firstAudioMs: null,
    errors: [],
  };
  const chunks: Buffer[] = [];
  const socket = new WebSocket(translationWsUrl(config), {
    headers: { Authorization: `Bearer ${token}` },
    handshakeTimeout: 10_000,
  });
  let startedAt = 0;

  const closed = new Promise<void>((resolve) => {
    socket.on('close', () => resolve());
    socket.on('error', (error) => {
      result.errors.push(error.message);
      resolve();
    });
    socket.on('unexpected-response', (_req, res) => {
      result.errors.push(`握手被拒：HTTP ${res.statusCode}`);
      resolve();
    });
  });

  socket.on('message', (data) => {
    const event = JSON.parse(data.toString());
    result.counts.set(event.type, (result.counts.get(event.type) ?? 0) + 1);
    if (event.type === 'session.output_audio.delta') {
      result.firstAudioMs ??= Date.now() - startedAt;
      chunks.push(Buffer.from(event.delta, 'base64'));
    } else if (event.type === 'session.output_transcript.delta') {
      result.translated += event.delta;
    } else if (event.type === 'session.input_transcript.delta') {
      result.source += event.delta;
    } else if (event.type === 'error') {
      result.errors.push(`${event.error?.code}: ${event.error?.message}`);
    }
  });

  const opened = await Promise.race([
    new Promise<boolean>((resolve) => socket.once('open', () => resolve(true))),
    closed.then(() => false),
  ]);
  result.opened = opened;
  if (!opened) return result;

  if (pcm) {
    socket.send(JSON.stringify({ type: 'session.update', session: sessionConfig(config, language as OutputLanguage) }));
    startedAt = Date.now();

    // 按真实速度推流，结尾补 4 秒静音让模型把最后一句说完。
    const silence = Buffer.alloc(SAMPLE_RATE * 2 * 4);
    const stream = Buffer.concat([pcm, silence]);
    const chunkBytes = CHUNK_SAMPLES * 2;
    for (let offset = 0; offset < stream.length; offset += chunkBytes) {
      if (switchTo && offset === chunkBytes * 5) {
        socket.send(JSON.stringify({ type: 'session.update', session: { audio: { output: { language: switchTo } } } }));
      }
      const audio = stream.subarray(offset, offset + chunkBytes).toString('base64');
      socket.send(JSON.stringify({ type: 'session.input_audio_buffer.append', audio }));
      await sleep(200);
    }
  } else {
    await sleep(1500);
  }

  socket.send(JSON.stringify({ type: 'session.close' }));
  await Promise.race([closed, sleep(8000)]);
  socket.terminate();
  result.audio = Buffer.concat(chunks);
  return result;
}

function report(result: RunResult): void {
  console.log(`    连接：${result.opened ? '成功' : '失败'}`);
  if (result.counts.size) {
    console.log('    事件统计：', Object.fromEntries(result.counts));
  }
  if (result.source) console.log(`    原文：${result.source}`);
  if (result.translated) console.log(`    译文：${result.translated}`);
  if (result.firstAudioMs !== null) console.log(`    首段译音延迟：${result.firstAudioMs}ms`);
  for (const error of result.errors) console.log(`    错误：${error}`);
}

const pcm = readPcm(wavPath);
console.log(`样本 ${wavPath}：${(pcm.length / 2 / SAMPLE_RATE).toFixed(1)} 秒，目标语言 ${language}`);

const secret = await mintSecret();

console.log('\n[2] 服务器密钥 + WebSocket 完整一轮');
const full = await run(config.openaiApiKey, pcm);
report(full);
if (full.audio.length) {
  writeWav('scripts/out.wav', full.audio);
  console.log(`    译音已保存：scripts/out.wav（${(full.audio.length / 2 / SAMPLE_RATE).toFixed(1)} 秒，可用 afplay 播放）`);
}

console.log('\n[3] 短期令牌能否直接用于 WebSocket');
if (secret) {
  const direct = await run(secret, null);
  report(direct);
  console.log(
    direct.opened && direct.counts.has('session.created')
      ? '    结论：可以。App 的直连路线可用 WebSocket。'
      : '    结论：不行。App 的直连路线需要改走 WebRTC，或在设置里只用中转。',
  );
} else {
  console.log('    跳过：第 1 步没拿到令牌');
}

const other = language === 'en' ? 'zh' : 'en';
console.log(`\n[4] 会话中途把目标语言切到 ${other}`);
const switched = await run(config.openaiApiKey, pcm, other);
report(switched);
console.log(
  switched.errors.length
    ? '    结论：切换被拒，App 换语言时需要重建会话。'
    : '    结论：未报错，请对照上面的译文确认后半段是否变成了新语言。',
);
