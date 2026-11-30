import Foundation
import os
import Security

/// 登录令牌的持久化。实现必须线程安全。
public protocol TokenStore: Sendable {
    func load() -> AuthTokens?
    func save(_ tokens: AuthTokens)
    func clear()
}

/// 只存在内存里，用于测试和预览。
public final class InMemoryTokenStore: TokenStore {
    private let tokens: OSAllocatedUnfairLock<AuthTokens?>

    public init(_ tokens: AuthTokens? = nil) {
        self.tokens = OSAllocatedUnfairLock(initialState: tokens)
    }

    public func load() -> AuthTokens? { tokens.withLock { $0 } }
    public func save(_ tokens: AuthTokens) { self.tokens.withLock { $0 = tokens } }
    public func clear() { tokens.withLock { $0 = nil } }
}

/// 存进系统钥匙串。仅本机可读、不随 iCloud 同步、设备首次解锁后可用
/// （这样锁屏状态下的后台传译也能刷新令牌）。
public struct KeychainTokenStore: TokenStore {
    private let service: String
    private let account = "auth-tokens"

    public init(service: String) {
        self.service = service
    }

    private var baseQuery: [String: Any] {
        [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
        ]
    }

    public func load() -> AuthTokens? {
        var query = baseQuery
        query[kSecReturnData as String] = true
        query[kSecMatchLimit as String] = kSecMatchLimitOne

        var item: CFTypeRef?
        guard SecItemCopyMatching(query as CFDictionary, &item) == errSecSuccess,
              let data = item as? Data else { return nil }
        return try? JSONDecoder().decode(AuthTokens.self, from: data)
    }

    public func save(_ tokens: AuthTokens) {
        guard let data = try? JSONEncoder().encode(tokens) else { return }
        let attributes: [String: Any] = [
            kSecValueData as String: data,
            kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
        ]

        let status = SecItemUpdate(baseQuery as CFDictionary, attributes as CFDictionary)
        if status == errSecItemNotFound {
            SecItemAdd(baseQuery.merging(attributes) { _, new in new } as CFDictionary, nil)
        }
    }

    public func clear() {
        SecItemDelete(baseQuery as CFDictionary)
    }
}

enum JWT {
    /// 不验签，只读出过期时间，用来判断要不要提前刷新。
    static func expiry(of token: String) -> Date? {
        let parts = token.split(separator: ".")
        guard parts.count == 3 else { return nil }

        var base64 = parts[1].replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        base64 += String(repeating: "=", count: (4 - base64.count % 4) % 4)

        guard let data = Data(base64Encoded: base64),
              let payload = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let exp = payload["exp"] as? Double else { return nil }
        return Date(timeIntervalSince1970: exp)
    }
}
