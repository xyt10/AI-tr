import AuthenticationServices
import SwiftUI
import TranslateKit

/// 登录 / 注册页。
struct AuthView: View {
    private enum Mode: Hashable {
        case signIn
        case register
    }

    private enum Field: Hashable {
        case email
        case password
        case invite
    }

    @Environment(AppModel.self) private var app
    @Environment(\.colorScheme) private var colorScheme

    @State private var mode: Mode = .signIn
    @State private var email = ""
    @State private var password = ""
    @State private var inviteCode = ""
    /// 服务器要求邀请码时才显示这一栏：第一次注册被拒后出现。
    @State private var needsInvite = false
    @State private var isWorking = false
    @State private var errorMessage: String?
    @State private var appleNonce = ""
    @State private var isResettingPassword = false
    @State private var isEditingServer = false
    @FocusState private var focus: Field?

    var body: some View {
        ScrollView {
            VStack(spacing: Theme.Spacing.section) {
                header

                // 用户自己切换登录/注册时清掉上一次的错误提示。
                Picker("", selection: Binding(get: { mode }, set: { mode = $0; errorMessage = nil })) {
                    Text("登录").tag(Mode.signIn)
                    Text("注册").tag(Mode.register)
                }
                .pickerStyle(.segmented)
                .labelsHidden()

                VStack(spacing: Theme.Spacing.item) {
                    InputField(icon: "envelope", placeholder: "邮箱", text: $email)
                        .textContentType(.username)
                        .keyboardType(.emailAddress)
                        .textInputAutocapitalization(.never)
                        .focused($focus, equals: .email)
                        .submitLabel(.next)
                        .onSubmit { focus = .password }

                    InputField(
                        icon: "lock",
                        placeholder: mode == .register ? "密码（至少 8 位）" : "密码",
                        text: $password,
                        isSecure: true
                    )
                    .textContentType(mode == .register ? .newPassword : .password)
                    .focused($focus, equals: .password)
                    .submitLabel(showsInvite ? .next : .go)
                    .onSubmit { showsInvite ? (focus = .invite) : submit() }

                    if showsInvite {
                        InputField(icon: "ticket", placeholder: "邀请码", text: $inviteCode)
                            // 邀请码是字母数字：直接给英文键盘，不走中文输入法。
                            .keyboardType(.asciiCapable)
                            .textInputAutocapitalization(.never)
                            .focused($focus, equals: .invite)
                            .submitLabel(.go)
                            .onSubmit(submit)
                            .transition(.opacity.combined(with: .move(edge: .top)))
                    }

                    if let errorMessage {
                        ErrorBanner(message: errorMessage)
                    }
                }

                VStack(spacing: Theme.Spacing.item) {
                    Button(mode == .register ? "创建账号" : "登录", action: submit)
                        .buttonStyle(PrimaryButtonStyle(isLoading: isWorking))
                        .disabled(!canSubmit || isWorking)

                    if mode == .signIn {
                        Button("忘记密码？") { isResettingPassword = true }
                            .font(.footnote)
                            .foregroundStyle(.secondary)
                            .padding(.top, 4)
                    }
                }

                if AppConfig.appleSignInEnabled {
                    appleSection
                }

                if AppConfig.allowsCustomServer {
                    Button {
                        isEditingServer = true
                    } label: {
                        Label("服务器设置", systemImage: "server.rack")
                            .font(.footnote)
                            .foregroundStyle(Color.secondary)
                    }
                    .padding(.top, 8)
                }
            }
            .padding(.horizontal, Theme.Spacing.page)
            .padding(.vertical, 40)
            .frame(maxWidth: 480)
            .frame(maxWidth: .infinity)
        }
        .scrollDismissesKeyboard(.interactively)
        .background(Theme.canvas)
        .animation(.smooth(duration: 0.25), value: mode)
        .animation(.smooth(duration: 0.25), value: errorMessage)
        .animation(.smooth(duration: 0.25), value: needsInvite)
        .sheet(isPresented: $isResettingPassword) {
            ResetPasswordView(email: email)
        }
        .sheet(isPresented: $isEditingServer) {
            ServerSettingsSheet()
        }
    }

    private var header: some View {
        VStack(spacing: 16) {
            BrandMark()
            VStack(spacing: 6) {
                Text("译声")
                    .font(.display)
                Text("实时同声传译，听懂每一种语言")
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
            }
        }
        .padding(.top, 24)
    }

    private var appleSection: some View {
        VStack(spacing: Theme.Spacing.section) {
            HStack(spacing: 12) {
                Rectangle().fill(Theme.hairline).frame(height: 1)
                Text("或")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                Rectangle().fill(Theme.hairline).frame(height: 1)
            }

            SignInWithAppleButton(.continue) { request in
                appleNonce = AppleSignIn.makeNonce()
                request.requestedScopes = [.fullName, .email]
                request.nonce = AppleSignIn.sha256(appleNonce)
            } onCompletion: { result in
                handleApple(result)
            }
            .signInWithAppleButtonStyle(colorScheme == .dark ? .white : .black)
            .frame(height: 54)
            .clipShape(Capsule())
            .disabled(isWorking)
        }
    }

    private var showsInvite: Bool { needsInvite && mode == .register }

    /// 没填时不发送这个字段。
    private var enteredInvite: String? {
        let trimmed = inviteCode.trimmingCharacters(in: .whitespaces)
        return trimmed.isEmpty ? nil : trimmed
    }

    private var canSubmit: Bool {
        let trimmed = email.trimmingCharacters(in: .whitespaces)
        guard trimmed.contains("@"), trimmed.contains(".") else { return false }
        return mode == .register ? password.count >= 8 : !password.isEmpty
    }

    private func submit() {
        guard canSubmit, !isWorking else { return }
        focus = nil
        let email = email.trimmingCharacters(in: .whitespaces)
        let password = password
        let registering = mode == .register
        let invite = enteredInvite

        run {
            if registering {
                try await app.register(email: email, password: password, inviteCode: invite)
            } else {
                try await app.signIn(email: email, password: password)
            }
        }
    }

    private func handleApple(_ result: Result<ASAuthorization, any Error>) {
        switch result {
        case .success(let authorization):
            guard let credential = AppleSignIn.credential(from: authorization) else {
                errorMessage = String(localized: "Apple 登录校验失败，请重试")
                return
            }
            let nonce = appleNonce
            let invite = enteredInvite
            run {
                try await app.signInWithApple(
                    identityToken: credential.identityToken, nonce: nonce,
                    displayName: credential.displayName, inviteCode: invite)
            }
        case .failure(let error):
            // 用户自己点了取消，不算错误。
            if (error as? ASAuthorizationError)?.code != .canceled {
                errorMessage = String(localized: "Apple 登录校验失败，请重试")
            }
        }
    }

    private func run(_ operation: @escaping () async throws -> Void) {
        isWorking = true
        errorMessage = nil
        Task {
            do {
                try await operation()
            } catch {
                if let code = (error as? APIError)?.code, code == "invite_required" || code == "invite_invalid" {
                    // 服务器要求邀请码：露出邀请码一栏（首次用 Apple 登录被拒时顺便切到注册）。
                    needsInvite = true
                    mode = .register
                }
                errorMessage = ErrorText.message(for: error)
            }
            isWorking = false
        }
    }
}
