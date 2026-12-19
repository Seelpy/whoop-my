package local.wearable.tracker

import java.time.LocalDate
import java.time.LocalTime

fun main() {
    val day = LocalDate.of(2026,12,18)
    val end = day.atTime(5,0)
    val plan = DayPlan(end.toLocalTime(),480,15,15)
    check(plan.bed == LocalTime.of(20,45))
    check(plan.window == "04:45–05:15")
    val main = Entry("sleep","a",end.minusHours(8),end,"false",mapOf("source" to "manual","Asleep duration (min)" to "455"))
    val nap = main.copy(label="true",key="b",end=day.atTime(13,0))
    val other = main.copy(key="c",fields=mapOf("source" to "hc"))
    check(mainNights(listOf(nap,main,other)) == listOf(main))
    check(DayReport(other,plan,emptyList()).slept == null)
    check(DayReport(main,plan,emptyList()).deficit == 25)
    fun progress(minutes: Int) = DayReport(main.copy(fields = mapOf("Asleep duration (min)" to minutes.toString())),plan,emptyList()).goalPercent
    check(progress(479) == 99)
    check(progress(480) == 100)
    check(progress(504) == 105)
    check(WeekSummary(emptyMap(),day,7).missing == 0)
    val entry = Morning(plan.wake,Cause.SELF,plan.wake,15,null,null,false,false)
    check(WeekSummary(mapOf(day to entry),day,30).missing == 0)
    check(WeekSummary(mapOf(day.minusDays(2) to entry,day to entry),day,7).missing == 1)
    val heart = HeartRecorder()
    for (i in 0..50) heart.sample(end.plusSeconds(i.toLong()),i*1000L,60,listOf(if (i%2 == 0) 1000 else 960))
    val first = heart.flush()!!
    check(first.fields["rmssd"] == "40")
    check(first.fields["ms"] == "50000")
    check(heart.flush() == null)
    heart.sample(end,1000,70,listOf(880))
    heart.sample(end.plusSeconds(5),6000,75,listOf(780))
    val interrupted = heart.flush()!!
    check(interrupted.fields["pairs"] == "0")
    check(interrupted.fields["ms"] == "0")
    check("rmssd" !in interrupted.fields)
    check(Lift.parse("Жим|10|40,5").volume == 405.0)
    check(runCatching { Lift.parse("Жим|10|NaN") }.isFailure)
    val timer = IntervalPlan(30,10,2,false)
    check(timer.at(30) == Phase("Отдых",10,1))
    check(timer.at(40) == Phase("Работа",30,2))
    check(timer.at(70) == null)
    check(IntervalPlan(4,6,1,true).at(9) == Phase("Выдох",1,1))
    println("23 checks passed: daily plan, overnight boundary, missing data, pulse, training and timers")
}
