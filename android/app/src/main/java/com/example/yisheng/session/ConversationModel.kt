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

/**
 * 对话模式：两个人轮流说话，各有一条翻译通道。
 *
 * 谁点了自己的麦克风按钮，录音就只送进“译成对方语言”的那条通道。
 * 这样外放的译音不会被另一条通道听到再翻回去，没人说话时也不产生费用。
 *
 * 外放时，上一位说话人的译音还没播完就点麦克风，会先排队（[pendingSide]），
 * 等译音放完再自动开麦：既不打断对方要听的内容，也不把它录进去。再点一次可以不等。
 * 只在主线程上使用。
 */
class ConversationModel(private val app: AppModel, context: Context) {
    enum class Side {
        ME, THEM;

        val other: Side get() = if (this == ME) THEM else ME
    }

    data class Turn(
        val id: String,
        val speaker: Side,
        val source: String = "",
        val translation: String = "",
    )

    enum class Phase { PREPARING, READY, ENDING, ENDED, MICROPHONE_DENIED }

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    var phase by mutableStateOf(Phase.PREPARING)
        private set
    var turns by mutableStateOf<List<Turn>>(emptyList())
        private set

    /** 当前正在说话的一方。 */
    var activeSide by mutableStateOf<Side?>(null)
        private set

    /** 点了麦克风、正在等上一段译音播完的一方。 */
    var pendingSide by mutableStateOf<Side?>(null)
        private set
    var errorMessage by mutableStateOf<UiText?>(null)
        private set
    var level by mutableFloatStateOf(0f)
        private set

    val myLanguage: OutputLanguage = app.settings.myLanguage
    val theirLanguage: OutputLanguage = app.settings.theirLanguage
    val audio = SessionAudio(appContext, app.settings)

    /** 以说话人为键：我说话时用的通道把内容译成对方的语言，反之亦然。 */
    private val channels: Map<Side, TranslationChannel> = mapOf(
        Side.ME to channel(theirLanguage),
        Side.THEM to channel(myLanguage),
    )

    /** 录音线程当前应该把录音交给哪条通道。 */
    @Volatile
    private var router: TranslationChannel? = null

    private var startedAtWallClock = System.currentTimeMillis()
    /** 有人在说话（录音送进翻译）的累计时长：和收听模式一样，只记真正在传译的时间。 */
    private var speakingMillis = 0L
    private var speakingSince: Long? = null
    private var levelDecay: Job? = null
    private var disposed = false

    /** 登记到 [AppModel.activeSession] 的函数；用同一个对象，注销时才认得出是自己。 */
    private val ender: () -> Unit = { dispose() }

    /** 正在进行的这一轮发言，以及说话期间先攒着的译音。 */
    private var activeTurnId: String? = null
    private val heldAudio = mutableListOf<ByteArray>()
    private var recordSaved = false

    /** 还没收尾的那几轮：谁说的，以及最近一次有动静（开口、说完、收到原文/译文/译音）的时刻。 */
    private class LiveTurn(val side: Side, var lastActivity: Long)

    private val liveTurns = mutableMapOf<String, LiveTurn>()
    private val statuses = mutableMapOf<Side, TranslationChannel.Status>()
    private var waiting: Job? = null

    init {
        audio.pipeline.playbackEnabled = app.settings.playVoice
        wire()
        app.activeSession = ender
    }

    private fun channel(language: OutputLanguage) =
        TranslationChannel(language, app.connector, app.api, scope) { app.settings.routePreference }

    /** 某一方看得懂的语言。 */
    fun language(side: Side): OutputLanguage = if (side == Side.ME) myLanguage else theirLanguage

    // region 控制

    /** 页面拿到麦克风权限的结果后调用。 */
    fun start(microphoneGranted: Boolean) {
        if (phase != Phase.PREPARING) return
        if (!microphoneGranted) {
            phase = Phase.MICROPHONE_DENIED
            return
        }
        startedAtWallClock = System.currentTimeMillis()
        try {
            startAudio()
        } catch (failure: AudioFailure) {
            errorMessage = ErrorText.of(failure)
        }
        phase = Phase.READY
    }

    /** 点击某一方的麦克风：开始说 / 说完了 / 排队时点第二下，不等了。 */
    fun toggle(side: Side) {
        if (phase != Phase.READY) return
        if (pendingSide == side) {
            cancelWait()
            begin(side, interruptPlayback = true)
            return
        }
        if (activeSide == side) {
            deactivate()
            return
        }
        cancelWait()
        // 说话人没点停止、对方直接点了自己的麦克风：先结束上一轮，它攒下的译音这时开始播。
        deactivate()

        if (mustWait()) {
            queue(side)
        } else {
            begin(side, interruptPlayback = !audio.outputIsPrivate)
        }
    }

    /**
     * 外放且译音还没放完（或还在路上）时要等：这时开麦，要么得掐掉对方正在听的译音，
     * 要么译音会被麦克风录进去。戴耳机时译音只有自己听得到，不用等。
     */
    private fun mustWait(): Boolean {
        val pipeline = audio.pipeline
        if (audio.outputIsPrivate || !pipeline.playbackEnabled || !pipeline.isRunning) return false
        return pipeline.isPlaying || awaitingVoice()
    }

    /**
     * 还可能有译音要来：所在通道正在第一次连接，或者连着且最近还有动静。
     * 不看“这一轮有没有收尾”：服务端收尾要等宽限期，断线重试更久，那时等下去也等不来声音。
     */
    private fun awaitingVoice(): Boolean {
        val now = SystemClock.elapsedRealtime()
        return liveTurns.values.any { turn ->
            when (statuses[turn.side]) {
                TranslationChannel.Status.Connecting -> true
                is TranslationChannel.Status.Live -> now - turn.lastActivity < QUIET_MILLIS
                else -> false
            }
        }
    }

    private fun touch(id: String?) {
        liveTurns[id ?: return]?.lastActivity = SystemClock.elapsedRealtime()
    }

    private fun queue(side: Side) {
        pendingSide = side
        waiting = scope.launch {
            val deadline = SystemClock.elapsedRealtime() + MAX_WAIT_MILLIS
            while (mustWait() && SystemClock.elapsedRealtime() < deadline) {
                delay(WAIT_POLL_MILLIS)
            }
            waiting = null
            pendingSide = null
            if (phase == Phase.READY) begin(side, interruptPlayback = true)
        }
    }

    private fun cancelWait() {
        waiting?.cancel()
        waiting = null
        pendingSide = null
    }

    private fun begin(side: Side, interruptPlayback: Boolean) {
        if (!audio.pipeline.isRunning) {
            try {
                startAudio()
            } catch (failure: AudioFailure) {
                errorMessage = ErrorText.of(failure)
                return
            }
        }

        errorMessage = null
        heldAudio.clear()
        // 外放时开口前停掉还没播完的译音，免得被麦克风录进去；戴耳机时让它接着播。
        if (interruptPlayback) audio.pipeline.stopPlayback()

        val turn = Turn(UUID.randomUUID().toString(), side)
        turns = turns + turn
        liveTurns[turn.id] = LiveTurn(side, SystemClock.elapsedRealtime())
        activeSide = side
        activeTurnId = turn.id
        speakingSince = SystemClock.elapsedRealtime()

        val channel = channels.getValue(side)
        channel.start(turn.id)
        router = channel
        audio.pipeline.captureEnabled = true
    }

    suspend fun end() {
        if (phase == Phase.ENDING || phase == Phase.ENDED) return
        cancelWait()
        deactivate()
        phase = Phase.ENDING
        channels.values.forEach { it.stopAndWait() }
        release()
        saveRecord()
        phase = Phase.ENDED
        unregister()
    }

    private fun unregister() {
        if (app.activeSession === ender) app.activeSession = null
    }

    /** 页面被销毁而没有走正常的结束流程时调用：立刻释放麦克风，并把已有的对话存进历史。 */
    fun dispose() {
        if (disposed) return
        disposed = true
        unregister()
        if (phase != Phase.ENDED) {
            cancelWait()
            deactivate()
            // 不能只 stop：收尾协程会随下面的 scope.cancel() 一起被取消，连接就断不掉了。
            channels.values.forEach { it.cancel() }
            release()
            saveRecord()
        }
        scope.cancel()
    }

    private fun release() {
        audio.shutdown()
        SessionService.stop(appContext)
        levelDecay?.cancel()
        level = 0f
    }

    // endregion

    // region 内部

    private fun deactivate() {
        val side = activeSide ?: return
        touch(activeTurnId)
        audio.pipeline.captureEnabled = false
        router = null
        channels[side]?.stop()
        activeSide = null
        activeTurnId = null
        level = 0f
        speakingSince?.let { speakingMillis += SystemClock.elapsedRealtime() - it }
        speakingSince = null

        // 说完了：把说话期间攒下的译音放给对方听，后续到达的部分会接着播。
        heldAudio.forEach(audio.pipeline::play)
        heldAudio.clear()
    }

    private fun startAudio() {
        audio.pipeline.captureEnabled = activeSide != null
        audio.start()
        SessionService.start(appContext)
    }

    private fun wire() {
        audio.shouldRun = { phase == Phase.READY }
        audio.onRestartFailed = { failure ->
            cancelWait()
            deactivate()
            errorMessage = ErrorText.of(failure)
        }
        // 这个回调跑在录音线程上：只做线程安全的事，界面状态切回主线程再改。
        audio.pipeline.onChunk = { pcm ->
            router?.sendAudio(pcm)
            val rms = Pcm16.level(pcm)
            scope.launch { bump(rms) }
        }
        audio.pipeline.onInterruption = { began ->
            // 来电时停止当前发言；打断结束后由用户再点一次麦克风继续。
            if (began) {
                cancelWait()
                deactivate()
                audio.stop()
            }
        }

        for ((side, channel) in channels) {
            channel.onStatus = { status ->
                statuses[side] = status
                if (status is TranslationChannel.Status.Failed) {
                    if (activeSide == side) deactivate()
                    errorMessage = ErrorText.of(status.failure)
                }
            }
            channel.onEvent = ::handle
        }
    }

    private fun handle(event: TranslationChannel.Event) {
        touch(event.tag)
        when (event) {
            is TranslationChannel.Event.Source -> update(event.tag) { it.copy(source = it.source + event.delta) }
            is TranslationChannel.Event.Translated ->
                update(event.tag) { it.copy(translation = it.translation + event.delta) }
            is TranslationChannel.Event.Audio -> {
                // 字幕实时显示，译音等说话人说完再播：面对面时边说边放会互相干扰。
                if (event.tag == activeTurnId) {
                    heldAudio.add(event.pcm)
                } else if (activeSide == null || audio.outputIsPrivate) {
                    audio.pipeline.play(event.pcm)
                }
                // 其余情况是外放时有人跳过排队、新的一轮已经开始：上一轮迟到的译音只能丢弃。
            }
            is TranslationChannel.Event.Finished -> {
                liveTurns -= event.tag
                update(event.tag) { it.copy(source = it.source.trim(), translation = it.translation.trim()) }
                // 点了麦克风却什么都没说：不留空白气泡。
                turns = turns.filterNot { it.id == event.tag && it.source.isEmpty() && it.translation.isEmpty() }
            }
        }
    }

    private fun update(id: String, change: (Turn) -> Turn) {
        val index = turns.indexOfLast { it.id == id }
        if (index < 0) return
        turns = turns.toMutableList().also { it[index] = change(it[index]) }
    }

    private fun bump(rms: Float) {
        if (activeSide == null) return
        level = maxOf(level * 0.6f, minOf(1f, rms * 6f))

        levelDecay?.cancel()
        levelDecay = scope.launch {
            delay(350)
            level = 0f
        }
    }

    private fun saveRecord() {
        val saved = turns
            .filter { it.source.isNotEmpty() || it.translation.isNotEmpty() }
            .map { turn ->
                SessionRecord.Turn(
                    speaker = if (turn.speaker == Side.ME) SessionRecord.Speaker.ME else SessionRecord.Speaker.THEM,
                    source = turn.source,
                    translation = turn.translation,
                    language = language(turn.speaker.other),
                )
            }
        // 正常结束和页面被销毁都会走到这里，只存一次。
        if (saved.isEmpty() || recordSaved) return
        recordSaved = true
        app.history.add(
            SessionRecord(
                startedAt = startedAtWallClock,
                durationSeconds = speakingMillis / 1000.0,
                mode = SessionMode.CONVERSATION,
                turns = saved,
            )
        )
    }

    // endregion

    private companion object {
        /** 排队最多等这么久：译音再长也不能让人一直干等。 */
        const val MAX_WAIT_MILLIS = 10_000L
        const val WAIT_POLL_MILLIS = 100L

        /** 连着的通道这么久没有新的原文、译文或译音，就当这一轮的译音不会再来了。 */
        const val QUIET_MILLIS = 2_000L
    }
}
