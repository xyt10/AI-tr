// 命令行冒烟测试：用 App 实际使用的网络代码，对着一台运行中的后端跑一遍
// “注册 → 取凭据 → 建立翻译连接 → 推音频 → 收译文和译音 → 正常收尾”。
//
//   swift run tk-smoke http://127.0.0.1:8787
//
// 后端可以指向真实 OpenAI，也可以指向 server/scripts/fake-openai.ts。

import Foundation
import TranslateKit

let arguments = CommandLine.arguments
guard arguments.count >= 2, let baseURL = URL(string: arguments[1]) else {
    print("用法：tk-smoke <后端地址>，例如 tk-smoke http://127.0.0.1:8787")
    exit(2)
}

/// 0.2 秒、440Hz 的正弦波，充当“麦克风输入”。
func toneChunk(index: Int) -> Data {
    let samplesPerChunk = Int(PCM16.sampleRate * PCM16.chunkDuration)
    let samples = (0..<samplesPerChunk).map { offset -> Float in
        let time = Double(index * samplesPerChunk + offset) / PCM16.sampleRate
        return Float(sin(2 * .pi * 440 * time)) * 0.3
    }
    return PCM16.data(from: samples)
}

struct Summary {
    var source = ""
    var translated = ""
    var audioSeconds = 0.0
    var closedCleanly = false
    var closeError: TranslationError?
}

func runSession(_ connector: TranslationConnector, preference: RoutePreference) async throws -> (Route, Summary) {
    let connection = try await connector.connect(language: .chinese, preference: preference)
    let session = connection.session

    let collector = Task { () -> Summary in
        var summary = Summary()
        for await event in session.events {
            switch event {
            case .sourceText(let delta): summary.source += delta
            case .translatedText(let delta): summary.translated += delta
            case .audio(let pcm): summary.audioSeconds += PCM16.duration(of: pcm)
            case .closed(let error):
                summary.closedCleanly = error == nil
                summary.closeError = error
            }
        }
        return summary
    }

    for index in 0..<15 {
        session.sendAudio(toneChunk(index: index))
        try await Task.sleep(for: .milliseconds(60))
    }
    await session.finish(grace: .seconds(3))
    return (connection.route, await collector.value)
}

let store = InMemoryTokenStore()
let api = APIClient(baseURL: baseURL, store: store)
var failures = 0

@MainActor func check(_ condition: Bool, _ label: String) {
    print("  \(condition ? "✓" : "✗") \(label)")
    if !condition { failures += 1 }
}

do {
    let email = "smoke-\(UUID().uuidString.prefix(8).lowercased())@example.com"
    let user = try await api.register(email: email, password: "smoke-test-password")
    print("注册成功：\(user.email ?? "-")")

    let before = try await api.account()
    check(before.user.id == user.id, "带令牌访问 /me")

    for preference in [RoutePreference.relay, .direct, .automatic] {
        print("\n线路偏好：\(preference.rawValue)")
        do {
            let connector = TranslationConnector(api: api)
            let (route, summary) = try await runSession(connector, preference: preference)
            print("  实际线路：\(route.rawValue)")
            print("  原文：\(summary.source)")
            print("  译文：\(summary.translated)")
            check(!summary.translated.isEmpty, "收到译文")
            check(summary.audioSeconds > 2.5, "收到译音 \(String(format: "%.1f", summary.audioSeconds)) 秒")
            check(summary.closedCleanly, "正常收尾\(summary.closeError.map { "（实际：\($0)）" } ?? "")")
        } catch {
            check(false, "建立连接失败：\(error)")
        }
    }

    print("\n错误处理")
    await api.logout()
    do {
        _ = try await TranslationConnector(api: api).connect(language: .chinese, preference: .relay)
        check(false, "未登录时应当被拒绝")
    } catch {
        check((error as? APIError) == .notSignedIn, "未登录时不发起连接")
    }

    let bad = TranslationEndpoint(
        url: await api.relayURL(language: .chinese), bearerToken: "not-a-valid-token", route: .relay, sessionJSON: nil)
    do {
        try await WebSocketTranslationSession(endpoint: bad).open(timeout: .seconds(5))
        check(false, "无效令牌应当被拒绝")
    } catch {
        check((error as? TranslationError) == .unauthorized, "无效令牌在握手阶段被识别为未授权（实际：\(error)）")
    }
} catch {
    print("失败：\(error)")
    failures += 1
}

print(failures == 0 ? "\n全部通过" : "\n有 \(failures) 项未通过")
exit(failures == 0 ? 0 : 1)
