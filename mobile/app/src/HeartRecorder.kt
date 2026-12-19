package local.wearable.tracker

import java.time.LocalDateTime
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal class HeartRecorder {
    private var start: LocalDateTime? = null
    private var last: LocalDateTime? = null
    private var lastTick: Long? = null
    private var beats = 0L
    private var count = 0
    private var low = Int.MAX_VALUE
    private var high = 0
    private var previousRr: Int? = null
    private var squared = 0.0
    private var pairs = 0
    private var coverage = 0L

    fun gap() { previousRr = null; lastTick = null }

    fun sample(time: LocalDateTime, tick: Long, bpm: Int, intervals: List<Int>): Entry? {
        if (bpm !in 25..250) { gap(); return null }
        val finished = if (start?.withSecond(0)?.withNano(0) != time.withSecond(0).withNano(0)) flush() else null
        if (start == null) start = time
        val delta = lastTick?.let { tick - it }
        if (delta == null || delta !in 1..3000) previousRr = null else coverage += delta
        lastTick = tick
        last = time
        count++
        beats += bpm
        low = minOf(low, bpm)
        high = maxOf(high, bpm)
        if (intervals.isEmpty()) previousRr = null
        for (rr in intervals) {
            if (rr !in 300..2000) { previousRr = null; continue }
            previousRr?.let {
                val difference = rr - it
                if (kotlin.math.abs(difference) <= it * 0.25) {
                    squared += difference.toDouble() * difference
                    pairs++
                }
            }
            previousRr = rr
        }
        return finished
    }

    fun flush(): Entry? {
        val first = start ?: return null
        val values = mutableMapOf("source" to "ble", "count" to count.toString(),
            "avg" to (beats.toDouble() / count).roundToInt().toString(), "min" to low.toString(),
            "max" to high.toString(), "ms" to coverage.toString(), "pairs" to pairs.toString())
        if (coverage >= 45000 && pairs >= 30) values["rmssd"] = sqrt(squared / pairs).roundToInt().toString()
        val entry = Entry("pulse", "ble/$first", first, last ?: first, "", values)
        start = null
        last = null
        beats = 0
        count = 0
        low = Int.MAX_VALUE
        high = 0
        squared = 0.0
        coverage = 0
        pairs = 0
        gap()
        return entry
    }
}
