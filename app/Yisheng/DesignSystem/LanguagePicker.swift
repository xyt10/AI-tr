import SwiftUI
import TranslateKit

/// 显示当前语言、点击后弹出选择列表的胶囊按钮。
struct LanguageChip: View {
    let title: LocalizedStringKey
    @Binding var selection: OutputLanguage
    @State private var isPicking = false

    var body: some View {
        Button {
            isPicking = true
        } label: {
            HStack(spacing: 6) {
                Text(selection.nativeName)
                    .font(.headlineRounded)
                    .lineLimit(1)
                Image(systemName: "chevron.down")
                    .font(.caption.weight(.bold))
                    .foregroundStyle(.secondary)
            }
            .foregroundStyle(.primary)
            .padding(.horizontal, 16)
            .frame(minHeight: 44)
            .background(Theme.canvas, in: Capsule())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(title)
        .accessibilityValue(selection.nativeName)
        .sheet(isPresented: $isPicking) {
            LanguagePickerSheet(title: title, selection: $selection)
        }
    }
}

struct LanguagePickerSheet: View {
    let title: LocalizedStringKey
    @Binding var selection: OutputLanguage
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            List(OutputLanguage.allCases) { language in
                Button {
                    selection = language
                    dismiss()
                } label: {
                    HStack {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(language.nativeName)
                                .font(.body.weight(.medium))
                                .foregroundStyle(.primary)
                            // 界面语言下的名称；和本名相同时（如中文界面里的“中文”）不重复显示。
                            if language.localizedName() != language.nativeName {
                                Text(language.localizedName())
                                    .font(.footnote)
                                    .foregroundStyle(.secondary)
                            }
                        }
                        Spacer()
                        if language == selection {
                            Image(systemName: "checkmark")
                                .fontWeight(.semibold)
                                .foregroundStyle(Theme.brand)
                        }
                    }
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
            }
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("取消") { dismiss() }
                }
            }
        }
        .presentationDetents([.medium, .large])
        // 半高的面板默认是半透明的，后面的主按钮会透出来。
        .presentationBackground(Color(.systemGroupedBackground))
    }
}

extension OutputLanguage {
    /// 对话模式里给对方看的提示语，用对方的语言显示。
    var tapToSpeak: String {
        switch self {
        case .chinese: "点击说话"
        case .english: "Tap to speak"
        case .japanese: "タップして話す"
        case .korean: "탭하여 말하기"
        case .spanish: "Toca para hablar"
        case .portuguese: "Toque para falar"
        case .french: "Touchez pour parler"
        case .german: "Zum Sprechen tippen"
        case .russian: "Нажмите, чтобы говорить"
        case .italian: "Tocca per parlare"
        case .hindi: "बोलने के लिए टैप करें"
        case .indonesian: "Ketuk untuk berbicara"
        case .vietnamese: "Chạm để nói"
        }
    }

    var listening: String {
        switch self {
        case .chinese: "正在听…"
        case .english: "Listening…"
        case .japanese: "聞いています…"
        case .korean: "듣는 중…"
        case .spanish: "Escuchando…"
        case .portuguese: "Ouvindo…"
        case .french: "À l'écoute…"
        case .german: "Hört zu…"
        case .russian: "Слушаю…"
        case .italian: "In ascolto…"
        case .hindi: "सुन रहा है…"
        case .indonesian: "Mendengarkan…"
        case .vietnamese: "Đang nghe…"
        }
    }

    /// 排队开麦时的提示：等上一段译音播完就开始录音，再点一次不等。
    var waitingForVoice: String {
        switch self {
        case .chinese: "译音播完就开始 · 点击不等"
        case .english: "Starts after the translation · tap to skip"
        case .japanese: "訳の再生が終わると開始・タップですぐ話す"
        case .korean: "번역 재생 후 시작 · 탭하면 바로 말하기"
        case .spanish: "Empieza tras la traducción · toca para no esperar"
        case .portuguese: "Começa após a tradução · toque para não esperar"
        case .french: "Commence après la traduction · touchez pour ne pas attendre"
        case .german: "Startet nach der Übersetzung · tippen, um nicht zu warten"
        case .russian: "Начнётся после перевода · нажмите, чтобы не ждать"
        case .italian: "Inizia dopo la traduzione · tocca per non aspettare"
        case .hindi: "अनुवाद के बाद शुरू होगा · तुरंत बोलने के लिए टैप करें"
        case .indonesian: "Mulai setelah terjemahan · ketuk agar tak menunggu"
        case .vietnamese: "Bắt đầu sau bản dịch · chạm để nói ngay"
        }
    }
}
