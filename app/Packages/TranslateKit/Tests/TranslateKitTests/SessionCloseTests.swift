import Foundation
import Testing
@testable import TranslateKit

@Suite("会话结束原因")
struct SessionCloseTests {
    private let start = ContinuousClock.now
    private let warning = TranslationError.server(code: "invalid_value", message: "unsupported parameter")

    @Test func 错误事件之后马上断开_以错误事件为准() {
        var state = SessionCloseState()
        state.record(.quotaExceeded, at: start)

        let reason = state.close(with: .unreachable("closed"), graceful: false, at: start + .milliseconds(200))
        #expect(reason == .some(.quotaExceeded))
    }

    @Test func 不致命的错误事件不影响之后的正常收尾() {
        var state = SessionCloseState()
        state.record(warning, at: start)

        // 收到 session.closed：即使刚有过错误事件，也是正常结束。
        let reason = state.close(with: nil, graceful: true, at: start + .seconds(1))
        #expect(reason == .some(nil))
    }

    @Test func 很久之前的错误事件不算这次断线的原因() {
        var state = SessionCloseState()
        state.record(warning, at: start)

        // 十分钟后网络断了：应当报告网络原因（可重连），而不是那条旧警告（不可重连）。
        let reason = state.close(with: .unreachable("network down"), graceful: false, at: start + .seconds(600))
        #expect(reason == .some(.unreachable("network down")))
    }

    @Test func 只有第一次关闭生效() {
        var state = SessionCloseState()
        #expect(state.close(with: .timeout, graceful: false, at: start) == .some(.timeout))
        #expect(state.close(with: nil, graceful: true, at: start) == nil)
        #expect(state.isClosed)
    }

    @Test func 个人额度和全站额度用完都归为额度错误() {
        #expect(WebSocketTranslationSession.error(code: "quota_exceeded", message: "") == .quotaExceeded)
        #expect(WebSocketTranslationSession.error(code: "service_quota_exceeded", message: "") == .quotaExceeded)
        #expect(WebSocketTranslationSession.error(code: "upstream_error", message: "") == .upstream)
        #expect(WebSocketTranslationSession.error(code: "other", message: "m") == .server(code: "other", message: "m"))
    }
}
