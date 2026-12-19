package local.wearable.tracker

import java.time.*
import java.math.BigDecimal
import java.util.UUID

internal enum class DayPhase { MORNING, DAY, EVENING, BED, NIGHT }
internal fun dayPhase(now: LocalDateTime, wake: LocalTime, bedtime: LocalTime, marked: LocalDateTime?, sleeping:Boolean): DayPhase {
    if(sleeping) return DayPhase.NIGHT
    val date=now.toLocalDate()
    val start=marked?.takeIf{it.toLocalDate()==date} ?: date.atTime(wake).minusMinutes(15)
    var bed=date.atTime(bedtime)
    if(bed <= date.atTime(wake)) bed=bed.plusDays(1)
    if(now < start) return DayPhase.NIGHT
    val prep=bed.minusHours(2)
    if(now>=prep) return DayPhase.BED
    if(now<start.plusHours(2)) return DayPhase.MORNING
    if(now>=minOf(date.atTime(17,0),prep.minusHours(1))) return DayPhase.EVENING
    return DayPhase.DAY
}
internal fun freshEntry(kind:String,label:String,fields:Map<String,String>,date:LocalDateTime=LocalDateTime.now(),key:String=UUID.randomUUID().toString())=
    Entry(kind,key,date,date,label,fields)
internal fun cents(value:String): Long = value.trim().replace(',','.').toBigDecimal().movePointRight(2).longValueExact()
internal fun money(value:Long):String=BigDecimal.valueOf(value,2).stripTrailingZeros().toPlainString().replace('.',',')
internal fun Entry.amount()=fields["amount"]?.toLongOrNull() ?: 0L
internal fun Entry.currency()=fields["currency"] ?: "RUB"
internal fun netExpense(rows:List<Entry>,currency:String):Long = rows.filter{it.currency()==currency}.sumOf {
    when(it.fields["type"]) { "expense","fee" -> it.amount(); "refund" -> -it.amount(); else -> 0L }
}
internal fun balance(account:Entry,rows:List<Entry>):Long {
    return account.amount()+rows.sumOf {
        val n=it.amount()
        val out=it.fields["account"]==account.key
        val into=it.fields["to"]==account.key
        when(it.fields["type"]){
            "expense","fee" -> if(out) -n else 0
            "refund","income" -> if(out) n else 0
            "transfer" -> (if(out) -n else 0)+(if(into) n else 0)
            else -> 0
        }
    }
}
internal fun Entry.validateLife() {
    when(kind) {
        "thought" -> require(label.length in 1..50000)
        "account" -> { require(label.isNotBlank() && currency() in listOf("RUB","EUR","USD")); require(fields.getValue("amount").toLong() in -1000000000000L..1000000000000L) }
        "money" -> { require(fields.getValue("amount").toLong() in 1..1000000000000L); require(fields["type"] in listOf("expense","income","refund","fee","transfer")); require(fields["account"]?.isNotBlank()==true); require(currency() in listOf("RUB","EUR","USD"))
            if(fields["type"]=="transfer") require(!fields["to"].isNullOrBlank() && fields["to"]!=fields["account"]) }
        "bill" -> { require(label.isNotBlank() && currency() in listOf("RUB","EUR","USD"));require(fields.getValue("amount").toLong() in 1..1000000000000L) }
        "tension" -> require(fields.getValue("score").toInt() in 1..5)
        "exercise" -> require(fields.getValue("seconds").toInt() in 0..3600)
    }
}
internal fun thoughtTokens(text:String)=Regex("[\\p{L}\\p{N}]+").findAll(text.lowercase()).map{it.value}.filter{it.length>2}.toSet()
internal fun relatedThoughts(rows:List<Entry>,source:Entry):List<Entry>{
    val words=thoughtTokens(source.label)
    return rows.filter{it.key!=source.key}.map{it to thoughtTokens(it.label).intersect(words).size}.filter{it.second>0}.sortedByDescending{it.second}.take(3).map{it.first}
}

// Adapted from the user's Tikho 1.8.1 DiscoveryEngine: only adjacent observed
// days, at least four opportunities and hits, and >=60% observed frequency.
// Here manual tags replace the optional online memory extraction.
internal data class ThoughtPattern(val trigger:String,val outcome:String,val hits:Int,val total:Int)
internal fun thoughtPatterns(rows:List<Entry>):List<ThoughtPattern>{
    val labels=rows.groupBy{it.end.toLocalDate()}.mapValues{(_,entries)->
        entries.flatMap{it.fields["tags"].orEmpty().split(',', ';', '\n')}.map{it.trim().lowercase()}.filter{it.length in 2..80}.toSet()
    }
    val totals=mutableMapOf<String,Int>()
    val hits=mutableMapOf<Pair<String,String>,Int>()
    for((day,tags) in labels){
        val next=labels[day.plusDays(1)]?:continue
        for(tag in tags){
            totals[tag]=(totals[tag]?:0)+1
            for(outcome in next.filter{it!=tag}){
                val key=tag to outcome
                hits[key]=(hits[key]?:0)+1
            }
        }
    }
    return hits.mapNotNull{(pair,n)->
        val total=totals.getValue(pair.first)
        if(total>=4 && n>=4 && n.toDouble()/total>=.60)ThoughtPattern(pair.first,pair.second,n,total) else null
    }.sortedWith(compareByDescending<ThoughtPattern>{it.hits.toDouble()/it.total}.thenByDescending{it.hits}).take(5)
}
