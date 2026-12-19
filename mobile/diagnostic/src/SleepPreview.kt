package local.wearable.tracker.diagnostic

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle

internal data class ImportedNight(
    val start: LocalDateTime,
    val end: LocalDateTime,
    val minutes: Int?,
    val score: Int?,
)

internal object SleepPreview {
    private val format = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss").withResolverStyle(ResolverStyle.STRICT)

    fun read(stream: InputStream): ImportedNight? {
        val limit = 2 * 1024 * 1024
        val content = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val size = stream.read(buffer)
            if (size < 0) break
            require(content.size() + size <= limit) { "Для просмотра выберите CSV размером до 2 МБ." }
            content.write(buffer, 0, size)
        }
        var heading: List<String>? = null
        var latest: ImportedNight? = null
        val rows = content.toByteArray().toString(Charsets.UTF_8).removePrefix("\uFEFF").lineSequence()
        for (row in rows) {
            if (row.isBlank()) continue
            val fields = parse(row) ?: continue
            val columns = heading
            if (columns == null) {
                require("Sleep onset" in fields && "Wake onset" in fields && "Nap" in fields) { "Выберите sleeps.csv из экспорта WHOOP." }
                heading = fields
                continue
            }
            if (fields.size != columns.size) continue
            fun get(name: String) = fields.getOrNull(columns.indexOf(name))?.trim()
            if (get("Nap")?.lowercase() !in setOf("false", "no", "0")) continue
            val start = get("Sleep onset")?.let(::parseDate) ?: continue
            val end = get("Wake onset")?.let(::parseDate) ?: continue
            if (start >= end) continue
            val minutes = get("Asleep duration (min)")?.toIntOrNull()?.takeIf { it in 1..1440 }
            val score = get("Sleep performance %")?.toIntOrNull()?.takeIf { it in 0..100 }
            if (latest == null || end > latest.end) latest = ImportedNight(start, end, minutes, score)
        }
        return latest
    }

    private fun parseDate(value: String): LocalDateTime? = runCatching { LocalDateTime.parse(value, format) }.getOrNull()

    private fun parse(row: String): List<String>? {
        val fields = mutableListOf<String>()
        val value = StringBuilder()
        var quoted = false
        var closed = false
        var i = 0
        while (i < row.length) {
            val ch = row[i++]
            when {
                quoted && ch == '"' && row.getOrNull(i) == '"' -> { value.append('"'); i++ }
                quoted && ch == '"' -> { quoted = false; closed = true }
                quoted -> value.append(ch)
                ch == ',' -> { fields += value.toString(); value.clear(); closed = false }
                closed -> return null
                ch == '"' && value.isEmpty() -> quoted = true
                ch == '"' -> return null
                else -> value.append(ch)
            }
        }
        if (quoted) return null
        return fields + value.toString()
    }
}
