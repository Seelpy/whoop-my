package local.wearable.tracker.diagnostic

fun main() {
    val csv = """
        Sleep onset,Wake onset,Nap,Asleep duration (min),Sleep performance %,Note
        2026-12-15 22:00:00,2026-12-16 05:00:00,false,400,86,"with, comma"
        2026-12-17 13:15:00,2026-12-17 13:55:00,true,35,,
        2026-12-16 21:00:00,2026-12-17 05:05:00,false,470,94,
        2026-12-18 07:00:00,2026-12-18 05:05:00,false,800,99,
    """.trimIndent()
    val last = SleepPreview.read(csv.byteInputStream()) ?: error("expected a night")
    check(last.start.dayOfMonth == 16 && last.end.dayOfMonth == 17)
    check(last.end.hour == 5 && last.end.minute == 5)
    check(last.minutes == 470 && last.score == 94)
    check(SleepPreview.read(csv.lineSequence().take(2).joinToString("\r\n", prefix = "\uFEFF").byteInputStream())?.minutes == 400)
    check(SleepPreview.read(csv.lineSequence().first().byteInputStream()) == null)
    check(runCatching { SleepPreview.read("not,here".byteInputStream()) }.isFailure)
    check(runCatching { SleepPreview.read(ByteArray(2 * 1024 * 1024 + 1).inputStream()) }.isFailure)
    println("7 WHOOP CSV preview checks passed")
}
