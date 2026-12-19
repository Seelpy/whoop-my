package local.wearable.tracker

import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime

internal data class Estimates(
    val sleep: Int? = null,
    val recovery: Int? = null,
    val nights: Int = 0,
    val reserve: Double? = null,
    val workout: Double? = null,
    val lastCycle: Double? = null,
    val sleepNeed: Int? = null,
)

// Build once for the entire requested range. Keep different Health Connect providers isolated.
internal class Estimator(sleeps: List<Entry>, frames: List<PulseMinute>,
        private val sessions: List<Entry>, private val maximum: Int?,
        private val groups: Map<String, List<PairReading>>) {
    private val nights = mainNights(sleeps).associateBy { it.end.toLocalDate() }
    private val naps = sleeps.filter { it.isDaySleep() }
    private val byDay = frames.groupBy { it.at.toLocalDate() }
    private val bleMinutes = frames.filter { it.ble && it.rr != null }.sortedBy { it.at }
    private val histories = mutableMapOf<String?, Map<LocalDate,RitmLab.Night>>()

    private fun history(source: String?) = histories.getOrPut(source) {
        val readings = groups[source].orEmpty().associateBy { it.date }
        nights.mapNotNull { (date, record) -> night(record,readings[date])?.let { date to it } }.toMap()
    }

    private fun night(e: Entry, p: PairReading?): RitmLab.Night? {
        val d = e.end.toLocalDate()
        val slept = e.sleepMinutes() ?: return null
        val inBed = e.fields["In bed duration (min)"]?.toIntOrNull() ?: e.elapsedMinutes()
        // Retain the original pair for fallback only if it is a Health Connect pair.
        val weighted = if (p?.source == "ble") {
            val spans = e.fields["deepWindows"]?.split(";").orEmpty().mapNotNull { item ->
                val a = item.substringBefore(",").toLongOrNull() ?: return@mapNotNull null
                val b = item.substringAfter(",").toLongOrNull() ?: return@mapNotNull null
                a until b
            }
            val window = Overnight(Duration.between(e.start,e.end).toMinutes().toInt())
            var i = bleMinutes.binarySearchBy(e.start) { it.at }
            if (i < 0) i = -i-1
            while (i < bleMinutes.size && bleMinutes[i].at < e.end) {
                val point = bleMinutes[i++]
                val offset = Duration.between(e.start,point.at).seconds
                if (point.at.plusMinutes(1) > e.end) continue
                val rr = point.rr ?: continue
                window.record((offset/60).toInt(),point.seconds,point.bpm.toDouble(),rr.toDouble(),
                    spans.any { offset in it })
            }
            window.result()
        } else null
        val hrv = if (p?.source == "ble") weighted?.hrv else p?.hrv
        val pulse = if (p?.source == "ble") weighted?.pulse else p?.pulse
        return RitmLab.Night(d.toEpochDay(), e.start.hour*60+e.start.minute,
            e.end.hour*60+e.end.minute, slept, inBed, hrv ?: Double.NaN,
            pulse ?: Double.NaN, p?.source.orEmpty())
    }

    fun estimate(day: LocalDate, source: String?, goal: Int, resting: Double?, measured: MeasuredLoad): Estimates {
        val main = nights[day]
        val history = history(source)
        val score = RitmLab.evaluate(history[day],history.values.toList())
        val signal = Signals.Day(resting?.toInt() ?: 0, maximum ?: 0)
        for (f in byDay[day].orEmpty()) signal.add(f.at.hour*60+f.at.minute, f.bpm, f.seconds, f.ble)
        // Never replace a longer workout record with a short fragment of the day.
        val reserve = signal.experimentalScore()?.takeIf { signal.seconds() >= measured.seconds }
        val workout = if (reserve == null && measured.score != null)
            sessionsFor(day.atStartOfDay(),day.plusDays(1).atStartOfDay(),sessions)?.estimate(false,0.0,0.0,0.0)
            else null
        val previous = nights[day.minusDays(1)]
        val cycle = if (main != null && previous != null && previous.end <= main.start) {
            val from = previous.start.toLocalDate()
            val span = (0L..3L).flatMap { byDay[from.plusDays(it)].orEmpty() }
            closedCycle(previous.start, main.start, span, sessions)
        } else null
        val need = if (cycle != null && previous != null && main != null && goal in 180..900) {
            val credit = naps.filter { it.start >= previous.end && it.end <= main.start }
                .distinctBy { it.start to it.end }.map { it.sleepMinutes() }
            val slept = previous.sleepMinutes()
            if (slept != null && credit.none { it == null } && credit.filterNotNull().sum() in 0..1439) {
                val debt = RitmLab.nextDebt(goal.toDouble(),slept.toDouble(),
                    (previous.fields["REM duration (min)"]?.toDoubleOrNull() ?: 0.0) > 113.333333)
                RitmLab.need(goal.toDouble(),cycle,debt,credit.filterNotNull().sum().toDouble())
                    .toInt().takeIf { it in 180..900 }
            } else null
        } else null
        return Estimates(score.sleep,score.recovery,score.pairs,reserve,workout,cycle,need)
    }
}

private fun closedCycle(start: LocalDateTime, end: LocalDateTime, frames: List<PulseMinute>,
                     sessions: List<Entry>): Double? {
    val seconds = Duration.between(start,end).seconds
    if (seconds !in 43200L..129600L) return null
    val points = frames.asSequence().filter { it.at >= start && it.at < end &&
        it.seconds in 1..60 && it.bpm in 25..250 }
        .groupBy { it.at.withSecond(0).withNano(0) }.values.map { samples ->
            samples.maxWith(compareBy<PulseMinute> { it.ble }.thenBy { it.seconds })
        }
    val covered = points.sumOf { it.seconds }
    if (covered < 0.9*seconds) return null
    val events = sessionsFor(start,end,sessions) ?: return null
    return events.estimate(true,points.sumOf { it.bpm.toDouble()*it.seconds }/covered,
        points.maxOf { it.bpm }.toDouble(),seconds/3600.0)
}

private fun sessionsFor(start: LocalDateTime, end: LocalDateTime, sessions: List<Entry>): RitmLab.Sessions? {
    val events = RitmLab.Sessions()
    var lastEnd = start
    for (entry in sessions.filter { it.kind == "workout" && it.start < end && it.end > start }.sortedBy { it.start }) {
        if (entry.start < lastEnd || entry.end > end) return null
        val f = entry.fields
        val duration = f["Duration (sec)"]?.toDoubleOrNull() ?: return null
        val recorded = f["HR observations"]?.toDoubleOrNull() ?: return null
        if (duration <= 0 || recorded !in (duration*0.9)..duration ||
            duration > Duration.between(entry.start,entry.end).seconds+1) return null
        val allZones = (0..5).map { f["Zone $it (sec)"]?.toIntOrNull() ?: return null }
        if (allZones.any { it !in 0..86400 } || allZones.sum().toDouble() != recorded) return null
        val avg = f["Average HR (bpm)"]?.toDoubleOrNull() ?: return null
        val peak = f["Max HR (bpm)"]?.toDoubleOrNull() ?: return null
        val zones = DoubleArray(5) { allZones[it+1]/60.0 }
        try { events.add(duration/60.0,avg,peak,zones) }
        catch (_: IllegalArgumentException) { return null }
        lastEnd = entry.end
    }
    return events
}
