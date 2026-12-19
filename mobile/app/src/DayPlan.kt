package local.wearable.tracker

import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlin.math.roundToInt

internal val clockFormat = DateTimeFormatter.ofPattern("HH:mm")

internal data class DayPlan(val wake: LocalTime, val goal: Int, val latency: Int, val radius: Int) {
    val asleep: LocalTime get() = wake.minusMinutes(goal.toLong())
    val bed: LocalTime get() = asleep.minusMinutes(latency.toLong())
    val window: String get() = listOf(wake.minusMinutes(radius.toLong()), wake.plusMinutes(radius.toLong()))
        .joinToString("–") { it.format(clockFormat) }
}

internal fun Entry.sleepMinutes() = fields["Asleep duration (min)"]?.toIntOrNull()?.takeIf { it in 1..1440 }

internal fun Entry.elapsedMinutes(): Int = fields["elapsed"]?.toIntOrNull()
    ?: Duration.between(start, end).toMinutes().toInt()

internal fun Entry.isDaySleep() = label.lowercase() in setOf("true","yes","1")

internal fun mainNights(records: List<Entry>): List<Entry> =
    records.filterNot { it.isDaySleep() }.groupBy { it.end.toLocalDate() }.values.map { choices ->
        choices.maxWith(compareBy<Entry> { it.fields["source"] == "manual" }
            .thenBy { it.sleepMinutes() ?: it.elapsedMinutes() }.thenBy { it.end })
    }.sortedByDescending { it.end }

internal data class DayReport(val night: Entry?, val plan: DayPlan, val workouts: List<Entry>) {
    val slept = night?.sleepMinutes()
    val goalPercent = slept?.let {
        val rounded = (it * 100.0 / plan.goal).roundToInt()
        if (it < plan.goal) rounded.coerceAtMost(99) else rounded
    }
    val deficit = slept?.let { (plan.goal - it).coerceAtLeast(0) }
    val trainingSeconds = workouts.mapNotNull { item ->
        item.fields["Duration (sec)"]?.toLongOrNull() ?: item.fields["Duration (min)"]?.toLongOrNull()?.times(60)
    }.sum()
    val volume = workouts.sumOf { it.fields["volume"]?.toDoubleOrNull() ?: 0.0 }
}

internal data class WeekSummary(val mornings: Map<LocalDate, Morning>, val end: LocalDate, val days: Int) {
    val start = maxOf(end.minusDays(days - 1L), mornings.keys.minOrNull() ?: end)
    val entries = mornings.filterKeys { it in start..end }.values
    val confirmed = entries.filter { it.confirmed }
    val successes = confirmed.count { it.success }
    val excluded = entries.count { it.excluded }
    val missing = if (mornings.isEmpty()) 0 else (end.toEpochDay() - start.toEpochDay() + 1).toInt() - confirmed.size - excluded
    val medianDeviation = confirmed.map { abs(it.offset) }.sorted().let {
        if (it.isEmpty()) null else (it[(it.size - 1) / 2] + it[it.size / 2]) / 2.0
    }
}
