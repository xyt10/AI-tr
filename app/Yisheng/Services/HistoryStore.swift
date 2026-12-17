import Foundation
import Observation
import TranslateKit

/// 一次传译的记录。只保存在本机，不上传服务器。
struct SessionRecord: Codable, Identifiable, Equatable, Sendable, Hashable {
    enum Mode: String, Codable, Sendable {
        case listen
        case conversation
    }

    enum Speaker: String, Codable, Sendable {
        case me
        case them
    }

    struct Turn: Codable, Identifiable, Equatable, Sendable, Hashable {
        var id = UUID()
        /// 收听模式下为 nil。
        var speaker: Speaker?
        var source: String
        var translation: String
        /// 这一段被译成的语言。
        var language: OutputLanguage
    }

    var id = UUID()
    var startedAt: Date
    var duration: TimeInterval
    var mode: Mode
    var turns: [Turn]

    /// 列表里显示的一行摘要。
    var preview: String {
        let text = turns.lazy.map(\.translation).first { !$0.isEmpty } ?? turns.first?.source ?? ""
        return text.replacingOccurrences(of: "\n", with: " ")
    }

    /// 用于分享和复制的纯文本。
    var plainText: String {
        turns.map { turn in
            [turn.source, turn.translation].filter { !$0.isEmpty }.joined(separator: "\n")
        }
        .filter { !$0.isEmpty }
        .joined(separator: "\n\n")
    }
}

/// 历史记录，按账号分别存成 Application Support 下的一个 JSON 文件。
@MainActor
@Observable
final class HistoryStore {
    private(set) var records: [SessionRecord] = []

    @ObservationIgnored private var fileURL: URL?
    @ObservationIgnored private let directory: URL
    private let limit = 200

    init(directory: URL? = nil) {
        self.directory = directory
            ?? FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
                .appendingPathComponent("History", isDirectory: true)
    }

    /// 登录后调用：切换到该账号的历史。
    func open(userID: String) {
        let url = directory.appendingPathComponent("\(userID).json")
        fileURL = url

        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .iso8601
        if let data = try? Data(contentsOf: url),
           let saved = try? decoder.decode([SessionRecord].self, from: data) {
            records = saved
        } else {
            records = []
        }
    }

    /// 退出登录后调用：内存里不再保留上一个账号的内容（文件保留，下次登录还在）。
    func close() {
        fileURL = nil
        records = []
    }

    func add(_ record: SessionRecord) {
        // 已经退出登录：不能把这条记录留在内存里，让下一个登录的账号看到。
        guard fileURL != nil else { return }
        records.insert(record, at: 0)
        if records.count > limit {
            records.removeLast(records.count - limit)
        }
        persist()
    }

    func delete(_ ids: Set<SessionRecord.ID>) {
        records.removeAll { ids.contains($0.id) }
        persist()
    }

    /// 注销账号时调用：连同文件一起删除。
    func eraseAll() {
        records = []
        if let fileURL {
            try? FileManager.default.removeItem(at: fileURL)
        }
    }

    private func persist() {
        guard let fileURL else { return }
        let encoder = JSONEncoder()
        encoder.dateEncodingStrategy = .iso8601
        guard let data = try? encoder.encode(records) else { return }

        try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        // 历史里是用户的对话内容：加上文件保护，开机后用户第一次解锁之前不可读。
        // 不用“锁屏时也不可读”的那一级：锁屏状态下结束的后台传译也要能写进来。
        try? data.write(to: fileURL, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }
}
