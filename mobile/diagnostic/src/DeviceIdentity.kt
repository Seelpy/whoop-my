package local.wearable.tracker.diagnostic

import java.util.UUID

internal object DeviceIdentity {
    val whoop4: UUID = UUID.fromString("61080001-8d6d-82b8-614a-1c8cb0f8dcc6")
    val whoop5: UUID = UUID.fromString("fd4b0001-cce1-4033-93ce-002d5875f58a")
    val heart: UUID = UUID.fromString("0000180d-0000-1000-8000-00805f9b34fb")

    fun family(services: Collection<UUID>): String? = when {
        whoop4 in services -> "4.0"
        whoop5 in services -> "5.0 / MG"
        else -> null
    }

    fun isWhoop(vararg names: String?): Boolean = names.any { it?.contains("WHOOP", ignoreCase = true) == true }

    fun canRead(services: Collection<UUID>, known: Boolean, advertisesHeartRate: Boolean): Boolean =
        family(services) != null || known || (advertisesHeartRate && heart in services)
}

internal enum class DeviceSource(val label: String) {
    CONNECTED("Уже подключено к Samsung"),
    SAVED("Ваш сохранённый браслет"),
    BONDED("Сопряжено с Samsung"),
    NEARBY("Обнаружено рядом")
}
