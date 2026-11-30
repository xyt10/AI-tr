import SwiftUI

@main
struct YishengApp: App {
    @State private var app = AppModel()

    var body: some Scene {
        WindowGroup {
            RootView()
                .environment(app)
                .tint(Theme.brand)
                .task { await app.bootstrap() }
        }
    }
}

/// 按登录状态在启动页、登录页和主界面之间切换。
struct RootView: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        ZStack {
            Theme.canvas.ignoresSafeArea()

            switch app.phase {
            case .launching:
                BrandMark(size: 88)
                    .transition(.opacity)
            case .signedOut:
                AuthView()
                    .transition(.opacity)
            case .signedIn:
                HomeView()
                    .transition(.opacity)
            }
        }
        .animation(.smooth(duration: 0.35), value: app.user?.id)
        .animation(.smooth(duration: 0.35), value: app.phase == .launching)
    }
}
