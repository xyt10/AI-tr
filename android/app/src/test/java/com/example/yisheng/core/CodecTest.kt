package com.example.yisheng.core

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class CodecTest {
    @Test
    fun `上行事件编码成约定的 JSON`() {
        val pcm = byteArrayOf(1, 2, 3, 4)
        val append = JSONObject(ClientEvents.appendAudio(pcm))
        assertEquals("session.input_audio_buffer.append", append.getString("type"))
        assertArrayEquals(pcm, Base64.getDecoder().decode(append.getString("audio")))

        val update = JSONObject(ClientEvents.sessionUpdate("""{"model":"x","audio":{"output":{"language":"zh"}}}"""))
        assertEquals("session.update", update.getString("type"))
        assertEquals("zh", update.getJSONObject("session").getJSONObject("audio").getJSONObject("output").getString("language"))

        assertEquals("session.close", JSONObject(ClientEvents.CLOSE).getString("type"))
    }

    @Test
    fun `下行事件按类型解析`() {
        assertEquals(ServerEvent.SessionCreated, ServerEvent.decode("""{"type":"session.created"}"""))
        assertEquals(ServerEvent.SessionClosed, ServerEvent.decode("""{"type":"session.closed"}"""))
        assertEquals(
            ServerEvent.OutputTranscript("你好"),
            ServerEvent.decode("""{"type":"session.output_transcript.delta","delta":"你好"}"""),
        )
        assertEquals(
            ServerEvent.InputTranscript("hello"),
            ServerEvent.decode("""{"type":"session.input_transcript.delta","delta":"hello"}"""),
        )

        val audio = ServerEvent.decode("""{"type":"session.output_audio.delta","delta":"AQIDBA=="}""")
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), (audio as ServerEvent.OutputAudio).pcm)

        assertEquals(
            ServerEvent.Error("quota_exceeded", "用完了"),
            ServerEvent.decode("""{"type":"error","error":{"code":"quota_exceeded","message":"用完了"}}"""),
        )
        assertEquals(ServerEvent.Unknown("something.new"), ServerEvent.decode("""{"type":"something.new"}"""))
    }

    @Test
    fun `残缺或非法的下行事件被忽略`() {
        assertNull(ServerEvent.decode("not json"))
        assertNull(ServerEvent.decode("""{"delta":"没有类型"}"""))
        assertNull(ServerEvent.decode("""{"type":"session.output_transcript.delta"}"""))
        assertNull(ServerEvent.decode("""{"type":"session.output_transcript.delta","delta":null}"""))
        assertNull(ServerEvent.decode("""{"type":"session.output_audio.delta","delta":"不是 base64 !!"}"""))
    }

    @Test
    fun `切块器把零散的录音攒成固定大小的块`() {
        val chunker = PcmChunker(chunkBytes = 10)
        assertTrue(chunker.append(ByteArray(4) { 1 }).isEmpty())
        val chunks = chunker.append(ByteArray(19) { 2 })
        assertEquals(2, chunks.size)
        assertArrayEquals(byteArrayOf(1, 1, 1, 1, 2, 2, 2, 2, 2, 2), chunks[0])
        assertEquals(10, chunks[1].size)
        // 还剩 3 个字节没凑满；重置后从头再攒。
        chunker.reset()
        assertEquals(1, chunker.append(ByteArray(10) { 3 }).size)
    }

    @Test
    fun `音量和采样转换`() {
        assertEquals(0f, Pcm16.level(ByteArray(0)), 0f)
        assertEquals(0f, Pcm16.level(ByteArray(200)), 0f)
        // 满幅方波的均方根是 1。
        val loud = Pcm16.bytes(ShortArray(100) { if (it % 2 == 0) Short.MAX_VALUE else (-Short.MAX_VALUE).toShort() })
        assertEquals(1f, Pcm16.level(loud), 0.001f)

        // 小端：0x0102 → 02 01。
        assertArrayEquals(byteArrayOf(0x02, 0x01), Pcm16.bytes(shortArrayOf(0x0102)))

        val out = ShortArray(2)
        assertEquals(2, Pcm16.halve(shortArrayOf(10, 20, -30, -50, 99), 5, out))
        assertArrayEquals(shortArrayOf(15, -40), out)
    }

    @Test
    fun `语言代码和后端一致`() {
        assertEquals(
            listOf("zh", "en", "ja", "ko", "es", "pt", "fr", "de", "ru", "it", "hi", "id", "vi"),
            OutputLanguage.entries.map { it.code },
        )
        assertEquals(OutputLanguage.JAPANESE, OutputLanguage.fromCode("ja"))
        assertNull(OutputLanguage.fromCode("xx"))
    }
}

class TranscriptStreamTest {
    @Test
    fun `句末标点处换行，太短的句子不单独成行`() {
        val stream = TranscriptStream()
        stream.append("好的。", 0.0)
        stream.append("我们现在开始今天的会议，请大家就座。", 0.1)
        stream.append("第一项", 0.2)

        val lines = stream.lines
        assertEquals(2, lines.size)
        assertEquals("好的。我们现在开始今天的会议，请大家就座。", lines[0].text)
        assertTrue(lines[0].isFinal)
        assertEquals("第一项", lines[1].text)
        assertTrue(!lines[1].isFinal)
    }

    @Test
    fun `停顿较久后另起一行`() {
        val stream = TranscriptStream()
        stream.append("Hello", 0.0)
        stream.append(" there", 1.0)
        stream.append(" Next thought", 5.0)
        assertEquals(listOf("Hello there", "Next thought"), stream.lines.map { it.text })
    }

    @Test
    fun `一行太长时在最近的断句处断开`() {
        val words = "one two three four five six seven eight nine ten eleven twelve".split(" ")
        val stream = TranscriptStream(maximumLineLength = 40)
        // 文字是一小段一小段到达的：超长的那一刻，在最近的空格处断开。
        words.forEachIndexed { index, word -> stream.append(if (index == 0) word else " $word", 0.0) }

        val lines = stream.lines
        assertEquals(2, lines.size)
        assertTrue(lines[0].isFinal)
        assertTrue("第一行有 ${lines[0].text.length} 个字符", lines[0].text.length <= 40)
        assertEquals(words, lines.flatMap { it.text.trim().split(" ") })
    }

    @Test
    fun `结束时收尾，空白不留行`() {
        val stream = TranscriptStream()
        assertTrue(stream.isEmpty)
        stream.append("   ", 0.0)
        assertTrue(stream.lines.isEmpty())
        stream.append("最后一句 ", 0.1)
        stream.finish()
        assertEquals("最后一句", stream.fullText)
        assertTrue(stream.lines.single().isFinal)
    }
}
