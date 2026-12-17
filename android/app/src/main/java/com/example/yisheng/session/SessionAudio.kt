package com.example.yisheng.session

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.yisheng.audio.AudioFailure
import com.example.yisheng.audio.AudioPipeline
import com.example.yisheng.audio.AudioPort
import com.example.yisheng.audio.AudioRoute
import com.example.yisheng.audio.AudioRouter
import com.example.yisheng.data.SettingsStore

/**
 * 传译页面用的录放音：在 [AudioPipeline] 之上加了“按用户的选择决定走哪个设备”，
 * 以及供设备面板显示的状态。收听和对话两个模式共用。只在主线程上使用。
 */
class SessionAudio(context: Context, private val settings: SettingsStore) {
    val pipeline = AudioPipeline(context)
    private val router = AudioRouter(context)

    /** 可选的输入设备。 */
    var inputs by mutableStateOf<List<AudioPort>>(emptyList())
        private set

    /** 可选的输出设备（不含“自动”这一项）。 */
    var outputs by mutableStateOf<List<AudioPort>>(emptyList())
        private set

    /** 正在使用的输入和输出。 */
    var currentInput by mutableStateOf<AudioPort?>(null)
        private set
    var currentOutput by mutableStateOf<AudioPort?>(null)
        private set

    /** 输出是否由用户指定（否则是“自动”）。 */
    val outputIsAutomatic: Boolean get() = settings.preferredOutputKey.isEmpty() || outputLockedToInput

    /** 选了蓝牙麦克风时，输出只能是同一副耳机，不能另选。 */
    var outputLockedToInput by mutableStateOf(false)
        private set

    /** 译音是否只有用户自己听得到（耳机、助听器等），而不是从扬声器外放。 */
    val outputIsPrivate: Boolean
        get() = currentOutput.let { it != null && it.kind != AudioPort.Kind.SPEAKER }

    /** 现在是否应该在录放音。设备变化时据此决定要不要按新线路重启。 */
    var shouldRun: () -> Boolean = { false }

    /** 设备变化后重启失败。 */
    var onRestartFailed: ((AudioFailure) -> Unit)? = null

    private var route: AudioRoute? = null

    init {
        pipeline.onDevicesChanged = ::devicesChanged
        refresh(router.resolve(settings.preferredInputKey, settings.preferredOutputKey))
    }

    /** 按当前的设备选择启动（或重启）录放音。 */
    @Throws(AudioFailure::class)
    fun start() {
        val resolved = router.resolve(settings.preferredInputKey, settings.preferredOutputKey)
        pipeline.start(resolved)
        route = resolved
        refresh(resolved)
    }

    fun stop() = pipeline.stop()

    fun shutdown() = pipeline.shutdown()

    /** 改用另一个输入设备，并记住这个选择。 */
    fun selectInput(port: AudioPort) {
        settings.preferredInputKey = if (port.kind == AudioPort.Kind.PHONE_MIC) "" else port.key
        devicesChanged()
    }

    /** 改用另一个输出设备；传 null 表示自动。 */
    fun selectOutput(port: AudioPort?) {
        settings.preferredOutputKey = port?.key.orEmpty()
        devicesChanged()
    }

    /** 设备接入、拔出或用户改选之后：刷新列表，线路变了就重启录放音（翻译连接不受影响）。 */
    private fun devicesChanged() {
        val resolved = router.resolve(settings.preferredInputKey, settings.preferredOutputKey)
        refresh(resolved)
        if (!shouldRun() || !pipeline.isRunning || resolved.signature == route?.signature) return
        try {
            start()
        } catch (failure: AudioFailure) {
            onRestartFailed?.invoke(failure)
        }
    }

    private fun refresh(resolved: AudioRoute) {
        inputs = router.inputs().map { it.first }
        outputs = router.outputs().map { it.first }
        currentInput = resolved.inputPort
        currentOutput = resolved.outputPort
        outputLockedToInput = resolved.inputPort?.kind == AudioPort.Kind.BLUETOOTH
    }
}
