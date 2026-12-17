@preconcurrency import AVFoundation
import os
import TranslateKit

/// 录音与播放。
///
/// 录音：麦克风 →（可选的系统回声消除）→ 重采样成 24kHz PCM16 → 每 200ms 交给 `onChunk`。
/// 播放：把翻译服务发回的 PCM16 排进播放队列，开头留一小段缓冲以抹平网络抖动。
@MainActor
final class AudioPipeline {
    enum Failure: Error {
        case noInput
        case engine(String)
    }

    /// 每凑满 200ms 的录音回调一次。**在音频线程上调用**，不要在里面碰界面状态。
    var onChunk: (@Sendable (Data) -> Void)?
    /// 音频硬件发生变化（插拔耳机等），引擎已停，需要调用方重新 `start`。
    var onConfigurationChange: (() -> Void)?
    /// 被来电等打断（true）或打断结束（false）。
    var onInterruption: ((Bool) -> Void)?
    /// 输入或输出设备变了（插拔耳机、蓝牙连接断开、用户改选）。引擎不一定停，由调用方决定是否重启。
    var onRouteChange: (() -> Void)?

    /// 关闭后丢弃录到的音频，但引擎保持运行（对话模式下没人说话时使用）。
    var captureEnabled: Bool {
        get { gate.withLock { $0 } }
        set { gate.withLock { $0 = newValue } }
    }

    /// 关闭后不播放译音（“仅字幕”）。
    var playbackEnabled = true {
        didSet { if !playbackEnabled { stopPlayback() } }
    }

    private(set) var isRunning = false

    private var engine = AVAudioEngine()
    private var player = AVAudioPlayerNode()
    private let playbackFormat = AVAudioFormat(
        commonFormat: .pcmFormatFloat32, sampleRate: PCM16.sampleRate, channels: 1, interleaved: false)!
    private let gate = OSAllocatedUnfairLock(initialState: true)
    private var playerAttached = false
    private var tapInstalled = false
    private var observers: [any NSObjectProtocol] = []
    #if targetEnvironment(simulator)
    private var demoInput: DemoInput?
    private var usesDemoInput = false
    #endif

    /// 播放队列里的音频预计播完的时刻。
    private var playbackHorizon = ContinuousClock.now
    /// 队列为空时先垫这么长的静音，给后续音频块留出到达的余量。
    private let prebuffer: Duration = .milliseconds(120)

    init() {
        observeSystemEvents()
    }

    // MARK: - 启停

    func start(voiceProcessing: Bool) throws(Failure) {
        stop()

        #if targetEnvironment(simulator)
        // 模拟器借用 Mac 的麦克风；Mac 没有麦克风时（如 Mac mini）改用一段合成语音当输入，
        // 这样仍然可以在模拟器里走通整个传译流程。是否没有麦克风要到下面读输入格式时才知道。
        if usesDemoInput {
            try startOutputOnly()
            return
        }
        #endif

        let input = engine.inputNode
        do {
            // 必须在引擎停止时切换；开启后系统会在输入端做回声消除和降噪。
            if input.isVoiceProcessingEnabled != voiceProcessing {
                try input.setVoiceProcessingEnabled(voiceProcessing)
            }
        } catch {
            throw .engine(error.localizedDescription)
        }

        if !playerAttached {
            engine.attach(player)
            playerAttached = true
        }
        engine.connect(player, to: engine.mainMixerNode, format: playbackFormat)

        // 切换语音处理会改变输入格式，所以在这之后再读取。
        let inputFormat = input.outputFormat(forBus: 0)
        #if targetEnvironment(simulator)
        if inputFormat.sampleRate == 0 {
            // 输入节点一旦创建，没有输入设备的引擎就启动不了，所以换一个新的。
            usesDemoInput = true
            engine = AVAudioEngine()
            player = AVAudioPlayerNode()
            playerAttached = false
            try startOutputOnly()
            return
        }
        #endif
        guard inputFormat.sampleRate > 0, inputFormat.channelCount > 0,
              let converter = CaptureConverter(inputFormat: inputFormat, gate: gate, onChunk: onChunk)
        else { throw .noInput }

        input.installTap(onBus: 0, bufferSize: 4096, format: inputFormat, block: Self.tapBlock(for: converter))
        tapInstalled = true

        engine.prepare()
        do {
            try engine.start()
        } catch {
            removeTap()
            throw .engine(error.localizedDescription)
        }
        player.play()
        playbackHorizon = .now
        isRunning = true
    }

    func stop() {
        guard isRunning else { return }
        isRunning = false
        #if targetEnvironment(simulator)
        demoInput?.stop()
        demoInput = nil
        #endif
        removeTap()
        player.stop()
        engine.stop()
    }

    private func removeTap() {
        guard tapInstalled else { return }
        tapInstalled = false
        engine.inputNode.removeTap(onBus: 0)
    }

    #if targetEnvironment(simulator)
    /// 只启动播放、不碰输入节点，录音由 `DemoInput` 代替。
    private func startOutputOnly() throws(Failure) {
        if !playerAttached {
            engine.attach(player)
            playerAttached = true
        }
        engine.connect(player, to: engine.mainMixerNode, format: playbackFormat)
        engine.prepare()
        do {
            try engine.start()
        } catch {
            throw .engine(error.localizedDescription)
        }
        player.play()
        playbackHorizon = .now
        isRunning = true
        demoInput = DemoInput(gate: gate, onChunk: onChunk)
    }
    #endif

    /// 传译页面结束时调用：停止引擎并注销系统通知。之后这个对象不能再用。
    /// （`stop()` 不注销通知，因为暂停期间还要靠它得知来电打断已结束。）
    func shutdown() {
        stop()
        observers.forEach(NotificationCenter.default.removeObserver)
        observers = []
    }

    /// tap 回调跑在音频线程上。闭包必须在非隔离的上下文里创建，
    /// 否则它会继承 MainActor 隔离，被音频线程调用时触发运行时断言。
    private nonisolated static func tapBlock(for converter: CaptureConverter) -> AVAudioNodeTapBlock {
        { buffer, _ in converter.process(buffer) }
    }

    // MARK: - 播放

    /// 播放一段 24kHz PCM16 译音。
    func play(_ pcm: Data) {
        guard isRunning, playbackEnabled else { return }
        let samples = PCM16.floats(from: pcm)
        guard !samples.isEmpty else { return }

        let now = ContinuousClock.now
        if playbackHorizon <= now {
            schedule([Float](repeating: 0, count: Int(PCM16.sampleRate * 0.12)))
            playbackHorizon = now + prebuffer
        }
        schedule(samples)
        playbackHorizon += .seconds(Double(samples.count) / PCM16.sampleRate)
    }

    /// 译音是否还在播放（含系统输出的一点延迟）。对话模式据此决定什么时候开麦。
    var isPlaying: Bool {
        isRunning && playbackHorizon + .milliseconds(200) > ContinuousClock.now
    }

    /// 立刻停掉还没播完的译音（用户开始说话、关闭译音时）。
    func stopPlayback() {
        guard isRunning else { return }
        player.stop()
        player.play()
        playbackHorizon = .now
    }

    private func schedule(_ samples: [Float]) {
        guard let buffer = AVAudioPCMBuffer(pcmFormat: playbackFormat, frameCapacity: AVAudioFrameCount(samples.count)),
              let channel = buffer.floatChannelData?[0] else { return }
        samples.withUnsafeBufferPointer { source in
            channel.update(from: source.baseAddress!, count: samples.count)
        }
        buffer.frameLength = AVAudioFrameCount(samples.count)
        player.scheduleBuffer(buffer, completionHandler: nil)
    }

    // MARK: - 系统事件

    private func observeSystemEvents() {
        let center = NotificationCenter.default

        observers.append(center.addObserver(
            forName: .AVAudioEngineConfigurationChange, object: nil, queue: .main
        ) { [weak self] _ in
            Task { @MainActor in
                guard let self, self.isRunning else { return }
                self.stop()
                self.onConfigurationChange?()
            }
        })

        #if os(iOS)
        observers.append(center.addObserver(
            forName: AVAudioSession.interruptionNotification, object: nil, queue: .main
        ) { [weak self] notification in
            let rawType = notification.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt
            let began = rawType == AVAudioSession.InterruptionType.began.rawValue
            Task { @MainActor in
                self?.onInterruption?(began)
            }
        })

        observers.append(center.addObserver(
            forName: AVAudioSession.routeChangeNotification, object: nil, queue: .main
        ) { [weak self] _ in
            Task { @MainActor in
                self?.onRouteChange?()
            }
        })
        #endif
    }
}

/// 把麦克风原始格式的音频转成 24kHz 单声道 PCM16 并切块。只在音频线程上使用。
private final class CaptureConverter: @unchecked Sendable {
    private let converter: AVAudioConverter
    private let outputFormat: AVAudioFormat
    private let ratio: Double
    private let gate: OSAllocatedUnfairLock<Bool>
    private let onChunk: (@Sendable (Data) -> Void)?
    private var chunker = PCMChunker()

    init?(inputFormat: AVAudioFormat, gate: OSAllocatedUnfairLock<Bool>, onChunk: (@Sendable (Data) -> Void)?) {
        guard let outputFormat = AVAudioFormat(
                commonFormat: .pcmFormatInt16, sampleRate: PCM16.sampleRate, channels: 1, interleaved: true),
              let converter = AVAudioConverter(from: inputFormat, to: outputFormat) else { return nil }

        // 开启语音处理后，部分设备的输入是多声道的：只取第一声道。
        if inputFormat.channelCount > 1 {
            converter.channelMap = [0]
        }
        self.converter = converter
        self.outputFormat = outputFormat
        self.ratio = PCM16.sampleRate / inputFormat.sampleRate
        self.gate = gate
        self.onChunk = onChunk
    }

    func process(_ buffer: AVAudioPCMBuffer) {
        guard gate.withLock({ $0 }) else {
            // 关闭采集时清掉攒了一半的块，下次开口不会带上之前的残音。
            _ = chunker.drain()
            return
        }

        let capacity = AVAudioFrameCount(Double(buffer.frameLength) * ratio) + 64
        guard let output = AVAudioPCMBuffer(pcmFormat: outputFormat, frameCapacity: capacity) else { return }

        // 转换器会反复向输入回调要数据：给一次，之后告诉它“暂时没有了”。
        nonisolated(unsafe) var supplied = false
        nonisolated(unsafe) let input = buffer
        var error: NSError?
        let status = converter.convert(to: output, error: &error) { _, inputStatus in
            if supplied {
                inputStatus.pointee = .noDataNow
                return nil
            }
            supplied = true
            inputStatus.pointee = .haveData
            return input
        }
        guard status != .error, output.frameLength > 0, let samples = output.int16ChannelData?[0] else { return }

        let data = Data(bytes: samples, count: Int(output.frameLength) * MemoryLayout<Int16>.size)
        for chunk in chunker.append(data) {
            onChunk?(chunk)
        }
    }
}

#if targetEnvironment(simulator)
/// 模拟器专用的“假麦克风”：把一段合成的英文语音按真实速度循环送出。
@MainActor
private final class DemoInput {
    private let synthesizer = AVSpeechSynthesizer()
    private let collector = DemoCollector()
    private var feeder: Task<Void, Never>?

    init(gate: OSAllocatedUnfairLock<Bool>, onChunk: (@Sendable (Data) -> Void)?) {
        let utterance = AVSpeechUtterance(string: """
            Good morning everyone, and thank you for joining today's meeting. \
            Let me walk you through the agenda. First, we will review the results of last quarter. \
            Then we will discuss the plan for next year.
            """)
        utterance.voice = AVSpeechSynthesisVoice(language: "en-US")
        synthesizer.write(utterance, toBufferCallback: Self.callback(for: collector))

        let collector = collector
        feeder = Task {
            let silence = Data(count: PCM16.bytesPerChunk)
            // 一遍讲完后停顿这么多块（每块 200ms）再重讲。
            let pause = 10
            var index = 0
            while !Task.isCancelled {
                try? await Task.sleep(for: .milliseconds(200))
                guard !Task.isCancelled else { return }
                guard gate.withLock({ $0 }) else { continue }

                let chunk = collector.chunk(at: index)
                onChunk?(chunk ?? silence)
                index = (index + 1) % (collector.count + pause)
            }
        }
    }

    func stop() {
        feeder?.cancel()
        feeder = nil
        synthesizer.stopSpeaking(at: .immediate)
    }

    /// 合成回调不在主线程上，闭包必须在非隔离的上下文里创建（理由同 `tapBlock`）。
    private nonisolated static func callback(for collector: DemoCollector) -> AVSpeechSynthesizer.BufferCallback {
        { buffer in collector.accept(buffer) }
    }
}

/// 把语音合成的输出转成 24kHz PCM16 的 200ms 小块存起来。
private final class DemoCollector: @unchecked Sendable {
    private let chunks = OSAllocatedUnfairLock(initialState: [Data]())
    private let open = OSAllocatedUnfairLock(initialState: true)
    /// 只在合成回调里使用（回调是串行的）。
    private var converter: CaptureConverter?

    var count: Int { chunks.withLock { $0.count } }

    func chunk(at index: Int) -> Data? {
        chunks.withLock { index < $0.count ? $0[index] : nil }
    }

    func accept(_ buffer: AVAudioBuffer) {
        guard let pcm = buffer as? AVAudioPCMBuffer, pcm.frameLength > 0 else { return }
        if converter == nil {
            let chunks = chunks
            converter = CaptureConverter(inputFormat: pcm.format, gate: open) { chunk in
                chunks.withLock { $0.append(chunk) }
            }
        }
        converter?.process(pcm)
    }
}
#endif
