import SwiftUI
import TranslateKit

/// 历史记录列表。内容只保存在本机。
struct HistoryView: View {
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            Group {
                if app.history.records.isEmpty {
                    ContentUnavailableView(
                        "还没有记录",
                        systemImage: "clock.arrow.circlepath",
                        description: Text("每次传译结束后，内容会自动保存在这台手机上。"))
                } else {
                    List {
                        ForEach(app.history.records) { record in
                            NavigationLink(value: record) {
                                HistoryRow(record: record)
                            }
                        }
                        .onDelete { offsets in
                            let ids = offsets.map { app.history.records[$0].id }
                            app.history.delete(Set(ids))
                        }
                    }
                }
            }
            .navigationTitle("历史记录")
            .navigationBarTitleDisplayMode(.inline)
            .navigationDestination(for: SessionRecord.self) { record in
                HistoryDetailView(record: record)
            }
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("完成") { dismiss() }
                }
            }
        }
    }
}

private struct HistoryRow: View {
    let record: SessionRecord

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack(spacing: 6) {
                Image(systemName: record.mode == .listen ? "ear" : "bubble.left.and.bubble.right")
                    .font(.caption)
                    .foregroundStyle(Theme.brand)
                Text(record.startedAt, format: .dateTime.month().day().hour().minute())
                Text(verbatim: "·")
                Text(record.duration.clockText)
            }
            .font(.footnote)
            .foregroundStyle(.secondary)

            Text(record.preview)
                .font(.body)
                .lineLimit(2)
        }
        .padding(.vertical, 4)
    }
}

private struct HistoryDetailView: View {
    let record: SessionRecord

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 20) {
                ForEach(record.turns) { turn in
                    VStack(alignment: .leading, spacing: 8) {
                        if let speaker = turn.speaker {
                            Text(speaker == .me ? "我" : "对方")
                                .font(.caption.weight(.semibold))
                                .foregroundStyle(Theme.brand)
                        }
                        if !turn.translation.isEmpty {
                            Text(turn.translation)
                                .font(.body.weight(.medium))
                        }
                        if !turn.source.isEmpty {
                            Text(turn.source)
                                .font(.subheadline)
                                .foregroundStyle(.secondary)
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .textSelection(.enabled)
                }
            }
            .padding(Theme.Spacing.page)
        }
        .background(Theme.canvas)
        .navigationTitle(Text(record.startedAt, format: .dateTime.month().day().hour().minute()))
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .primaryAction) {
                ShareLink(item: record.plainText)
            }
        }
    }
}
