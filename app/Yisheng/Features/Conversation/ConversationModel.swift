import Foundation
import Observation
import os
import TranslateKit

/// 对话模式：两个人轮流说话，各有一条翻译通道。
///
/// 谁点了自己的麦克风按钮，录音就只送进“译成对方语言”的那条通道。
/// 这样外放的译音不会被另一条通道听到再翻回去，没人说话时也不产生费用。
///
/// 外放时，上一位说话人的译音还没播完就点麦克风，会先排队（`pendingSide`），
/// 等译音放完再自动开麦：既不打断对方要听的内容，也不把它录进去。再点一次可以不等。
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
    /// 点了麦克风、正在等上一段译音播完的一方。
    private(set) var pendingSide: Side?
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
    @ObservationIgnored private var startedAt = Date()
    /// 有人在说话（录音送进翻译）的累计时长：和收听模式一样，只记真正在传译的时间。
    @ObservationIgnored private var speakingTime: TimeInterval = 0
    @ObservationIgnored private var speakingSince: Date?
    @ObservationIgnored private var levelDecay: Task<Void, Never>?
    @ObservationIgnored private var recordSaved = false
    @ObservationIgnored private var disposed = false
    /// 登记到 `AppModel.activeSession` 的那一个，注销时按身份认出自己。
    @ObservationIgnored private var ender: AppModel.SessionEnder?
    /// 正在进行的这一轮发言，以及说话期间先攒着的译音。
    @ObservationIgnored private var activeTurnID: UUID?
    @ObservationIgnored private var heldAudio: [Data] = []
    /// 排队开麦的等待任务。
    @ObservationIgnored private var waiting: Task<Void, Never>?
    /// 还没收尾的那几轮：谁说的，以及最近一次有动静（开口、说完、收到原文/译文/译音）的时刻。
    @ObservationIgnored private var liveTurns: [UUID: (side: Side, lastActivity: ContinuousClock.Instant)] = [:]
    /// 排队最多等这么久：译音再长也不能让人一直干等。
    private static let maxWait: Duration = .seconds(10)
    /// 连着的通道这么久没有新的原文、译文或译音，就当这一轮的译音不会再来了。
    private static let quietPeriod: Duration = .seconds(2)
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

        let ender = AppModel.SessionEnder { [weak self] in self?.dispose() }
        self.ender = ender
        app.activeSession = ender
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
        startedAt = Date()
        do {
            try startAudio()
            phase = .ready
        } catch {
            errorMessage = ErrorText.message(for: error)
            phase = .ready
        }
    }

    /// 点击某一方的麦克风：开始说 / 说完了 / 排队时点第二下，不等了。
    func toggle(_ side: Side) {
        guard phase == .ready else { return }
        if pendingSide == side {
            cancelWait()
            begin(side, interruptPlayback: true)
            return
        }
        if activeSide == side {
            deactivate()
            return
        }
        cancelWait()
        // 说话人没点停止、对方直接点了自己的麦克风：先结束上一轮，它攒下的译音这时开始播。
        deactivate()

        if mustWait {
            queue(side)
        } else {
            begin(side, interruptPlayback: !AudioSessionManager.outputIsPrivate)
        }
    }

    /// 外放且译音还没放完（或还在路上）时要等：这时开麦，要么得掐掉对方正在听的译音，
    /// 要么译音会被麦克风录进去。戴耳机时译音只有自己听得到，不用等。
    private var mustWait: Bool {
        guard !AudioSessionManager.outputIsPrivate, audio.playbackEnabled, audio.isRunning else { return false }
        return audio.isPlaying || awaitingVoice
    }

    /// 还可能有译音要来：所在通道正在第一次连接，或者连着且最近还有动静。
    /// 不看“这一轮有没有收尾”：服务端收尾要等宽限期，断线重试更久，那时等下去也等不来声音。
    private var awaitingVoice: Bool {
        let now = ContinuousClock.now
        return liveTurns.values.contains { turn in
            switch statuses[turn.side] {
            case .connecting: true
            case .live: now - turn.lastActivity < ConversationModel.quietPeriod
            default: false
            }
        }
    }

    private func touch(_ id: UUID?) {
        guard let id, liveTurns[id] != nil else { return }
        liveTurns[id]?.lastActivity = .now
    }

    private func queue(_ side: Side) {
        pendingSide = side
        waiting = Task { [weak self] in
            let deadline = ContinuousClock.now + ConversationModel.maxWait
            while !Task.isCancelled, ContinuousClock.now < deadline, self?.mustWait == true {
                try? await Task.sleep(for: .milliseconds(100))
            }
            guard let self, !Task.isCancelled else { return }
            self.waiting = nil
            self.pendingSide = nil
            if self.phase == .ready { self.begin(side, interruptPlayback: true) }
        }
    }

    private func cancelWait() {
        waiting?.cancel()
        waiting = nil
        pendingSide = nil
    }

    private func begin(_ side: Side, interruptPlayback: Bool) {
        if !audio.isRunning {
            do {
                try startAudio()
            } catch {
                errorMessage = ErrorText.message(for: error)
                return
            }
        }

        errorMessage = nil
        heldAudio = []
        // 外放时开口前停掉还没播完的译音，免得被麦克风录进去；戴耳机时让它接着播。
        if interruptPlayback { audio.stopPlayback() }

        let turn = Turn(id: UUID(), speaker: side)
        turns.append(turn)
        liveTurns[turn.id] = (side, .now)
        activeSide = side
        activeTurnID = turn.id
        speakingSince = Date()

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
        cancelWait()
        deactivate()
        phase = .ending
        for channel in channels.values {
            await channel.stopAndWait()
        }
        audio.shutdown()
        AudioSessionManager.deactivate()
        saveRecord()
        phase = .ended
        unregister()
    }

    /// 页面被直接撤掉、来不及走正常的结束流程时调用（例如登录失效被踢回登录页）：
    /// 立刻断开连接，释放麦克风和音频会话，把已有的对话存进历史。
    func dispose() {
        guard !disposed else { return }
        disposed = true
        unregister()
        guard phase != .ended else { return }

        cancelWait()
        deactivate()
        for channel in channels.values { channel.cancel() }
        audio.shutdown()
        AudioSessionManager.deactivate()
        levelDecay?.cancel()
        level = 0
        saveRecord()
        phase = .ended
    }

    private func unregister() {
        if let ender, app.activeSession === ender { app.activeSession = nil }
    }

    // MARK: - 内部

    private func deactivate() {
        guard let side = activeSide else { return }
        touch(activeTurnID)
        audio.captureEnabled = false
        router.withLock { $0 = nil }
        channels[side]?.stop()
        activeSide = nil
        activeTurnID = nil
        level = 0
        if let since = speakingSince {
            speakingTime += Date().timeIntervalSince(since)
            speakingSince = nil
        }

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
            cancelWait()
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
            self.cancelWait()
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
        case .source(let id, _), .translated(let id, _), .audio(let id, _): touch(id)
        case .finished(let id): liveTurns[id] = nil
        }
        switch event {
        case .source(let id, let delta):
            update(id) { $0.source += delta }
        case .translated(let id, let delta):
            update(id) { $0.translation += delta }
        case .audio(let id, let pcm):
            // 字幕实时显示，译音等说话人说完再播：面对面时边说边放会互相干扰。
            if id == activeTurnID {
                heldAudio.append(pcm)
            } else if activeSide == nil || AudioSessionManager.outputIsPrivate {
                audio.play(pcm)
            }
            // 其余情况是外放时有人跳过排队、新的一轮已经开始：上一轮迟到的译音只能丢弃。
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

    /// 正常结束和强制结束都会走到这里，只存一次。
    private func saveRecord() {
        guard !recordSaved else { return }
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
        recordSaved = true
        app.history.add(SessionRecord(
            startedAt: startedAt,
            duration: speakingTime,
            mode: .conversation,
            turns: saved))
    }
}
