import SwiftUI

/// 随声音起伏的光球。`level` 为 0...1 的音量，`isActive` 为 false 时静止变灰。
struct VoiceOrb: View {
    var level: Float
    var isActive = true
    var size: CGFloat = 120

    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        TimelineView(.animation(minimumInterval: 1 / 30, paused: !isActive || reduceMotion)) { context in
            let time = context.date.timeIntervalSinceReferenceDate
            // 没有声音时也保留缓慢的“呼吸”，表示仍在聆听。
            let breath = isActive && !reduceMotion ? (sin(time * 1.6) + 1) / 2 * 0.04 : 0
            let boost = CGFloat(min(1, max(0, level)))

            ZStack {
                // 外圈光晕：音量越大越向外扩散。
                Circle()
                    .fill(Theme.gradient)
                    .scaleEffect(0.98 + boost * 0.24 + breath)
                    .opacity(isActive ? 0.16 + Double(boost) * 0.12 : 0)
                    .blur(radius: size * 0.09)

                Circle()
                    .fill(Theme.gradient)
                    .scaleEffect(0.84 + boost * 0.2 + breath)
                    .opacity(isActive ? 0.28 : 0)
                    .blur(radius: size * 0.04)

                // 球体本身。
                Circle()
                    .fill(isActive ? AnyShapeStyle(Theme.gradient) : AnyShapeStyle(Color.secondary.opacity(0.25)))
                    .scaleEffect(0.66 + boost * 0.12 + breath)
                    .overlay {
                        // 缓慢转动的高光，让球体看起来是“活”的。
                        Circle()
                            .fill(
                                AngularGradient(
                                    // 首尾同色，转一圈回到起点时才不会出现一条硬边。
                                    colors: [.white.opacity(0.3), .clear, .white.opacity(0.12), .clear, .white.opacity(0.3)],
                                    center: .center,
                                    angle: .degrees(isActive ? time * 40 : 0)))
                            .scaleEffect(0.66 + boost * 0.12 + breath)
                            .blendMode(.plusLighter)
                            .opacity(isActive ? 1 : 0)
                    }
            }
            .frame(width: size, height: size)
            .animation(.spring(response: 0.28, dampingFraction: 0.7), value: boost)
        }
        .animation(.smooth(duration: 0.4), value: isActive)
        .accessibilityHidden(true)
    }
}
