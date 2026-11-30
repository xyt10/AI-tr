import SwiftUI

/// 找回密码：先发验证码到邮箱，再凭验证码设置新密码。成功后直接登录。
struct ResetPasswordView: View {
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss

    @State private var email: String
    @State private var code = ""
    @State private var newPassword = ""
    @State private var codeSent = false
    @State private var isWorking = false
    @State private var errorMessage: String?

    init(email: String) {
        _email = State(initialValue: email)
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: Theme.Spacing.section) {
                    Text(codeSent
                         ? "验证码已发送。请查看邮箱，并在 15 分钟内完成重置。"
                         : "输入注册时使用的邮箱，我们会发送一个 6 位验证码。")
                        .font(.subheadline)
                        .foregroundStyle(.secondary)

                    VStack(spacing: Theme.Spacing.item) {
                        InputField(icon: "envelope", placeholder: "邮箱", text: $email)
                            .textContentType(.username)
                            .keyboardType(.emailAddress)
                            .textInputAutocapitalization(.never)
                            .disabled(codeSent)
                            .opacity(codeSent ? 0.6 : 1)

                        if codeSent {
                            InputField(icon: "number", placeholder: "6 位验证码", text: $code)
                                .textContentType(.oneTimeCode)
                                .keyboardType(.numberPad)
                            InputField(icon: "lock", placeholder: "新密码（至少 8 位）", text: $newPassword, isSecure: true)
                                .textContentType(.newPassword)
                        }

                        if let errorMessage {
                            ErrorBanner(message: errorMessage)
                        }
                    }

                    VStack(spacing: Theme.Spacing.item) {
                        Button(codeSent ? "重置密码并登录" : "发送验证码", action: submit)
                            .buttonStyle(PrimaryButtonStyle(isLoading: isWorking))
                            .disabled(!canSubmit || isWorking)

                        if codeSent {
                            Button("重新发送") {
                                codeSent = false
                                code = ""
                                errorMessage = nil
                            }
                            .font(.footnote)
                            .foregroundStyle(.secondary)
                            .frame(maxWidth: .infinity)
                        }
                    }
                }
                .padding(Theme.Spacing.page)
            }
            .background(Theme.canvas)
            .navigationTitle("找回密码")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("取消") { dismiss() }
                }
            }
            .animation(.smooth(duration: 0.25), value: codeSent)
            .animation(.smooth(duration: 0.25), value: errorMessage)
        }
    }

    private var trimmedEmail: String {
        email.trimmingCharacters(in: .whitespaces)
    }

    private var canSubmit: Bool {
        guard trimmedEmail.contains("@") else { return false }
        return !codeSent || (code.count == 6 && newPassword.count >= 8)
    }

    private func submit() {
        isWorking = true
        errorMessage = nil
        Task {
            do {
                if codeSent {
                    try await app.resetPassword(email: trimmedEmail, code: code, newPassword: newPassword)
                    dismiss()
                } else {
                    try await app.requestPasswordReset(email: trimmedEmail)
                    codeSent = true
                }
            } catch {
                errorMessage = ErrorText.message(for: error)
            }
            isWorking = false
        }
    }
}

/// 修改后端地址。用于自己部署了服务器、或需要切换到中转服务器的情况。
struct ServerSettingsSheet: View {
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss

    @State private var address = ""
    @State private var isSaving = false

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField(AppConfig.defaultServerURL.absoluteString, text: $address)
                        .keyboardType(.URL)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                } header: {
                    Text("服务器地址")
                } footer: {
                    VStack(alignment: .leading, spacing: 6) {
                        Text("留空则使用默认地址。修改后需要重新登录。")
                        if !isValid {
                            Text("请输入以 http:// 或 https:// 开头的完整地址。")
                                .foregroundStyle(.red)
                        }
                    }
                }

                if !app.settings.serverAddress.isEmpty {
                    Section {
                        Button("恢复默认地址") { address = "" }
                    }
                }
            }
            .navigationTitle("服务器设置")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("取消") { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("保存", action: save)
                        .disabled(!isValid || isSaving || trimmed == app.settings.serverAddress)
                }
            }
            .onAppear { address = app.settings.serverAddress }
        }
        .presentationDetents([.medium])
        .presentationBackground(Color(.systemGroupedBackground))
    }

    private var trimmed: String {
        address.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private var isValid: Bool {
        trimmed.isEmpty || SettingsStore.parseServerAddress(trimmed) != nil
    }

    private func save() {
        isSaving = true
        Task {
            await app.changeServer(to: trimmed)
            dismiss()
        }
    }
}
