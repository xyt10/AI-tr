import Foundation

/// 编译期注入的配置，值来自 project.yml 写进 Info.plist 的键。
enum AppConfig {
    /// 后端地址，编译时写死。Debug 指向本机，Release 指向你部署的服务器（在 project.yml 里改）。
    static let defaultServerURL: URL = {
        if let raw = Bundle.main.object(forInfoDictionaryKey: "APIBaseURL") as? String,
           let url = URL(string: raw), url.scheme != nil {
            return url
        }
        return URL(string: "http://localhost:8787")!
    }()

    /// 是否允许在 App 里改后端地址。只有调试版允许（真机调试时要指向 Mac 的局域网地址）；
    /// 正式版固定用编译时的地址：否则别人可以诱导用户把地址改成假服务器，骗走账号密码。
    #if DEBUG
    static let allowsCustomServer = true
    #else
    static let allowsCustomServer = false
    #endif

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
