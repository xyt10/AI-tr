import Foundation
import TranslateKit

/// 把各层的错误翻成给用户看的一句话。
enum ErrorText {
    static func message(for error: any Error) -> String {
        switch error {
        case let error as APIError:
            return message(for: error)
        case let error as TranslationError:
            return message(for: error)
        case let error as AudioPipeline.Failure:
            return message(for: error)
        default:
            return String(localized: "出了点问题，请稍后再试")
        }
    }

    private static func message(for error: APIError) -> String {
        switch error.code {
        case "network":
            String(localized: "连不上服务器，请检查网络后重试")
        case "invalid_credentials":
            String(localized: "邮箱或密码不正确")
        case "email_taken":
            String(localized: "该邮箱已注册，请直接登录")
        case "invalid_code":
            String(localized: "验证码不正确或已过期")
        case "quota_exceeded":
            String(localized: "今日传译时长已用完，明天再来吧")
        case "service_quota_exceeded":
            String(localized: "今日服务的总额度已用完，明天再来吧")
        case "invite_required":
            String(localized: "注册需要邀请码")
        case "invite_invalid":
            String(localized: "邀请码不正确")
        case "direct_disabled":
            String(localized: "服务器未开启直连线路，请在设置里把线路改为“自动”或“中转”")
        case "rate_limited":
            String(localized: "操作太频繁，请稍后再试")
        case "session_expired", "not_signed_in", "unauthorized":
            String(localized: "登录已过期，请重新登录")
        case "apple_not_configured":
            String(localized: "服务器尚未开启 Apple 登录")
        case "apple_token_invalid":
            String(localized: "Apple 登录校验失败，请重试")
        case "openai_not_configured", "upstream_error", "upstream_unreachable":
            String(localized: "翻译服务暂时不可用，请稍后再试")
        default:
            // 其余情况（例如参数校验）直接显示服务器给出的说明。
            error.message.isEmpty ? String(localized: "出了点问题，请稍后再试") : error.message
        }
    }

    private static func message(for error: TranslationError) -> String {
        switch error {
        case .quotaExceeded:
            String(localized: "今日传译时长已用完，明天再来吧")
        case .unauthorized:
            String(localized: "登录已过期，请重新登录")
        case .timeout, .unreachable, .rejected:
            String(localized: "连接翻译服务失败，请检查网络后重试")
        case .upstream, .server:
            String(localized: "翻译服务暂时不可用，请稍后再试")
        }
    }

    private static func message(for error: AudioPipeline.Failure) -> String {
        switch error {
        case .noInput:
            String(localized: "找不到可用的麦克风")
        case .engine:
            String(localized: "无法启动录音，请关闭其他正在使用麦克风的 App 后重试")
        }
    }

    static func message(for failure: TranslationChannel.Failure) -> String {
        switch failure {
        case .quota:
            String(localized: "今日传译时长已用完，明天再来吧")
        case .signedOut:
            String(localized: "登录已过期，请重新登录")
        case .unavailable:
            String(localized: "翻译服务暂时不可用，请稍后再试")
        case .network:
            String(localized: "连接翻译服务失败，请检查网络后重试")
        case .directDisabled:
            String(localized: "服务器未开启直连线路，请在设置里把线路改为“自动”或“中转”")
        }
    }
}
