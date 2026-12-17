import Foundation
import os

/// 基于 `URLSessionWebSocketTask` 的翻译会话。
///
/// 直连时对端是 OpenAI，中转时对端是自建服务器；两者说的是同一套协议，
/// 区别只在 `TranslationEndpoint` 里的地址和令牌。
public final class WebSocketTranslationSession: TranslationSession {
    public let events: AsyncStream<SessionEvent>

    private let endpoint: TranslationEndpoint
    private let task: URLSessionWebSocketTask
    private let eventSink: AsyncStream<SessionEvent>.Continuation
    private let outbox: AsyncStream<String>
    private let outboxSink: AsyncStream<String>.Continuation

    private let state = OSAllocatedUnfairLock(initialState: SessionCloseState())

    /// 与 server/src/realtime/relay.ts 约定的应用层关闭码。
    private enum CloseCode {
        static let quota = 4008
        static let upstream = 4502
    }

    public init(endpoint: TranslationEndpoint, urlSession: URLSession = .shared) {
        self.endpoint = endpoint

        var request = URLRequest(url: endpoint.url)
        request.setValue("Bearer \(endpoint.bearerToken)", forHTTPHeaderField: "Authorization")
        request.timeoutInterval = 15
        task = urlSession.webSocketTask(with: request)
        // 一条 200ms 音频事件约 13KB，留足余量。
        task.maximumMessageSize = 1 << 20

        (events, eventSink) = AsyncStream.makeStream(of: SessionEvent.self)
        // 网络卡住时最多积压约 10 秒音频，再多就丢最旧的：同传宁可跳过也不要越积越晚。
        (outbox, outboxSink) = AsyncStream.makeStream(of: String.self, bufferingPolicy: .bufferingNewest(50))
    }

    public func open(timeout: Duration) async throws {
        task.resume()

        do {
            try await withThrowingTaskGroup(of: Void.self) { group in
                group.addTask { try await self.awaitFirstMessage() }
                group.addTask {
                    try await Task.sleep(for: timeout)
                    throw TranslationError.timeout
                }
                defer { group.cancelAll() }
                try await group.next()
            }
        } catch {
            let reason = (error as? TranslationError) ?? closeReason(for: error) ?? .unreachable(error.localizedDescription)
            task.cancel(with: .goingAway, reason: nil)
            close(with: reason)
            throw reason
        }

        if let sessionJSON = endpoint.sessionJSON {
            outboxSink.yield(ClientEvent.sessionUpdate(sessionJSON: sessionJSON).encoded())
        }
        Task { await self.sendLoop() }
        Task { await self.receiveLoop() }
    }

    /// 服务端连上后会先发一条 `session.created`；收到任何非错误消息都视为就绪。
    private func awaitFirstMessage() async throws {
        while true {
            let message = try await task.receive()
            guard case .string(let text) = message, let event = ServerEvent.decode(text) else { continue }
            if case .error(let code, let message) = event {
                throw Self.error(code: code, message: message)
            }
            handle(event)
            return
        }
    }

    public func sendAudio(_ pcm: Data) {
        outboxSink.yield(ClientEvent.appendAudio(pcm).encoded())
    }

    public func finish(grace: Duration) async {
        outboxSink.yield(ClientEvent.close.encoded())

        // 文档提示：必须等到 session.closed 再断开，否则会丢掉最后一段译音。
        let deadline = ContinuousClock.now + grace
        while ContinuousClock.now < deadline {
            if state.withLock(\.isClosed) { return }
            try? await Task.sleep(for: .milliseconds(50))
        }
        cancel()
    }

    public func cancel() {
        task.cancel(with: .normalClosure, reason: nil)
        close(with: nil, graceful: true)
    }

    // MARK: - 收发

    private func sendLoop() async {
        for await text in outbox {
            do {
                try await task.send(.string(text))
            } catch {
                return  // 断开的原因由接收循环负责上报
            }
        }
    }

    private func receiveLoop() async {
        while true {
            do {
                let message = try await task.receive()
                if case .string(let text) = message, let event = ServerEvent.decode(text) {
                    handle(event)
                }
            } catch {
                close(with: closeReason(for: error) ?? .unreachable(error.localizedDescription))
                return
            }
        }
    }

    private func handle(_ event: ServerEvent) {
        switch event {
        case .outputAudio(let pcm):
            eventSink.yield(.audio(pcm))
        case .outputTranscript(let delta):
            eventSink.yield(.translatedText(delta))
        case .inputTranscript(let delta):
            eventSink.yield(.sourceText(delta))
        case .sessionClosed:
            task.cancel(with: .normalClosure, reason: nil)
            close(with: nil, graceful: true)
        case .error(let code, let message):
            // 致命的错误事件之后服务端会马上断开：先记下原因，断开时一并上报。
            // 不致命的（会话照常继续）过一会儿就不再算数，见 SessionCloseState。
            let error = Self.error(code: code, message: message)
            state.withLock { $0.record(error, at: .now) }
        case .sessionCreated, .unknown:
            break
        }
    }

    /// 只有第一次调用生效，保证 `.closed` 恰好发出一次。
    /// - Parameter graceful: 正常收尾（收到 `session.closed`，或本端主动取消）。
    private func close(with error: TranslationError?, graceful: Bool = false) {
        let reason = state.withLock { $0.close(with: error, graceful: graceful, at: .now) }
        guard let reason else { return }

        eventSink.yield(.closed(reason))
        eventSink.finish()
        outboxSink.finish()
    }

    // MARK: - 错误归类

    static func error(code: String, message: String) -> TranslationError {
        switch code {
        // 个人额度和全站总额度用完，对用户来说是同一件事。
        case "quota_exceeded", "service_quota_exceeded": .quotaExceeded
        case "upstream_error": .upstream
        default: .server(code: code, message: message)
        }
    }

    /// 根据握手的 HTTP 状态码或 WebSocket 关闭码判断断开原因；判断不出返回 nil。
    private func closeReason(for error: any Error) -> TranslationError? {
        if let http = task.response as? HTTPURLResponse, http.statusCode != 101 {
            switch http.statusCode {
            case 401, 403: return .unauthorized
            case 429:
                // 同是 429，“额度用完”不该重试，“请求太频繁”稍后再试就好。
                // 握手失败时读不到响应体，服务器把错误码放在响应头里说明是哪一种。
                return http.value(forHTTPHeaderField: "X-Error-Code") == "rate_limited"
                    ? .rejected(status: 429) : .quotaExceeded
            case 400...: return .rejected(status: http.statusCode)
            default: break
            }
        }
        switch task.closeCode.rawValue {
        case CloseCode.quota: return .quotaExceeded
        case CloseCode.upstream: return .upstream
        default: break
        }
        if error is CancellationError { return .timeout }
        return nil
    }
}

/// 会话是怎么结束的：把“服务端用 error 事件说明的原因”和“连接实际断开”对上号。
///
/// 服务端的 error 事件有两种：致命的（随后马上断开，例如额度用完）和不致命的（会话照常继续，
/// 例如某个参数不被接受）。只有紧跟着断开的那一种才算这次会话结束的原因——
/// 否则一次无关紧要的警告会让后面每一次正常收尾都被当成失败，断线也不再重连。
struct SessionCloseState: Sendable {
    /// error 事件之后这么久之内断开，才认为断开是它造成的。
    static let errorLinger: Duration = .seconds(5)

    private(set) var isClosed = false
    private var pending: (error: TranslationError, at: ContinuousClock.Instant)?

    mutating func record(_ error: TranslationError, at time: ContinuousClock.Instant) {
        pending = (error, time)
    }

    /// 第一次调用返回结束原因（`.some(nil)` 表示正常收尾）；之后的调用返回 nil。
    mutating func close(
        with error: TranslationError?, graceful: Bool, at time: ContinuousClock.Instant
    ) -> TranslationError?? {
        guard !isClosed else { return nil }
        isClosed = true
        if graceful { return .some(nil) }
        if let pending, time - pending.at <= Self.errorLinger { return .some(pending.error) }
        return .some(error)
    }
}
