package com.example.yisheng.session

import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.yisheng.AppModel
import com.example.yisheng.audio.AudioFailure
import com.example.yisheng.core.OutputLanguage
import com.example.yisheng.core.Pcm16
import com.example.yisheng.core.TranscriptLine
import com.example.yisheng.core.TranscriptStream
import com.example.yisheng.data.SessionMode
import com.example.yisheng.data.SessionRecord
import com.example.yisheng.ui.ErrorText
import com.example.yisheng.ui.UiText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID

/** 收听模式的一次传译：一条翻译通道 + 录放音。只在主线程上使用。 */
class ListenModel(private val app: AppModel, context: Context) {
    sealed interface Phase {
        data object Preparing : Phase
        data object Running : Phase
        data object Paused : Phase
        data object Ending : Phase
        data object Ended : Phase
        data object MicrophoneDenied : Phase
        data class Failed(val message: UiText) : Phase
    }

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    var phase: Phase by mutableStateOf(Phase.Preparing)
        private set
    var status: TranslationChannel.Status by mutableStateOf(TranslationChannel.Status.Idle)
        private set

    /** 译文（大字）和原文（小字）各自独立分行。 */
    var translated by mutableStateOf<List<TranscriptLine>>(emptyList())
        private set
    var source by mutableStateOf<List<TranscriptLine>>(emptyList())
        private set

    /** 0..1，驱动光球动效。 */
    var level by mutableFloatStateOf(0f)
        private set

    val language: OutputLanguage = app.settings.listenLanguage
    val audio = SessionAudio(appContext, app.settings)

    var playVoice: Boolean by mutableStateOf(app.settings.playVoice)
        private set

    private val translatedStream = TranscriptStream()
    private val sourceStream = TranscriptStream()
    private val channel = TranslationChannel(language, app.connector, app.api, scope) { app.settings.routePreference }

    private var startedAtWallClock = System.currentTimeMillis()
    private var accumulatedMillis = 0L
    private var runningSince: Long? = null
    private var pausedByInterruption = false
    private var levelDecay: Job? = null

    /** 前台服务是否已经在运行。 */
    private var serviceRunning = false
    private var recordSaved = false
    private var disposed = false

    /** 登记到 [AppModel.activeSession] 的函数；用同一个对象，注销时才认得出是自己。 */
    private val ender: () -> Unit = { dispose() }

    val isLive: Boolean get() = phase == Phase.Running

    init {
        audio.pipeline.playbackEnabled = playVoice
        wire()
        app.activeSession = ender
    }

    /** 到现在为止实际传译了多少秒。只有真正在传译的时间才算，暂停和出错期间不算。 */
    fun elapsedSeconds(): Double {
        val running = runningSince?.let { SystemClock.elapsedRealtime() - it } ?: 0L
        return (accumulatedMillis + running) / 1000.0
    }

    // region 控制

    /** 页面拿到麦克风权限的结果后调用。 */
    fun start(microphoneGranted: Boolean) {
        if (phase != Phase.Preparing) return
        if (!microphoneGranted) {
            phase = Phase.MicrophoneDenied
            return
        }
        startedAtWallClock = System.currentTimeMillis()
        resume()
    }

    /** 暂停：关麦并结束当前连接（暂停期间不计时长）；已有字幕保留。 */
    fun pause() {
        // 用户自己的操作优先：之后打断结束时不再自动继续。
        pausedByInterruption = false
        pause(byInterruption = false)
    }

    /**
     * @param byInterruption 被来电等打断而暂停。这时前台服务要留着：打断多半发生在锁屏或后台，
     *   而系统不允许后台 App 重新启动麦克风类的前台服务——停掉它，打断结束后就再也录不到声音了。
     */
    private fun pause(byInterruption: Boolean) {
        if (phase != Phase.Running) return
        moveTo(Phase.Paused)
        audio.stop()
        channel.stop()
        if (!byInterruption) stopService()
        level = 0f
    }

    /** 开始、继续，或出错后重试。 */
    fun resume() {
        pausedByInterruption = false
        resume(afterInterruption = false)
    }

    private fun resume(afterInterruption: Boolean) {
        // 打断结束后自动继续时，如果前台服务起不来（App 在后台），录到的只会是静音：
        // 那就保持暂停，等用户回到 App 再手动继续，而不是假装在传译、白白计时。
        if (!ensureService() && afterInterruption) return

        try {
            audio.pipeline.captureEnabled = true
            audio.start()
        } catch (failure: AudioFailure) {
            stopService()
            moveTo(Phase.Failed(ErrorText.of(failure)))
            return
        }
        channel.start(UUID.randomUUID().toString())
        moveTo(Phase.Running)
    }

    private fun ensureService(): Boolean {
        if (!serviceRunning) serviceRunning = SessionService.start(appContext)
        return serviceRunning
    }

    private fun stopService() {
        serviceRunning = false
        SessionService.stop(appContext)
    }

    fun togglePause() {
        when (phase) {
            Phase.Running -> pause()
            Phase.Paused, is Phase.Failed -> resume()
            else -> Unit
        }
    }

    fun togglePlayVoice() {
        playVoice = !playVoice
        app.settings.playVoice = playVoice
        audio.pipeline.playbackEnabled = playVoice
    }

    /** 结束：等最后一段译文和译音收完，保存到历史。 */
    suspend fun end() {
        if (phase == Phase.Ending || phase == Phase.Ended) return
        moveTo(Phase.Ending)
        audio.pipeline.captureEnabled = false
        channel.stopAndWait()
        release()

        translatedStream.finish()
        sourceStream.finish()
        publishTranscripts()
        saveRecord()
        moveTo(Phase.Ended)
        unregister()
    }

    private fun unregister() {
        if (app.activeSession === ender) app.activeSession = null
    }

    /**
     * 页面被销毁而没有走正常的结束流程时调用（例如系统回收了页面）：
     * 立刻释放麦克风，并把已经得到的字幕存进历史。
     */
    fun dispose() {
        if (disposed) return
        disposed = true
        unregister()
        if (phase != Phase.Ended) {
            // 不能只 stop：收尾协程会随下面的 scope.cancel() 一起被取消，连接就断不掉了。
            channel.cancel()
            release()
            translatedStream.finish()
            sourceStream.finish()
            saveRecord()
        }
        scope.cancel()
    }

    private fun release() {
        audio.shutdown()
        stopService()
        levelDecay?.cancel()
        level = 0f
    }

    // endregion

    // region 内部

    private fun moveTo(next: Phase) {
        val wasRunning = phase == Phase.Running
        phase = next
        val isRunning = next == Phase.Running
        if (wasRunning == isRunning) return
        if (isRunning) {
            runningSince = SystemClock.elapsedRealtime()
        } else {
            runningSince?.let { accumulatedMillis += SystemClock.elapsedRealtime() - it }
            runningSince = null
        }
    }

    private fun wire() {
        audio.shouldRun = { phase == Phase.Running }
        audio.onRestartFailed = { failure ->
            channel.stop()
            stopService()
            moveTo(Phase.Failed(ErrorText.of(failure)))
        }
        // 这个回调跑在录音线程上：只做线程安全的事，界面状态切回主线程再改。
        audio.pipeline.onChunk = { pcm ->
            channel.sendAudio(pcm)
            val rms = Pcm16.level(pcm)
            scope.launch { bump(rms) }
        }
        audio.pipeline.onInterruption = { began ->
            if (began && phase == Phase.Running) {
                pausedByInterruption = true
                pause(byInterruption = true)
            } else if (!began && pausedByInterruption && phase == Phase.Paused) {
                pausedByInterruption = false
                resume(afterInterruption = true)
            }
        }

        channel.onStatus = { next ->
            status = next
            if (next is TranslationChannel.Status.Failed && phase == Phase.Running) {
                audio.stop()
                stopService()
                level = 0f
                moveTo(Phase.Failed(ErrorText.of(next.failure)))
            }
        }
        channel.onEvent = { event ->
            val now = SystemClock.elapsedRealtime() / 1000.0
            when (event) {
                is TranslationChannel.Event.Source -> {
                    sourceStream.append(event.delta, now)
                    source = sourceStream.lines
                }
                is TranslationChannel.Event.Translated -> {
                    translatedStream.append(event.delta, now)
                    translated = translatedStream.lines
                }
                is TranslationChannel.Event.Audio -> {
                    audio.pipeline.play(event.pcm)
                    if (playVoice) bump(Pcm16.level(event.pcm))
                }
                is TranslationChannel.Event.Finished -> Unit
            }
        }
    }

    private fun publishTranscripts() {
        translated = translatedStream.lines
        source = sourceStream.lines
    }

    /** 把音量推高，稍后自动回落；这样光球跟着说话的节奏起伏而不是忽闪。 */
    private fun bump(rms: Float) {
        if (phase != Phase.Running && phase != Phase.Ending) return
        // 正常说话的均方根音量大约在 0.02~0.2，放大到 0..1。
        level = maxOf(level * 0.6f, minOf(1f, rms * 6f))

        levelDecay?.cancel()
        levelDecay = scope.launch {
            delay(350)
            level = 0f
        }
    }

    /** 正常结束和页面被销毁都会走到这里，只存一次。 */
    private fun saveRecord() {
        if (recordSaved || (translatedStream.isEmpty && sourceStream.isEmpty)) return
        recordSaved = true
        app.history.add(
            SessionRecord(
                startedAt = startedAtWallClock,
                durationSeconds = elapsedSeconds(),
                mode = SessionMode.LISTEN,
                turns = listOf(
                    SessionRecord.Turn(
                        speaker = null,
                        source = sourceStream.fullText,
                        translation = translatedStream.fullText,
                        language = language,
                    )
                ),
            )
        )
    }

    // endregion
}
