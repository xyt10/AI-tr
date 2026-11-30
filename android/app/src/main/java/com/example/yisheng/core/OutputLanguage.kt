package com.example.yisheng.core

import java.util.Locale

/**
 * gpt-realtime-translate 支持的 13 种输出语言。源语言由模型自动识别，无需选择。
 *
 * @property nativeName 该语言自己的写法，任何界面语言下都这样显示。
 * @property tapToSpeak 对话模式里给对方看的提示语，用对方的语言显示。
 */
enum class OutputLanguage(
    val code: String,
    val nativeName: String,
    val tapToSpeak: String,
    val listening: String,
) {
    CHINESE("zh", "中文", "点击说话", "正在听…"),
    ENGLISH("en", "English", "Tap to speak", "Listening…"),
    JAPANESE("ja", "日本語", "タップして話す", "聞いています…"),
    KOREAN("ko", "한국어", "탭하여 말하기", "듣는 중…"),
    SPANISH("es", "Español", "Toca para hablar", "Escuchando…"),
    PORTUGUESE("pt", "Português", "Toque para falar", "Ouvindo…"),
    FRENCH("fr", "Français", "Touchez pour parler", "À l'écoute…"),
    GERMAN("de", "Deutsch", "Zum Sprechen tippen", "Hört zu…"),
    RUSSIAN("ru", "Русский", "Нажмите, чтобы говорить", "Слушаю…"),
    ITALIAN("it", "Italiano", "Tocca per parlare", "In ascolto…"),
    HINDI("hi", "हिन्दी", "बोलने के लिए टैप करें", "सुन रहा है…"),
    INDONESIAN("id", "Bahasa Indonesia", "Ketuk untuk berbicara", "Mendengarkan…"),
    VIETNAMESE("vi", "Tiếng Việt", "Chạm để nói", "Đang nghe…");

    /** 按当前界面语言显示的名称（例如中文界面下日语显示“日语”）。 */
    fun localizedName(locale: Locale = Locale.getDefault()): String =
        Locale.forLanguageTag(code).getDisplayLanguage(locale).ifEmpty { nativeName }

    companion object {
        fun fromCode(code: String?): OutputLanguage? = entries.firstOrNull { it.code == code }
    }
}
