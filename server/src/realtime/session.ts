import type { Config, OutputLanguage } from '../config.ts';
import { sha256 } from '../auth/tokens.ts';

/** 翻译会话的配置：目标语言 + 打开原文转写（用于双语字幕）+ 近场降噪。 */
export function sessionConfig(config: Config, language: OutputLanguage) {
  return {
    model: config.translateModel,
    audio: {
      input: {
        transcription: { model: config.transcribeModel },
        noise_reduction: { type: 'near_field' },
      },
      output: { language },
    },
  };
}

/** 发给 OpenAI 的匿名用户标识，用于其滥用检测；不暴露真实用户 id。 */
export function safetyIdentifier(userId: string): string {
  return sha256(`yisheng:${userId}`).slice(0, 32);
}

export function translationWsUrl(config: Config): string {
  return `${config.openaiWsUrl}/v1/realtime/translations?model=${encodeURIComponent(config.translateModel)}`;
}
