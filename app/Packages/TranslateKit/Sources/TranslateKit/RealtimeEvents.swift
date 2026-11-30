import Foundation

/// App 发给翻译会话的事件。
public enum ClientEvent: Sendable, Equatable {
    /// 完整的会话配置（JSON 对象），由服务器在签发令牌时给出。
    case sessionUpdate(sessionJSON: Data)
    /// 一块 24kHz 单声道 PCM16 音频。
    case appendAudio(Data)
    /// 请求收尾：服务端会把剩余译音发完，再回 `session.closed`。
    case close

    public func encoded() -> String {
        switch self {
        case .sessionUpdate(let sessionJSON):
            let session = String(decoding: sessionJSON, as: UTF8.self)
            return #"{"type":"session.update","session":\#(session)}"#
        case .appendAudio(let pcm):
            // base64 不含需要转义的字符，直接拼接比走 JSONEncoder 快得多（每秒 5 次）。
            return #"{"type":"session.input_audio_buffer.append","audio":"\#(pcm.base64EncodedString())"}"#
        case .close:
            return #"{"type":"session.close"}"#
        }
    }
}

/// 翻译会话发回的事件。
public enum ServerEvent: Sendable, Equatable {
    case sessionCreated
    /// 译音，24kHz 单声道 PCM16。
    case outputAudio(Data)
    /// 译文增量。
    case outputTranscript(String)
    /// 原文转写增量。
    case inputTranscript(String)
    case sessionClosed
    case error(code: String, message: String)
    /// 认不出的事件类型，忽略即可。
    case unknown(type: String)

    private struct Raw: Decodable {
        struct Failure: Decodable {
            let code: String?
            let message: String?
        }
        let type: String
        let delta: String?
        let error: Failure?
    }

    public static func decode(_ text: String) -> ServerEvent? {
        guard let raw = try? JSONDecoder().decode(Raw.self, from: Data(text.utf8)) else { return nil }

        switch raw.type {
        case "session.created":
            return .sessionCreated
        case "session.output_audio.delta":
            guard let delta = raw.delta, let pcm = Data(base64Encoded: delta) else { return nil }
            return .outputAudio(pcm)
        case "session.output_transcript.delta":
            return raw.delta.map(ServerEvent.outputTranscript)
        case "session.input_transcript.delta":
            return raw.delta.map(ServerEvent.inputTranscript)
        case "session.closed":
            return .sessionClosed
        case "error":
            return .error(code: raw.error?.code ?? "unknown", message: raw.error?.message ?? "")
        default:
            return .unknown(type: raw.type)
        }
    }
}
