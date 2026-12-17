import Foundation
import os
import Testing
@testable import TranslateKit

/// 不联网的假会话：`open` 的结果由测试指定。
final class FakeSession: TranslationSession {
    let events: AsyncStream<SessionEvent>
    let endpoint: TranslationEndpoint
    private let openResult: TranslationError?

    init(endpoint: TranslationEndpoint, failingWith error: TranslationError?) {
        self.endpoint = endpoint
        self.openResult = error
        (events, _) = AsyncStream.makeStream(of: SessionEvent.self)
    }

    func open(timeout: Duration) async throws {
        if let openResult { throw openResult }
    }
    func sendAudio(_ pcm: Data) {}
    func finish(grace: Duration) async {}
    func cancel() {}
}

/// 记录连接器尝试过哪些线路，并按线路决定成败。
final class Harness: Sendable {
    let attempts = OSAllocatedUnfairLock(initialState: [Route]())
    let directError = OSAllocatedUnfairLock<TranslationError?>(initialState: nil)
    let clock = OSAllocatedUnfairLock(initialState: Date(timeIntervalSince1970: 1_000_000))
    let http: MockHTTP
    let api: APIClient

    init(mintStatus: Int = 200) {
        let access = fakeJWT(expiresIn: 900)
        http = MockHTTP { request in
            guard request.url?.path == "/realtime/client-secret" else { return (404, "{}") }
            if mintStatus == 429 {
                return (429, #"{"error":{"code":"quota_exceeded","message":"今日传译时长已用完，明天再来吧"}}"#)
            }
            if mintStatus == 403 {
                return (403, #"{"error":{"code":"direct_disabled","message":"服务器未开启直连线路"}}"#)
            }
            if mintStatus != 200 {
                return (mintStatus, #"{"error":{"code":"upstream_error","message":"翻译服务暂时不可用，请稍后再试"}}"#)
            }
            return (200, #"{"mintId":"m-1","clientSecret":"ek_abc","url":"wss://api.openai.com/v1/realtime/translations?model=x","session":{"model":"x"}}"#)
        }
        api = APIClient(
            baseURL: URL(string: "https://relay.example.com")!,
            store: InMemoryTokenStore(AuthTokens(accessToken: access, refreshToken: "r1")),
            http: http)
    }

    var connector: TranslationConnector {
        TranslationConnector(api: api, now: { [clock] in clock.withLock { $0 } }) { [attempts, directError] endpoint in
            attempts.withLock { $0.append(endpoint.route) }
            let error = endpoint.route == .direct ? directError.withLock { $0 } : nil
            return FakeSession(endpoint: endpoint, failingWith: error)
        }
    }

    var routes: [Route] { attempts.withLock { $0 } }
    func advance(minutes: Double) { clock.withLock { $0 += minutes * 60 } }
}

@Suite("线路选择")
struct ConnectorTests {
    @Test func 自动模式优先直连() async throws {
        let harness = Harness()
        let connection = try await harness.connector.connect(language: .chinese, preference: .automatic)

        #expect(connection.route == .direct)
        #expect(connection.mintId == "m-1")
        #expect(harness.routes == [.direct])

        let endpoint = try #require((connection.session as? FakeSession)?.endpoint)
        #expect(endpoint.bearerToken == "ek_abc")
        #expect(endpoint.url.host == "api.openai.com")
        #expect(endpoint.sessionJSON != nil)
    }

    @Test(arguments: [
        TranslationError.timeout,
        .unreachable("offline"),
        .rejected(status: 403),
        .unauthorized,
    ])
    func 直连到不了OpenAI时自动回落中转(error: TranslationError) async throws {
        let harness = Harness()
        harness.directError.withLock { $0 = error }

        let connection = try await harness.connector.connect(language: .japanese, preference: .automatic)

        #expect(connection.route == .relay)
        #expect(connection.mintId == nil)
        #expect(harness.routes == [.direct, .relay])

        let endpoint = try #require((connection.session as? FakeSession)?.endpoint)
        #expect(endpoint.url.absoluteString == "wss://relay.example.com/realtime/relay?lang=ja")
        #expect(endpoint.sessionJSON == nil)
    }

    @Test func 直连失败后十分钟内直接走中转_之后重新尝试直连() async throws {
        let harness = Harness()
        let connector = harness.connector
        harness.directError.withLock { $0 = .timeout }
        _ = try await connector.connect(language: .chinese, preference: .automatic)
        #expect(harness.routes == [.direct, .relay])

        harness.advance(minutes: 5)
        _ = try await connector.connect(language: .chinese, preference: .automatic)
        #expect(harness.routes == [.direct, .relay, .relay])

        harness.advance(minutes: 6)
        harness.directError.withLock { $0 = nil }
        let connection = try await connector.connect(language: .chinese, preference: .automatic)
        #expect(connection.route == .direct)
        #expect(harness.routes == [.direct, .relay, .relay, .direct])
    }

    @Test func 网络变化后可立即重试直连() async throws {
        let harness = Harness()
        let connector = harness.connector
        harness.directError.withLock { $0 = .timeout }
        _ = try await connector.connect(language: .chinese, preference: .automatic)

        harness.directError.withLock { $0 = nil }
        await connector.resetRouteMemory()
        let connection = try await connector.connect(language: .chinese, preference: .automatic)
        #expect(connection.route == .direct)
    }

    @Test func 额度用完不换线路重试() async {
        let harness = Harness(mintStatus: 429)
        do {
            _ = try await harness.connector.connect(language: .chinese, preference: .automatic)
            Issue.record("应当抛出错误")
        } catch {
            #expect((error as? APIError)?.code == "quota_exceeded")
        }
        #expect(harness.routes.isEmpty)
    }

    @Test func 签发令牌时OpenAI不可用则改走中转() async throws {
        let harness = Harness(mintStatus: 502)
        let connection = try await harness.connector.connect(language: .chinese, preference: .automatic)
        #expect(connection.route == .relay)
        #expect(harness.routes == [.relay])
    }

    @Test func 服务器未开放直连时自动改走中转() async throws {
        let harness = Harness(mintStatus: 403)
        let connection = try await harness.connector.connect(language: .chinese, preference: .automatic)
        #expect(connection.route == .relay)
        #expect(harness.routes == [.relay])
    }

    @Test func 服务器未开放直连而用户指定直连时如实报错() async {
        let harness = Harness(mintStatus: 403)
        do {
            _ = try await harness.connector.connect(language: .chinese, preference: .direct)
            Issue.record("应当抛出错误")
        } catch {
            #expect((error as? APIError)?.code == "direct_disabled")
        }
        #expect(harness.routes.isEmpty)
    }

    @Test func 指定直连时失败就是失败() async {
        let harness = Harness()
        harness.directError.withLock { $0 = .timeout }
        await #expect(throws: TranslationError.timeout) {
            try await harness.connector.connect(language: .chinese, preference: .direct)
        }
        #expect(harness.routes == [.direct])
    }

    @Test func 指定中转时不签发直连令牌() async throws {
        let harness = Harness()
        let connection = try await harness.connector.connect(language: .korean, preference: .relay)
        #expect(connection.route == .relay)
        #expect(harness.routes == [.relay])
        #expect(harness.http.requests.isEmpty)
    }

    @Test func 指定直连时OpenAI拒绝短期令牌_不当成登录失效() async throws {
        let harness = Harness()
        harness.directError.withLock { $0 = .unauthorized }

        await #expect(throws: TranslationError.rejected(status: 401)) {
            _ = try await harness.connector.connect(language: .chinese, preference: .direct)
        }
        #expect(harness.routes == [.direct])
    }
}
