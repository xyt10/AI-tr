import Foundation
import os
import TranslateKit

/// 一个方向的翻译通道：把送进来的音频译成 `language`。
///
/// 负责连接、断线重连、收尾，以及在连接建立前暂存音频。
/// 每次 `start` 对应一段连续的传译（收听模式的一次开始/继续，或对话模式的一轮发言），
/// 用 `tag` 区分——上一段的收尾还没结束时就可以开始下一段，事件不会串。
@MainActor
final class TranslationChannel {
    enum Failure: Equatable {
        case quota
        case signedOut
        case unavailable
        case network
        /// 用户把线路固定为直连，但服务器没有开放直连。
        case directDisabled
    }

    enum Status: Equatable {
        case idle
        case connecting
        case live(Route)
        case reconnecting
        case failed(Failure)
    }

    enum Event {
        case source(UUID, String)
        case translated(UUID, String)
        case audio(UUID, Data)
        /// 这一段彻底结束（译文和译音都已收完），之后不会再有带这个 tag 的事件。
        case finished(UUID)
    }

    let language: OutputLanguage
    var onStatus: ((Status) -> Void)?
    var onEvent: ((Event) -> Void)?

    private(set) var status: Status = .idle {
        didSet { if status != oldValue { onStatus?(status) } }
    }

    private let connector: TranslationConnector
    private let api: APIClient
    private let preference: () -> RoutePreference

    /// 一段传译的运行状态。
    @MainActor
    private final class Run {
        let tag: UUID
        let gate = AudioGate()
        var stopRequested = false
        var session: (any TranslationSession)?
        /// 正在用的连接和它接通的时刻，用于直连回报时长。
        var connection: TranslationConnection?
        var connectedAt = ContinuousClock.now

        init(tag: UUID) {
            self.tag = tag
        }
    }

    private var latest: Run?
    /// 还在执行中的各段（收尾中的上一段和刚开始的下一段可能同时存在）。
    private var active: [Run] = []
    /// 各段按顺序执行：上一段收尾完成后，下一段才开始连接。
    private var chain: Task<Void, Never>?
    /// 音频线程当前应该把数据交给谁。
    private let target = OSAllocatedUnfairLock<AudioGate?>(initialState: nil)

    private let maxRetries = 4
    private let finishGrace: Duration = .seconds(3)
    /// 连接至少稳定了这么久，才把重试次数清零。
    /// 不这样的话，“一连上就断”的连接会被当成每次都成功，于是每秒重连一次、永远不放弃。
    private let stableAfter: Duration = .seconds(10)

    init(
        language: OutputLanguage,
        connector: TranslationConnector,
        api: APIClient,
        preference: @escaping () -> RoutePreference
    ) {
        self.language = language
        self.connector = connector
        self.api = api
        self.preference = preference
    }

    // MARK: - 控制

    /// 开始一段传译。立即开始接收音频（连接建立前先暂存）。
    func start(tag: UUID) {
        stop()

        let run = Run(tag: tag)
        latest = run
        target.withLock { $0 = run.gate }

        let previous = chain
        chain = Task { [weak self] in
            await previous?.value
            await self?.execute(run)
        }
    }

    /// 结束当前这一段：不再接收新音频，等服务端把剩余的译文和译音发完。
    func stop() {
        guard let run = latest, !run.stopRequested else { return }
        run.stopRequested = true
        target.withLock { if $0 === run.gate { $0 = nil } }
        finish(run)
    }

    func stopAndWait() async {
        stop()
        await chain?.value
    }

    /// 页面被强制关闭时调用：立刻断开所有连接，不等服务端收尾。直连的时长照常回报。
    func cancel() {
        stop()
        target.withLock { $0 = nil }
        for run in active {
            run.stopRequested = true
            run.session?.cancel()
            reportUsage(for: run)
        }
    }

    /// 送入一块 PCM16 音频。可在任意线程调用。
    nonisolated func sendAudio(_ pcm: Data) {
        target.withLock { $0 }?.send(pcm)
    }

    // MARK: - 运行

    private func finish(_ run: Run) {
        guard let session = run.session else { return }
        let grace = finishGrace
        Task { await session.finish(grace: grace) }
    }

    private func execute(_ run: Run) async {
        active.append(run)
        defer { active.removeAll { $0 === run } }

        var attempt = 0
        var failure: Failure?

        while true {
            // 还没连上用户就结束了，而且已经失败过：不再重试。
            if run.stopRequested && attempt > 0 { break }
            status = attempt == 0 ? .connecting : .reconnecting

            do {
                let connection = try await connector.connect(language: language, preference: preference())
                run.session = connection.session
                run.gate.attach(connection.session)
                status = .live(connection.route)

                // 连接期间用户已经说完并结束：暂存的音频刚刚送出，现在直接收尾。
                if run.stopRequested { finish(run) }

                let startedAt = ContinuousClock.now
                run.connection = connection
                run.connectedAt = startedAt
                let closeError = await pump(connection.session, tag: run.tag)
                run.gate.detach()
                run.session = nil
                reportUsage(for: run)
                if ContinuousClock.now - startedAt >= stableAfter { attempt = 0 }

                guard let closeError else { break }
                if let fatal = Self.failure(for: closeError) {
                    failure = fatal
                    break
                }
                if run.stopRequested { break }
            } catch {
                if let fatal = Self.failure(for: error) {
                    failure = fatal
                    break
                }
            }

            attempt += 1
            if attempt > maxRetries {
                failure = .network
                break
            }
            try? await Task.sleep(for: .seconds(1 << (attempt - 1)))
        }

        run.gate.close()
        target.withLock { if $0 === run.gate { $0 = nil } }
        onEvent?(.finished(run.tag))

        // 后面还排着新的一段时，状态交给它来更新。
        if latest === run {
            status = failure.map(Status.failed) ?? .idle
        }
    }

    /// 转发会话事件，直到会话关闭。返回关闭原因（nil 为正常收尾）。
    private func pump(_ session: any TranslationSession, tag: UUID) async -> TranslationError? {
        for await event in session.events {
            switch event {
            case .sourceText(let delta):
                onEvent?(.source(tag, delta))
            case .translatedText(let delta):
                onEvent?(.translated(tag, delta))
            case .audio(let pcm):
                onEvent?(.audio(tag, pcm))
            case .closed(let error):
                return error
            }
        }
        return nil
    }

    /// 直连时服务器看不到音频流，需要客户端回报时长来统计每日额度。每条连接只报一次。
    private func reportUsage(for run: Run) {
        guard let connection = run.connection else { return }
        run.connection = nil
        guard let mintId = connection.mintId else { return }
        let elapsed = ContinuousClock.now - run.connectedAt
        let seconds = Double(elapsed.components.seconds) + Double(elapsed.components.attoseconds) / 1e18
        Task { [api] in
            try? await api.reportUsage(mintId: mintId, seconds: seconds)
        }
    }

    /// 重试也没用的错误返回对应的失败类型；值得重试的返回 nil。
    private static func failure(for error: any Error) -> Failure? {
        switch error {
        case let error as TranslationError:
            switch error {
            case .quotaExceeded: .quota
            case .unauthorized: .signedOut
            case .server: .unavailable
            case .timeout, .unreachable, .rejected, .upstream: nil
            }
        case let error as APIError:
            switch error.code {
            case "quota_exceeded", "service_quota_exceeded": .quota
            case "direct_disabled": .directDisabled
            case "session_expired", "not_signed_in", "unauthorized": .signedOut
            case "openai_not_configured": .unavailable
            default: nil
            }
        default:
            nil
        }
    }
}

/// 音频线程与会话之间的闸口：会话没就绪时暂存音频，就绪后按顺序补发。
private final class AudioGate: Sendable {
    private struct State {
        var session: (any TranslationSession)?
        var pending: [Data] = []
        var closed = false
    }

    private let state = OSAllocatedUnfairLock(initialState: State())
    /// 最多暂存约 10 秒（50 块 × 200ms），超出时丢弃最早的。
    private let capacity = 50

    func send(_ pcm: Data) {
        state.withLock { state in
            if let session = state.session {
                session.sendAudio(pcm)
            } else if !state.closed {
                state.pending.append(pcm)
                if state.pending.count > capacity {
                    state.pending.removeFirst()
                }
            }
        }
    }

    func attach(_ session: any TranslationSession) {
        state.withLock { state in
            for pcm in state.pending {
                session.sendAudio(pcm)
            }
            state.pending = []
            state.session = session
        }
    }

    func detach() {
        state.withLock { $0.session = nil }
    }

    func close() {
        state.withLock { state in
            state.session = nil
            state.pending = []
            state.closed = true
        }
    }
}
