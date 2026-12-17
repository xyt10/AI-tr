package com.example.yisheng.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.yisheng.core.OutputLanguage
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** 一次传译的记录。 */
data class SessionRecord(
    val id: String = UUID.randomUUID().toString(),
    /** 开始时间，毫秒时间戳。 */
    val startedAt: Long,
    val durationSeconds: Double,
    val mode: SessionMode,
    val turns: List<Turn>,
) {
    enum class Speaker(val key: String) { ME("me"), THEM("them") }

    data class Turn(
        /** 对话模式下是谁说的；收听模式为 null。 */
        val speaker: Speaker?,
        val source: String,
        val translation: String,
        val language: OutputLanguage,
    )

    /** 列表里显示的摘要：第一段译文。 */
    val preview: String
        get() = (turns.firstOrNull { it.translation.isNotEmpty() }?.translation ?: turns.firstOrNull()?.source ?: "")
            .replace("\n", " ")

    /** 分享用的纯文本。 */
    val plainText: String
        get() = turns
            .map { turn -> listOf(turn.source, turn.translation).filter { it.isNotEmpty() }.joinToString("\n") }
            .filter { it.isNotEmpty() }
            .joinToString("\n\n")

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("startedAt", startedAt)
        .put("duration", durationSeconds)
        .put("mode", mode.key)
        .put("turns", JSONArray(turns.map { turn ->
            JSONObject()
                .put("speaker", turn.speaker?.key ?: JSONObject.NULL)
                .put("source", turn.source)
                .put("translation", turn.translation)
                .put("language", turn.language.code)
        }))

    companion object {
        fun fromJson(json: JSONObject): SessionRecord {
            val turns = json.getJSONArray("turns")
            return SessionRecord(
                id = json.getString("id"),
                startedAt = json.getLong("startedAt"),
                durationSeconds = json.getDouble("duration"),
                mode = SessionMode.entries.firstOrNull { it.key == json.optString("mode") } ?: SessionMode.LISTEN,
                turns = (0 until turns.length()).map { index ->
                    val turn = turns.getJSONObject(index)
                    Turn(
                        speaker = Speaker.entries.firstOrNull { it.key == turn.opt("speaker") },
                        source = turn.optString("source"),
                        translation = turn.optString("translation"),
                        language = OutputLanguage.fromCode(turn.optString("language")) ?: OutputLanguage.ENGLISH,
                    )
                },
            )
        }
    }
}

/**
 * 历史记录，按账号分文件存在 App 的私有目录里（别的 App 读不到，卸载即清除）。只在主线程上读写。
 */
class HistoryStore(private val directory: File) {
    var records by mutableStateOf<List<SessionRecord>>(emptyList())
        private set

    private var file: File? = null

    fun open(userId: String) {
        // 账号 id 是服务器给的 UUID；仍然只保留安全字符，避免被拼成奇怪的路径。
        val name = userId.filter { it.isLetterOrDigit() || it == '-' }.ifEmpty { "user" }
        val target = File(directory, "$name.json")
        file = target
        records = runCatching {
            val array = JSONArray(target.readText())
            (0 until array.length()).map { SessionRecord.fromJson(array.getJSONObject(it)) }
        }.getOrDefault(emptyList())
    }

    fun close() {
        file = null
        records = emptyList()
    }

    fun add(record: SessionRecord) {
        // 已经退出登录：不能把这条记录留在内存里，让下一个登录的账号看到。
        if (file == null) return
        records = (listOf(record) + records).take(LIMIT)
        persist()
    }

    fun delete(id: String) {
        records = records.filterNot { it.id == id }
        persist()
    }

    fun eraseAll() {
        records = emptyList()
        file?.delete()
    }

    private fun persist() {
        val target = file ?: return
        runCatching {
            directory.mkdirs()
            // 先写临时文件再改名：写到一半被杀掉也不会留下损坏的记录。
            val temp = File(directory, target.name + ".tmp")
            temp.writeText(JSONArray(records.map { it.toJson() }).toString())
            temp.renameTo(target)
        }
    }

    private companion object {
        const val LIMIT = 200
    }
}
