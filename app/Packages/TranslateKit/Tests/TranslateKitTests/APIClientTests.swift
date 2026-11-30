import Foundation
import os
import Testing
@testable import TranslateKit

/// 按脚本应答的假 HTTP 层，并记录收到的请求。
final class MockHTTP: HTTPTransport {
    typealias Handler = @Sendable (URLRequest) throws -> (Int, String)

    private let handler: Handler
    private let recorded = OSAllocatedUnfairLock(initialState: [URLRequest]())

    init(_ handler: @escaping Handler) {
        self.handler = handler
    }

    var requests: [URLRequest] { recorded.withLock { $0 } }
    func count(path: String) -> Int { requests.filter { $0.url?.path == path }.count }

    func send(_ request: URLRequest) async throws -> (Data, HTTPURLResponse) {
        recorded.withLock { $0.append(request) }
        // 让并发请求有机会交错，暴露重复刷新之类的问题。
        await Task.yield()
        let (status, body) = try handler(request)
        let response = HTTPURLResponse(url: request.url!, statusCode: status, httpVersion: nil, headerFields: nil)!
        return (Data(body.utf8), response)
    }
}

/// 造一个只有 exp 字段的假 JWT（客户端只读过期时间，不验签）。
func fakeJWT(expiresIn seconds: TimeInterval, tag: String = "t") -> String {
    func base64url(_ data: Data) -> String {
        data.base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }
    let payload = try! JSONSerialization.data(withJSONObject: [
        "exp": Date().timeIntervalSince1970 + seconds, "sub": "user-1", "tag": tag,
    ])
    return "\(base64url(Data(#"{"alg":"HS256"}"#.utf8))).\(base64url(payload)).signature"
}

let userJSON = #"{"id":"user-1","email":"a@b.co","displayName":null,"hasPassword":true,"appleLinked":false,"createdAt":"2026-01-01T00:00:00.000Z"}"#
let accountJSON = #"{"user":\#(userJSON),"usage":{"usedSeconds":120,"limitSeconds":3600}}"#
let baseURL = URL(string: "https://api.example.com")!

func bodyJSON(_ request: URLRequest) -> [String: Any] {
    (try? JSONSerialization.jsonObject(with: request.httpBody ?? Data()) as? [String: Any]) ?? [:]
}

@Suite("后端 API 客户端")
struct APIClientTests {
    @Test func 登录后保存令牌() async throws {
        let access = fakeJWT(expiresIn: 900)
        let http = MockHTTP { _ in
            (200, #"{"user":\#(userJSON),"accessToken":"\#(access)","refreshToken":"r1","expiresIn":900}"#)
        }
        let store = InMemoryTokenStore()
        let api = APIClient(baseURL: baseURL, store: store, http: http)
        #expect(!api.hasStoredSession)

        let user = try await api.login(email: "a@b.co", password: "pass-word")

        #expect(user.id == "user-1")
        #expect(store.load() == AuthTokens(accessToken: access, refreshToken: "r1"))
        #expect(api.hasStoredSession)

        let request = try #require(http.requests.first)
        #expect(request.url?.absoluteString == "https://api.example.com/auth/login")
        #expect(request.httpMethod == "POST")
        #expect(request.value(forHTTPHeaderField: "Authorization") == nil)
        #expect(bodyJSON(request)["email"] as? String == "a@b.co")
    }

    @Test func 服务器的业务错误被解析成APIError() async {
        let http = MockHTTP { _ in (409, #"{"error":{"code":"email_taken","message":"该邮箱已注册，请直接登录"}}"#) }
        let api = APIClient(baseURL: baseURL, store: InMemoryTokenStore(), http: http)

        await #expect(throws: APIError(status: 409, code: "email_taken", message: "该邮箱已注册，请直接登录")) {
            try await api.register(email: "a@b.co", password: "pass-word")
        }
    }

    @Test func 网络不通归类为网络错误() async {
        let http = MockHTTP { _ in throw URLError(.notConnectedToInternet) }
        let api = APIClient(baseURL: baseURL, store: InMemoryTokenStore(), http: http)

        do {
            _ = try await api.login(email: "a@b.co", password: "pass-word")
            Issue.record("应当抛出错误")
        } catch let error as APIError {
            #expect(error.isNetwork)
        } catch {
            Issue.record("错误类型不对：\(error)")
        }
    }

    @Test func 带令牌访问受保护接口() async throws {
        let access = fakeJWT(expiresIn: 900)
        let http = MockHTTP { _ in (200, accountJSON) }
        let store = InMemoryTokenStore(AuthTokens(accessToken: access, refreshToken: "r1"))
        let api = APIClient(baseURL: baseURL, store: store, http: http)

        let account = try await api.account()

        #expect(account.usage.remainingSeconds == 3480)
        #expect(http.requests.count == 1)
        #expect(http.requests[0].value(forHTTPHeaderField: "Authorization") == "Bearer \(access)")
    }

    @Test func 未登录时不发请求() async {
        let http = MockHTTP { _ in (200, accountJSON) }
        let api = APIClient(baseURL: baseURL, store: InMemoryTokenStore(), http: http)

        await #expect(throws: APIError.notSignedIn) { try await api.account() }
        #expect(http.requests.isEmpty)
    }

    @Test func 令牌快过期时先刷新再请求() async throws {
        let fresh = fakeJWT(expiresIn: 900, tag: "fresh")
        let http = MockHTTP { request in
            request.url?.path == "/auth/refresh"
                ? (200, #"{"accessToken":"\#(fresh)","refreshToken":"r2","expiresIn":900}"#)
                : (200, accountJSON)
        }
        let store = InMemoryTokenStore(AuthTokens(accessToken: fakeJWT(expiresIn: 20), refreshToken: "r1"))
        let api = APIClient(baseURL: baseURL, store: store, http: http)

        _ = try await api.account()

        #expect(http.requests.map { $0.url!.path } == ["/auth/refresh", "/me"])
        #expect(bodyJSON(http.requests[0])["refreshToken"] as? String == "r1")
        #expect(http.requests[1].value(forHTTPHeaderField: "Authorization") == "Bearer \(fresh)")
        #expect(store.load()?.refreshToken == "r2")
    }

    @Test func 服务器回401时刷新并重试一次() async throws {
        let stale = fakeJWT(expiresIn: 900, tag: "stale")
        let fresh = fakeJWT(expiresIn: 900, tag: "fresh")
        let http = MockHTTP { request in
            if request.url?.path == "/auth/refresh" {
                return (200, #"{"accessToken":"\#(fresh)","refreshToken":"r2","expiresIn":900}"#)
            }
            return request.value(forHTTPHeaderField: "Authorization") == "Bearer \(fresh)"
                ? (200, accountJSON)
                : (401, #"{"error":{"code":"unauthorized","message":"登录已过期，请重新登录"}}"#)
        }
        let store = InMemoryTokenStore(AuthTokens(accessToken: stale, refreshToken: "r1"))
        let api = APIClient(baseURL: baseURL, store: store, http: http)

        let account = try await api.account()

        #expect(account.user.id == "user-1")
        #expect(http.requests.map { $0.url!.path } == ["/me", "/auth/refresh", "/me"])
    }

    @Test func 刷新令牌也失效时清空登录并通知App() async {
        let http = MockHTTP { _ in (401, #"{"error":{"code":"unauthorized","message":"登录已失效，请重新登录"}}"#) }
        let store = InMemoryTokenStore(AuthTokens(accessToken: fakeJWT(expiresIn: -10), refreshToken: "dead"))
        let api = APIClient(baseURL: baseURL, store: store, http: http)
        let expired = OSAllocatedUnfairLock(initialState: 0)
        await api.setSessionExpiredHandler { expired.withLock { $0 += 1 } }

        await #expect(throws: APIError.sessionExpired) { try await api.account() }

        #expect(store.load() == nil)
        #expect(expired.withLock { $0 } == 1)
    }

    @Test func 刷新时断网不会把用户踢下线() async {
        let http = MockHTTP { _ in throw URLError(.timedOut) }
        let tokens = AuthTokens(accessToken: fakeJWT(expiresIn: -10), refreshToken: "r1")
        let store = InMemoryTokenStore(tokens)
        let api = APIClient(baseURL: baseURL, store: store, http: http)

        do {
            _ = try await api.account()
            Issue.record("应当抛出错误")
        } catch {
            #expect((error as? APIError)?.isNetwork == true)
        }
        #expect(store.load() == tokens)
    }

    @Test func 并发请求只触发一次刷新() async throws {
        let fresh = fakeJWT(expiresIn: 900, tag: "fresh")
        let http = MockHTTP { request in
            request.url?.path == "/auth/refresh"
                ? (200, #"{"accessToken":"\#(fresh)","refreshToken":"r2","expiresIn":900}"#)
                : (200, accountJSON)
        }
        let store = InMemoryTokenStore(AuthTokens(accessToken: fakeJWT(expiresIn: -10), refreshToken: "r1"))
        let api = APIClient(baseURL: baseURL, store: store, http: http)

        try await withThrowingTaskGroup(of: Void.self) { group in
            for _ in 0..<8 {
                group.addTask { _ = try await api.account() }
            }
            try await group.waitForAll()
        }

        // 刷新令牌是一次性的：重复刷新会触发服务器的重放检测，把用户踢下线。
        #expect(http.count(path: "/auth/refresh") == 1)
        #expect(http.count(path: "/me") == 8)
    }

    @Test func 退出登录即使请求失败也清空本机令牌() async {
        let http = MockHTTP { _ in throw URLError(.notConnectedToInternet) }
        let store = InMemoryTokenStore(AuthTokens(accessToken: fakeJWT(expiresIn: 900), refreshToken: "r1"))
        let api = APIClient(baseURL: baseURL, store: store, http: http)

        await api.logout()

        #expect(store.load() == nil)
        #expect(http.count(path: "/auth/logout") == 1)
    }

    @Test func 解析直连凭据并保留会话配置原貌() async throws {
        let http = MockHTTP { _ in
            (200, #"""
            {"mintId":"m-1","clientSecret":"ek_abc","expiresAt":1900000000,
             "url":"wss://api.openai.com/v1/realtime/translations?model=gpt-realtime-translate",
             "session":{"model":"gpt-realtime-translate","audio":{"output":{"language":"ja"}}},
             "remainingSeconds":3000}
            """#)
        }
        let store = InMemoryTokenStore(AuthTokens(accessToken: fakeJWT(expiresIn: 900), refreshToken: "r1"))
        let api = APIClient(baseURL: baseURL, store: store, http: http)

        let grant = try await api.mintClientSecret(language: .japanese)

        #expect(grant.mintId == "m-1")
        #expect(grant.clientSecret == "ek_abc")
        #expect(grant.url.host == "api.openai.com")
        #expect(bodyJSON(http.requests[0])["language"] as? String == "ja")

        let session = try #require(try JSONSerialization.jsonObject(with: grant.sessionJSON) as? [String: Any])
        #expect(session["model"] as? String == "gpt-realtime-translate")
    }

    @Test func 中转地址按服务器协议换成ws或wss() async {
        let store = InMemoryTokenStore()
        let secure = APIClient(baseURL: URL(string: "https://api.example.com/base")!, store: store)
        #expect(await secure.relayURL(language: .chinese).absoluteString
            == "wss://api.example.com/base/realtime/relay?lang=zh")

        let local = APIClient(baseURL: URL(string: "http://localhost:8787")!, store: store)
        #expect(await local.relayURL(language: .english).absoluteString
            == "ws://localhost:8787/realtime/relay?lang=en")
    }
}
