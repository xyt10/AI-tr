import AVFoundation

/// 一个音频输入或输出设备（手机麦克风、有线耳机、蓝牙耳机等）。
struct AudioPort: Identifiable, Equatable, Sendable {
    /// 系统给设备的唯一标识，用来记住用户的选择。
    let id: String
    /// 系统提供的设备名称，已按系统语言本地化。
    let name: String
    /// 对应的 SF Symbol 图标。
    let symbol: String
    /// 是否是手机自带的麦克风。
    var isBuiltInMic = false
}

/// 系统音频会话（麦克风权限、输入输出设备、与其他 App 的音频协调）。
enum AudioSessionManager {
    static func requestMicrophoneAccess() async -> Bool {
        await AVAudioApplication.requestRecordPermission()
    }

    /// 译音是否只有用户自己听得到（耳机、蓝牙耳机、车载等）。
    /// 外放时麦克风会录到译音，需要打开回声消除。
    static var outputIsPrivate: Bool {
        #if os(iOS)
        let speakerPorts: Set<AVAudioSession.Port> = [.builtInSpeaker, .builtInReceiver]
        let outputs = AVAudioSession.sharedInstance().currentRoute.outputs
        return !outputs.isEmpty && outputs.allSatisfy { !speakerPorts.contains($0.portType) }
        #else
        return false
        #endif
    }

    /// 激活录放会话。返回是否应当启用系统的语音处理（回声消除）。
    ///
    /// `preferredInputID` 是用户选过的输入设备；为空或该设备当前不在时用手机自带的麦克风。
    /// 默认不用蓝牙耳机的麦克风：戴 AirPods 时译音走耳机，录音仍用手机——
    /// 手机可以放在讲话人附近，音质也远好于耳机麦克风。用户可以在设备面板里改选。
    @discardableResult
    static func activate(preferredInputID: String = "") throws -> Bool {
        #if os(iOS)
        let session = AVAudioSession.sharedInstance()
        // 同时允许蓝牙的通话模式（HFP）和高音质模式（A2DP）：
        // 前者让蓝牙耳机的麦克风出现在可选输入里，后者保证不用它时译音仍是高音质。
        try session.setCategory(
            .playAndRecord, mode: .default,
            options: [.defaultToSpeaker, .allowBluetoothA2DP, .allowBluetoothHFP])
        try session.setActive(true)
        applyPreferredInput(preferredInputID, to: session)

        let needsEchoCancellation = !outputIsPrivate
        if needsEchoCancellation {
            try session.setMode(.voiceChat)
            // 切换模式后系统可能重新挑选输入，再确认一次。
            applyPreferredInput(preferredInputID, to: session)
        }
        return needsEchoCancellation
        #else
        return false
        #endif
    }

    static func deactivate() {
        #if os(iOS)
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
        #endif
    }

    // MARK: - 设备

    /// 当前可以选用的输入设备。只在会话激活后有意义。
    static var availableInputs: [AudioPort] {
        #if os(iOS)
        (AVAudioSession.sharedInstance().availableInputs ?? []).map(AudioPort.init)
        #else
        []
        #endif
    }

    /// 正在使用的输入设备。
    static var currentInput: AudioPort? {
        #if os(iOS)
        AVAudioSession.sharedInstance().currentRoute.inputs.first.map(AudioPort.init)
        #else
        nil
        #endif
    }

    /// 正在使用的输出设备。
    static var currentOutput: AudioPort? {
        #if os(iOS)
        AVAudioSession.sharedInstance().currentRoute.outputs.first.map(AudioPort.init)
        #else
        nil
        #endif
    }

    #if os(iOS)
    private static func applyPreferredInput(_ id: String, to session: AVAudioSession) {
        let inputs = session.availableInputs ?? []
        let chosen = inputs.first { $0.uid == id } ?? inputs.first { $0.portType == .builtInMic }
        guard let chosen, session.preferredInput?.uid != chosen.uid else { return }
        // 设置失败不致命：继续用系统当前的输入。
        try? session.setPreferredInput(chosen)
    }
    #endif
}

#if os(iOS)
private extension AudioPort {
    init(_ port: AVAudioSessionPortDescription) {
        self.init(
            id: port.uid, name: port.portName, symbol: Self.symbol(for: port.portType),
            isBuiltInMic: port.portType == .builtInMic)
    }

    static func symbol(for type: AVAudioSession.Port) -> String {
        switch type {
        case .builtInMic, .builtInReceiver: "iphone"
        case .builtInSpeaker: "speaker.wave.2"
        case .headphones, .headsetMic: "headphones"
        case .bluetoothA2DP, .bluetoothHFP, .bluetoothLE: "airpods"
        case .usbAudio: "cable.connector"
        case .carAudio: "car"
        case .airPlay: "airplayaudio"
        default: "hifispeaker"
        }
    }
}
#endif
