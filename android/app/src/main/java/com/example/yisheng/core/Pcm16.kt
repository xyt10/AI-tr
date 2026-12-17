package com.example.yisheng.core

import kotlin.math.sqrt

/** 翻译接口使用的音频格式：24kHz、单声道、16 位小端 PCM。 */
object Pcm16 {
    const val SAMPLE_RATE = 24_000

    /** 文档示例使用的上行块大小：200ms。 */
    const val BYTES_PER_CHUNK = SAMPLE_RATE / 5 * 2

    /** 采样数组 → 小端字节。只转换前 [count] 个采样。 */
    fun bytes(samples: ShortArray, count: Int = samples.size): ByteArray {
        val out = ByteArray(count * 2)
        for (i in 0 until count) {
            val value = samples[i].toInt()
            out[i * 2] = (value and 0xFF).toByte()
            out[i * 2 + 1] = ((value shr 8) and 0xFF).toByte()
        }
        return out
    }

    /** 均方根音量，范围 0..1，用于驱动界面上的声音动效。结尾的半个采样被忽略。 */
    fun level(pcm: ByteArray): Float {
        val count = pcm.size / 2
        if (count == 0) return 0f
        var sum = 0.0
        for (i in 0 until count) {
            val sample = (pcm[i * 2].toInt() and 0xFF) or (pcm[i * 2 + 1].toInt() shl 8)
            val value = sample.toShort() / 32767.0
            sum += value * value
        }
        return sqrt(sum / count).toFloat()
    }

    fun durationSeconds(pcm: ByteArray): Double = (pcm.size / 2).toDouble() / SAMPLE_RATE
}

/**
 * 48kHz → 24kHz 的降采样器：先用低通滤波器滤掉 11kHz 以上的成分，再隔一个采样取一个。
 *
 * 不滤波直接取平均的话，12kHz 以上的声音（齿音、电子噪声）会折叠成可听频段里的杂音。
 * 滤波器带状态，同一条录音要一直用同一个实例。不是线程安全的。
 */
class HalfRateDecimator {
    /** 最近 [TAPS] 个输入采样，最新的在末尾。 */
    private val window = FloatArray(TAPS.size)
    /** 下一个输入采样是否要产生一个输出（输入是奇数长度时，跨调用接上节奏）。 */
    private var emitNext = true

    /** 处理 [input] 的前 [count] 个采样，写入 [out]，返回写入的采样数（约为 count / 2）。 */
    fun process(input: ShortArray, count: Int, out: ShortArray): Int {
        var written = 0
        for (i in 0 until count) {
            System.arraycopy(window, 1, window, 0, window.size - 1)
            window[window.size - 1] = input[i].toFloat()
            if (emitNext) {
                var sum = 0f
                for (k in TAPS.indices) sum += TAPS[k] * window[k]
                out[written++] = sum.coerceIn(Short.MIN_VALUE.toFloat(), Short.MAX_VALUE.toFloat()).toInt().toShort()
            }
            emitNext = !emitNext
        }
        return written
    }

    private companion object {
        /** 31 阶、汉明窗的 sinc 低通，截止频率 11kHz（采样率 48kHz），系数之和为 1。 */
        val TAPS: FloatArray = run {
            val count = 31
            val middle = (count - 1) / 2.0
            val cutoff = 11_000.0 / 48_000.0
            val raw = DoubleArray(count) { n ->
                val x = n - middle
                val sinc = if (x == 0.0) 2 * cutoff else kotlin.math.sin(2 * Math.PI * cutoff * x) / (Math.PI * x)
                val hamming = 0.54 - 0.46 * kotlin.math.cos(2 * Math.PI * n / (count - 1))
                sinc * hamming
            }
            val total = raw.sum()
            FloatArray(count) { (raw[it] / total).toFloat() }
        }
    }
}

/** 把麦克风给出的任意长度的 PCM 攒成固定 200ms 的块。不是线程安全的。 */
class PcmChunker(private val chunkBytes: Int = Pcm16.BYTES_PER_CHUNK) {
    private var buffer = ByteArray(chunkBytes)
    private var filled = 0

    /** 追加数据，返回已凑满的块（可能为空）。 */
    fun append(data: ByteArray, length: Int = data.size): List<ByteArray> {
        var chunks: MutableList<ByteArray>? = null
        var offset = 0
        while (offset < length) {
            val take = minOf(chunkBytes - filled, length - offset)
            System.arraycopy(data, offset, buffer, filled, take)
            filled += take
            offset += take
            if (filled == chunkBytes) {
                (chunks ?: mutableListOf<ByteArray>().also { chunks = it }).add(buffer)
                buffer = ByteArray(chunkBytes)
                filled = 0
            }
        }
        return chunks ?: emptyList()
    }

    /** 丢掉攒了一半的块。 */
    fun reset() {
        filled = 0
    }
}
