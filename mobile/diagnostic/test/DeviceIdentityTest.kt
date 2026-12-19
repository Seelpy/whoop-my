package local.wearable.tracker.diagnostic

fun main() {
    check(DeviceIdentity.isWhoop(null, "whoop 5.0"))
    check(DeviceIdentity.isWhoop("WHOOP 4.0", "Спортивный браслет"))
    check(!DeviceIdentity.isWhoop(null, "Samsung Ring"))
    check(DeviceIdentity.family(listOf(DeviceIdentity.whoop4)) == "4.0")
    check(DeviceIdentity.family(listOf(DeviceIdentity.whoop5)) == "5.0 / MG")
    check(DeviceIdentity.family(listOf(DeviceIdentity.heart)) == null)
    check(DeviceIdentity.canRead(listOf(DeviceIdentity.whoop4), known = false, advertisesHeartRate = false))
    check(!DeviceIdentity.canRead(listOf(DeviceIdentity.heart), known = false, advertisesHeartRate = false))
    check(DeviceIdentity.canRead(listOf(DeviceIdentity.heart), known = false, advertisesHeartRate = true))
    check(!DeviceIdentity.canRead(emptyList(), known = false, advertisesHeartRate = true))
    check(DeviceIdentity.canRead(emptyList(), known = true, advertisesHeartRate = false))
    println("11 checks passed: WHOOP identity and selected GATT profiles")
}
