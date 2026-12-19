package local.wearable.tracker.diagnostic

fun main() {
    check(Measurements.heartRate(byteArrayOf(0, 68)) == HeartRate(68, emptyList(), null))
    check(Measurements.heartRate(byteArrayOf(0x1f, 4, 1, 0, 0, 0, 4, 0, 2)) == HeartRate(260, listOf(1000, 500), true, 0))
    check(Measurements.heartRate(byteArrayOf(4, 68))?.contact == false)
    check(Measurements.heartRate(byteArrayOf(0x10, 58, 0)) == null)
    check(Measurements.heartRate(byteArrayOf(0x10, 58)) == null)
    check(Measurements.heartRate(byteArrayOf(1, 68)) == null)
    check(Measurements.heartRate(byteArrayOf(8, 68, 0)) == null)
    check(Measurements.heartRate(byteArrayOf(0, 68, 0)) == null)
    check(Measurements.battery(byteArrayOf(100)) == 100)
    check(Measurements.battery(byteArrayOf(-1)) == null)
    check(Measurements.battery(byteArrayOf()) == null)
    println("11 BLE decoding checks passed")
}
