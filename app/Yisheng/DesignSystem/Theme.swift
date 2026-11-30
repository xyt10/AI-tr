import SwiftUI

/// 视觉规范：大留白、一种强调色、其余全部中性色。
/// 颜色定义在 Assets.xcassets 里，各自带浅色/深色两套值。
enum Theme {
    /// 强调色（靛蓝）。只用于主按钮、选中态和声音光球。
    static let brand = Color("Brand")
    /// 渐变的另一端（青色）。
    static let brandAlt = Color("BrandAlt")
    /// 页面背景。
    static let canvas = Color("Canvas")
    /// 卡片、输入框等浮在背景之上的表面。
    static let surface = Color("Surface")
    /// 发丝线和描边。
    static let hairline = Color.primary.opacity(0.08)

    static let gradient = LinearGradient(
        colors: [brand, brandAlt], startPoint: .topLeading, endPoint: .bottomTrailing)

    enum Radius {
        static let card: CGFloat = 24
        static let control: CGFloat = 16
    }

    enum Spacing {
        static let page: CGFloat = 24
        static let section: CGFloat = 28
        static let item: CGFloat = 12
    }
}

extension Font {
    /// 页面大标题。
    static let display = Font.system(.largeTitle, design: .rounded, weight: .bold)
    /// 卡片标题、按钮文字。
    static let headlineRounded = Font.system(.headline, design: .rounded, weight: .semibold)
    /// 实时字幕：跟随系统的动态字体设置缩放。
    static let caption1Live = Font.system(.title, design: .rounded, weight: .semibold)
}

extension View {
    /// 白色（深色模式下为深灰）圆角卡片。
    func card(padding: CGFloat = 20) -> some View {
        self
            .padding(padding)
            .background(Theme.surface, in: RoundedRectangle(cornerRadius: Theme.Radius.card, style: .continuous))
            .overlay {
                RoundedRectangle(cornerRadius: Theme.Radius.card, style: .continuous)
                    .strokeBorder(Theme.hairline)
            }
    }
}

/// App 的标志：渐变圆角方块里的一道声波。
struct BrandMark: View {
    var size: CGFloat = 72

    var body: some View {
        RoundedRectangle(cornerRadius: size * 0.28, style: .continuous)
            .fill(Theme.gradient)
            .frame(width: size, height: size)
            .overlay {
                Image(systemName: "waveform")
                    .font(.system(size: size * 0.44, weight: .semibold))
                    .foregroundStyle(.white)
            }
            .shadow(color: Theme.brand.opacity(0.3), radius: size * 0.25, y: size * 0.12)
            .accessibilityHidden(true)
    }
}
