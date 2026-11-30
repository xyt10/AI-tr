import Foundation

/// 与自建后端通信：登录、账号、签发传译凭据。
/// 负责在请求前后自动刷新登录令牌，调用方不需要关心令牌过期。
public actor APIClient {
    public private(set) var baseURL: URL

    private let store: any TokenStore
    private let http: any HTTPTransport
    private let now: @Sendable () -> Date
    private var refreshTask: Task<AuthTokens, any Error>?
    private var onSessionExpired: (@Sendable () -> Void)?

    public init(
        baseURL: URL,
        store: any TokenStore,
        http: any HTTPTransport = URLSession.shared,
        now: @escaping @Sendable () -> Date = Date.init
    ) {
        self.baseURL = baseURL
        self.store = store
        self.http = http
        self.now = now
    }

    public func setBaseURL(_ url: URL) {
        baseURL = url
    }

    /// 刷新令牌也失效（被踢下线、账号被删）时回调，App 据此回到登录页。
    public func setSessionExpiredHandler(_ handler: @escaping @Sendable () -> Void) {
        onSessionExpired = handler
    }

    public nonisolated var hasStoredSession: Bool { store.load() != nil }

    // MARK: - 登录

    private struct SessionResponse: Decodable {
        let user: User
        let accessToken: String
        let refreshToken: String
    }

    private struct Credentials: Encodable {
        let email: String
        let password: String
        /// 服务器设置了邀请码时，注册需要带上；为 nil 时不发送这个字段。
        var inviteCode: String?
    }

    private func adopt(_ session: SessionResponse) -> User {
        store.save(AuthTokens(accessToken: session.accessToken, refreshToken: session.refreshToken))
        return session.user
    }

    public func register(email: String, password: String, inviteCode: String? = nil) async throws -> User {
        let body = Credentials(email: email, password: password, inviteCode: inviteCode)
        return adopt(try await send("POST", "auth/register", body: body, authorized: false))
    }

    public func login(email: String, password: String) async throws -> User {
        let body = Credentials(email: email, password: password)
        return adopt(try await send("POST", "auth/login", body: body, authorized: false))
    }

    public func signInWithApple(
        identityToken: String, nonce: String, displayName: String?, inviteCode: String? = nil
    ) async throws -> User {
        struct Body: Encodable {
            let identityToken: String
            let nonce: String
            let displayName: String?
            let inviteCode: String?
        }
        let body = Body(identityToken: identityToken, nonce: nonce, displayName: displayName, inviteCode: inviteCode)
        return adopt(try await send("POST", "auth/apple", body: body, authorized: false))
    }

    public func requestPasswordReset(email: String) async throws {
        struct Body: Encodable { let email: String }
        let _: Empty = try await send("POST", "auth/forgot", body: Body(email: email), authorized: false)
    }

    public func resetPassword(email: String, code: String, newPassword: String) async throws -> User {
        struct Body: Encodable {
            let email: String
            let code: String
            let password: String
        }
        let body = Body(email: email, code: code, password: newPassword)
        return adopt(try await send("POST", "auth/reset", body: body, authorized: false))
    }

    /// 退出登录。即使通知服务器失败，本机令牌也会被清除。
    public func logout() async {
        struct Body: Encodable { let refreshToken: String }
        if let tokens = store.load() {
            let _: Empty? = try? await send(
                "POST", "auth/logout", body: Body(refreshToken: tokens.refreshToken), authorized: false)
        }
        store.clear()
    }

    // MARK: - 账号

    public func account() async throws -> Account {
        try await send("GET", "me", authorized: true)
    }

    public func deleteAccount() async throws {
        let _: Empty = try await send("DELETE", "me", authorized: true)
        store.clear()
    }

    // MARK: - 传译

    public func mintClientSecret(language: OutputLanguage) async throws -> ClientSecretGrant {
        struct Body: Encodable { let language: String }
        let data = try await sendRaw("POST", "realtime/client-secret", body: Body(language: language.code), authorized: true)

        // session 字段要原样转发给 OpenAI，所以用 JSONSerialization 保留其原始结构。
        guard let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let mintId = json["mintId"] as? String,
              let secret = json["clientSecret"] as? String,
              let urlString = json["url"] as? String, let url = URL(string: urlString),
              let session = json["session"],
              let sessionJSON = try? JSONSerialization.data(withJSONObject: session)
        else {
            throw APIError(status: 502, code: "bad_response", message: "服务器返回了无法识别的数据")
        }
        return ClientSecretGrant(mintId: mintId, clientSecret: secret, url: url, sessionJSON: sessionJSON)
    }

    /// 直连会话结束后回报时长，用于每日额度统计。
    public func reportUsage(mintId: String, seconds: Double) async throws {
        struct Body: Encodable {
            let mintId: String
            let seconds: Double
        }
        let _: Empty = try await send(
            "POST", "realtime/usage", body: Body(mintId: mintId, seconds: seconds), authorized: true)
    }

    /// 中转路线的 WebSocket 地址（http→ws，https→wss）。
    public func relayURL(language: OutputLanguage) -> URL {
        var components = URLComponents(
            url: baseURL.appendingPathComponent("realtime/relay"), resolvingAgainstBaseURL: false)!
        components.scheme = baseURL.scheme == "http" ? "ws" : "wss"
        components.queryItems = [URLQueryItem(name: "lang", value: language.code)]
        return components.url!
    }

    // MARK: - 令牌

    /// 返回一个至少还有一分钟有效期的 access token，必要时先刷新。
    public func accessToken() async throws -> String {
        guard let tokens = store.load() else { throw APIError.notSignedIn }
        if let expiry = JWT.expiry(of: tokens.accessToken), expiry.timeIntervalSince(now()) > 60 {
            return tokens.accessToken
        }
        return try await refresh().accessToken
    }

    /// 多个请求同时发现令牌过期时，只发起一次刷新。
    private func refresh() async throws -> AuthTokens {
        if let refreshTask {
            return try await refreshTask.value
        }
        guard let current = store.load() else { throw APIError.notSignedIn }

        let task = Task { () throws -> AuthTokens in
            struct Body: Encodable { let refreshToken: String }
            struct Response: Decodable {
                let accessToken: String
                let refreshToken: String
            }
            let response: Response = try await send(
                "POST", "auth/refresh", body: Body(refreshToken: current.refreshToken), authorized: false)
            return AuthTokens(accessToken: response.accessToken, refreshToken: response.refreshToken)
        }
        refreshTask = task
        defer { refreshTask = nil }

        do {
            let tokens = try await task.value
            store.save(tokens)
            return tokens
        } catch let error as APIError where error.status == 401 {
            store.clear()
            onSessionExpired?()
            throw APIError.sessionExpired
        }
    }

    // MARK: - 请求

    private struct Empty: Decodable {}

    private struct ErrorEnvelope: Decodable {
        struct Body: Decodable {
            let code: String
            let message: String
        }
        let error: Body
    }

    private func send<Response: Decodable>(
        _ method: String,
        _ path: String,
        body: (any Encodable & Sendable)? = nil,
        authorized: Bool
    ) async throws -> Response {
        let data = try await sendRaw(method, path, body: body, authorized: authorized)
        if Response.self == Empty.self {
            return Empty() as! Response
        }
        do {
            return try JSONDecoder().decode(Response.self, from: data)
        } catch {
            throw APIError(status: 502, code: "bad_response", message: "服务器返回了无法识别的数据")
        }
    }

    private func sendRaw(
        _ method: String,
        _ path: String,
        body: (any Encodable & Sendable)?,
        authorized: Bool
    ) async throws -> Data {
        var request = URLRequest(url: baseURL.appendingPathComponent(path))
        request.httpMethod = method
        request.timeoutInterval = 15
        if let body {
            request.httpBody = try JSONEncoder().encode(body)
            request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        }

        guard authorized else { return try await perform(request) }

        request.setValue("Bearer \(try await accessToken())", forHTTPHeaderField: "Authorization")
        do {
            return try await perform(request)
        } catch let error as APIError where error.status == 401 {
            // access token 在服务器看来已失效（例如时钟偏差）：强制刷新后重试一次。
            request.setValue("Bearer \(try await refresh().accessToken)", forHTTPHeaderField: "Authorization")
            return try await perform(request)
        }
    }

    private func perform(_ request: URLRequest) async throws -> Data {
        let data: Data
        let response: HTTPURLResponse
        do {
            (data, response) = try await http.send(request)
        } catch {
            throw APIError.network(error.localizedDescription)
        }

        guard (200..<300).contains(response.statusCode) else {
            if let envelope = try? JSONDecoder().decode(ErrorEnvelope.self, from: data) {
                throw APIError(status: response.statusCode, code: envelope.error.code, message: envelope.error.message)
            }
            throw APIError(status: response.statusCode, code: "http_\(response.statusCode)", message: "请求失败（\(response.statusCode)）")
        }
        return data
    }
}
