import SwiftUI

// Xcode 画布预览。不联网也能看的几个静态页面。

#Preview("登录") {
    AuthView()
        .environment(AppModel())
}

#Preview("主页") {
    HomeView()
        .environment(AppModel())
}

#Preview("光球") {
    VStack(spacing: 40) {
        VoiceOrb(level: 0.6)
        VoiceOrb(level: 0, isActive: false)
    }
    .padding(60)
    .background(Theme.canvas)
}
