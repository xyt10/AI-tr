// swift-tools-version: 6.0
import PackageDescription

let package = Package(
    name: "TranslateKit",
    platforms: [.iOS(.v17), .macOS(.v14)],
    products: [
        .library(name: "TranslateKit", targets: ["TranslateKit"]),
    ],
    targets: [
        .target(name: "TranslateKit"),
        // 命令行冒烟工具：在 Mac 上直接跑通“登录 → 连接 → 收发”，不依赖 Xcode。
        .executableTarget(name: "tk-smoke", dependencies: ["TranslateKit"]),
        .testTarget(name: "TranslateKitTests", dependencies: ["TranslateKit"]),
    ]
)
