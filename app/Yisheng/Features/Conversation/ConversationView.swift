import SwiftUI
import TranslateKit

/// 对话模式：手机平放在两人之间，上半屏倒过来给对面的人看。
struct ConversationView: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.openURL) private var openURL
    @State private var model: ConversationModel
    @State private var isChoosingDevices = false

    init(app: AppModel) {
        _model = State(initialValue: ConversationModel(app: app))
    }

    var body: some View {
        Group {
            if model.phase == .microphoneDenied {
                microphoneDenied
            } else {
                VStack(spacing: 0) {
                    ConversationPane(model: model, side: .them)
                        .rotationEffect(.degrees(180))
                    centerBar
                    ConversationPane(model: model, side: .me)
                }
            }
        }
        .background(Theme.canvas)
        .task { await model.start() }
        .keepsScreenAwake()
        .sensoryFeedback(.impact(weight: .medium), trigger: model.activeSide)
        .interactiveDismissDisabled()
        .sheet(isPresented: $isChoosingDevices) {
            AudioDeviceSheet(devices: model.devices, selectInput: model.selectInput)
        }
    }

    /// 两个半屏之间的分隔条：结束按钮、语言对、状态。
    private var centerBar: some View {
        HStack(spacing: 12) {
            Button {
                Task {
                    await model.end()
                    dismiss()
                }
            } label: {
                Label("结束", systemImage: "xmark")
                    .font(.footnote.weight(.semibold))
                    .foregroundStyle(.primary)
                    .padding(.horizontal, 14)
                    .frame(minHeight: 36)
                    .background(Theme.surface, in: Capsule())
                    .overlay { Capsule().strokeBorder(Theme.hairline) }
            }
            .buttonStyle(.plain)
            .disabled(model.phase == .ending)

            CircleIconButton(systemName: "headphones", label: "音频设备", size: 36, tint: .secondary) {
                isChoosingDevices = true
            }
            .disabled(model.phase == .ending)

            Spacer(minLength: 0)

            if model.phase == .ending {
                ProgressView()
            } else if let message = model.errorMessage {
                Text(message)
                    .font(.caption)
                    .foregroundStyle(.red)
                    .lineLimit(2)
                    .multilineTextAlignment(.trailing)
            } else {
                HStack(spacing: 8) {
                    Text(model.theirLanguage.nativeName)
                    Image(systemName: "arrow.up.arrow.down")
                        .font(.caption2.weight(.bold))
                    Text(model.myLanguage.nativeName)
                }
                .font(.footnote.weight(.medium))
                .foregroundStyle(.secondary)
            }
        }
        .padding(.horizontal, Theme.Spacing.page)
        .frame(minHeight: 52)
        .background(Theme.canvas)
        .overlay(alignment: .top) { Rectangle().fill(Theme.hairline).frame(height: 1) }
        .overlay(alignment: .bottom) { Rectangle().fill(Theme.hairline).frame(height: 1) }
        .animation(.smooth, value: model.errorMessage)
    }

    private var microphoneDenied: some View {
        VStack(spacing: 20) {
            Spacer()
            Image(systemName: "mic.slash")
                .font(.system(size: 44, weight: .medium))
                .foregroundStyle(.secondary)
            VStack(spacing: 8) {
                Text("需要麦克风权限")
                    .font(.title3.weight(.semibold))
                Text("请在系统设置里允许“译声”使用麦克风，才能听到并翻译对方的讲话。")
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
            }
            Spacer()
            VStack(spacing: Theme.Spacing.item) {
                Button("打开系统设置") {
                    if let url = URL(string: "app-settings:") { openURL(url) }
                }
                .buttonStyle(PrimaryButtonStyle())
                Button("返回") { dismiss() }
                    .buttonStyle(SecondaryButtonStyle())
            }
        }
        .padding(Theme.Spacing.page)
    }
}

/// 一方的半屏：对方说的话（已译成这一方的语言）大字显示，自己说的原话小字显示。
private struct ConversationPane: View {
    let model: ConversationModel
    let side: ConversationModel.Side

    private var language: OutputLanguage { model.language(of: side) }
    private var isActive: Bool { model.activeSide == side }

    var body: some View {
        VStack(spacing: 0) {
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    ForEach(model.turns) { turn in
                        bubble(for: turn)
                    }
                }
                .padding(.horizontal, Theme.Spacing.page)
                .padding(.vertical, 16)
                .frame(maxWidth: .infinity, alignment: .leading)
                .animation(.smooth(duration: 0.25), value: model.turns.count)
            }
            .defaultScrollAnchor(.bottom)
            .scrollIndicators(.hidden)

            micButton
                .padding(.bottom, 14)
                .padding(.top, 6)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }

    @ViewBuilder
    private func bubble(for turn: ConversationModel.Turn) -> some View {
        if turn.speaker == side {
            // 自己说的话：识别出的原文，次要样式，靠右。
            if !turn.source.isEmpty {
                Text(turn.source)
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.trailing)
                    .frame(maxWidth: .infinity, alignment: .trailing)
            }
        } else if !turn.translation.isEmpty {
            // 对方说的话：译文，大字。
            Text(turn.translation)
                .font(.system(.title2, design: .rounded, weight: .semibold))
                .foregroundStyle(.primary)
                .opacity(turn.id == lastHeardID ? 1 : 0.55)
                .frame(maxWidth: .infinity, alignment: .leading)
        }
    }

    /// 这一方最近听到的一句，用来突出显示。
    private var lastHeardID: UUID? {
        model.turns.last { $0.speaker != side && !$0.translation.isEmpty }?.id
    }

    private var micButton: some View {
        Button {
            model.toggle(side)
        } label: {
            VStack(spacing: 8) {
                ZStack {
                    if isActive {
                        VoiceOrb(level: model.level, isActive: true, size: 112)
                    } else {
                        Circle()
                            .fill(Theme.surface)
                            .overlay { Circle().strokeBorder(Theme.hairline) }
                            .frame(width: 74, height: 74)
                        if isWaiting {
                            // 排队中：转圈表示译音播完就会自动开麦。
                            WaitingRing()
                                .frame(width: 86, height: 86)
                        }
                    }
                    Image(systemName: isActive ? "stop.fill" : "mic.fill")
                        .font(.system(size: 24, weight: .semibold))
                        .foregroundStyle(isActive ? AnyShapeStyle(.white) : AnyShapeStyle(Theme.brand))
                        .contentTransition(.symbolEffect(.replace))
                }
                .frame(height: 112)

                // 提示语用这一方自己的语言显示，对面的人不需要懂 App 的界面语言。
                Text(prompt)
                    .font(.footnote.weight(.medium))
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
            }
        }
        .buttonStyle(.plain)
        .disabled(model.phase != .ready)
        .accessibilityLabel(Text(prompt))
        .animation(.smooth(duration: 0.25), value: isActive)
        .animation(.smooth(duration: 0.25), value: isWaiting)
    }

    private var isWaiting: Bool { model.pendingSide == side }

    private var prompt: String {
        if isActive { return language.listening }
        if isWaiting { return language.waitingForVoice }
        return language.tapToSpeak
    }
}

/// 排队开麦时绕着麦克风按钮转的一段弧。
private struct WaitingRing: View {
    @State private var spinning = false

    var body: some View {
        Circle()
            .trim(from: 0, to: 0.28)
            .stroke(Theme.brand, style: StrokeStyle(lineWidth: 3, lineCap: .round))
            .rotationEffect(.degrees(spinning ? 360 : 0))
            .animation(.linear(duration: 1).repeatForever(autoreverses: false), value: spinning)
            .onAppear { spinning = true }
    }
}
