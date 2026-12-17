package com.example.yisheng.core

import java.util.Locale

/**
 * gpt-realtime-translate 支持的 13 种输出语言。源语言由模型自动识别，无需选择。
 *
 * @property nativeName 该语言自己的写法，任何界面语言下都这样显示。
 * @property tapToSpeak 对话模式里给对方看的提示语，用对方的语言显示。
 * @property waitingForVoice 排队开麦时的提示：等上一段译音播完就开始录音，再点一次不等。
 */
enum class OutputLanguage(
    val code: String,
    val nativeName: String,
    val tapToSpeak: String,
    val listening: String,
    val waitingForVoice: String,
) {
    CHINESE("zh", "中文", "点击说话", "正在听…",
        "译音播完就开始 · 点击不等",
    ),
    ENGLISH("en", "English", "Tap to speak", "Listening…",
        "Starts after the translation · tap to skip",
    ),
    JAPANESE("ja", "日本語", "タップして話す", "聞いています…",
        "訳の再生が終わると開始・タップですぐ話す",
    ),
    KOREAN("ko", "한국어", "탭하여 말하기", "듣는 중…",
        "번역 재생 후 시작 · 탭하면 바로 말하기",
    ),
    SPANISH("es", "Español", "Toca para hablar", "Escuchando…",
        "Empieza tras la traducción · toca para no esperar",
    ),
    PORTUGUESE("pt", "Português", "Toque para falar", "Ouvindo…",
        "Começa após a tradução · toque para não esperar",
    ),
    FRENCH("fr", "Français", "Touchez pour parler", "À l'écoute…",
        "Commence après la traduction · touchez pour ne pas attendre",
    ),
    GERMAN("de", "Deutsch", "Zum Sprechen tippen", "Hört zu…",
        "Startet nach der Übersetzung · tippen, um nicht zu warten",
    ),
    RUSSIAN("ru", "Русский", "Нажмите, чтобы говорить", "Слушаю…",
        "Начнётся после перевода · нажмите, чтобы не ждать",
    ),
    ITALIAN("it", "Italiano", "Tocca per parlare", "In ascolto…",
        "Inizia dopo la traduzione · tocca per non aspettare",
    ),
    HINDI("hi", "हिन्दी", "बोलने के लिए टैप करें", "सुन रहा है…",
        "अनुवाद के बाद शुरू होगा · तुरंत बोलने के लिए टैप करें",
    ),
    INDONESIAN("id", "Bahasa Indonesia", "Ketuk untuk berbicara", "Mendengarkan…",
        "Mulai setelah terjemahan · ketuk agar tak menunggu",
    ),
    VIETNAMESE("vi", "Tiếng Việt", "Chạm để nói", "Đang nghe…",
        "Bắt đầu sau bản dịch · chạm để nói ngay",
    );

    /** 按当前界面语言显示的名称（例如中文界面下日语显示“日语”）。 */
    fun localizedName(locale: Locale = Locale.getDefault()): String =
        Locale.forLanguageTag(code).getDisplayLanguage(locale).ifEmpty { nativeName }

    companion object {
        fun fromCode(code: String?): OutputLanguage? = entries.firstOrNull { it.code == code }
    }
}
