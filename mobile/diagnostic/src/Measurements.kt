package local.wearable.tracker.diagnostic

import local.wearable.tracker.Signals

internal data class HeartRate(val bpm: Int, val intervalsMs: List<Int>, val contact: Boolean?,
                              val energyKj: Int? = null)
internal object Measurements {
    fun heartRate(data: ByteArray): HeartRate? = Signals.decode(data)?.let {
        HeartRate(it.bpm,it.intervals,it.contact,it.energyKj)
    }
    fun battery(data: ByteArray): Int? = Signals.battery(data)
}
