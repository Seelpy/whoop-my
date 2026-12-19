package local.wearable.tracker

import java.time.LocalDate
import java.time.LocalDateTime

internal enum class Trend(val label: String, val unit: String, val kind: String, val field: String, val bounds: ClosedFloatingPointRange<Double>) {
    SLEEP("Сон", "мин", "sleep", "Asleep duration (min)", 1.0..1440.0),
    RECOVERY("Восстановление WHOOP", "%", "cycle", "Recovery score %", 0.0..100.0),
    STRAIN("Нагрузка WHOOP", "баллы", "cycle", "Day Strain", 0.0..21.0),
    HRV("HRV", "мс", "cycle", "Heart rate variability (ms)", 1.0..1000.0),
    RHR("Пульс покоя","уд/мин","cycle","Resting heart rate (bpm)",1.0..400.0),
    STEPS("Шаги","шагов","cycle","Steps",0.0..1000000.0),
    DISTANCE("Дистанция","км","cycle","Distance (km)",0.0..10000.0),
    ENERGY("Расход энергии","ккал","cycle","Energy (kcal)",0.0..100000.0),
    RESP("Частота дыхания","вдохов/мин","cycle","Respiratory rate (rpm)",0.0..200.0),
    SPO2("SpO₂","%","cycle","Blood oxygen %",0.0..100.0),
    WEIGHT("Масса тела","кг","cycle","Weight (kg)",0.1..1000.0),
    FAT("Доля жира","%","cycle","Body fat %",0.0..100.0),
    VO2("VO₂ max","мл/кг/мин","cycle","VO2 max",0.0..200.0),
    HYDRATION("Вода","мл","cycle","Water (ml)",0.0..100000.0),
    ACTIVE("Активная энергия","ккал","cycle","Active (kcal)",0.0..100000.0),
    GAIN("Набор высоты","м","cycle","Elevation (m)",0.0..100000.0),
    HEIGHT("Рост","см","cycle","Height (cm)",1.0..300.0),
    LEAN("Безжировая масса","кг","cycle","Lean (kg)",0.0..1000.0);

    fun read(entry: Entry): Double? = (entry.fields[field]
        ?: if (this == STRAIN) entry.fields["Day strain"] else null)
        ?.replace(',', '.')?.toDoubleOrNull()?.takeIf { it in bounds }
}

internal fun Entry.cycleDate(): LocalDate {
    val wake = fields["Wake onset"] ?: return start.toLocalDate()
    return runCatching { LocalDateTime.parse(wake.replace(' ', 'T')).toLocalDate() }.getOrDefault(start.toLocalDate())
}
