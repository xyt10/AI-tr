import AuthenticationServices
import CryptoKit
import Foundation

/// Sign in with Apple 的辅助：生成一次性随机数，并从授权结果里取出要交给后端的内容。
enum AppleSignIn {
    struct Credential {
        let identityToken: String
        let displayName: String?
    }

    /// 每次登录生成一个随机数：哈希值交给 Apple 写进 identityToken，
    /// 原值交给后端比对，这样截获的 token 无法被重放。
    static func makeNonce() -> String {
        var bytes = [UInt8](repeating: 0, count: 32)
        let status = SecRandomCopyBytes(kSecRandomDefault, bytes.count, &bytes)
        precondition(status == errSecSuccess, "无法生成安全随机数")
        return Data(bytes).base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }

    static func sha256(_ text: String) -> String {
        SHA256.hash(data: Data(text.utf8)).map { String(format: "%02x", $0) }.joined()
    }

    static func credential(from authorization: ASAuthorization) -> Credential? {
        guard let apple = authorization.credential as? ASAuthorizationAppleIDCredential,
              let tokenData = apple.identityToken,
              let token = String(data: tokenData, encoding: .utf8) else { return nil }

        // 姓名只在用户第一次授权时提供。
        let name = apple.fullName.map { PersonNameComponentsFormatter().string(from: $0) }
        return Credential(identityToken: token, displayName: name?.isEmpty == false ? name : nil)
    }
}
