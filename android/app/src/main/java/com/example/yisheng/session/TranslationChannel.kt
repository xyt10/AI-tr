package com.example.yisheng.session

import com.example.yisheng.core.ApiClient
import com.example.yisheng.core.ApiError
import com.example.yisheng.core.OutputLanguage
import com.example.yisheng.core.Route
import com.example.yisheng.core.RoutePreference
import com.example.yisheng.core.SessionEvent
import com.example.yisheng.core.TranslationConnection
import com.example.yisheng.core.TranslationConnector
import com.example.yisheng.core.TranslationError
import com.example.yisheng.core.TranslationSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 一个方向的翻译通道：把送进来的音频译成 [language]。
 *
 * 负责连接、断线重连、收尾，以及在连接建立前暂存音频。
 * 每次 [start] 对应一段连续的传译（收听模式的一次开始/继续，或对话模式的一轮发言），
 * 用 `tag` 区分——上一段的收尾还没结束时就可以开始下一段，事件不会串。
 *
 * 除 [sendAudio] 外都在主线程上使用；[scope] 必须运行在主线程。
 */
class TranslationChannel(
    val language: OutputLanguage,
    private val connector: TranslationConnector,
    private val api: ApiClient,
    private val scope: CoroutineScope,
    private val preference: () -> RoutePreference,
) {
    enum class Failure {
        QUOTA,
        SIGNED_OUT,
        UNAVAILABLE,
        NETWORK,

        /** 用户把线路固定为直连，但服务器没有开放直连。 */
        DIRECT_DISABLED,
    }

    sealed interface Status {
        data object Idle : Status
        data object Connecting : Status
        data class Live(val route: Route) : Status
        data object Reconnecting : Status
        data class Failed(val failure: Failure) : Status
    }

    sealed interface Event {
        val tag: String

        data class Source(override val tag: String, val delta: String) : Event
        data class Translated(override val tag: String, val delta: String) : Event
        class Audio(override val tag: String, val pcm: ByteArray) : Event

        /** 这一段彻底结束（译文和译音都已收完），之后不会再有带这个 tag 的事件。 */
        data class Finished(override val tag: String) : Event
    }

    var onStatus: ((Status) -> Unit)? = null
    var onEvent: ((Event) -> Unit)? = null

    var status: Status = Status.Idle
        private set(value) {
            if (field != value) {
                field = value
                onStatus?.invoke(value)
            }
        }

    /** 一段传译的运行状态。 */
    private class Run(val tag: String) {
        val gate = AudioGate()
        var stopRequested = false
        var session: TranslationSession? = null

        /** 正在用的连接和它接通的时刻，用于直连回报时长。 */
        var connection: TranslationConnection? = null
        var connectedAtNanos = 0L
    }

    private var latest: Run? = null

    /** 还在执行中的各段（收尾中的上一段和刚开始的下一段可能同时存在）。 */
    private val active = mutableSetOf<Run>()

    /** 各段按顺序执行：上一段收尾完成后，下一段才开始连接。 */
    private var chain: Job? = null

    /** 录音线程当前应该把数据交给谁。 */
    @Volatile
    private var target: AudioGate? = null

    // region 控制

    /** 开始一段传译。立即开始接收音频（连接建立前先暂存）。 */
    fun start(tag: String) {
        stop()
        val run = Run(tag)
        latest = run
        target = run.gate

        val previous = chain
        chain = scope.launch {
            previous?.join()
            execute(run)
        }
    }

    /** 结束当前这一段：不再接收新音频，等服务端把剩余的译文和译音发完。 */
    fun stop() {
        val run = latest ?: return
        if (run.stopRequested) return
        run.stopRequested = true
        if (target === run.gate) target = null
        finish(run)
    }

    suspend fun stopAndWait() {
        stop()
        chain?.join()
    }

    /**
     * 页面被销毁时调用：立刻断开所有连接，不等服务端收尾。
     *
     * 只调 [stop] 不够：它把收尾交给 [scope] 里的协程，而调用方紧接着就会取消 [scope]，
     * 主动断开那一步就永远执行不到，连接会一直开着（中转线路还会一直计时扣额度）。
     */
    fun cancel() {
        stop()
        target = null
        for (run in active.toList()) {
            run.stopRequested = true
            run.session?.cancel()
            reportUsage(run)
        }
    }

    /** 送入一块 PCM16 音频。可在任意线程调用。 */
    fun sendAudio(pcm: ByteArray) {
        target?.send(pcm)
    }

    // endregion

    // region 运行

    private fun finish(run: Run) {
        val session = run.session ?: return
        scope.launch { session.finish(FINISH_GRACE_MILLIS) }
    }

    private suspend fun execute(run: Run) {
        active += run
        try {
            executeLoop(run)
        } finally {
            active -= run
        }
    }

    private suspend fun executeLoop(run: Run) {
        var attempt = 0
        var failure: Failure? = null

        while (true) {
            // 还没连上用户就结束了，而且已经失败过：不再重试。
            if (run.stopRequested && attempt > 0) break
            status = if (attempt == 0) Status.Connecting else Status.Reconnecting

            try {
                val connection = connector.connect(language, preference())
                run.session = connection.session
                run.gate.attach(connection.session)
                status = Status.Live(connection.route)
                // 连接期间用户已经说完并结束：暂存的音频刚刚送出，现在直接收尾。
                if (run.stopRequested) finish(run)

                val startedAt = System.nanoTime()
                run.connection = connection
                run.connectedAtNanos = startedAt
                val closeError = pump(connection.session, run.tag)
                run.gate.detach()
                run.session = null
                reportUsage(run)
                // 连接稳定过一阵才把重试次数清零。不这样的话，“一连上就断”的连接
                // 会被当成每次都成功，于是每秒重连一次、永远不放弃。
                if (System.nanoTime() - startedAt >= STABLE_AFTER_NANOS) attempt = 0

                if (closeError == null) break
                failureFor(closeError)?.let { failure = it }
                if (failure != null || run.stopRequested) break
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                failureFor(error)?.let { failure = it }
                if (failure != null) break
            }

            attempt += 1
            if (attempt > MAX_RETRIES) {
                failure = Failure.NETWORK
                break
            }
            delay(1000L shl (attempt - 1))
        }

        run.gate.close()
        if (target === run.gate) target = null
        onEvent?.invoke(Event.Finished(run.tag))
        // 后面还排着新的一段时，状态交给它来更新。
        if (latest === run) {
            status = failure?.let(Status::Failed) ?: Status.Idle
        }
    }

    /** 转发会话事件，直到会话关闭。返回关闭原因（null 为正常收尾）。 */
    private suspend fun pump(session: TranslationSession, tag: String): TranslationError? {
        var closeError: TranslationError? = null
        session.events.collect { event ->
            when (event) {
                is SessionEvent.SourceText -> onEvent?.invoke(Event.Source(tag, event.delta))
                is SessionEvent.TranslatedText -> onEvent?.invoke(Event.Translated(tag, event.delta))
                is SessionEvent.Audio -> onEvent?.invoke(Event.Audio(tag, event.pcm))
                is SessionEvent.Closed -> closeError = event.error
            }
        }
        return closeError
    }

    /**
     * 直连时服务器看不到音频流，需要客户端回报时长来统计每日额度。每条连接只报一次。
     * 用独立的作用域发出：页面关掉、[scope] 被取消之后也要报上去。
     */
    private fun reportUsage(run: Run) {
        val connection = run.connection ?: return
        run.connection = null
        val mintId = connection.mintId ?: return
        val seconds = (System.nanoTime() - run.connectedAtNanos) / 1e9
        reporting.launch { runCatching { api.reportUsage(mintId, seconds) } }
    }

    // endregion

    companion object {
        private val reporting = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private const val MAX_RETRIES = 4
        private const val FINISH_GRACE_MILLIS = 3_000L
        private const val STABLE_AFTER_NANOS = 10_000_000_000L

        /** 重试也没用的错误返回对应的失败类型；值得重试的返回 null。 */
        fun failureFor(error: Throwable): Failure? = when (error) {
            is TranslationError.QuotaExceeded -> Failure.QUOTA
            is TranslationError.Unauthorized -> Failure.SIGNED_OUT
            is TranslationError.Server -> Failure.UNAVAILABLE
            is TranslationError -> null
            is ApiError -> when (error.code) {
                "quota_exceeded", "service_quota_exceeded" -> Failure.QUOTA
                "direct_disabled" -> Failure.DIRECT_DISABLED
                "session_expired", "not_signed_in", "unauthorized" -> Failure.SIGNED_OUT
                "openai_not_configured" -> Failure.UNAVAILABLE
                else -> null
            }
            else -> null
        }
    }
}

/** 录音线程与会话之间的闸口：会话没就绪时暂存音频，就绪后按顺序补发。线程安全。 */
internal class AudioGate {
    private var session: TranslationSession? = null
    private val pending = ArrayDeque<ByteArray>()
    private var closed = false

    @Synchronized
    fun send(pcm: ByteArray) {
        val current = session
        if (current != null) {
            current.sendAudio(pcm)
        } else if (!closed) {
            pending.addLast(pcm)
            // 最多暂存约 10 秒（50 块 × 200ms），超出时丢弃最早的。
            if (pending.size > CAPACITY) pending.removeFirst()
        }
    }

    @Synchronized
    fun attach(session: TranslationSession) {
        pending.forEach(session::sendAudio)
        pending.clear()
        this.session = session
    }

    @Synchronized
    fun detach() {
        session = null
    }

    @Synchronized
    fun close() {
        session = null
        pending.clear()
        closed = true
    }

    private companion object {
        const val CAPACITY = 50
    }
}
