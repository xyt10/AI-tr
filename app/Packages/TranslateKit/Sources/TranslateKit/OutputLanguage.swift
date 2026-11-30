import Foundation

/// gpt-realtime-translate 支持的 13 种输出语言。源语言由模型自动识别，无需选择。
public enum OutputLanguage: String, CaseIterable, Codable, Sendable, Identifiable {
    case chinese = "zh"
    case english = "en"
    case japanese = "ja"
    case korean = "ko"
    case spanish = "es"
    case portuguese = "pt"
    case french = "fr"
    case german = "de"
    case russian = "ru"
    case italian = "it"
    case hindi = "hi"
    case indonesian = "id"
    case vietnamese = "vi"

    public var id: String { rawValue }
    public var code: String { rawValue }

    /// 该语言自己的写法，任何界面语言下都这样显示。
    public var nativeName: String {
        switch self {
        case .chinese: "中文"
        case .english: "English"
        case .japanese: "日本語"
        case .korean: "한국어"
        case .spanish: "Español"
        case .portuguese: "Português"
        case .french: "Français"
        case .german: "Deutsch"
        case .russian: "Русский"
        case .italian: "Italiano"
        case .hindi: "हिन्दी"
        case .indonesian: "Bahasa Indonesia"
        case .vietnamese: "Tiếng Việt"
        }
    }

    /// 按当前界面语言显示的名称（例如中文界面下 `.japanese` 显示“日语”）。
    public func localizedName(locale: Locale = .current) -> String {
        locale.localizedString(forLanguageCode: rawValue) ?? nativeName
    }
}
