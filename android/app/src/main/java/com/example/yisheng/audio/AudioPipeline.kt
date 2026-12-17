package com.example.yisheng.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import com.example.yisheng.core.HalfRateDecimator
import com.example.yisheng.core.Pcm16
import com.example.yisheng.core.PcmChunker
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

sealed class AudioFailure(detail: String? = null) : Exception(detail) {
    /** 没有可用的麦克风，或系统不给录音。 */
    class NoInput : AudioFailure()

    /** 录音或播放启动失败（通常是别的 App 占着麦克风）。 */
    class Engine(detail: String) : AudioFailure(detail)
}

/**
 * 录音与播放。
 *
 * 录音：麦克风 →（可选的系统回声消除）→ 24kHz PCM16 → 每 200ms 交给 [onChunk]。
 * 播放：把翻译服务发回的 PCM16 排队写进系统的播放缓冲。
 *
 * 除 [onChunk] 外，所有方法和回调都在主线程上。
 */
class AudioPipeline(context: Context) {
    /** 每凑满 200ms 的录音回调一次。**在录音线程上调用**，不要在里面碰界面状态。 */
    @Volatile
    var onChunk: ((ByteArray) -> Unit)? = null

    /** 有设备接入或拔出（耳机、蓝牙）。由调用方决定是否重启。 */
    var onDevicesChanged: (() -> Unit)? = null

    /** 被来电等打断（true）或打断结束（false）。 */
    var onInterruption: ((Boolean) -> Unit)? = null

    /** 关闭后丢弃录到的音频，但录音保持运行（对话模式下没人说话时使用）。 */
    @Volatile
    var captureEnabled = true

    /** 关闭后不播放译音（“仅字幕”）。 */
    var playbackEnabled = true
        set(value) {
            field = value
            if (!value) stopPlayback()
        }

    var isRunning = false
        private set

    private val manager = context.getSystemService(AudioManager::class.java)
    private val main = Handler(Looper.getMainLooper())

    private var recorder: Recorder? = null
    private var player: Player? = null
    private var callMode = false
    private var focusRequest: AudioFocusRequest? = null

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            onDevicesChanged?.invoke()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            onDevicesChanged?.invoke()
        }
    }

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                // 永久失去焦点（例如用户去别的 App 放音乐）：系统已经把我们移出焦点栈，
                // 之后不会再发 GAIN。必须忘掉这次申请，下次开始时重新申请，否则会在没有焦点的情况下录放音，
                // 之后的焦点变化也收不到。
                abandonFocus()
                onInterruption?.invoke(true)
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> onInterruption?.invoke(true)
            AudioManager.AUDIOFOCUS_GAIN -> onInterruption?.invoke(false)
        }
    }

    init {
        manager.registerAudioDeviceCallback(deviceCallback, main)
    }

    // region 启停

    /** 按给定线路启动录放音。已在运行时先停掉再按新线路启动。 */
    @Throws(AudioFailure::class)
    fun start(route: AudioRoute) {
        stop()
        requestFocus(route.callMode)
        applySystemRouting(route)

        try {
            val track = createTrack(route)
            val record = try {
                createRecord(route)
            } catch (failure: AudioFailure) {
                // 录音没起来：刚建好的播放对象还没人接手，要在这里释放。
                track.release()
                throw failure
            }
            player = Player(track).also { it.start() }
            recorder = Recorder(record.first, record.second).also { it.start() }
        } catch (failure: AudioFailure) {
            stop()
            resetSystemRouting()
            // 没能开始录放音就把焦点还回去，不要让别的 App 的声音一直被压着。
            abandonFocus()
            throw failure
        }
        isRunning = true
    }

    fun stop() {
        isRunning = false
        recorder?.shutdown()
        recorder = null
        player?.shutdown()
        player = null
        resetSystemRouting()
    }

    /** 传译页面结束时调用：停止录放音并归还系统资源。之后这个对象不能再用。 */
    fun shutdown() {
        stop()
        manager.unregisterAudioDeviceCallback(deviceCallback)
        abandonFocus()
    }

    // endregion

    // region 播放

    /** 播放一段 24kHz PCM16 译音。 */
    fun play(pcm: ByteArray) {
        if (!isRunning || !playbackEnabled || pcm.isEmpty()) return
        player?.enqueue(pcm)
    }

    /** 立刻停掉还没播完的译音（用户开始说话、关闭译音时）。 */
    fun stopPlayback() {
        player?.flush()
    }

    /** 译音是否还在播放（含系统缓冲的延迟）。对话模式据此决定什么时候开麦。 */
    val isPlaying: Boolean get() = player?.isPlaying == true

    // endregion

    // region 系统音频状态

    private fun requestFocus(callMode: Boolean) {
        if (focusRequest != null) return
        val attributes = AudioAttributes.Builder()
            .setUsage(if (callMode) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attributes)
            .setOnAudioFocusChangeListener(focusListener, main)
            .build()
        manager.requestAudioFocus(request)
        focusRequest = request
    }

    private fun abandonFocus() {
        focusRequest?.let(manager::abandonAudioFocusRequest)
        focusRequest = null
    }

    private fun applySystemRouting(route: AudioRoute) {
        callMode = route.callMode
        if (!route.callMode) return

        manager.mode = AudioManager.MODE_IN_COMMUNICATION
        val wantsSpeaker = route.outputPort == null || route.outputPort.kind == AudioPort.Kind.SPEAKER
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val target = manager.availableCommunicationDevices.firstOrNull { device ->
                if (wantsSpeaker) {
                    device.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                } else {
                    (device.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || device.type == AudioDeviceInfo.TYPE_BLE_HEADSET) &&
                        (route.input == null || device.address == route.input.address)
                }
            }
            target?.let(manager::setCommunicationDevice)
        } else {
            @Suppress("DEPRECATION")
            manager.isSpeakerphoneOn = wantsSpeaker
        }
    }

    private fun resetSystemRouting() {
        if (!callMode) return
        callMode = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            manager.clearCommunicationDevice()
        } else {
            @Suppress("DEPRECATION")
            manager.isSpeakerphoneOn = false
        }
        manager.mode = AudioManager.MODE_NORMAL
    }

    // endregion

    // region 创建录音和播放

    /** 返回录音对象和它实际使用的采样率。 */
    @SuppressLint("MissingPermission") // 调用方在开始传译前已经确认过麦克风权限。
    private fun createRecord(route: AudioRoute): Pair<AudioRecord, Int> {
        // 通话模式用“语音通话”音源，系统会在这一路上做回声消除和降噪；
        // 戴耳机时没有回声问题，用“语音识别”音源，拿到的是处理最少、最干净的声音。
        val source = if (route.callMode) MediaRecorder.AudioSource.VOICE_COMMUNICATION
        else MediaRecorder.AudioSource.VOICE_RECOGNITION

        // 优先直接以 24kHz 录；个别设备不支持时改录 48kHz 再减半。
        for (rate in intArrayOf(Pcm16.SAMPLE_RATE, Pcm16.SAMPLE_RATE * 2)) {
            val minimum = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (minimum <= 0) continue
            val record = try {
                AudioRecord.Builder()
                    .setAudioSource(source)
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(rate)
                            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                            .build()
                    )
                    // 至少能装下 400ms，录音线程偶尔被耽搁也不会丢数据。
                    .setBufferSizeInBytes(maxOf(minimum, rate * 2 * 2 / 5))
                    .build()
            } catch (_: UnsupportedOperationException) {
                continue
            } catch (_: SecurityException) {
                throw AudioFailure.NoInput()
            }
            if (record.state != AudioRecord.STATE_INITIALIZED) {
                record.release()
                continue
            }

            route.input?.let(record::setPreferredDevice)
            val started = runCatching { record.startRecording() }.isSuccess
            if (!started || record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                // 别的 App 占着麦克风时会走到这里；不释放的话这个对象会一直占着录音资源。
                record.release()
                throw AudioFailure.Engine("recording did not start")
            }
            return record to rate
        }
        throw AudioFailure.NoInput()
    }

    private fun createTrack(route: AudioRoute): AudioTrack {
        val minimum = AudioTrack.getMinBufferSize(
            Pcm16.SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        val track = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(
                            if (route.callMode) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_MEDIA
                        )
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(Pcm16.SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                // 半秒的缓冲，抹平网络抖动造成的断续。
                .setBufferSizeInBytes(maxOf(minimum, Pcm16.SAMPLE_RATE))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        } catch (error: UnsupportedOperationException) {
            throw AudioFailure.Engine(error.message ?: "playback unavailable")
        }
        if (track.state != AudioTrack.STATE_INITIALIZED) {
            track.release()
            throw AudioFailure.Engine("playback did not initialize")
        }
        // 通话模式下输出由系统的通话线路决定；其余情况直接指定设备（高音质的蓝牙或有线耳机）。
        if (!route.callMode) route.output?.let(track::setPreferredDevice)
        track.play()
        return track
    }

    // endregion

    /** 录音线程：读麦克风，切成 200ms 的块。 */
    private inner class Recorder(private val record: AudioRecord, private val rate: Int) : Thread("yisheng-record") {
        @Volatile
        private var running = true
        private val echoCanceler = if (callMode && AcousticEchoCanceler.isAvailable()) {
            runCatching { AcousticEchoCanceler.create(record.audioSessionId)?.apply { enabled = true } }.getOrNull()
        } else null
        private val noiseSuppressor = if (callMode && NoiseSuppressor.isAvailable()) {
            runCatching { NoiseSuppressor.create(record.audioSessionId)?.apply { enabled = true } }.getOrNull()
        } else null

        override fun run() {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            val buffer = ShortArray(rate / 50) // 20ms
            val halved = ShortArray(buffer.size / 2 + 1)
            val chunker = PcmChunker()
            // 48kHz 录音时先低通滤波再隔一取一；滤波器带状态，整条录音共用一个。
            val decimator = if (rate != Pcm16.SAMPLE_RATE) HalfRateDecimator() else null

            while (running) {
                val read = record.read(buffer, 0, buffer.size)
                if (read < 0) break
                if (read == 0) continue
                if (!captureEnabled) {
                    // 关闭采集时清掉攒了一半的块，下次开口不会带上之前的残音。
                    chunker.reset()
                    continue
                }
                val bytes = if (decimator != null) Pcm16.bytes(halved, decimator.process(buffer, read, halved))
                else Pcm16.bytes(buffer, read)
                for (chunk in chunker.append(bytes)) {
                    onChunk?.invoke(chunk)
                }
            }
        }

        fun shutdown() {
            running = false
            runCatching { record.stop() }
            // 等录音线程退出后再释放，避免它正读到一半。
            runCatching { join(500) }
            echoCanceler?.release()
            noiseSuppressor?.release()
            record.release()
        }
    }

    /** 播放线程：把排队的译音写进系统缓冲（写入会阻塞到有空位为止）。 */
    private inner class Player(private val track: AudioTrack) : Thread("yisheng-play") {
        @Volatile
        private var running = true
        private val queue = LinkedBlockingQueue<ByteArray>()

        /**
         * 每次 [flush] 加一。播放线程取出一块之后、写进系统之前要核对它：
         * 否则刚取出还没写的那一块会在“停止播放”之后照样放出来，对话模式下还会被麦克风录进去。
         */
        @Volatile
        private var generation = 0

        /**
         * 本轮（上次 [flush] 以来）写进系统的帧数。和 [generation] 一起由 [lock] 保护：
         * 冲掉之前写进去、冲掉之后才来记账的那一段不能算数，否则会一直以为还有没播完的。
         */
        private val lock = Any()
        private var framesWritten = 0L

        /** 上次 [flush] 后播放头的位置。按理会清零，但不依赖这一点。 */
        @Volatile
        private var headBase = 0L

        /** 最近一次看到还有没播完的音频的时刻（elapsedRealtime 毫秒）。只在主线程上用。 */
        private var lastBusyAt = 0L

        override fun run() {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            while (running) {
                val taken = generation
                val pcm = queue.poll(100, TimeUnit.MILLISECONDS) ?: continue
                // 分成 20ms 的小段写，每段前都核对一次：被冲掉时最多多出 20ms。
                var offset = 0
                while (running && offset < pcm.size && taken == generation) {
                    val length = minOf(WRITE_SLICE_BYTES, pcm.size - offset)
                    val written = track.write(pcm, offset, length)
                    if (written <= 0) break
                    synchronized(lock) {
                        if (taken == generation) framesWritten += written / 2
                    }
                    offset += written
                }
            }
        }

        /**
         * 还有没播完的译音：队列里有，或者写进系统的帧数多于播放头走过的帧数。
         * 按实际播放进度判断，不按入队时间估算：系统缓冲攒够才开始播、中途断流，估算都会偏早。
         * 播放头到头之后再多算 [PLAYBACK_TAIL_MS]，留给硬件输出的延迟。
         */
        val isPlaying: Boolean
            get() {
                val now = SystemClock.elapsedRealtime()
                if (queue.isNotEmpty() || unplayedFrames() > 0) lastBusyAt = now
                return now - lastBusyAt < PLAYBACK_TAIL_MS
            }

        private fun unplayedFrames(): Long {
            val written = synchronized(lock) { framesWritten }
            val played = (head() ?: return 0) - headBase
            return written - played
        }

        /** 播放头：32 位无符号帧数，按 24kHz 要两天多才回绕一次。 */
        private fun head(): Long? =
            runCatching { track.playbackHeadPosition.toLong() and 0xFFFFFFFFL }.getOrNull()

        fun enqueue(pcm: ByteArray) {
            queue.offer(pcm)
            lastBusyAt = SystemClock.elapsedRealtime()
        }

        fun flush() {
            synchronized(lock) {
                // 先清队列再换代：播放线程换代之后取到的只能是之后新排的音频。
                queue.clear()
                generation += 1
                framesWritten = 0
            }
            lastBusyAt = 0L
            runCatching {
                track.pause()
                track.flush()
                track.play()
            }
            headBase = head() ?: 0
        }

        fun shutdown() {
            running = false
            queue.clear()
            runCatching { track.pause() }
            runCatching { track.flush() }
            runCatching { join(500) }
            track.release()
        }
    }

    private companion object {
        /** 20ms 的 24kHz PCM16。 */
        const val WRITE_SLICE_BYTES = Pcm16.SAMPLE_RATE / 50 * 2

        /** 播放头走完之后，声音从扬声器出来还要一点时间。 */
        const val PLAYBACK_TAIL_MS = 300L
    }
}
