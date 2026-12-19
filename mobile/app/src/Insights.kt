package local.wearable.tracker

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters
import kotlin.math.abs
import kotlin.math.roundToInt

internal fun LocalDate.monday(): LocalDate = with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

internal fun Iterable<Entry>.dailyValues(metric: Trend): Map<LocalDate, Double> {
    val candidates = if (metric == Trend.SLEEP) mainNights(toList()) else sortedByDescending { it.end }
    val result = linkedMapOf<LocalDate, Double>()
    for (record in candidates) {
        val date = if (metric == Trend.SLEEP) record.end.toLocalDate() else record.cycleDate()
        val value = metric.read(record) ?: continue
        result.putIfAbsent(date,value)
    }
    return result
}

internal fun consecutive(dates: Set<LocalDate>, end: LocalDate): Int {
    var count = 0
    var date = end
    while (date in dates) { count++; date = date.minusDays(1) }
    return count
}

internal data class SleepBalance(
    val valid: Int, val shortfall: Int, val napMinutes: Int, val goalNights: Int,
    val deviation: Int?, val pairs: Int, val streak: Int
)
internal fun sleepBalance(rows: List<Entry>, goal: Int, day: LocalDate): SleepBalance {
    val main = mainNights(rows)
    val week = day.minusDays(6)..day
    val known = main.filter { it.end.toLocalDate() in week }.associateBy { it.end.toLocalDate() }
    val values = known.values.mapNotNull { it.sleepMinutes() }
    val differences = known.mapNotNull { (date,row) ->
        val before = known[date.minusDays(1)] ?: return@mapNotNull null
        val delta = abs(row.end.toLocalTime().toSecondOfDay()-before.end.toLocalTime().toSecondOfDay())/60
        minOf(delta,1440-delta)
    }
    val naps = rows.filter { it.isDaySleep() && it.end.toLocalDate() in week }.sumOf { it.sleepMinutes() ?: 0 }
    val met = main.filter { (it.sleepMinutes() ?: 0) >= goal }.map { it.end.toLocalDate() }.toSet()
    return SleepBalance(values.size,values.sumOf { (goal - it).coerceAtLeast(0) },naps,
        values.count { it >= goal },differences.takeIf { it.isNotEmpty() }?.average()?.roundToInt(),
        differences.size,consecutive(met,day))
}

internal data class Contrast(val yes: List<Double>, val no: List<Double>) {
    val delta get() = if (yes.size >= 5 && no.size >= 5) yes.average()-no.average() else null
}
internal fun Entry.answer(): Boolean? = when ((fields["Answered yes"] ?: fields["Answer"])?.trim()?.lowercase()) {
    "да","yes","true","1" -> true
    "нет","no","false","0" -> false
    else -> null
}

// One explicit answer per exposure date. Missing or free-form notes never stand for "no".
internal fun contrasts(rows: List<Entry>, habit: String, measurements: Map<LocalDate,Double>,
                       end: LocalDate, lag: Int): Contrast {
    val yes = mutableListOf<Double>()
    val no = mutableListOf<Double>()
    val answers = rows.filter { it.label.trim().equals(habit,true) && it.answer() != null }
        .sortedByDescending { it.start }.distinctBy { it.start.toLocalDate() }
    for (row in answers) {
        val date = row.start.toLocalDate().plusDays(lag.toLong())
        if (date !in end.minusDays(89)..end) continue
        val v = measurements[date] ?: continue
        if (row.answer() == true) yes.add(v) else no.add(v)
    }
    return Contrast(yes,no)
}

internal data class Goals(val nights: Int, val activity: Int, val habits: Int, val habit: String, val sleep: Int) {
    fun validate() {
        require(nights in 0..7 && activity in 0..7 && habits in 0..7 && nights+activity+habits>0) {
            "Укажите от 0 до 7 дней и хотя бы одну цель."
        }
        require(habit.length <= 90 && (habits == 0 || habit.isNotBlank())) { "Укажите привычку для цели." }
        require(sleep in 1..1440)
    }
    fun entry(date: LocalDate): Entry {
        validate()
        val monday = date.monday().atStartOfDay()
        return Entry("plan","week/${monday.toLocalDate()}",monday,monday.plusDays(6),"Неделя", mapOf(
            "nights" to nights.toString(),"activity" to activity.toString(),"habits" to habits.toString(),
            "habit" to habit, "sleep" to sleep.toString()))
    }
    companion object {
        fun from(row: Entry): Goals = with(row.fields) {
            Goals(getValue("nights").toInt(),getValue("activity").toInt(),getValue("habits").toInt(),
                getValue("habit"),getValue("sleep").toInt()).also { it.validate() }
        }
    }
}

internal fun weeklyCounts(goals: Goals, day: LocalDate, sleep: List<Entry>, sessions: List<Entry>, habits: List<Entry>): List<Int> {
    val range = day.monday()..day
    val n = mainNights(sleep).count { it.end.toLocalDate() in range && (it.sleepMinutes() ?: 0) >= goals.sleep }
    val active = sessions.filter { it.start.toLocalDate() in range }.map { it.start.toLocalDate() }.distinct().size
    val h = habits.filter { it.label.trim().equals(goals.habit,true) && it.start.toLocalDate() in range && it.answer()!=null }
        .sortedByDescending { it.start }.distinctBy { it.start.toLocalDate() }.count { it.answer() == true }
    return listOf(n,active,h)
}

// Keep all originals in history. Do not inflate the daily total with parallel imports.
internal fun dailyWorkouts(rows: List<Entry>): List<Entry> {
    val result = rows.filterNot { it.fields["source"]=="hc" }.toMutableList()
    rows.filter { it.fields["source"]=="hc" }.sortedByDescending { it.elapsedMinutes() }.forEach { candidate ->
        if (result.none { it.start < candidate.end && it.end > candidate.start }) result.add(candidate)
    }
    return result
}
