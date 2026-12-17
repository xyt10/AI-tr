import Foundation

/// 一条已经就绪的翻译连接。
public struct TranslationConnection: Sendable {
    public let session: any TranslationSession
    public let route: Route
    /// 仅直连：会话结束后用它向服务器回报时长。
    public let mintId: String?
}

/// 按线路偏好建立翻译连接：取凭据、连接、必要时从直连回落到中转。
public actor TranslationConnector {
    public typealias SessionFactory = @Sendable (TranslationEndpoint) -> any TranslationSession

    private let api: APIClient
    private let makeSession: SessionFactory
    private let openTimeout: Duration
    private let now: @Sendable () -> Date

    /// “自动”模式下直连失败后，这段时间内不再重试直连，避免每次开始都白等一次超时。
    private let directCooldown: TimeInterval = 10 * 60
    private var directFailedAt: Date?

    public init(
        api: APIClient,
        openTimeout: Duration = .seconds(6),
        now: @escaping @Sendable () -> Date = Date.init,
        makeSession: @escaping SessionFactory = { WebSocketTranslationSession(endpoint: $0) }
    ) {
        self.api = api
        self.openTimeout = openTimeout
        self.now = now
        self.makeSession = makeSession
    }

    public func connect(language: OutputLanguage, preference: RoutePreference) async throws -> TranslationConnection {
        switch preference {
        case .direct:
            return try await connectDirect(language)
        case .relay:
            return try await connectRelay(language)
        case .automatic:
            if let failedAt = directFailedAt, now().timeIntervalSince(failedAt) < directCooldown {
                return try await connectRelay(language)
            }
            do {
                let connection = try await connectDirect(language)
                directFailedAt = nil
                return connection
            } catch where Self.shouldFallBack(after: error) {
                directFailedAt = now()
                return try await connectRelay(language)
            }
        }
    }

    /// 网络环境变化（例如切换了 Wi-Fi）后调用，让“自动”重新尝试直连。
    public func resetRouteMemory() {
        directFailedAt = nil
    }

    private func connectDirect(_ language: OutputLanguage) async throws -> TranslationConnection {
        let grant = try await api.mintClientSecret(language: language)
        let session = makeSession(TranslationEndpoint(
            url: grant.url, bearerToken: grant.clientSecret, route: .direct, sessionJSON: grant.sessionJSON))
        do {
            try await session.open(timeout: openTimeout)
        } catch TranslationError.unauthorized {
            // 直连时的 401 来自 OpenAI（短期令牌不被接受），不是用户的登录失效：
            // 不能让上层当成“请重新登录”，按一次普通的握手被拒处理（可以重试、可以回落中转）。
            throw TranslationError.rejected(status: 401)
        }
        return TranslationConnection(session: session, route: .direct, mintId: grant.mintId)
    }

    private func connectRelay(_ language: OutputLanguage) async throws -> TranslationConnection {
        let endpoint = TranslationEndpoint(
            url: await api.relayURL(language: language),
            bearerToken: try await api.accessToken(),
            route: .relay,
            sessionJSON: nil)
        let session = makeSession(endpoint)
        try await session.open(timeout: openTimeout)
        return TranslationConnection(session: session, route: .relay, mintId: nil)
    }

    /// 只有“到不了 OpenAI”这一类失败才值得换中转再试；
    /// 没登录、额度用完这类问题换线路也解决不了。
    static func shouldFallBack(after error: any Error) -> Bool {
        switch error {
        case let error as TranslationError:
            switch error {
            case .timeout, .unreachable, .rejected: true
            case .unauthorized:
                // connectDirect 已把 OpenAI 的 401 换成 .rejected；这里留着兜底。
                true
            case .quotaExceeded, .upstream, .server: false
            }
        case let error as APIError:
            // 502：服务器自己也连不上 OpenAI。direct_disabled：服务器没有开放直连。
            error.status == 502 || error.code == "direct_disabled"
        default:
            false
        }
    }
}
