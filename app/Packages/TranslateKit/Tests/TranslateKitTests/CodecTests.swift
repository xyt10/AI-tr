import Foundation
import Testing
@testable import TranslateKit

@Suite("协议事件编解码")
struct RealtimeEventsTests {
    private func json(_ text: String) throws -> [String: Any] {
        try #require(try JSONSerialization.jsonObject(with: Data(text.utf8)) as? [String: Any])
    }

    @Test func 音频事件按文档格式编码() throws {
        let pcm = Data([0x01, 0x02, 0x03, 0x04])
        let object = try json(ClientEvent.appendAudio(pcm).encoded())
        #expect(object["type"] as? String == "session.input_audio_buffer.append")
        #expect(object["audio"] as? String == pcm.base64EncodedString())
    }

    @Test func 会话配置原样嵌入() throws {
        let session = Data(#"{"model":"gpt-realtime-translate","audio":{"output":{"language":"zh"}}}"#.utf8)
        let object = try json(ClientEvent.sessionUpdate(sessionJSON: session).encoded())
        #expect(object["type"] as? String == "session.update")
        let audio = (object["session"] as? [String: Any])?["audio"] as? [String: Any]
        #expect((audio?["output"] as? [String: Any])?["language"] as? String == "zh")
    }

    @Test func 收尾事件() {
        #expect(ClientEvent.close.encoded() == #"{"type":"session.close"}"#)
    }

    @Test func 解码各类下行事件() {
        #expect(ServerEvent.decode(#"{"type":"session.created","session":{}}"#) == .sessionCreated)
        #expect(ServerEvent.decode(#"{"type":"session.output_transcript.delta","delta":"你好"}"#) == .outputTranscript("你好"))
        #expect(ServerEvent.decode(#"{"type":"session.input_transcript.delta","delta":"Hello"}"#) == .inputTranscript("Hello"))
        #expect(ServerEvent.decode(#"{"type":"session.closed"}"#) == .sessionClosed)
        #expect(ServerEvent.decode(#"{"type":"error","error":{"code":"quota_exceeded","message":"用完了"}}"#)
            == .error(code: "quota_exceeded", message: "用完了"))
        #expect(ServerEvent.decode(#"{"type":"session.something_new"}"#) == .unknown(type: "session.something_new"))
    }

    @Test func 解码译音() {
        let pcm = Data([0x10, 0x20, 0x30, 0x40])
        let text = #"{"type":"session.output_audio.delta","delta":"\#(pcm.base64EncodedString())"}"#
        #expect(ServerEvent.decode(text) == .outputAudio(pcm))
    }

    @Test func 坏数据返回空而不是崩溃() {
        #expect(ServerEvent.decode("not json") == nil)
        #expect(ServerEvent.decode(#"{"delta":"缺少 type"}"#) == nil)
        #expect(ServerEvent.decode(#"{"type":"session.output_audio.delta","delta":"***"}"#) == nil)
        #expect(ServerEvent.decode(#"{"type":"session.output_transcript.delta"}"#) == nil)
    }
}

@Suite("PCM16 音频处理")
struct PCM16Tests {
    @Test func 浮点与整数互转() {
        let samples: [Float] = [0, 0.5, -0.5, 1, -1]
        let data = PCM16.data(from: samples)
        #expect(data.count == 10)

        let back = PCM16.floats(from: data)
        for (original, restored) in zip(samples, back) {
            #expect(abs(original - restored) < 0.001)
        }
    }

    @Test func 小端字节序() {
        // 0.5 * 32767 = 16383 = 0x3FFF
        #expect(PCM16.data(from: [0.5]) == Data([0xFF, 0x3F]))
    }

    @Test func 越界采样被钳制而不是回绕() {
        let back = PCM16.floats(from: PCM16.data(from: [2.0, -3.0]))
        #expect(back[0] > 0.99)
        #expect(back[1] < -0.99)
    }

    @Test func 音量() {
        #expect(PCM16.level(of: PCM16.data(from: [Float](repeating: 0, count: 100))) == 0)
        #expect(abs(PCM16.level(of: PCM16.data(from: [Float](repeating: 0.5, count: 100))) - 0.5) < 0.01)
        #expect(PCM16.level(of: Data()) == 0)
    }

    @Test func 一块正好是200毫秒() {
        #expect(PCM16.bytesPerChunk == 9_600)
        #expect(PCM16.duration(of: Data(count: PCM16.bytesPerChunk)) == 0.2)
    }

    @Test func 分块器攒满才吐块且不丢字节() {
        var chunker = PCMChunker(chunkBytes: 8)
        #expect(chunker.append(Data([1, 2, 3])).isEmpty)

        let chunks = chunker.append(Data([4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18]))
        #expect(chunks == [Data([1, 2, 3, 4, 5, 6, 7, 8]), Data([9, 10, 11, 12, 13, 14, 15, 16])])
        #expect(chunker.drain() == Data([17, 18]))
        #expect(chunker.drain() == nil)
    }
}

@Suite("字幕分行")
struct TranscriptStreamTests {
    @Test func 增量拼成一行_句末换行() {
        var stream = TranscriptStream()
        stream.minimumLineLength = 5
        for (index, delta) in ["大家", "早上好，", "欢迎参加", "今天的会议。", "我们", "开始吧"].enumerated() {
            stream.append(delta, at: Double(index) * 0.2)
        }

        #expect(stream.lines.map(\.text) == ["大家早上好，欢迎参加今天的会议。", "我们开始吧"])
        #expect(stream.lines.map(\.isFinal) == [true, false])
    }

    @Test func 太短的句子不单独成行() {
        var stream = TranscriptStream()
        stream.append("好的。", at: 0)
        stream.append("我们继续。", at: 0.3)
        #expect(stream.lines.count == 1)
        #expect(stream.lines[0].text == "好的。我们继续。")
        #expect(!stream.lines[0].isFinal)
    }

    @Test func 长停顿后另起一行() {
        var stream = TranscriptStream()
        stream.append("Hello there", at: 0)
        stream.append(" next thought", at: 5)
        #expect(stream.lines.map(\.text) == ["Hello there", "next thought"])
        #expect(stream.lines[0].isFinal)
    }

    @Test func 过长的行在标点处断开_余下部分进入下一行() {
        var stream = TranscriptStream()
        stream.minimumLineLength = 4
        stream.maximumLineLength = 12
        stream.append("一二三四五六，七八九十甲乙丙", at: 0)

        #expect(stream.lines.map(\.text) == ["一二三四五六，", "七八九十甲乙丙"])
        #expect(stream.lines.map(\.isFinal) == [true, false])
    }

    @Test func 没有可断之处时整行收尾() {
        var stream = TranscriptStream()
        stream.maximumLineLength = 10
        stream.append("abcdefghijklmnop", at: 0)
        #expect(stream.lines.map(\.text) == ["abcdefghijklmnop"])
        #expect(stream.lines[0].isFinal)
    }

    @Test func 结束时收尾并去掉首尾空白() {
        var stream = TranscriptStream()
        stream.append("  Hello world ", at: 0)
        stream.finish()
        #expect(stream.lines.map(\.text) == ["Hello world"])
        #expect(stream.lines[0].isFinal)
        #expect(stream.fullText == "Hello world")
    }

    @Test func 英文句号后面紧跟数字或缩写时不换行_跟着空格的正常句末才换行() {
        var stream = TranscriptStream()
        stream.append("The price went up by 3.", at: 0)
        stream.append("5 percent according to Mr.", at: 0.1)
        stream.append(" Smith and the U.S.", at: 0.2)
        stream.append(" team. ", at: 0.3)
        stream.append("Next topic", at: 0.4)

        #expect(stream.lines.map(\.text) == [
            "The price went up by 3.5 percent according to Mr. Smith and the U.S. team.", "Next topic",
        ])
        #expect(stream.lines[0].isFinal)
    }

    @Test func 句号后另起的话以空格开头时换行() {
        var stream = TranscriptStream()
        stream.append("This is the first sentence.", at: 0)
        #expect(!stream.lines[0].isFinal)
        stream.append(" Second one", at: 0.1)
        #expect(stream.lines.map(\.text) == ["This is the first sentence.", "Second one"])
    }

    @Test func 空增量和纯空白不产生空行() {
        var stream = TranscriptStream()
        stream.append("", at: 0)
        stream.append("   ", at: 0.1)
        #expect(stream.lines.isEmpty)
        #expect(stream.isEmpty)
        stream.finish()
        #expect(stream.fullText == "")
    }
}
