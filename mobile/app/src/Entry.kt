package local.wearable.tracker

import java.time.LocalDateTime

internal data class Entry(
    val kind: String,
    val key: String,
    val start: LocalDateTime,
    val end: LocalDateTime,
    val label: String,
    val fields: Map<String, String>,
)
