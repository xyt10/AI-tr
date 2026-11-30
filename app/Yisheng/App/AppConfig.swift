import Foundation

/// 编译期注入的配置，值来自 project.yml 写进 Info.plist 的键。
enum AppConfig {
    /// 后端地址，编译时写死。所有构建共用 project.yml 中的配置。
    static let defaultServerURL: URL = {
        if let raw = Bundle.main.object(forInfoDictionaryKey: "APIBaseURL") as? String,
           let url = URL(string: raw), url.scheme != nil {
            return url
        }
        return URL(string: "https://trans.mkrke.uk")!
    }()

    static let allowsCustomServer = false

    /// 是否显示 Apple 登录按钮。需要付费开发者账号并开启相应能力后才能设为 YES。
    static let appleSignInEnabled: Bool =
        (Bundle.main.object(forInfoDictionaryKey: "AppleSignInEnabled") as? String) == "YES"

    static let keychainService = Bundle.main.bundleIdentifier ?? "com.example.yisheng"

    static var versionText: String {
        let version = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "0.1.0"
        let build = Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? "1"
        return "\(version) (\(build))"
    }
}
