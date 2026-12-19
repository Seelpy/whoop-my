package local.wearable.tracker

import java.time.LocalDate
import java.time.LocalDateTime

internal fun Entry.eventDate(): LocalDate = when(kind) {
    "workout","journal" -> start.toLocalDate()
    "cycle" -> cycleDate()
    else -> end.toLocalDate()
}
internal fun Entry.eventTime(): LocalDateTime = if(kind in setOf("workout","journal")) start else end
internal fun Entry.categoryName() = fields["category"].orEmpty().trim().ifBlank { "Без категории" }

internal data class Ledger(val records:List<Entry>, val unit:String) {
    val items = records.filter { it.kind=="money" && it.currency()==unit }
    val spent = netExpense(items,unit)
    val earned = items.filter { it.fields["type"]=="income" }.sumOf { it.amount() }
    val breakdown = items.filter { it.fields["type"] in setOf("expense","fee","refund") }
        .groupBy { it.categoryName() }.map { (name,list)-> name to netExpense(list,unit) }
        .sortedByDescending { it.second }
    val canDrawRing = spent>0 && breakdown.all { it.second>=0 }
}

internal fun dailyEvents(rows: List<Entry>, day:LocalDate, money:Boolean, thoughts:Boolean):List<Entry> {
    val records=rows.filter{it.eventDate()==day}
    val sleep=records.filter{it.kind=="sleep"}
    val primary=mainNights(sleep).firstOrNull()
    val sessions=dailyWorkouts(records.filter{it.kind=="workout"})
    return records.filter {
        when(it.kind){
            "money" -> money
            "thought" -> thoughts
            "sleep" -> it==primary || it.isDaySleep()
            "workout" -> it in sessions
            "exercise","morning","ritual","tension","journal","reflection","intention" -> true
            else -> false
        }
    }.sortedBy{it.eventTime()}
}
