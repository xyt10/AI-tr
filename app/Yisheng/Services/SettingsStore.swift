import Foundation
import Observation
import TranslateKit

enum SessionMode: String, CaseIterable, Identifiable {
    /// 单向收听：听别人讲，译成我的语言。
    case listen
    /// 双向对话：两个人面对面，各说各的语言。
    case conversation

    var id: String { rawValue }
}

/// 用户偏好，存在 UserDefaults 里。
@MainActor
@Observable
final class SettingsStore {
    private enum Key {
        static let mode = "mode"
        static let route = "routePreference"
        static let listenLanguage = "listenLanguage"
        static let myLanguage = "myLanguage"
        static let theirLanguage = "theirLanguage"
        static let playVoice = "playVoice"
        static let serverAddress = "serverAddress"
        static let preferredInputID = "preferredInputID"
    }

    @ObservationIgnored private let defaults: UserDefaults

    var mode: SessionMode { didSet { defaults.set(mode.rawValue, forKey: Key.mode) } }
    var routePreference: RoutePreference { didSet { defaults.set(routePreference.rawValue, forKey: Key.route) } }

    /// 收听模式：译成哪种语言。
    var listenLanguage: OutputLanguage { didSet { defaults.set(listenLanguage.code, forKey: Key.listenLanguage) } }
    /// 对话模式：我说的语言 / 对方说的语言。
    var myLanguage: OutputLanguage { didSet { defaults.set(myLanguage.code, forKey: Key.myLanguage) } }
    var theirLanguage: OutputLanguage { didSet { defaults.set(theirLanguage.code, forKey: Key.theirLanguage) } }

    /// 是否播放译音；关闭时只显示字幕。
    var playVoice: Bool { didSet { defaults.set(playVoice, forKey: Key.playVoice) } }

    /// 用户选用的音频输入设备；留空表示用手机自带的麦克风。
    var preferredInputID: String { didSet { defaults.set(preferredInputID, forKey: Key.preferredInputID) } }

    /// 调试版里手动填写的服务器地址；留空表示用编译时配置的地址。正式版不读取它。
    var serverAddress: String { didSet { defaults.set(serverAddress, forKey: Key.serverAddress) } }

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults

        // 默认把内容译成手机的系统语言；系统语言不在支持列表里时用英语。
        let deviceLanguage = Locale.current.language.languageCode?.identifier
        let preferred = deviceLanguage.flatMap(OutputLanguage.init(rawValue:)) ?? .english
        let counterpart: OutputLanguage = preferred == .english ? .chinese : .english

        func language(_ key: String, fallback: OutputLanguage) -> OutputLanguage {
            defaults.string(forKey: key).flatMap(OutputLanguage.init(rawValue:)) ?? fallback
        }

        mode = defaults.string(forKey: Key.mode).flatMap(SessionMode.init(rawValue:)) ?? .listen
        routePreference = defaults.string(forKey: Key.route).flatMap(RoutePreference.init(rawValue:)) ?? .automatic
        listenLanguage = language(Key.listenLanguage, fallback: preferred)
        myLanguage = language(Key.myLanguage, fallback: preferred)
        theirLanguage = language(Key.theirLanguage, fallback: counterpart)
        playVoice = defaults.object(forKey: Key.playVoice) as? Bool ?? true
        serverAddress = defaults.string(forKey: Key.serverAddress) ?? ""
        preferredInputID = defaults.string(forKey: Key.preferredInputID) ?? ""
    }

    var serverURL: URL {
        guard AppConfig.allowsCustomServer else { return AppConfig.defaultServerURL }
        return Self.parseServerAddress(serverAddress) ?? AppConfig.defaultServerURL
    }

    /// 只接受带主机名的 http(s) 地址。
    static func parseServerAddress(_ text: String) -> URL? {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let url = URL(string: trimmed),
              let scheme = url.scheme?.lowercased(), scheme == "http" || scheme == "https",
              let host = url.host, !host.isEmpty else { return nil }
        return url
    }

    func swapConversationLanguages() {
        (myLanguage, theirLanguage) = (theirLanguage, myLanguage)
    }
}
