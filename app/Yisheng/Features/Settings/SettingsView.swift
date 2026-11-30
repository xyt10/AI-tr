import SwiftUI
import TranslateKit

struct SettingsView: View {
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss

    @State private var isEditingServer = false
    @State private var isConfirmingSignOut = false
    @State private var isConfirmingDeletion = false
    @State private var isDeleting = false
    @State private var errorMessage: String?

    var body: some View {
        @Bindable var settings = app.settings

        NavigationStack {
            Form {
                accountSection

                Section {
                    Picker("线路", selection: $settings.routePreference) {
                        Text("自动").tag(RoutePreference.automatic)
                        Text("直连").tag(RoutePreference.direct)
                        Text("中转").tag(RoutePreference.relay)
                    }
                    Toggle("播放译音", isOn: $settings.playVoice)
                } header: {
                    Text("传译")
                } footer: {
                    Text(routeExplanation(settings.routePreference))
                }

                if AppConfig.allowsCustomServer {
                    Section {
                        Button {
                            isEditingServer = true
                        } label: {
                            LabeledContent("服务器地址") {
                                Text(app.settings.serverURL.host ?? app.settings.serverURL.absoluteString)
                                    .lineLimit(1)
                            }
                        }
                        .foregroundStyle(.primary)
                    } header: {
                        Text("服务器")
                    } footer: {
                        Text("仅调试版可见。正式版的服务器地址在打包时固定。")
                    }
                }

                Section {
                    LabeledContent("版本", value: AppConfig.versionText)
                } header: {
                    Text("关于")
                } footer: {
                    Text("传译时，麦克风录到的声音会实时发送到 OpenAI 进行翻译。字幕和历史记录只保存在这台手机上。")
                }

                Section {
                    // 确认框挂在各自的按钮上，弹出时才会紧贴着被点的那一行。
                    Button("退出登录") { isConfirmingSignOut = true }
                        .confirmationDialog(
                            "确定要退出登录吗？", isPresented: $isConfirmingSignOut, titleVisibility: .visible
                        ) {
                            Button("退出登录", role: .destructive) {
                                Task { await app.signOut() }
                            }
                        }
                    Button("注销账号", role: .destructive) { isConfirmingDeletion = true }
                        .disabled(isDeleting)
                        .confirmationDialog(
                            "注销后，账号和这台手机上的历史记录都会被永久删除，无法恢复。",
                            isPresented: $isConfirmingDeletion, titleVisibility: .visible
                        ) {
                            Button("永久删除账号", role: .destructive, action: deleteAccount)
                        }
                } footer: {
                    if let errorMessage {
                        Text(errorMessage).foregroundStyle(.red)
                    }
                }
            }
            .navigationTitle("设置")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("完成") { dismiss() }
                }
            }
            .sheet(isPresented: $isEditingServer) { ServerSettingsSheet() }
            .task { await app.refreshUsage() }
        }
    }

    private var accountSection: some View {
        Section {
            if let user = app.user {
                LabeledContent("账号") {
                    Text(user.email ?? user.displayName ?? String(localized: "Apple 账号"))
                        .lineLimit(1)
                }
            }
            if let usage = app.usage {
                VStack(alignment: .leading, spacing: 8) {
                    LabeledContent("今日用量") {
                        // 和主页的“今日剩余 N 分钟”用同一种取整，两处的数字才对得上。
                        Text("\(usage.limitSeconds / 60 - usage.remainingSeconds / 60) / \(usage.limitSeconds / 60) 分钟")
                            .monospacedDigit()
                    }
                    ProgressView(
                        value: Double(min(usage.usedSeconds, usage.limitSeconds)),
                        total: Double(max(usage.limitSeconds, 1)))
                        .tint(usage.remainingSeconds > 0 ? Theme.brand : .orange)
                }
            }
        } header: {
            Text("账号")
        }
    }

    private func routeExplanation(_ preference: RoutePreference) -> LocalizedStringKey {
        switch preference {
        case .automatic: "优先直连 OpenAI，延迟最低；连不上时自动改走服务器中转。"
        case .direct: "手机直接连接 OpenAI。所在网络无法访问 OpenAI 时会失败。"
        case .relay: "所有音频经你的服务器转发。适合无法直接访问 OpenAI 的网络，延迟略高。"
        }
    }

    private func deleteAccount() {
        isDeleting = true
        errorMessage = nil
        Task {
            do {
                try await app.deleteAccount()
            } catch {
                errorMessage = ErrorText.message(for: error)
            }
            isDeleting = false
        }
    }
}
