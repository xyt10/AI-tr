import Foundation
import Observation
import TranslateKit

/// 全局状态：登录、账号、以及各页面共用的服务。
@MainActor
@Observable
final class AppModel {
    enum Phase: Equatable {
        case launching
        case signedOut
        case signedIn(User)
    }

    private(set) var phase: Phase = .launching
    private(set) var usage: Usage?

    let settings: SettingsStore
    let history: HistoryStore
    @ObservationIgnored let api: APIClient
    @ObservationIgnored let connector: TranslationConnector

    @ObservationIgnored private let defaults: UserDefaults
    private static let cachedUserKey = "cachedUser"

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        settings = SettingsStore(defaults: defaults)
        history = HistoryStore()
        api = APIClient(
            baseURL: settings.serverURL,
            store: KeychainTokenStore(service: AppConfig.keychainService))
        connector = TranslationConnector(api: api)
    }

    var user: User? {
        if case .signedIn(let user) = phase { user } else { nil }
    }

    // MARK: - 启动

    func bootstrap() async {
        await api.setSessionExpiredHandler { [weak self] in
            Task { @MainActor in self?.leave() }
        }

        guard api.hasStoredSession else {
            phase = .signedOut
            return
        }

        // 先用上次缓存的账号信息进入主界面，再在后台向服务器确认，避免每次启动都等网络。
        let cached = cachedUser
        if let cached { enter(cached) }

        do {
            let account = try await api.account()
            enter(account.user)
            usage = account.usage
        } catch let error as APIError where error.status == 401 {
            leave()
        } catch {
            // 暂时连不上服务器：有缓存就保持登录状态，否则回到登录页。
            if cached == nil { phase = .signedOut }
        }
    }

    // MARK: - 登录

    func signIn(email: String, password: String) async throws {
        enter(try await api.login(email: email, password: password))
        await refreshUsage()
    }

    func register(email: String, password: String, inviteCode: String? = nil) async throws {
        enter(try await api.register(email: email, password: password, inviteCode: inviteCode))
        await refreshUsage()
    }

    func signInWithApple(
        identityToken: String, nonce: String, displayName: String?, inviteCode: String? = nil
    ) async throws {
        enter(try await api.signInWithApple(
            identityToken: identityToken, nonce: nonce, displayName: displayName, inviteCode: inviteCode))
        await refreshUsage()
    }

    func requestPasswordReset(email: String) async throws {
        try await api.requestPasswordReset(email: email)
    }

    func resetPassword(email: String, code: String, newPassword: String) async throws {
        enter(try await api.resetPassword(email: email, code: code, newPassword: newPassword))
        await refreshUsage()
    }

    func signOut() async {
        await api.logout()
        leave()
    }

    func deleteAccount() async throws {
        try await api.deleteAccount()
        history.eraseAll()
        leave()
    }

    func refreshUsage() async {
        if let account = try? await api.account() {
            usage = account.usage
        }
    }

    /// 换服务器：旧服务器的登录状态在新服务器上无效，所以先退出。
    func changeServer(to address: String) async {
        if user != nil {
            await signOut()
        }
        settings.serverAddress = address
        await api.setBaseURL(settings.serverURL)
        await connector.resetRouteMemory()
    }

    // MARK: - 内部

    private func enter(_ user: User) {
        if self.user?.id != user.id {
            history.open(userID: user.id)
        }
        cachedUser = user
        phase = .signedIn(user)
    }

    private func leave() {
        cachedUser = nil
        usage = nil
        history.close()
        phase = .signedOut
    }

    private var cachedUser: User? {
        get {
            defaults.data(forKey: Self.cachedUserKey).flatMap { try? JSONDecoder().decode(User.self, from: $0) }
        }
        set {
            if let newValue, let data = try? JSONEncoder().encode(newValue) {
                defaults.set(data, forKey: Self.cachedUserKey)
            } else {
                defaults.removeObject(forKey: Self.cachedUserKey)
            }
        }
    }
}
