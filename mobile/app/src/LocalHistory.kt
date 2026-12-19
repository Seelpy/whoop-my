package local.wearable.tracker

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONObject
import java.time.LocalDateTime
import java.time.LocalDate

internal class LocalHistory(context: Context) : SQLiteOpenHelper(context, "ritm.db", null, 1) {
    companion object { val revision=java.util.concurrent.atomic.AtomicLong() }
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE entries (
            kind TEXT NOT NULL, entry_key TEXT NOT NULL, started TEXT NOT NULL, ended TEXT NOT NULL,
            label TEXT NOT NULL, fields TEXT NOT NULL, PRIMARY KEY (kind, entry_key)
        )""")
        db.execSQL("CREATE INDEX entry_dates ON entries (kind, ended DESC)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    private fun write(db: SQLiteDatabase, entry: Entry, replace: Boolean = true) {
        val data = ContentValues().apply {
            put("kind", entry.kind)
            put("entry_key", entry.key)
            put("started", entry.start.toString())
            put("ended", entry.end.toString())
            put("label", entry.label)
            put("fields", JSONObject(entry.fields).toString())
        }
        val mode = if (replace) SQLiteDatabase.CONFLICT_REPLACE else SQLiteDatabase.CONFLICT_ABORT
        check(db.insertWithOnConflict("entries", null, data, mode) >= 0)
    }

    private fun transaction(block: (SQLiteDatabase) -> Unit) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            block(db)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
            revision.incrementAndGet()
        }
    }

    fun save(entries: List<Entry>) = transaction { db ->
        for (entry in entries) write(db, entry)
    }

    // Only manual records collide. The same night may also exist in Health Connect.
    fun saveManualSleep(original: Entry?, begin: LocalDateTime, finish: LocalDateTime,
                        nap: Boolean, fields: Map<String,String>) = transaction { db ->
        require(begin < finish && fields["source"] == "manual")
        val key = original?.key ?: "manual/${java.util.UUID.randomUUID()}"
        val next = Entry("sleep",key,begin,finish,nap.toString(),fields)
        val candidates = queryEntries(
            "kind='sleep' AND (entry_key=? OR (started < ? AND ended > ?))",
            arrayOf(key,finish.toString(),begin.toString()),null)
        if (original != null) {
            require(original.fields["source"] == "manual" && candidates.any { it == original }) {
                "Эта запись изменилась. Откройте её заново."
            }
        }
        val overlaps = candidates.filter { it.key != key && it.fields["source"] == "manual" &&
            it.start < finish && it.end > begin }
        if (overlaps.isNotEmpty()) {
            val same = overlaps.singleOrNull()
            if (original == null && same != null && same.start == begin && same.end == finish &&
                same.isDaySleep() == nap && same.sleepMinutes() == next.sleepMinutes()) return@transaction
            val other = overlaps.first()
            val interval = "${other.start.format(clockFormat)}–${other.end.format(clockFormat)}"
            throw IllegalArgumentException("Уже есть сон $interval. Измените время или откройте запись в истории.")
        }
        write(db,next,replace = original != null)
    }

    fun delete(entry: Entry) {
        writableDatabase.delete("entries", "kind = ? AND entry_key = ?", arrayOf(entry.kind, entry.key))
        revision.incrementAndGet()
    }

    private val healthRows = "entry_key LIKE 'hc/%' AND kind IN ('sleep','cycle','workout','pulseDay')"

    fun hasHealthCopy() = readableDatabase.rawQuery("SELECT 1 FROM entries WHERE $healthRows LIMIT 1",null)
        .use { it.moveToFirst() }

    fun removeHealth() {
        writableDatabase.delete("entries", healthRows, null)
        revision.incrementAndGet()
    }

    fun cycles(end: java.time.LocalDate, days: Int): List<Entry> =
        queryEntries("kind = ? AND ended >= ? AND ended < ?",arrayOf("cycle",end.minusDays(days.toLong()).toString(),
            end.plusDays(2).toString()),null)

    fun forDay(date: java.time.LocalDate) = cycles(date,1).filter { it.cycleDate()==date }

    fun during(from:java.time.LocalDate,to:java.time.LocalDate):List<Entry>{
        val first=from.toString()
        val limit=to.plusDays(1).toString()
        return queryEntries("((ended>=? AND ended<?) OR (started>=? AND started<?)) AND kind NOT IN ('settings','pulse','pulseDay','cycle','profile','bill','account','plan')",arrayOf(first,limit,first,limit),null)
            .filter{it.eventDate() in from..to}
    }

    // Called off the main thread. Stream BLE minutes, keeping no per-minute JSON in memory.
    fun bodyDays(end:LocalDate,count:Int=7):List<BodyDay>{
        val settings=list("settings",1).firstOrNull()?.fields.orEmpty()
        val goal=settings["goal"]?.toIntOrNull()?.takeIf{it in 1..1440}?:480
        val max=settings["maxPulse"]?.toIntOrNull()?.takeIf{it in 60..250}
        val from=end.minusDays(count+28L)
        val first=end.minusDays(count+2L)
        fun between(kind:String,start:LocalDate)=queryEntries("kind=? AND ended>=? AND ended<?",
            arrayOf(kind,start.toString(),end.plusDays(1).toString()),null)
        val frames=ArrayList<PulseMinute>()
        val nights=between("sleep",from)
        val range=if(nights.isEmpty())first else from
        readableDatabase.query("entries",arrayOf("started","fields"),
            "kind='pulse' AND ended>=? AND ended<? AND (ended>=? OR fields LIKE '%rmssd%')",
            arrayOf(range.toString(),end.plusDays(1).toString(),first.toString()),null,null,null).use{cursor->
            while(cursor.moveToNext()){
                val at=LocalDateTime.parse(cursor.getString(0))
                val values=JSONObject(cursor.getString(1))
                val map=values.keys().asSequence().associateWith{values.optString(it)}
                Entry("pulse","",at,at,"",map).bleMinute()?.let{frames.add(it)}
            }
        }
        for(row in between("pulseDay",first))frames.addAll(row.hcMinutes())
        return bodySeries(end,count,goal,max,nights,cycles(end,count+28),frames,between("workout",first))
    }

    fun all(): List<Entry> = queryEntries(null, null, null)
    fun list(kind: String, limit: Int): List<Entry> = queryEntries("kind = ?", arrayOf(kind),limit.toString())

    private fun queryEntries(where: String?, args: Array<String>?, limit: String?): List<Entry> =
        readableDatabase.query(
            "entries", arrayOf("kind", "entry_key", "started", "ended", "label", "fields"),
            where, args, null, null, "ended DESC", limit
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val fields = JSONObject(cursor.getString(5))
                    add(Entry(
                        cursor.getString(0), cursor.getString(1), LocalDateTime.parse(cursor.getString(2)),
                        LocalDateTime.parse(cursor.getString(3)), cursor.getString(4),
                        fields.keys().asSequence().associateWith(fields::getString),
                    ))
                }
            }
        }
}
