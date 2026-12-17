import Foundation
import Observation
import TranslateKit

/// 收听模式的一次传译：一条翻译通道 + 录放音。
@MainActor
@Observable
final class ListenModel {
    enum Phase: Equatable {
        case preparing
        case running
        case paused
        case ending
        case ended
        case microphoneDenied
        case failed(String)
    }

    private(set) var phase: Phase = .preparing {
        didSet {
            // 只有真正在传译的时间才计入时长，暂停和出错期间不算。
            guard (oldValue == .running) != (phase == .running) else { return }
            if phase == .running {
                runningSince = Date()
            } else if let since = runningSince {
                accumulated += Date().timeIntervalSince(since)
                runningSince = nil
            }
        }
    }
    private(set) var status: TranslationChannel.Status = .idle
    /// 译文（大字）和原文（小字）各自独立分行。
    private(set) var translated = TranscriptStream()
    private(set) var source = TranscriptStream()
    /// 0...1，驱动光球动效。
    private(set) var level: Float = 0
    private(set) var startedAt = Date()

    let language: OutputLanguage
    /// 可选的输入设备和当前的输入输出，供设备面板显示。
    let devices = AudioDevices()

    var playVoice: Bool {
        didSet {
            app.settings.playVoice = playVoice
            audio.playbackEnabled = playVoice
        }
    }

    @ObservationIgnored private let app: AppModel
    @ObservationIgnored private let channel: TranslationChannel
    @ObservationIgnored private let audio = AudioPipeline()
    @ObservationIgnored private var pausedByInterruption = false
    /// 这次启动录放音时是否开了回声消除。
    @ObservationIgnored private var voiceProcessing = false
    @ObservationIgnored private var accumulated: TimeInterval = 0
    @ObservationIgnored private var runningSince: Date?
    @ObservationIgnored private var levelDecay: Task<Void, Never>?
    @ObservationIgnored private var recordSaved = false
    @ObservationIgnored private var disposed = false
    /// 登记到 `AppModel.activeSession` 的那一个，注销时按身份认出自己。
    @ObservationIgnored private var ender: AppModel.SessionEnder?

    init(app: AppModel) {
        self.app = app
        language = app.settings.listenLanguage
        playVoice = app.settings.playVoice

        let settings = app.settings
        channel = TranslationChannel(
            language: language, connector: app.connector, api: app.api,
            preference: { settings.routePreference })

        audio.playbackEnabled = playVoice
        wire()

        let ender = AppModel.SessionEnder { [weak self] in self?.dispose() }
        self.ender = ender
        app.activeSession = ender
    }

    var isLive: Bool { phase == .running }

    /// 到 `date` 为止实际传译了多久。
    func elapsed(at date: Date = Date()) -> TimeInterval {
        accumulated + (runningSince.map { max(0, date.timeIntervalSince($0)) } ?? 0)
    }

    // MARK: - 控制

    func start() async {
        guard phase == .preparing else { return }
        guard await AudioSessionManager.requestMicrophoneAccess() else {
            phase = .microphoneDenied
            return
        }
        startedAt = Date()
        resume()
    }

    /// 暂停：关麦并结束当前连接（暂停期间不计时长）；已有字幕保留。
    func pause() {
        guard phase == .running else { return }
        // 用户自己的操作优先：之后打断结束时不再自动继续（被打断时由调用处重新标记）。
        pausedByInterruption = false
        phase = .paused
        audio.stop()
        channel.stop()
        level = 0
    }

    /// 开始、继续，或出错后重试。
    func resume() {
        pausedByInterruption = false
        do {
            try startAudio()
        } catch {
            phase = .failed(ErrorText.message(for: error))
            return
        }
        channel.start(tag: UUID())
        phase = .running
    }

    /// 改用另一个输入设备，并记住这个选择。
    func selectInput(_ port: AudioPort) {
        app.settings.preferredInputID = port.isBuiltInMic ? "" : port.id
        if phase == .running {
            restartAudio()
        }
    }

    func togglePause() {
        switch phase {
        case .running: pause()
        case .paused, .failed: resume()
        default: break
        }
    }

    /// 结束：等最后一段译文和译音收完，保存到历史。
    func end() async {
        guard phase != .ending, phase != .ended else { return }
        phase = .ending
        audio.captureEnabled = false
        await channel.stopAndWait()
        audio.shutdown()
        AudioSessionManager.deactivate()
        levelDecay?.cancel()
        level = 0

        translated.finish()
        source.finish()
        saveRecord()
        phase = .ended
        unregister()
    }

    /// 页面被直接撤掉、来不及走正常的结束流程时调用（例如登录失效被踢回登录页）：
    /// 立刻断开连接，释放麦克风和音频会话，把已有的字幕存进历史。
    func dispose() {
        guard !disposed else { return }
        disposed = true
        unregister()
        guard phase != .ended else { return }

        channel.cancel()
        audio.shutdown()
        AudioSessionManager.deactivate()
        levelDecay?.cancel()
        level = 0
        translated.finish()
        source.finish()
        saveRecord()
        phase = .ended
    }

    private func unregister() {
        if let ender, app.activeSession === ender { app.activeSession = nil }
    }

    // MARK: - 内部

    private func startAudio() throws {
        voiceProcessing = try AudioSessionManager.activate(preferredInputID: app.settings.preferredInputID)
        audio.captureEnabled = true
        try audio.start(voiceProcessing: voiceProcessing)
        devices.refresh()
    }

    /// 设备变化后重新启动录放音；翻译连接不受影响。
    private func restartAudio() {
        do {
            try startAudio()
        } catch {
            channel.stop()
            phase = .failed(ErrorText.message(for: error))
        }
    }

    private func wire() {
        let channel = channel

        audio.onChunk = { [weak self] pcm in
            channel.sendAudio(pcm)
            let level = PCM16.level(of: pcm)
            Task { @MainActor in self?.bump(level) }
        }
        audio.onConfigurationChange = { [weak self] in
            // 插拔耳机后重新启动录放音；回声消除的开关会随输出设备重新判断。
            guard let self, self.phase == .running else { return }
            self.restartAudio()
        }
        audio.onRouteChange = { [weak self] in
            guard let self else { return }
            self.devices.refresh()
            // 输出在外放和耳机之间切换时引擎不一定重启，但回声消除必须跟着开或关。
            guard self.phase == .running, self.audio.isRunning,
                  self.voiceProcessing == AudioSessionManager.outputIsPrivate else { return }
            self.restartAudio()
        }
        audio.onInterruption = { [weak self] began in
            guard let self else { return }
            if began, self.phase == .running {
                self.pause()
                self.pausedByInterruption = true
            } else if !began, self.pausedByInterruption, self.phase == .paused {
                self.pausedByInterruption = false
                self.resume()
            }
        }

        channel.onStatus = { [weak self] status in
            guard let self else { return }
            self.status = status
            if case .failed(let failure) = status, self.phase == .running {
                self.audio.stop()
                self.level = 0
                self.phase = .failed(ErrorText.message(for: failure))
            }
        }
        channel.onEvent = { [weak self] event in
            guard let self else { return }
            let now = ProcessInfo.processInfo.systemUptime
            switch event {
            case .source(_, let delta):
                self.source.append(delta, at: now)
            case .translated(_, let delta):
                self.translated.append(delta, at: now)
            case .audio(_, let pcm):
                self.audio.play(pcm)
                if self.playVoice { self.bump(PCM16.level(of: pcm)) }
            case .finished:
                break
            }
        }
    }

    /// 把音量推高，稍后自动回落；这样光球跟着说话的节奏起伏而不是忽闪。
    private func bump(_ rms: Float) {
        guard phase == .running || phase == .ending else { return }
        // 正常说话的均方根音量大约在 0.02~0.2，放大到 0...1。
        level = max(level * 0.6, min(1, rms * 6))

        levelDecay?.cancel()
        levelDecay = Task { [weak self] in
            try? await Task.sleep(for: .milliseconds(350))
            guard !Task.isCancelled else { return }
            self?.level = 0
        }
    }

    /// 正常结束和强制结束都会走到这里，只存一次。
    private func saveRecord() {
        guard !recordSaved, !translated.isEmpty || !source.isEmpty else { return }
        recordSaved = true
        app.history.add(SessionRecord(
            startedAt: startedAt,
            duration: elapsed(),
            mode: .listen,
            turns: [.init(speaker: nil, source: source.fullText, translation: translated.fullText, language: language)]))
    }
}
