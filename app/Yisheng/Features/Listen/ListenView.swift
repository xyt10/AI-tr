import SwiftUI
import TranslateKit

/// 收听模式：全屏实时字幕。译文大字居上，原文小字在下。
struct ListenView: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.openURL) private var openURL
    @State private var model: ListenModel
    @State private var isChoosingDevices = false

    init(app: AppModel) {
        _model = State(initialValue: ListenModel(app: app))
    }

    var body: some View {
        VStack(spacing: 0) {
            topBar

            switch model.phase {
            case .microphoneDenied:
                microphoneDenied
            default:
                captions
                sourceTicker
                controls
            }
        }
        .background(Theme.canvas)
        .task { await model.start() }
        .keepsScreenAwake()
        .sensoryFeedback(.impact(weight: .light), trigger: model.phase == .paused)
        .animation(.smooth(duration: 0.3), value: model.phase)
        .interactiveDismissDisabled()
        .sheet(isPresented: $isChoosingDevices) {
            AudioDeviceSheet(devices: model.devices, selectInput: model.selectInput)
        }
    }

    // MARK: - 顶栏

    private var topBar: some View {
        HStack {
            StatusPill(status: model.phase == .paused ? .idle : model.status)
                // 还没开始、或因麦克风等本地原因失败时，没有连接状态可言。
                .opacity(showsStatus ? 1 : 0)
            Spacer()
            TimelineView(.periodic(from: model.startedAt, by: 1)) { context in
                Text(model.elapsed(at: context.date).clockText)
                    .font(.footnote.monospacedDigit().weight(.medium))
                    .foregroundStyle(.secondary)
            }
            Spacer()
            CircleIconButton(systemName: "headphones", label: "音频设备", size: 34, tint: .secondary) {
                isChoosingDevices = true
            }
            .disabled(model.phase == .ending || model.phase == .microphoneDenied)
            Text(model.language.nativeName)
                .font(.footnote.weight(.medium))
                .foregroundStyle(.secondary)
                .padding(.horizontal, 12)
                .padding(.vertical, 7)
                .background(Theme.surface, in: Capsule())
                .overlay { Capsule().strokeBorder(Theme.hairline) }
        }
        .padding(.horizontal, Theme.Spacing.page)
        .padding(.vertical, 12)
    }

    // MARK: - 字幕

    private var captions: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                if model.translated.isEmpty {
                    emptyHint
                } else {
                    let lines = model.translated.lines
                    ForEach(lines) { line in
                        Text(line.text)
                            .font(.caption1Live)
                            // 最新一行最醒目，较早的内容逐渐淡出视线。
                            .foregroundStyle(line.id == lines.last?.id ? .primary : .secondary)
                            .opacity(line.id == lines.last?.id ? 1 : 0.55)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .transition(.opacity)
                    }
                }
            }
            .padding(.horizontal, Theme.Spacing.page)
            .padding(.vertical, 16)
            .animation(.smooth(duration: 0.25), value: model.translated.lines.count)
        }
        .defaultScrollAnchor(.bottom)
        .scrollIndicators(.hidden)
        .frame(maxHeight: .infinity)
    }

    @ViewBuilder
    private var emptyHint: some View {
        if case .failed(let message) = model.phase {
            Label(message, systemImage: "exclamationmark.triangle")
                .font(.title3.weight(.medium))
                .foregroundStyle(.secondary)
        } else {
            VStack(alignment: .leading, spacing: 10) {
                Text(model.status == .connecting ? "正在连接…" : "正在聆听…")
                    .font(.caption1Live)
                    .foregroundStyle(.secondary)
                Text("把手机靠近讲话的人。戴上耳机可以边听原声边听译音。")
                    .font(.subheadline)
                    .foregroundStyle(.tertiary)
            }
        }
    }

    /// 原文：只显示最近的一句，供对照。
    private var sourceTicker: some View {
        Text(model.source.lines.last?.text ?? "")
            .font(.footnote)
            .foregroundStyle(.secondary)
            .lineLimit(2)
            .truncationMode(.head)
            .frame(maxWidth: .infinity, minHeight: 36, alignment: .bottomLeading)
            .padding(.horizontal, Theme.Spacing.page)
            // 留出光球光晕扩散的位置。
            .padding(.bottom, 22)
    }

    // MARK: - 控制

    private var controls: some View {
        VStack(spacing: 10) {
            if case .failed(let message) = model.phase, !model.translated.isEmpty {
                ErrorBanner(message: message)
                    .padding(.horizontal, Theme.Spacing.page)
            }

            HStack {
                sideControl(caption: model.playVoice ? "播放译音" : "仅字幕") {
                    CircleIconButton(
                        systemName: model.playVoice ? "speaker.wave.2.fill" : "speaker.slash.fill",
                        label: model.playVoice ? "关闭译音" : "播放译音"
                    ) {
                        model.playVoice.toggle()
                    }
                }

                Button(action: model.togglePause) {
                    ZStack {
                        VoiceOrb(level: model.level, isActive: model.isLive, size: 128)
                        Image(systemName: centerIcon)
                            .font(.system(size: 26, weight: .bold))
                            .foregroundStyle(.white)
                            .contentTransition(.symbolEffect(.replace))
                    }
                }
                .buttonStyle(.plain)
                .disabled(model.phase == .ending || model.phase == .preparing)
                .accessibilityLabel(centerLabel)

                sideControl(caption: "结束") {
                    CircleIconButton(systemName: "xmark", label: "结束") {
                        Task {
                            await model.end()
                            dismiss()
                        }
                    }
                }
            }
            .overlay {
                if model.phase == .ending {
                    Label("正在收尾…", systemImage: "hourglass")
                        .font(.footnote.weight(.medium))
                        .padding(.horizontal, 14)
                        .padding(.vertical, 8)
                        .background(.thinMaterial, in: Capsule())
                        .offset(y: -84)
                }
            }
        }
        .padding(.bottom, 20)
    }

    /// 两侧的小按钮，下面带一行说明。
    private func sideControl(caption: LocalizedStringKey, @ViewBuilder button: () -> some View) -> some View {
        VStack(spacing: 8) {
            button()
            Text(caption)
                .font(.caption)
                .foregroundStyle(.secondary)
        }
        .frame(maxWidth: .infinity)
    }

    private var showsStatus: Bool {
        switch model.phase {
        case .preparing, .microphoneDenied: false
        case .failed: model.status != .idle
        default: true
        }
    }

    private var centerIcon: String {
        switch model.phase {
        case .running: "pause.fill"
        case .failed: "arrow.clockwise"
        default: "play.fill"
        }
    }

    private var centerLabel: LocalizedStringKey {
        switch model.phase {
        case .running: "暂停"
        case .failed: "重试"
        default: "继续"
        }
    }

    // MARK: - 无麦克风权限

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

extension View {
    /// 传译过程中不让屏幕自动熄灭。
    func keepsScreenAwake() -> some View {
        #if os(iOS)
        return self
            .onAppear { UIApplication.shared.isIdleTimerDisabled = true }
            .onDisappear { UIApplication.shared.isIdleTimerDisabled = false }
        #else
        return self
        #endif
    }
}
