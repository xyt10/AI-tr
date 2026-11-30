import Foundation
import Observation

/// 传译页面上显示的音频设备状态：有哪些输入可选、正在用哪个输入和输出。
@MainActor
@Observable
final class AudioDevices {
    private(set) var inputs: [AudioPort] = []
    private(set) var currentInputID: String?
    private(set) var output: AudioPort?

    /// 从系统重新读取。会话激活后、以及每次设备变化（插拔耳机、蓝牙连接断开）时调用。
    func refresh() {
        inputs = AudioSessionManager.availableInputs
        currentInputID = AudioSessionManager.currentInput?.id
        output = AudioSessionManager.currentOutput
    }
}
