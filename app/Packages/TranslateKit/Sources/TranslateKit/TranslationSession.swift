import Foundation

/// 连接走的线路。
public enum Route: String, Sendable, Codable {
    /// 手机直接连 OpenAI，延迟最低。
    case direct
    /// 经自建服务器转发，OpenAI 不可直达的网络下使用。
    case relay
}

/// 用户在设置里选的线路偏好。
public enum RoutePreference: String, Sendable, Codable, CaseIterable {
    /// 先试直连，连不上自动改走中转。
    case automatic
    case direct
    case relay
}

/// 建立一条翻译连接所需的全部信息。
public struct TranslationEndpoint: Sendable, Equatable {
    public let url: URL
    public let bearerToken: String
    public let route: Route
    /// 仅直连：连上后要发出的会话配置。中转路线由服务器代发。
    public let sessionJSON: Data?

    public init(url: URL, bearerToken: String, route: Route, sessionJSON: Data?) {
        self.url = url
        self.bearerToken = bearerToken
        self.route = route
        self.sessionJSON = sessionJSON
    }
}

public enum TranslationError: Error, Sendable, Equatable {
    /// 登录令牌无效。
    case unauthorized
    /// 今日额度用完。
    case quotaExceeded
    /// 在限定时间内没有连上。
    case timeout
    /// 网络不可达或连接中断。
    case unreachable(String)
    /// 握手被服务器以该 HTTP 状态码拒绝。
    case rejected(status: Int)
    /// OpenAI 一侧出错（经中转转述）。
    case upstream
    /// 翻译会话返回的错误事件。
    case server(code: String, message: String)
}

/// 会话运行期间上报给调用方的事件。
public enum SessionEvent: Sendable, Equatable {
    case sourceText(String)
    case translatedText(String)
    /// 译音，24kHz 单声道 PCM16。
    case audio(Data)
    /// 会话结束。`nil` 表示正常收尾。之后不会再有事件。
    case closed(TranslationError?)
}

/// 一条翻译会话。直连和中转共用同一实现，测试时可替换。
public protocol TranslationSession: Sendable {
    /// 建立连接并等到服务端就绪。失败时抛出 `TranslationError`。
    func open(timeout: Duration) async throws
    /// 只能有一个消费者。
    var events: AsyncStream<SessionEvent> { get }
    /// 发送一块 PCM16 音频。不阻塞，保证按调用顺序送出。
    func sendAudio(_ pcm: Data)
    /// 正常收尾：通知服务端并等它把剩余译音发完（最多等 `grace`）。
    func finish(grace: Duration) async
    /// 立即断开。
    func cancel()
}
