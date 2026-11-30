import Foundation

public struct AuthTokens: Codable, Sendable, Equatable {
    public var accessToken: String
    public var refreshToken: String

    public init(accessToken: String, refreshToken: String) {
        self.accessToken = accessToken
        self.refreshToken = refreshToken
    }
}

public struct User: Codable, Sendable, Equatable, Identifiable {
    public let id: String
    public let email: String?
    public let displayName: String?
    public let hasPassword: Bool
    public let appleLinked: Bool

    public init(id: String, email: String?, displayName: String?, hasPassword: Bool, appleLinked: Bool) {
        self.id = id
        self.email = email
        self.displayName = displayName
        self.hasPassword = hasPassword
        self.appleLinked = appleLinked
    }
}

public struct Usage: Codable, Sendable, Equatable {
    public let usedSeconds: Int
    public let limitSeconds: Int

    public init(usedSeconds: Int, limitSeconds: Int) {
        self.usedSeconds = usedSeconds
        self.limitSeconds = limitSeconds
    }

    public var remainingSeconds: Int { max(0, limitSeconds - usedSeconds) }
}

public struct Account: Codable, Sendable, Equatable {
    public let user: User
    public let usage: Usage
}

/// 直连路线的一次性凭据。
public struct ClientSecretGrant: Sendable, Equatable {
    public let mintId: String
    public let clientSecret: String
    public let url: URL
    /// 连接后要作为 `session.update` 发出的会话配置（JSON 对象）。
    public let sessionJSON: Data
}

/// 服务器返回的业务错误，或到不了服务器的网络错误。
public struct APIError: Error, Sendable, Equatable {
    /// HTTP 状态码；网络层失败时为 0。
    public let status: Int
    public let code: String
    /// 服务器给出的中文说明，可直接展示。
    public let message: String

    public init(status: Int, code: String, message: String) {
        self.status = status
        self.code = code
        self.message = message
    }

    public static let notSignedIn = APIError(status: 401, code: "not_signed_in", message: "请先登录")
    public static let sessionExpired = APIError(status: 401, code: "session_expired", message: "登录已过期，请重新登录")

    public static func network(_ detail: String) -> APIError {
        APIError(status: 0, code: "network", message: detail)
    }

    public var isNetwork: Bool { status == 0 }
}

extension APIError: LocalizedError {
    public var errorDescription: String? { message }
}

/// 抽象出 HTTP 层，测试时可以替换。
public protocol HTTPTransport: Sendable {
    func send(_ request: URLRequest) async throws -> (Data, HTTPURLResponse)
}

extension URLSession: HTTPTransport {
    public func send(_ request: URLRequest) async throws -> (Data, HTTPURLResponse) {
        let (data, response) = try await data(for: request)
        guard let http = response as? HTTPURLResponse else {
            throw URLError(.badServerResponse)
        }
        return (data, http)
    }
}
