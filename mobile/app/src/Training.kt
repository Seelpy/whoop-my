package local.wearable.tracker

internal data class Lift(val name: String, val repeats: Int, val kg: Double) {
    val volume get() = repeats * kg
    val summary get() = "$name · $repeats × ${kg.toString().removeSuffix(".0")} кг"
    companion object {
        fun parse(row: String): Lift {
            val (name, reps, weight) = row.split('|').map { it.trim() }.also {
                require(it.size == 3) { "В каждой строке укажите упражнение, повторы и вес через |" }
            }
            require(name.isNotEmpty() && name.length <= 100) { "Укажите название упражнения" }
            val count = reps.toIntOrNull()
            val kg = weight.replace(',','.').toDoubleOrNull()
            require(count != null && count in 1..1000) { "Проверьте число повторений" }
            require(kg != null && kg in 0.0..2000.0) { "Укажите вес в кг. Для своего веса введите 0" }
            return Lift(name,count,kg)
        }
    }
}

internal data class Phase(val name: String, val remaining: Int, val round: Int)
internal data class IntervalPlan(val work: Int, val rest: Int, val rounds: Int, val breathing: Boolean) {
    fun at(seconds: Int): Phase? {
        val n = seconds / (work + rest)
        val second = seconds % (work + rest)
        if (n >= rounds || (!breathing && n == rounds - 1 && second >= work)) return null
        return if (second < work) Phase(if (breathing) "Вдох" else "Работа",work-second,n+1)
        else Phase(if (breathing) "Выдох" else "Отдых",work+rest-second,n+1)
    }
}
