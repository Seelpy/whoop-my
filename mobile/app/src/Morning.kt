package local.wearable.tracker

import java.time.LocalTime
import kotlin.math.abs

internal enum class Cause(val title: String) {
    SELF("Сам"), ALARM("Будильник"), OTHER("Разбудило другое"), UNKNOWN("Не уверен")
}

internal data class Morning(
    val wake: LocalTime,
    val cause: Cause,
    val target: LocalTime,
    val radius: Int,
    val alertness: Int?,
    val alertAfter: Int?,
    val externalAlarm: Boolean?,
    val excluded: Boolean,
    val reservePlanned: Boolean = false,
    val reserveFiredBeforeWake: Boolean = false,
) {
    val offset: Int get() {
        val minutes = wake.toSecondOfDay() / 60 - target.toSecondOfDay() / 60
        return Math.floorMod(minutes + 720, 1440) - 720
    }
    val confirmed get() = !excluded && cause != Cause.UNKNOWN && !(cause == Cause.SELF && reserveFiredBeforeWake)
    val success get() = confirmed && cause == Cause.SELF && abs(offset) <= radius
    val beforeReserve get() = success && reservePlanned && !reserveFiredBeforeWake
    val withoutAlarm get() = success && !reservePlanned && !reserveFiredBeforeWake && externalAlarm == false
}
