import SwiftUI
import TranslateKit

/// 主按钮：整行宽的渐变胶囊。
struct PrimaryButtonStyle: ButtonStyle {
    var isLoading = false
    @Environment(\.isEnabled) private var isEnabled

    func makeBody(configuration: Configuration) -> some View {
        ZStack {
            configuration.label
                .font(.headlineRounded)
                .opacity(isLoading ? 0 : 1)
            if isLoading {
                ProgressView().tint(.white)
            }
        }
        .foregroundStyle(.white)
        .frame(maxWidth: .infinity, minHeight: 54)
        .background(Theme.gradient, in: Capsule())
        .opacity(isEnabled ? 1 : 0.45)
        .scaleEffect(configuration.isPressed ? 0.98 : 1)
        .animation(.snappy(duration: 0.2), value: configuration.isPressed)
    }
}

/// 次要按钮：中性色胶囊。
struct SecondaryButtonStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.headlineRounded)
            .foregroundStyle(.primary)
            .frame(maxWidth: .infinity, minHeight: 54)
            .background(Theme.surface, in: Capsule())
            .overlay { Capsule().strokeBorder(Theme.hairline) }
            .opacity(configuration.isPressed ? 0.7 : 1)
    }
}

/// 带图标的输入框。
struct InputField: View {
    let icon: String
    let placeholder: LocalizedStringKey
    @Binding var text: String
    var isSecure = false

    var body: some View {
        HStack(spacing: 12) {
            Image(systemName: icon)
                .foregroundStyle(.secondary)
                .frame(width: 22)
            Group {
                if isSecure {
                    SecureField(placeholder, text: $text)
                } else {
                    TextField(placeholder, text: $text)
                }
            }
            .autocorrectionDisabled()
        }
        .padding(.horizontal, 16)
        .frame(minHeight: 54)
        .background(Theme.surface, in: RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous))
        .overlay {
            RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous)
                .strokeBorder(Theme.hairline)
        }
    }
}

/// 圆形图标按钮（传译页面底部的控制键）。
struct CircleIconButton: View {
    let systemName: String
    let label: LocalizedStringKey
    var size: CGFloat = 56
    var tint: Color = .primary
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Image(systemName: systemName)
                .font(.system(size: size * 0.36, weight: .semibold))
                .foregroundStyle(tint)
                .frame(width: size, height: size)
                .background(Theme.surface, in: Circle())
                .overlay { Circle().strokeBorder(Theme.hairline) }
                .contentTransition(.symbolEffect(.replace))
        }
        .buttonStyle(.plain)
        .accessibilityLabel(label)
    }
}

/// 连接状态的小胶囊。
struct StatusPill: View {
    let status: TranslationChannel.Status

    var body: some View {
        HStack(spacing: 6) {
            Circle()
                .fill(color)
                .frame(width: 7, height: 7)
            Text(text)
                .font(.footnote.weight(.medium))
                .foregroundStyle(.secondary)
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 7)
        .background(Theme.surface, in: Capsule())
        .overlay { Capsule().strokeBorder(Theme.hairline) }
        .animation(.smooth, value: status)
        .accessibilityElement(children: .combine)
    }

    private var color: Color {
        switch status {
        case .live: .green
        case .connecting, .reconnecting: .orange
        case .failed: .red
        case .idle: .secondary
        }
    }

    private var text: LocalizedStringKey {
        switch status {
        case .idle: "已暂停"
        case .connecting: "连接中…"
        case .live(.direct): "传译中 · 直连"
        case .live(.relay): "传译中 · 中转"
        case .reconnecting: "重新连接中…"
        case .failed: "已断开"
        }
    }
}

/// 页面内的错误提示条。
struct ErrorBanner: View {
    let message: String

    var body: some View {
        Label(message, systemImage: "exclamationmark.circle.fill")
            .font(.footnote)
            .foregroundStyle(.red)
            .frame(maxWidth: .infinity, alignment: .leading)
            .transition(.opacity.combined(with: .move(edge: .top)))
    }
}

extension TimeInterval {
    /// 计时显示：`3:07` 或 `1:02:45`。
    var clockText: String {
        let total = max(0, Int(self))
        let (hours, minutes, seconds) = (total / 3600, total % 3600 / 60, total % 60)
        return hours > 0
            ? String(format: "%d:%02d:%02d", hours, minutes, seconds)
            : String(format: "%d:%02d", minutes, seconds)
    }
}
