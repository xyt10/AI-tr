package com.example.yisheng.core

data class TranscriptLine(
    val id: Long,
    val text: String,
    /** 已收尾的行不会再变化。 */
    val isFinal: Boolean = false,
)

/**
 * 把一路增量文本（原文或译文）切成适合阅读的行。
 *
 * 翻译接口只给连续的文本增量，没有“这一句结束了”的标记，而且原文和译文各自到达、
 * 无法可靠地一一配对，所以两路文本分别用一个 `TranscriptStream` 独立分行：
 * 遇到句末标点、较长停顿或行太长时换行。
 */
class TranscriptStream(
    /** 停顿超过这个时长，下一段文字另起一行。 */
    private val pauseThresholdSeconds: Double = 2.5,
    /** 行短于这个长度时，即使遇到句末标点也不换行，避免“好的。”这种碎行。 */
    private val minimumLineLength: Int = 18,
    /** 超过这个长度时在最近的断句处强制换行。 */
    private val maximumLineLength: Int = 140,
) {
    private val current = mutableListOf<TranscriptLine>()
    private var lastActivity: Double? = null
    private var nextId = 0L

    /** 当前所有行的快照。 */
    val lines: List<TranscriptLine> get() = current.toList()

    val isEmpty: Boolean get() = current.all { it.text.isEmpty() }

    val fullText: String get() = current.map { it.text }.filter { it.isNotEmpty() }.joinToString("\n")

    /** @param timeSeconds 单调时钟的秒数，只用来判断停顿。 */
    fun append(delta: String, timeSeconds: Double) {
        if (delta.isEmpty()) return

        lastActivity?.let { if (timeSeconds - it > pauseThresholdSeconds) finishCurrentLine() }
        lastActivity = timeSeconds

        val last = current.lastOrNull()
        if (last == null || last.isFinal) {
            // 新行不以空白开头。
            val trimmed = delta.trimStart()
            if (trimmed.isEmpty()) return
            current.add(TranscriptLine(nextId++, trimmed))
        } else {
            current[current.lastIndex] = last.copy(text = last.text + delta)
        }
        breakIfNeeded()
    }

    /** 会话结束时调用，把最后一行标记为完成。 */
    fun finish() = finishCurrentLine()

    private fun finishCurrentLine() {
        val last = current.lastOrNull() ?: return
        if (last.isFinal) return
        val text = last.text.trim()
        if (text.isEmpty()) {
            current.removeAt(current.lastIndex)
        } else {
            current[current.lastIndex] = last.copy(text = text, isFinal = true)
        }
    }

    private fun breakIfNeeded() {
        val last = current.lastOrNull() ?: return
        val text = last.text

        val lastVisible = text.lastOrNull { !it.isWhitespace() }
        if (text.length >= minimumLineLength && lastVisible != null && lastVisible in SENTENCE_ENDERS) {
            finishCurrentLine()
            return
        }

        if (text.length <= maximumLineLength) return
        // 太长了：优先在标点或空格处断开，剩余部分留给下一行。
        val cut = text.indexOfLast { it in SOFT_BREAKS || it in SENTENCE_ENDERS }
        if (cut < minimumLineLength) {
            finishCurrentLine()
            return
        }
        val head = text.substring(0, cut + 1)
        val tail = text.substring(cut + 1).trimStart()
        current[current.lastIndex] = last.copy(text = head)
        finishCurrentLine()
        if (tail.isNotEmpty()) {
            current.add(TranscriptLine(nextId++, tail))
        }
    }

    private companion object {
        val SENTENCE_ENDERS = setOf('。', '！', '？', '.', '!', '?', '…')
        val SOFT_BREAKS = setOf('，', '、', '；', ',', ';', ' ')
    }
}
