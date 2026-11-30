import Foundation
import Observation
import os
import TranslateKit

/// 对话模式：两个人轮流说话，各有一条翻译通道。
///
/// 谁点了自己的麦克风按钮，录音就只送进“译成对方语言”的那条通道。
/// 这样外放的译音不会被另一条通道听到再翻回去，没人说话时也不产生费用。
@MainActor
@Observable
final class ConversationModel {
    enum Side: Hashable {
        case me
        case them

        var other: Side { self == .me ? .them : .me }
    }

    struct Turn: Identifiable, Equatable {
        let id: UUID
        let speaker: Side
        var source = ""
        var translation = ""
        /// 这一轮的译文是否还在陆续到达。
        var isLive = true
    }

    enum Phase: Equatable {
        case preparing
        case ready
        case ending
        case ended
        case microphoneDenied
    }

    private(set) var phase: Phase = .preparing
    private(set) var turns: [Turn] = []
    /// 当前正在说话的一方。
    private(set) var activeSide: Side?
    private(set) var statuses: [Side: TranslationChannel.Status] = [.me: .idle, .them: .idle]
    private(set) var errorMessage: String?
    private(set) var level: Float = 0

    let myLanguage: OutputLanguage
    let theirLanguage: OutputLanguage
    /// 可选的输入设备和当前的输入输出，供设备面板显示。
    let devices = AudioDevices()

    @ObservationIgnored private let app: AppModel
    @ObservationIgnored private let audio = AudioPipeline()
    /// 以说话人为键：我说话时用的通道把内容译成对方的语言，反之亦然。
    @ObservationIgnored private let channels: [Side: TranslationChannel]
    /// 音频线程当前应该把录音交给哪条通道。
    @ObservationIgnored private let router = OSAllocatedUnfairLock<TranslationChannel?>(initialState: nil)
    @ObservationIgnored private let startedAt = Date()
    @ObservationIgnored private var levelDecay: Task<Void, Never>?
    /// 正在进行的这一轮发言，以及说话期间先攒着的译音。
    @ObservationIgnored private var activeTurnID: UUID?
    @ObservationIgnored private var heldAudio: [Data] = []
    /// 这次启动录放音时是否开了回声消除。
    @ObservationIgnored private var voiceProcessing = false

    init(app: AppModel) {
        self.app = app
        myLanguage = app.settings.myLanguage
        theirLanguage = app.settings.theirLanguage

        let settings = app.settings
        func channel(to language: OutputLanguage) -> TranslationChannel {
            TranslationChannel(
                language: language, connector: app.connector, api: app.api,
                preference: { settings.routePreference })
        }
        channels = [.me: channel(to: theirLanguage), .them: channel(to: myLanguage)]
        audio.playbackEnabled = app.settings.playVoice
        wire()
    }

    /// 某一方看得懂的语言。
    func language(of side: Side) -> OutputLanguage {
        side == .me ? myLanguage : theirLanguage
    }

    // MARK: - 控制

    func start() async {
        guard phase == .preparing else { return }
        guard await AudioSessionManager.requestMicrophoneAccess() else {
            phase = .microphoneDenied
            return
        }
        do {
            try startAudio()
            phase = .ready
        } catch {
            errorMessage = ErrorText.message(for: error)
            phase = .ready
        }
    }

    /// 点击某一方的麦克风：开始说 / 说完了。
    func toggle(_ side: Side) {
        guard phase == .ready else { return }
        if activeSide == side {
            deactivate()
            return
        }
        deactivate()

        if !audio.isRunning {
            do {
                try startAudio()
            } catch {
                errorMessage = ErrorText.message(for: error)
                return
            }
        }

        errorMessage = nil
        // 开口时打断还没播完的上一段译音，免得被麦克风录进去。
        heldAudio = []
        audio.stopPlayback()

        let turn = Turn(id: UUID(), speaker: side)
        turns.append(turn)
        activeSide = side
        activeTurnID = turn.id

        let channel = channels[side]!
        channel.start(tag: turn.id)
        router.withLock { $0 = channel }
        audio.captureEnabled = true
    }

    /// 改用另一个输入设备，并记住这个选择。
    func selectInput(_ port: AudioPort) {
        app.settings.preferredInputID = port.isBuiltInMic ? "" : port.id
        if phase == .ready, audio.isRunning {
            restartAudio()
        }
    }

    func end() async {
        guard phase != .ending, phase != .ended else { return }
        deactivate()
        phase = .ending
        for channel in channels.values {
            await channel.stopAndWait()
        }
        audio.shutdown()
        AudioSessionManager.deactivate()
        saveRecord()
        phase = .ended
    }

    // MARK: - 内部

    private func deactivate() {
        guard let side = activeSide else { return }
        audio.captureEnabled = false
        router.withLock { $0 = nil }
        channels[side]?.stop()
        activeSide = nil
        activeTurnID = nil
        level = 0

        // 说完了：把说话期间攒下的译音放给对方听，后续到达的部分会接着播。
        for pcm in heldAudio {
            audio.play(pcm)
        }
        heldAudio = []
    }

    private func startAudio() throws {
        voiceProcessing = try AudioSessionManager.activate(preferredInputID: app.settings.preferredInputID)
        audio.captureEnabled = activeSide != nil
        try audio.start(voiceProcessing: voiceProcessing)
        devices.refresh()
    }

    /// 设备变化后重新启动录放音；翻译连接不受影响。
    private func restartAudio() {
        do {
            try startAudio()
        } catch {
            deactivate()
            errorMessage = ErrorText.message(for: error)
        }
    }

    private func wire() {
        let router = router
        audio.onChunk = { [weak self] pcm in
            router.withLock { $0 }?.sendAudio(pcm)
            let level = PCM16.level(of: pcm)
            Task { @MainActor in self?.bump(level) }
        }
        audio.onConfigurationChange = { [weak self] in
            guard let self, self.phase == .ready else { return }
            self.restartAudio()
        }
        audio.onRouteChange = { [weak self] in
            guard let self else { return }
            self.devices.refresh()
            // 输出在外放和耳机之间切换时引擎不一定重启，但回声消除必须跟着开或关。
            guard self.phase == .ready, self.audio.isRunning,
                  self.voiceProcessing == AudioSessionManager.outputIsPrivate else { return }
            self.restartAudio()
        }
        audio.onInterruption = { [weak self] began in
            // 来电时停止当前发言；打断结束后由用户再点一次麦克风继续。
            guard let self, began else { return }
            self.deactivate()
            self.audio.stop()
        }

        for (side, channel) in channels {
            channel.onStatus = { [weak self] status in
                guard let self else { return }
                self.statuses[side] = status
                if case .failed(let failure) = status {
                    if self.activeSide == side { self.deactivate() }
                    self.errorMessage = ErrorText.message(for: failure)
                }
            }
            channel.onEvent = { [weak self] event in
                self?.handle(event)
            }
        }
    }

    private func handle(_ event: TranslationChannel.Event) {
        switch event {
        case .source(let id, let delta):
            update(id) { $0.source += delta }
        case .translated(let id, let delta):
            update(id) { $0.translation += delta }
        case .audio(let id, let pcm):
            // 字幕实时显示，译音等说话人说完再播：面对面时边说边放会互相干扰。
            if activeSide == nil {
                audio.play(pcm)
            } else if id == activeTurnID {
                heldAudio.append(pcm)
            }
            // 其余情况是上一轮迟到的译音，而新的一轮已经开始：丢弃。
        case .finished(let id):
            update(id) { turn in
                turn.isLive = false
                turn.source = turn.source.trimmingCharacters(in: .whitespacesAndNewlines)
                turn.translation = turn.translation.trimmingCharacters(in: .whitespacesAndNewlines)
            }
            // 点了麦克风却什么都没说：不留空白气泡。
            turns.removeAll { $0.id == id && $0.source.isEmpty && $0.translation.isEmpty }
        }
    }

    private func update(_ id: UUID, _ change: (inout Turn) -> Void) {
        guard let index = turns.lastIndex(where: { $0.id == id }) else { return }
        change(&turns[index])
    }

    private func bump(_ rms: Float) {
        guard activeSide != nil else { return }
        level = max(level * 0.6, min(1, rms * 6))

        levelDecay?.cancel()
        levelDecay = Task { [weak self] in
            try? await Task.sleep(for: .milliseconds(350))
            guard !Task.isCancelled else { return }
            self?.level = 0
        }
    }

    private func saveRecord() {
        let saved = turns
            .filter { !$0.source.isEmpty || !$0.translation.isEmpty }
            .map { turn in
                SessionRecord.Turn(
                    speaker: turn.speaker == .me ? .me : .them,
                    source: turn.source,
                    translation: turn.translation,
                    language: language(of: turn.speaker.other))
            }
        guard !saved.isEmpty else { return }
        app.history.add(SessionRecord(
            startedAt: startedAt,
            duration: Date().timeIntervalSince(startedAt),
            mode: .conversation,
            turns: saved))
    }
}
