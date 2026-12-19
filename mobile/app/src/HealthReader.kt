package local.wearable.tracker

import android.content.Context
import android.content.pm.PackageManager
import android.health.connect.*
import android.health.connect.datatypes.*
import android.health.connect.datatypes.Record
import android.health.connect.datatypes.ExerciseSessionType.*
import android.health.connect.datatypes.SleepSessionRecord.StageType.*
import android.os.OutcomeReceiver
import java.time.Duration
import java.time.Period
import java.time.LocalDate
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.Executor

internal val healthWorker by lazy { java.util.concurrent.Executors.newSingleThreadExecutor() }

internal class HealthReader(private val context: Context, private val executor: Executor) {
    private val manager = context.getSystemService(HealthConnectManager::class.java)
    private val end = Instant.now()
    private val range = TimeInstantRangeFilter.Builder().setStartTime(end.minus(Duration.ofDays(29))).setEndTime(end).build()
    private val records = mutableListOf<Entry>()
    private fun permitted(permission: String) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    var missed = 0
        private set
    fun read(done: (Result<List<Entry>>) -> Unit) {
        val tasks = ArrayDeque<() -> Unit>()
        fun next() {
            if (tasks.isEmpty()) done(Result.success(records))
            else tasks.removeFirst().invoke()
        }
        fun skip() {
            missed++
            next()
        }
        fun <T: Record> load(type: Class<T>, finish:()->Unit={}, transform: (T) -> Entry?) {
            fun page(token: Long?) {
                try {
                    val request = ReadRecordsRequestUsingFilters.Builder(type).setTimeRangeFilter(range).setPageSize(500)
                    if (token != null) request.setPageToken(token)
                    manager.readRecords(request.build(), executor, object : OutcomeReceiver<ReadRecordsResponse<T>, HealthConnectException> {
                        override fun onResult(result: ReadRecordsResponse<T>) {
                            try {
                                records.addAll(result.records.mapNotNull(transform))
                                if (result.nextPageToken == -1L) {finish();next()} else page(result.nextPageToken)
                            } catch (e: Exception) { skip() }
                        }
                        override fun onError(error: HealthConnectException) = skip()
                    })
                } catch (e: Exception) { skip() }
            }
            tasks.add { page(null) }
        }
        // Ask the platform for daily totals. Adding raw samples would count overlapping providers twice.
        fun <T: Any> daily(type: AggregationType<T>, metric: Trend, value: (T) -> Double) {
            tasks.add {
                try {
                val until = LocalDateTime.ofInstant(end,ZoneId.systemDefault())
                val interval = LocalTimeRangeFilter.Builder().setStartTime(until.toLocalDate().minusDays(28).atStartOfDay())
                    .setEndTime(until).build()
                val request = AggregateRecordsRequest.Builder<T>(interval).addAggregationType(type).build()
                    manager.aggregateGroupByPeriod(request,Period.ofDays(1),executor,
                        object : OutcomeReceiver<List<AggregateRecordsGroupedByPeriodResponse<T>>,HealthConnectException> {
                            override fun onResult(result: List<AggregateRecordsGroupedByPeriodResponse<T>>) {
                                try {
                                    for (bucket in result) {
                                        val raw = bucket.get(type) ?: continue
                                        val origin = bucket.getDataOrigins(type).map { it.packageName }.sorted().joinToString(", ")
                                        val date = bucket.startTime.toLocalDate()
                                        dailyMetric(metric,date,value(raw),origin)?.let(records::add)
                                    }
                                    next()
                                } catch (e: Exception) { skip() }
                            }
                            override fun onError(error: HealthConnectException) = skip()
                        })
                } catch (e: Exception) { skip() }
            }
        }
        if (permitted(HealthPermissions.READ_STEPS)) daily(StepsRecord.STEPS_COUNT_TOTAL,Trend.STEPS) { it.toDouble() }
        if (permitted(HealthPermissions.READ_DISTANCE)) daily(DistanceRecord.DISTANCE_TOTAL,Trend.DISTANCE) { it.inMeters/1000 }
        if (permitted(HealthPermissions.READ_TOTAL_CALORIES_BURNED)) daily(TotalCaloriesBurnedRecord.ENERGY_TOTAL,Trend.ENERGY) { it.inCalories/1000 }
        if (permitted(HealthPermissions.READ_HYDRATION)) daily(HydrationRecord.VOLUME_TOTAL,Trend.HYDRATION) { it.inLiters*1000 }
        if (permitted(HealthPermissions.READ_ACTIVE_CALORIES_BURNED)) daily(ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL,Trend.ACTIVE) { it.inCalories/1000 }
        if (permitted(HealthPermissions.READ_ELEVATION_GAINED)) daily(ElevationGainedRecord.ELEVATION_GAINED_TOTAL,Trend.GAIN) { it.inMeters }
        if (permitted(HealthPermissions.READ_HEIGHT)) load(HeightRecord::class.java) {
            vital(it,it.time,Trend.HEIGHT.field,decimal(it.height.inMeters*100))
        }
        if (permitted(HealthPermissions.READ_LEAN_BODY_MASS)) load(LeanBodyMassRecord::class.java) {
            vital(it,it.time,Trend.LEAN.field,decimal(it.mass.inGrams/1000))
        }
        if (permitted(HealthPermissions.READ_WEIGHT)) load(WeightRecord::class.java) {
            vital(it,it.time,Trend.WEIGHT.field,decimal(it.weight.inGrams/1000))
        }
        if (permitted(HealthPermissions.READ_BODY_FAT)) load(BodyFatRecord::class.java) {
            vital(it,it.time,Trend.FAT.field,decimal(it.percentage.value))
        }
        if (permitted(HealthPermissions.READ_RESPIRATORY_RATE)) load(RespiratoryRateRecord::class.java) {
            vital(it,it.time,Trend.RESP.field,decimal(it.rate))
        }
        if (permitted(HealthPermissions.READ_OXYGEN_SATURATION)) load(OxygenSaturationRecord::class.java) {
            vital(it,it.time,Trend.SPO2.field,decimal(it.percentage.value))
        }
        if (permitted(HealthPermissions.READ_VO2_MAX)) load(Vo2MaxRecord::class.java) {
            vital(it,it.time,Trend.VO2.field,decimal(it.vo2MillilitersPerMinuteKilogram))
        }
        if (permitted(HealthPermissions.READ_EXERCISE)) load(ExerciseSessionRecord::class.java) { convertSession(it,end) }
        if(permitted(HealthPermissions.READ_HEART_RATE)){
            val minutes=HeartBuckets()
            val zone=ZoneId.systemDefault()
            load(HeartRateRecord::class.java,{records.addAll(minutes.entries())}){record->
                val provider=record.metadata.dataOrigin.packageName
                for(sample in record.samples)if(!sample.time.isAfter(end) && sample.time>=end.minus(Duration.ofDays(29))){
                    minutes.add(provider,LocalDateTime.ofInstant(sample.time,zone),sample.beatsPerMinute.toInt())
                }
                null
            }
        }
        if (permitted(HealthPermissions.READ_SLEEP)) load(SleepSessionRecord::class.java) { convertSleep(it,end) }
        if (permitted(HealthPermissions.READ_RESTING_HEART_RATE)) load(RestingHeartRateRecord::class.java) {
            vital(it, it.time, "Resting heart rate (bpm)", it.beatsPerMinute.toString())
        }
        if (permitted(HealthPermissions.READ_HEART_RATE_VARIABILITY)) load(HeartRateVariabilityRmssdRecord::class.java) {
            vital(it, it.time, "Heart rate variability (ms)", it.heartRateVariabilityMillis.toString())
        }
        next()
    }

    private fun vital(record: Record, time: Instant, name: String, value: String): Entry {
        val local = LocalDateTime.ofInstant(time, ZoneId.systemDefault())
        return Entry("cycle", "hc/${record.metadata.id}", local, local, "", mapOf(
            "source" to "hc", "origin" to record.metadata.dataOrigin.packageName, name to value))
    }

}

internal fun convertSleep(record: SleepSessionRecord, end: Instant): Entry? {
    val elapsed = Duration.between(record.startTime, record.endTime).seconds
    if (elapsed !in 60..86400 || record.endTime > end) return null
    val totals = mutableMapOf<String, Long>()
    val stages = record.stages.sortedBy { it.startTime }
    var previous = record.startTime
    var complete = stages.isNotEmpty()
    for (stage in stages) {
        if (previous != stage.startTime || stage.endTime > record.endTime) complete = false
        previous = stage.endTime
        val key = when (stage.type) {
            STAGE_TYPE_AWAKE, STAGE_TYPE_AWAKE_IN_BED, STAGE_TYPE_AWAKE_OUT_OF_BED -> "Awake duration (min)"
            STAGE_TYPE_SLEEPING_LIGHT -> "Light sleep duration (min)"
            STAGE_TYPE_SLEEPING_DEEP -> "Deep (SWS) duration (min)"
            STAGE_TYPE_SLEEPING_REM -> "REM duration (min)"
            STAGE_TYPE_SLEEPING -> "sleep"
            else -> { complete = false; continue }
        }
        totals[key] = (totals[key] ?: 0L) + Duration.between(stage.startTime, stage.endTime).seconds
    }
    val fields = mutableMapOf("source" to "hc", "origin" to record.metadata.dataOrigin.packageName,
        "elapsed" to (elapsed / 60).toString())
    if (complete && previous == record.endTime) {
        // Relative offsets only. Skip uncertain or incomplete stage timelines.
        if (record.startZoneOffset == record.endZoneOffset) {
            val deep = stages.filter { it.type == STAGE_TYPE_SLEEPING_DEEP }.joinToString(";") {
                Duration.between(record.startTime,it.startTime).seconds.toString() + "," +
                    Duration.between(record.startTime,it.endTime).seconds
            }
            if (deep.isNotEmpty()) fields["deepWindows"] = deep
        }
        val slept = elapsed - (totals["Awake duration (min)"] ?: 0L)
        fields["Asleep duration (min)"] = (slept / 60).toString()
        for ((name, seconds) in totals) if (name != "sleep") fields[name] = (seconds / 60).toString()
    }
    return Entry("sleep", "hc/${record.metadata.id}", LocalDateTime.ofInstant(record.startTime, record.startZoneOffset),
        LocalDateTime.ofInstant(record.endTime, record.endZoneOffset), "false", fields)
}

private fun decimal(value: Double) = java.math.BigDecimal.valueOf(value)
    .setScale(2,java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()

internal fun dailyMetric(metric: Trend, day: LocalDate, value: Double, origin: String): Entry? {
    if (value !in metric.bounds || metric !in setOf(Trend.STEPS,Trend.DISTANCE,Trend.ENERGY,Trend.HYDRATION,Trend.ACTIVE,Trend.GAIN)) return null
    return Entry("cycle","hc/daily/${metric.name}/$day",day.atStartOfDay(),day.atStartOfDay(),"",
        mapOf("source" to "hc","origin" to origin.ifBlank { "Сводка за день" },metric.field to decimal(value)))
}

internal fun convertSession(item: ExerciseSessionRecord, now: Instant): Entry? {
    val seconds = Duration.between(item.startTime,item.endTime).seconds
    if (item.endTime>now || seconds !in 1..604800 || item.metadata.id.isBlank()) return null
    val fallback = when (item.exerciseType) {
        EXERCISE_SESSION_TYPE_BIKING, EXERCISE_SESSION_TYPE_BIKING_STATIONARY -> "Велосипед"
        EXERCISE_SESSION_TYPE_RUNNING, EXERCISE_SESSION_TYPE_RUNNING_TREADMILL -> "Бег"
        EXERCISE_SESSION_TYPE_WALKING -> "Ходьба"
        EXERCISE_SESSION_TYPE_SWIMMING_OPEN_WATER, EXERCISE_SESSION_TYPE_SWIMMING_POOL -> "Плавание"
        EXERCISE_SESSION_TYPE_YOGA -> "Йога"
        EXERCISE_SESSION_TYPE_STRENGTH_TRAINING -> "Силовая"
        EXERCISE_SESSION_TYPE_HIKING -> "Поход"
        EXERCISE_SESSION_TYPE_ROWING, EXERCISE_SESSION_TYPE_ROWING_MACHINE -> "Гребля"
        else -> "Тренировка"
    }
    val start=LocalDateTime.ofInstant(item.startTime,item.startZoneOffset)
    val end=LocalDateTime.ofInstant(item.endTime,item.endZoneOffset)
    return Entry("workout","hc/session/${item.metadata.id}",start,end,
        item.title?.toString()?.trim()?.take(120)?.ifEmpty { fallback } ?: fallback,
        mapOf("source" to "hc","origin" to item.metadata.dataOrigin.packageName,
            "Duration (sec)" to seconds.toString(),"exerciseType" to item.exerciseType.toString()))
}
