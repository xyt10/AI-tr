import SwiftUI
import TranslateKit

/// 主页：选模式、选语言、开始。
struct HomeView: View {
    @Environment(AppModel.self) private var app

    @State private var activeSession: SessionMode?
    @State private var isShowingHistory = false
    @State private var isShowingSettings = false

    var body: some View {
        @Bindable var settings = app.settings

        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: Theme.Spacing.section) {
                    VStack(alignment: .leading, spacing: 6) {
                        Text("译声")
                            .font(.display)
                        Text("选择一种方式，开始传译")
                            .font(.subheadline)
                            .foregroundStyle(.secondary)
                    }

                    VStack(spacing: Theme.Spacing.item) {
                        ModeCard(
                            icon: "ear",
                            title: "收听",
                            subtitle: "听别人讲话，实时译成你的语言",
                            isSelected: settings.mode == .listen
                        ) { settings.mode = .listen }

                        ModeCard(
                            icon: "bubble.left.and.bubble.right",
                            title: "对话",
                            subtitle: "两个人面对面，各说各的语言",
                            isSelected: settings.mode == .conversation
                        ) { settings.mode = .conversation }
                    }

                    languageSection(settings: settings)
                }
                .padding(.horizontal, Theme.Spacing.page)
                .padding(.top, 8)
                .padding(.bottom, 24)
                .frame(maxWidth: 560)
                .frame(maxWidth: .infinity)
            }
            .background(Theme.canvas)
            .safeAreaInset(edge: .bottom) { startBar }
            .toolbar {
                ToolbarItemGroup(placement: .topBarTrailing) {
                    Button("历史记录", systemImage: "clock.arrow.circlepath") { isShowingHistory = true }
                    Button("设置", systemImage: "gearshape") { isShowingSettings = true }
                }
            }
            .sensoryFeedback(.selection, trigger: settings.mode)
            .animation(.smooth(duration: 0.3), value: settings.mode)
        }
        .sheet(isPresented: $isShowingHistory) { HistoryView() }
        .sheet(isPresented: $isShowingSettings) { SettingsView() }
        .fullScreenCover(item: $activeSession, onDismiss: sessionEnded) { mode in
            switch mode {
            case .listen: ListenView(app: app)
            case .conversation: ConversationView(app: app)
            }
        }
        .task { await app.refreshUsage() }
    }

    @ViewBuilder
    private func languageSection(settings: SettingsStore) -> some View {
        @Bindable var settings = settings

        VStack(alignment: .leading, spacing: 14) {
            switch settings.mode {
            case .listen:
                Text("译成")
                    .font(.footnote.weight(.medium))
                    .foregroundStyle(.secondary)
                HStack {
                    LanguageChip(title: "译成", selection: $settings.listenLanguage)
                    Spacer()
                }
                Text("对方说的语言会自动识别，无需选择。")
                    .font(.footnote)
                    .foregroundStyle(.tertiary)

            case .conversation:
                HStack(alignment: .bottom, spacing: 10) {
                    VStack(alignment: .leading, spacing: 8) {
                        Text("我说")
                            .font(.footnote.weight(.medium))
                            .foregroundStyle(.secondary)
                        LanguageChip(title: "我说", selection: $settings.myLanguage)
                    }

                    Button("交换语言", systemImage: "arrow.left.arrow.right") {
                        settings.swapConversationLanguages()
                    }
                    .labelStyle(.iconOnly)
                    .font(.footnote.weight(.bold))
                    .foregroundStyle(.secondary)
                    .frame(width: 36, height: 44)

                    VStack(alignment: .leading, spacing: 8) {
                        Text("对方说")
                            .font(.footnote.weight(.medium))
                            .foregroundStyle(.secondary)
                        LanguageChip(title: "对方说", selection: $settings.theirLanguage)
                    }
                    Spacer(minLength: 0)
                }

                if settings.myLanguage == settings.theirLanguage {
                    Text("两边的语言相同，请为其中一方换一种语言。")
                        .font(.footnote)
                        .foregroundStyle(.orange)
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .card()
    }

    private var startBar: some View {
        VStack(spacing: 10) {
            Button {
                activeSession = app.settings.mode
            } label: {
                Label(app.settings.mode == .listen ? "开始收听" : "开始对话", systemImage: "waveform")
            }
            .buttonStyle(PrimaryButtonStyle())
            .disabled(!canStart)

            Text(usageText)
                .font(.footnote)
                .foregroundStyle(isOutOfQuota ? AnyShapeStyle(.orange) : AnyShapeStyle(.tertiary))
                .contentTransition(.numericText())
        }
        .padding(.horizontal, Theme.Spacing.page)
        .padding(.top, 12)
        .padding(.bottom, 8)
        .frame(maxWidth: 560)
        .frame(maxWidth: .infinity)
        .background(Theme.canvas)
    }

    private var isOutOfQuota: Bool {
        app.usage.map { $0.remainingSeconds <= 0 } ?? false
    }

    private var canStart: Bool {
        if isOutOfQuota { return false }
        if app.settings.mode == .conversation {
            return app.settings.myLanguage != app.settings.theirLanguage
        }
        return true
    }

    private var usageText: LocalizedStringKey {
        guard let usage = app.usage else { return " " }
        if usage.remainingSeconds <= 0 {
            return "今日传译时长已用完，明天再来吧"
        }
        return "今日剩余 \(usage.remainingSeconds / 60) 分钟"
    }

    private func sessionEnded() {
        Task { await app.refreshUsage() }
    }
}

/// 模式选择卡片。
private struct ModeCard: View {
    let icon: String
    let title: LocalizedStringKey
    let subtitle: LocalizedStringKey
    let isSelected: Bool
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 16) {
                Image(systemName: icon)
                    .font(.system(size: 22, weight: .semibold))
                    .foregroundStyle(isSelected ? AnyShapeStyle(.white) : AnyShapeStyle(.secondary))
                    .frame(width: 52, height: 52)
                    .background {
                        RoundedRectangle(cornerRadius: 16, style: .continuous)
                            .fill(isSelected ? AnyShapeStyle(Theme.gradient) : AnyShapeStyle(Theme.canvas))
                    }

                VStack(alignment: .leading, spacing: 4) {
                    Text(title)
                        .font(.headlineRounded)
                        .foregroundStyle(.primary)
                    Text(subtitle)
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                        .multilineTextAlignment(.leading)
                }
                Spacer(minLength: 0)

                Image(systemName: isSelected ? "checkmark.circle.fill" : "circle")
                    .font(.title3)
                    .foregroundStyle(isSelected ? AnyShapeStyle(Theme.brand) : AnyShapeStyle(.quaternary))
            }
            .padding(16)
            .background(Theme.surface, in: RoundedRectangle(cornerRadius: Theme.Radius.card, style: .continuous))
            .overlay {
                RoundedRectangle(cornerRadius: Theme.Radius.card, style: .continuous)
                    .strokeBorder(isSelected ? Theme.brand.opacity(0.6) : Theme.hairline, lineWidth: isSelected ? 1.5 : 1)
            }
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(isSelected ? .isSelected : [])
    }
}
