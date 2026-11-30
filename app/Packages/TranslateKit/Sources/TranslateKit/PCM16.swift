import Foundation

/// 翻译接口使用的音频格式：24kHz、单声道、16 位小端 PCM。
public enum PCM16 {
    public static let sampleRate: Double = 24_000
    /// 文档示例使用的上行块大小：200ms。
    public static let chunkDuration: Double = 0.2
    public static let bytesPerChunk = Int(sampleRate * chunkDuration) * 2

    /// [-1, 1] 的浮点采样 → PCM16。越界值被钳制，避免爆音时整数回绕。
    public static func data(from samples: UnsafeBufferPointer<Float>) -> Data {
        var data = Data(count: samples.count * 2)
        data.withUnsafeMutableBytes { raw in
            let out = raw.bindMemory(to: Int16.self)
            for index in samples.indices {
                let clamped = max(-1, min(1, samples[index]))
                out[index] = Int16(clamped * Float(Int16.max)).littleEndian
            }
        }
        return data
    }

    public static func data(from samples: [Float]) -> Data {
        samples.withUnsafeBufferPointer(data(from:))
    }

    /// PCM16 → [-1, 1] 的浮点采样。结尾的半个采样（奇数字节）被丢弃。
    public static func floats(from data: Data) -> [Float] {
        let count = data.count / 2
        guard count > 0 else { return [] }
        return data.withUnsafeBytes { raw in
            (0..<count).map { index in
                let sample = Int16(littleEndian: raw.loadUnaligned(fromByteOffset: index * 2, as: Int16.self))
                return Float(sample) / Float(Int16.max)
            }
        }
    }

    /// 均方根音量，范围 0...1，用于驱动界面上的声音动效。
    public static func level(of data: Data) -> Float {
        let count = data.count / 2
        guard count > 0 else { return 0 }
        let sum: Float = data.withUnsafeBytes { raw in
            var total: Float = 0
            for index in 0..<count {
                let sample = Int16(littleEndian: raw.loadUnaligned(fromByteOffset: index * 2, as: Int16.self))
                let value = Float(sample) / Float(Int16.max)
                total += value * value
            }
            return total
        }
        return (sum / Float(count)).squareRoot()
    }

    public static func duration(of data: Data) -> Double {
        Double(data.count / 2) / sampleRate
    }
}

/// 把麦克风给出的任意长度的 PCM 攒成固定 200ms 的块。
public struct PCMChunker: Sendable {
    private var buffer = Data()
    private let chunkBytes: Int

    public init(chunkBytes: Int = PCM16.bytesPerChunk) {
        self.chunkBytes = chunkBytes
    }

    /// 追加数据，返回已凑满的块（可能为空）。
    public mutating func append(_ data: Data) -> [Data] {
        buffer.append(data)
        var chunks: [Data] = []
        while buffer.count >= chunkBytes {
            chunks.append(Data(buffer.prefix(chunkBytes)))
            buffer.removeFirst(chunkBytes)
        }
        return chunks
    }

    /// 取出不足一块的余量。
    public mutating func drain() -> Data? {
        guard !buffer.isEmpty else { return nil }
        defer { buffer = Data() }
        return buffer
    }
}
