package com.example.yisheng.audio

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build

/** 一个音频输入或输出设备（手机麦克风、扬声器、有线耳机、蓝牙耳机等）。 */
data class AudioPort(
    /** 用来记住用户选择的标识：同一副耳机拔掉再插上后仍然相同。 */
    val key: String,
    val kind: Kind,
    /** 外接设备自己报告的名称；手机自带的设备为 null，界面上显示本地化的固定名称。 */
    val productName: String?,
) {
    enum class Kind { PHONE_MIC, SPEAKER, WIRED, USB, BLUETOOTH, HEARING_AID }
}

/** 一次录放音实际使用的输入输出组合。 */
class AudioRoute(
    val input: AudioDeviceInfo?,
    val inputPort: AudioPort?,
    val output: AudioDeviceInfo?,
    val outputPort: AudioPort?,
    /**
     * 是否使用系统的“通话”音频模式。两种情况需要：
     * 用扬声器外放（要靠它做回声消除），或选用了蓝牙耳机的麦克风（蓝牙只有通话模式下才能录音）。
     */
    val callMode: Boolean,
) {
    /** 两条线路相同则不需要重启录放音。 */
    val signature: String get() = "${inputPort?.key}|${outputPort?.key}|$callMode"
}

/** 枚举可用的音频设备，并按用户的选择决定实际走哪条线路。 */
class AudioRouter(context: Context) {
    private val manager = context.getSystemService(AudioManager::class.java)

    fun inputs(): List<Pair<AudioPort, AudioDeviceInfo>> =
        manager.getDevices(AudioManager.GET_DEVICES_INPUTS)
            .mapNotNull { device -> inputPort(device)?.let { it to device } }
            // 手机自带的麦克风通常有好几个（底部、背面），界面上只显示一项。
            .distinctBy { it.first.key }

    fun outputs(): List<Pair<AudioPort, AudioDeviceInfo>> =
        manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .mapNotNull { device -> outputPort(device)?.let { it to device } }
            .distinctBy { it.first.key }

    /**
     * @param inputKey 用户选的输入；为空或设备不在时用手机自带的麦克风。
     * @param outputKey 用户选的输出；为空或设备不在时自动：接了耳机用耳机，否则用扬声器。
     */
    fun resolve(inputKey: String, outputKey: String): AudioRoute {
        val inputs = inputs()
        val outputs = outputs()

        val input = inputs.firstOrNull { it.first.key == inputKey && inputKey.isNotEmpty() }
            ?: inputs.firstOrNull { it.first.kind == AudioPort.Kind.PHONE_MIC }
            ?: inputs.firstOrNull()

        // 选了蓝牙耳机的麦克风：蓝牙录音只能走通话模式，声音也只能从这副耳机出。
        if (input?.first?.kind == AudioPort.Kind.BLUETOOTH) {
            val headset = outputs.firstOrNull {
                it.first.kind == AudioPort.Kind.BLUETOOTH && it.second.address == input.second.address
            } ?: outputs.firstOrNull { it.first.kind == AudioPort.Kind.BLUETOOTH }
            return AudioRoute(input.second, input.first, headset?.second, headset?.first, callMode = true)
        }

        val output = outputs.firstOrNull { it.first.key == outputKey && outputKey.isNotEmpty() }
            ?: outputs.firstOrNull { it.first.kind != AudioPort.Kind.SPEAKER }
            ?: outputs.firstOrNull { it.first.kind == AudioPort.Kind.SPEAKER }

        // 外放时麦克风会录到译音，需要系统的回声消除，它只在通话模式下工作。
        val speaker = output == null || output.first.kind == AudioPort.Kind.SPEAKER
        return AudioRoute(input?.second, input?.first, output?.second, output?.first, callMode = speaker)
    }

    private fun inputPort(device: AudioDeviceInfo): AudioPort? = when (device.type) {
        AudioDeviceInfo.TYPE_BUILTIN_MIC -> AudioPort("builtin-mic", AudioPort.Kind.PHONE_MIC, null)
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> AudioPort("wired", AudioPort.Kind.WIRED, null)
        AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE -> external(device, AudioPort.Kind.USB)
        // 蓝牙麦克风要靠 Android 12 才有的接口来切换；更早的系统上不提供这一项。
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) external(device, AudioPort.Kind.BLUETOOTH) else null
        else -> when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && device.type == AudioDeviceInfo.TYPE_BLE_HEADSET ->
                external(device, AudioPort.Kind.BLUETOOTH)
            else -> null
        }
    }

    private fun outputPort(device: AudioDeviceInfo): AudioPort? = when (device.type) {
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> AudioPort("speaker", AudioPort.Kind.SPEAKER, null)
        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES ->
            AudioPort("wired", AudioPort.Kind.WIRED, null)
        AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE -> external(device, AudioPort.Kind.USB)
        // 同一副蓝牙耳机会同时以“高音质”和“通话”两种身份出现，输出列表里只保留高音质的那个。
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> external(device, AudioPort.Kind.BLUETOOTH)
        AudioDeviceInfo.TYPE_HEARING_AID -> external(device, AudioPort.Kind.HEARING_AID)
        else -> when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                (device.type == AudioDeviceInfo.TYPE_BLE_HEADSET || device.type == AudioDeviceInfo.TYPE_BLE_SPEAKER) ->
                external(device, AudioPort.Kind.BLUETOOTH)
            else -> null
        }
    }

    private fun external(device: AudioDeviceInfo, kind: AudioPort.Kind): AudioPort {
        val name = device.productName?.toString()?.trim().orEmpty()
        return AudioPort("${kind.name}:$name", kind, name.ifEmpty { null })
    }
}
