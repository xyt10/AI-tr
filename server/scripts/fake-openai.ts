/**
 * 本地假冒的 OpenAI 翻译服务：不花钱、不需要密钥，用来开发界面和联调。
 *
 *   node scripts/fake-openai.ts            # 监听 127.0.0.1:8788
 *
 * 然后让后端指向它（另开一个终端）：
 *   OPENAI_API_KEY=sk-fake OPENAI_BASE_URL=http://127.0.0.1:8788 OPENAI_WS_URL=ws://127.0.0.1:8788 npm run dev
 *
 * 行为：收到的音频原样作为“译音”回放（你会听到自己的声音），
 * 同时按固定台词滚动输出原文和译文字幕。
 */
import { createServer } from 'node:http';
import { WebSocketServer } from 'ws';

const PORT = Number(process.env.FAKE_OPENAI_PORT ?? 8788);

const SCRIPT: [source: string, translated: string][] = [
  ['Good morning everyone, and thank you for joining us today. ', '大家早上好，感谢各位今天的参与。'],
  ['Before we begin, let me walk you through the agenda. ', '在开始之前，我先介绍一下今天的议程。'],
  ['First, we will review the results from the last quarter. ', '首先，我们会回顾上个季度的成果。'],
  ['Then we will discuss our plans for the coming year. ', '然后讨论我们来年的计划。'],
  ['Please feel free to ask questions at any time. ', '大家有任何问题都可以随时提出。'],
];

/** 把一句话切成几个字符一段，模拟流式增量。 */
function* pieces(text: string, size: number): Generator<string> {
  for (let index = 0; index < text.length; index += size) yield text.slice(index, index + size);
}

const server = createServer((req, res) => {
  if (req.method === 'POST' && req.url === '/v1/realtime/translations/client_secrets') {
    req.resume();
    req.on('end', () => {
      res.writeHead(200, { 'content-type': 'application/json' });
      res.end(JSON.stringify({ value: 'ek_fake_client_secret', expires_at: Math.floor(Date.now() / 1000) + 60 }));
    });
    return;
  }
  res.writeHead(404).end();
});

const wss = new WebSocketServer({ server, path: '/v1/realtime/translations' });

wss.on('connection', (socket, req) => {
  const auth = String(req.headers.authorization ?? '');
  console.log(`[fake-openai] 新会话，凭据类型：${auth.startsWith('Bearer ek_') ? '短期令牌（直连）' : '服务器密钥（中转）'}`);

  const send = (event: object) => socket.send(JSON.stringify(event));
  send({ type: 'session.created', session: { model: 'gpt-realtime-translate' } });

  let sentence = 0;
  let sourceQueue: string[] = [];
  let translatedQueue: string[] = [];
  let chunks = 0;

  socket.on('message', (data) => {
    const event = JSON.parse(data.toString());

    if (event.type === 'session.update') {
      console.log(`[fake-openai] 目标语言：${event.session?.audio?.output?.language ?? '未指定'}`);
    } else if (event.type === 'session.input_audio_buffer.append') {
      chunks += 1;
      // 回声：把收到的音频当作译音送回。
      send({ type: 'session.output_audio.delta', delta: event.audio });

      if (sourceQueue.length === 0 && translatedQueue.length === 0 && chunks % 8 === 1) {
        const [source, translated] = SCRIPT[sentence % SCRIPT.length]!;
        sentence += 1;
        sourceQueue = [...pieces(source, 9)];
        translatedQueue = [...pieces(translated, 3)];
      }
      // 原文先到，译文稍后跟上，贴近真实同传的节奏。
      const source = sourceQueue.shift();
      if (source) send({ type: 'session.input_transcript.delta', delta: source });
      if (sourceQueue.length < 3) {
        const translated = translatedQueue.shift();
        if (translated) send({ type: 'session.output_transcript.delta', delta: translated });
      }
    } else if (event.type === 'session.close') {
      for (const translated of translatedQueue) send({ type: 'session.output_transcript.delta', delta: translated });
      send({ type: 'session.closed' });
      socket.close();
      console.log(`[fake-openai] 会话结束，共收到 ${chunks} 块音频（约 ${(chunks * 0.2).toFixed(1)} 秒）`);
    }
  });
});

server.listen(PORT, '127.0.0.1', () => {
  console.log(`[fake-openai] 已启动：http://127.0.0.1:${PORT}`);
});
