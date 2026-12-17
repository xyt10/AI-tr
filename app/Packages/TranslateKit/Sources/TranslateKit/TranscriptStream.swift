import Foundation

public struct TranscriptLine: Identifiable, Sendable, Equatable, Codable {
    public let id: UUID
    public var text: String
    /// 已收尾的行不会再变化。
    public var isFinal: Bool

    public init(id: UUID = UUID(), text: String, isFinal: Bool = false) {
        self.id = id
        self.text = text
        self.isFinal = isFinal
    }
}

/// 把一路增量文本（原文或译文）切成适合阅读的行。
///
/// 翻译接口只给连续的文本增量，没有“这一句结束了”的标记，而且原文和译文各自到达、
/// 无法可靠地一一配对，所以两路文本分别用一个 `TranscriptStream` 独立分行：
/// 遇到句末标点、较长停顿或行太长时换行。
public struct TranscriptStream: Sendable, Equatable {
    public private(set) var lines: [TranscriptLine] = []

    /// 停顿超过这个时长，下一段文字另起一行。
    public var pauseThreshold: TimeInterval = 2.5
    /// 行短于这个长度时，即使遇到句末标点也不换行，避免“好的。”这种碎行。
    public var minimumLineLength = 18
    /// 超过这个长度时在最近的断句处强制换行。
    public var maximumLineLength = 140

    private var lastActivity: TimeInterval?

    private static let sentenceEnders: Set<Character> = ["。", "！", "？", ".", "!", "?", "…"]
    private static let softBreaks: Set<Character> = ["，", "、", "；", ",", ";", " "]

    public init() {}

    public var isEmpty: Bool { lines.allSatisfy { $0.text.isEmpty } }

    public var fullText: String {
        lines.map(\.text).filter { !$0.isEmpty }.joined(separator: "\n")
    }

    /// - Parameter time: 单调时钟的秒数，只用来判断停顿。
    public mutating func append(_ delta: String, at time: TimeInterval) {
        guard !delta.isEmpty else { return }

        if let last = lastActivity, time - last > pauseThreshold {
            finishCurrentLine()
        }
        lastActivity = time

        // 上一段以英文句号结尾时先不换行（可能是 3.5 或 Mr. 这样的小数点、缩写），
        // 等这一段来了再看：以空白开头才说明那是句末。
        if let last = lines.last, !last.isFinal, delta.first?.isWhitespace == true, endsWithPeriodBreak(last.text) {
            finishCurrentLine()
        }

        if lines.last?.isFinal ?? true {
            // 新行不以空白开头。
            let trimmed = String(delta.drop(while: \.isWhitespace))
            guard !trimmed.isEmpty else { return }
            lines.append(TranscriptLine(text: trimmed))
        } else {
            lines[lines.count - 1].text += delta
        }

        breakIfNeeded()
    }

    /// 会话结束时调用，把最后一行标记为完成。
    public mutating func finish() {
        finishCurrentLine()
    }

    private mutating func finishCurrentLine() {
        guard let index = lines.indices.last, !lines[index].isFinal else { return }
        lines[index].text = lines[index].text.trimmingCharacters(in: .whitespaces)
        if lines[index].text.isEmpty {
            lines.removeLast()
        } else {
            lines[index].isFinal = true
        }
    }

    /// 以英文句号结尾、够长、而且句号前不是缩写：下一段以空白开头时就该换行。
    private func endsWithPeriodBreak(_ text: String) -> Bool {
        text.count >= minimumLineLength && text.last == "." && !Self.isAbbreviation(text)
    }

    private static let abbreviations: Set<String> = [
        "mr", "mrs", "ms", "dr", "prof", "sr", "jr", "st", "vs", "etc", "inc", "ltd", "co", "corp",
        "no", "fig", "approx", "dept", "est", "jan", "feb", "mar", "apr", "jun", "jul", "aug", "sep",
        "sept", "oct", "nov", "dec",
    ]

    /// 最后一个句号是否属于缩写（Mr. / e.g. / U.S.）或首字母（J.）。
    private static func isAbbreviation(_ text: String) -> Bool {
        guard let end = text.lastIndex(of: ".") else { return false }
        let head = text[...end]
        let start = head.lastIndex(where: \.isWhitespace).map(head.index(after:)) ?? head.startIndex
        let word = head[start...].drop(while: { "(\"“'".contains($0) })
        var bare = word
        while bare.last == "." { bare = bare.dropLast() }
        if bare.count == 1, bare.first?.isLetter == true { return true }
        // 中间还有句号的（U.S. / e.g.）都是缩写。
        if bare.contains(".") { return true }
        return abbreviations.contains(bare.lowercased())
    }

    private mutating func breakIfNeeded() {
        guard let index = lines.indices.last else { return }
        let text = lines[index].text

        if text.count >= minimumLineLength,
           let last = text.last(where: { !$0.isWhitespace }),
           Self.sentenceEnders.contains(last) {
            // 英文句号紧贴在末尾时还看不出是不是句末，留给下一段决定（见 append）。
            let undecided = last == "." && text.last == "."
            if !undecided && !(last == "." && Self.isAbbreviation(text)) {
                finishCurrentLine()
                return
            }
        }

        guard text.count > maximumLineLength else { return }
        // 太长了：优先在标点或空格处断开，剩余部分留给下一行。
        let cut = text.lastIndex(where: { Self.softBreaks.contains($0) || Self.sentenceEnders.contains($0) })
        guard let cut, text.distance(from: text.startIndex, to: cut) >= minimumLineLength else {
            finishCurrentLine()
            return
        }
        let head = String(text[...cut])
        let tail = String(text[text.index(after: cut)...]).drop(while: \.isWhitespace)
        lines[index].text = head
        finishCurrentLine()
        if !tail.isEmpty {
            lines.append(TranscriptLine(text: String(tail)))
        }
    }
}
