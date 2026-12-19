package local.wearable.tracker
import java.time.*
fun main(){
    val d=LocalDate.of(2026,12,18)
    val wake=LocalTime.of(5,0); val bed=LocalTime.of(20,45)
    fun phase(h:Int,m:Int)=dayPhase(d.atTime(h,m),wake,bed,null,false)
    check(phase(0,1)==DayPhase.NIGHT)
    check(phase(5,0)==DayPhase.MORNING)
    check(phase(12,0)==DayPhase.DAY)
    check(phase(18,44)==DayPhase.EVENING)
    check(phase(18,45)==DayPhase.BED)
    check(dayPhase(d.atTime(9,30),wake,bed,d.atTime(9,0),false)==DayPhase.MORNING)
    check(dayPhase(d.atTime(12,0),wake,bed,null,true)==DayPhase.NIGHT)
    check(cents("10,50")==1050L && money(1050)=="10,5")
    check(runCatching{cents("1.234")}.isFailure)
    fun account(key:String)=freshEntry("account",key,mapOf("amount" to "100000","currency" to "RUB"),d.atStartOfDay(),key)
    fun transaction(type:String,amount:Long,from:String,to:String="",currency:String="RUB")=freshEntry("money","test",mapOf("type" to type,"amount" to amount.toString(),"account" to from,"to" to to,"currency" to currency),d.atStartOfDay())
    val a=account("a"); val b=account("b")
    val rows=listOf(transaction("expense",20000,"a"),transaction("income",30000,"a"),transaction("refund",5000,"a"),transaction("transfer",10000,"a","b"),transaction("fee",100,"a"),transaction("expense",1000,"x",currency="EUR"))
    rows.forEach{it.validateLife()}
    check(netExpense(rows,"RUB")==15100L)
    check(netExpense(rows,"EUR")==1000L)
    check(balance(a,rows)==104900L)
    check(balance(b,rows)==110000L)
    check(runCatching{transaction("transfer",1,"a","a").validateLife()}.isFailure)
    check(runCatching{transaction("expense",-1,"a").validateLife()}.isFailure)
    val thoughts=(0..4).flatMap{index->listOf(freshEntry("thought","Работа и отдых",mapOf("tags" to "работа"),d.plusDays((index*2).toLong()).atStartOfDay()),freshEntry("thought","Отдых",mapOf("tags" to "отдых"),d.plusDays((index*2+1).toLong()).atStartOfDay()))}
    check(thoughtPatterns(thoughts).any{it.trigger=="работа" && it.outcome=="отдых" && it.hits==5})
    check(thoughtPatterns(thoughts.take(3)).isEmpty())
    check(relatedThoughts(thoughts,thoughts.first()).isNotEmpty())
    println("18 checks passed: day phases, money precision, transfer, refund, diary patterns and related thoughts")
}
