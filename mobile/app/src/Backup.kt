package local.wearable.tracker

import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.io.OutputStream
import java.time.LocalDateTime
import java.time.LocalTime

internal object Backup {
    private val kinds = setOf("sleep", "cycle", "workout", "journal", "morning", "ritual", "settings", "pulse", "pulseDay", "strength", "profile", "plan", "thought", "account", "money", "tension", "exercise", "bill", "intention", "reflection")

    fun write(output: OutputStream, password: CharArray, entries: List<Entry>) {
        val contents = JSONArray().apply {
            for (record in entries) put(JSONObject().apply {
                put("kind", record.kind)
                put("key", record.key)
                put("start", record.start.toString())
                put("end", record.end.toString())
                put("label", record.label)
                put("fields", JSONObject(record.fields))
            })
        }.toString().toByteArray(Charsets.UTF_8)
        BackupEnvelope.write(output, password, contents)
    }

    fun read(input: InputStream, password: CharArray): List<Entry> {
        val bytes = BackupEnvelope.read(input, password)
        try {
            val records = JSONArray(bytes.toString(Charsets.UTF_8))
            val keys = hashSetOf<Pair<String,String>>()
            // Decode and validate the entire payload before LocalHistory opens its transaction.
            return List(records.length()) { index ->
                val record = records.getJSONObject(index)
                val kind = record.get("kind") as String
                val key = record.get("key") as String
                require(kind in kinds && key.isNotBlank() && keys.add(kind to key))
                val fields = record.getJSONObject("fields")
                Entry(kind,key,LocalDateTime.parse(record.get("start") as String),
                    LocalDateTime.parse(record.get("end") as String),record.get("label") as String,
                    fields.keys().asSequence().associateWith { fields.get(it) as String }).also(::validate)
            }
        } catch (e: Exception) {
            throw InvalidContents(e)
        } finally {
            bytes.fill(0)
        }
    }

    class InvalidContents(cause: Throwable) : IllegalArgumentException("Некорректные данные в копии",cause)

    private fun validate(record: Entry) {
        record.validateLife()
        val fields = record.fields
        fun range(name: String, allowed: IntRange) {
            fields[name]?.let { require(it.toInt() in allowed) }
        }
        when (record.kind) {
            "plan" -> if (record.key.startsWith("week/")) {
                require(Goals.from(record).entry(record.start.toLocalDate()).key == record.key)
            }
            "pulseDay" -> {record.hcMinutes()}
            "settings" -> {
                fields["maxPulse"]?.takeIf{it.isNotBlank()}?.let{require(it.toInt() in 60..250)}
                require(record.key == "program")
                fields["target"]?.let { LocalTime.parse(it) }
                fields["bedShare"]?.let { require(it in setOf("70","85","100")) }
                fields["hidden"]?.toBooleanStrict()
                for (i in 1..7) fields["wake$i"]?.takeIf(String::isNotEmpty)?.let { LocalTime.parse(it) }
                range("goal",1..1440)
                range("radius",0..180)
                range("latency",0..360)
                fields["phrases"]?.let { parsePhrases(it) }
            }
            "morning" -> {
                require(record.key == record.end.toLocalDate().toString())
                Cause.valueOf(fields.getValue("cause"))
                LocalTime.parse(fields.getValue("target"))
                require(fields.getValue("radius").toInt() in 0..180)
                range("alertness",1..5)
                range("alertAfter",0..1440)
                range("reserveMinute",0..1439)
                for (key in listOf("reserveFired","reservePlanned","external","excluded")) {
                    fields[key]?.toBooleanStrict()
                }
            }
            "workout" -> if (fields["source"] == "strength") {
                val sets = fields.getValue("sets").lines().map(Lift::parse)
                val volume = fields.getValue("volume").toDouble()
                require(volume.isFinite() && kotlin.math.abs(sets.sumOf { it.volume } - volume) < 0.001)
            }
            "sleep" -> if (fields["source"] == "manual") {
                require(record.start < record.end)
                require(fields.getValue("Asleep duration (min)").toInt() in 1..record.elapsedMinutes())
            }
            "ritual" -> if ("total" in fields || "done" in fields) {
                val total = fields.getValue("total").toInt()
                require(total in 1..100 && fields.getValue("done").toInt() in 0..total)
            }
        }
    }

    fun parsePhrases(json: String): List<String> {
        val items = JSONArray(json)
        require(items.length() <= 100)
        return List(items.length()) { i ->
            (items.get(i) as String).also { phrase ->
                require(phrase.length <= 500 && phrase.any { it.isLetterOrDigit() })
            }
        }
    }
}
