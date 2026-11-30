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

    /**
     * 48kHz → 24kHz：相邻两个采样取平均。
     * 个别设备不支持直接以 24kHz 录音时用它。返回写入 [out] 的采样数。
     */
    fun halve(input: ShortArray, count: Int, out: ShortArray): Int {
        val pairs = count / 2
        for (i in 0 until pairs) {
            out[i] = ((input[i * 2] + input[i * 2 + 1]) / 2).toShort()
        }
        return pairs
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
