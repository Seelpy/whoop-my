package local.wearable.tracker

import java.time.*
import kotlin.math.*

/** Ритм v1. Scores are computed on demand. No derived value becomes a measurement. */
internal data class PulseMinute(val at:LocalDateTime,val bpm:Int,val seconds:Int,val rr:Int?=null,val ble:Boolean=true)
internal fun Entry.bleMinute():PulseMinute? {
    if(kind!="pulse" || fields["source"]!="ble")return null
    val bpm=fields["avg"]?.toIntOrNull()?.takeIf{it in 25..250}?:return null
    val ms=fields["ms"]?.toLongOrNull()?.takeIf{it in 1000..60000}?:return null
    val rr=fields["rmssd"]?.toIntOrNull()?.takeIf{it in 1..400 && ms>=45000 && (fields["pairs"]?.toIntOrNull()?:0)>=30}
    return PulseMinute(start.withSecond(0).withNano(0),bpm,(ms/1000).toInt(),rr)
}

// One record per provider and day. Count only adjacent populated one-second bins.
// Sparse measurements do not stand for unobserved time.
internal class HeartBuckets {
    private class Bin(var bits:Long=0,var sum:Int=0)
    private val days=mutableMapOf<Pair<String,LocalDate>,MutableMap<Int,Bin>>()
    fun add(origin:String,time:LocalDateTime,bpm:Int){
        if(bpm !in 25..250 || origin.isBlank())return
        val bin=days.getOrPut(origin to time.toLocalDate()){mutableMapOf()}.getOrPut(time.toLocalTime().toSecondOfDay()/60){Bin()}
        val mask=1L shl time.second
        if(bin.bits and mask==0L){bin.bits=bin.bits or mask;bin.sum+=bpm}
    }
    fun entries()=days.map{(key,values)->
        val (provider,date)=key
        val points=values.entries.sortedBy{it.key}.mapNotNull{(i,bin)->
            val seconds=(bin.bits and (bin.bits ushr 1)).countOneBits()
            if(seconds==0)null else "$i,${(bin.sum.toDouble()/bin.bits.countOneBits()).roundToInt()},$seconds"
        }
        Entry("pulseDay","hc/pulse/$provider/$date",date.atStartOfDay(),date.atStartOfDay(),"",
            mapOf("origin" to provider,"source" to "hc","values" to points.joinToString(";")))
    }
}
internal fun Entry.hcMinutes():List<PulseMinute>{
    require(kind=="pulseDay" && fields["source"]=="hc" && key.startsWith("hc/pulse/"))
    val encoded=fields.getValue("values")
    if(encoded.isEmpty())return emptyList()
    require(encoded.length<=20000)
    var last=-1
    return encoded.split(';').map{
        val (minute,rate,seconds)=it.split(',').map(String::toInt)
        require(minute in 0..1439 && minute>last && seconds in 1..59 && rate in 25..250)
        last=minute
        PulseMinute(start.toLocalDate().atStartOfDay().plusMinutes(minute.toLong()),rate,seconds,ble=false)
    }
}
internal fun pulseZone(bpm:Int,max:Int)=when{
    bpm*100<max*50->0
    bpm*100<max*60->1
    bpm*100<max*70->2
    bpm*100<max*80->3
    bpm*100<max*90->4
    else->5
}
internal data class MeasuredLoad(val zones:List<Int>,val sources:Set<String>,val maximum:Int?,val signalAvailable:Boolean) {
    val seconds=zones.sum()
    val points=zones.mapIndexed{i,s->s*i/60.0}.sum()
    val score=if(seconds<60)null else (210*(1-exp(-points/150))).roundToInt()/10.0
}
internal fun measuredLoad(day:LocalDate,frames:List<PulseMinute>,sessions:List<Entry>,maximum:Int?):MeasuredLoad{
    val max=maximum?.takeIf{it in 60..250}
    val zones=IntArray(6)
    val sources=linkedSetOf<String>()
    val used=mutableListOf<Entry>()
    // Session summaries cannot be split at midnight. Use minute data instead in that case.
    for(w in sessions.sortedByDescending{it.fields["HR observations"]?.toIntOrNull()?:0}){
        if(w.kind!="workout" || w.start.toLocalDate()!=day || w.end>day.plusDays(1).atStartOfDay() || w.end<=w.start)continue
        if(w.fields["HR max setting"]?.toIntOrNull() !in 60..250)continue
        val z=(0..5).map{w.fields["Zone $it (sec)"]?.toIntOrNull()?:0}
        if(z.any{it !in 0..86400} || z.sum() !in 1..Duration.between(w.start,w.end).seconds.toInt() ||
            z.sum()!=w.fields["HR observations"]?.toIntOrNull() || used.any{it.start<w.end && it.end>w.start})continue
        used+=w
        z.forEachIndexed{i,s->zones[i]+=s}
        sources+="Тренировка · максимум ${w.fields["HR max setting"]} уд/мин"
    }
    val unique=frames.filter{it.at.toLocalDate()==day && it.bpm in 25..250 && it.seconds in 1..60}
        .groupBy{it.at}.values.map{it.maxWith(compareBy<PulseMinute>{p->p.seconds}.thenBy{p->p.ble})}
    if(max!=null)for(p in unique){
        if(used.any{it.start<p.at.plusMinutes(1) && it.end>p.at})continue
        zones[pulseZone(p.bpm,max)]+=p.seconds
        sources+=if(p.ble)"Bluetooth" else "Health Connect"
    }
    return MeasuredLoad(zones.toList(),sources,max,unique.isNotEmpty())
}
private fun List<Double>.median():Double {
    val sorted=sorted()
    return (sorted[(size-1)/2]+sorted[size/2])/2
}
internal data class PairReading(val date:LocalDate,val source:String,val hrv:Double,val pulse:Double,val covered:Int=0)
internal data class RecoveryIndex(val today:PairReading?,val days:Int,val source:String?,val hrvBase:Double?,val pulseBase:Double?,val score:Int?)
internal data class BodyDay(val day:LocalDate,val sleep:Int?,val goal:Int,val load:MeasuredLoad,val recovery:RecoveryIndex,
                            val estimates: Estimates = Estimates()){
    val recoveryScore get() = estimates.recovery ?: recovery.score
    val loadScore get() = estimates.reserve ?: estimates.workout ?: load.score
    val sleepScore=estimates.sleep ?: sleep?.let{ if(it>=goal)100 else (it*100.0/goal).roundToInt().coerceAtMost(99) }
}
internal fun bodySeries(end:LocalDate,count:Int,goal:Int,maximum:Int?,sleeps:List<Entry>,cycles:List<Entry>,frames:List<PulseMinute>,sessions:List<Entry>):List<BodyDay>{
    require(count in 1..31 && goal in 1..1440)
    val nights=mainNights(sleeps).associateBy{it.end.toLocalDate()}
    val byDate=frames.groupBy{it.at.toLocalDate()}
    val readings=mutableListOf<PairReading>()
    for((day,night)in nights){
        val minutes=Duration.between(night.start,night.end).toMinutes()
        if(minutes !in 30..1440)continue
        val pulse=(byDate[day.minusDays(1)].orEmpty()+byDate[day].orEmpty()).filter{
            it.ble && it.rr!=null && it.seconds>=45 && it.at>=night.start && it.at.plusMinutes(1)<=night.end
        }.distinctBy{it.at}
        if(pulse.size>=30 && pulse.size*2>=minutes)readings+=PairReading(day,"ble",
            pulse.map{it.rr!!.toDouble()}.median(),pulse.map{it.bpm.toDouble()}.median(),pulse.size)
    }
    val hc=cycles.filter{it.kind=="cycle" && it.fields["source"]=="hc" && !it.fields["origin"].isNullOrBlank()}
    for((key,rows)in hc.groupBy{it.cycleDate() to it.fields.getValue("origin")}){
        val h=rows.mapNotNull(Trend.HRV::read).filter{it in 1.0..400.0}
        val r=rows.mapNotNull(Trend.RHR::read).filter{it in 25.0..250.0}
        if(h.isNotEmpty() && r.isNotEmpty())readings+=PairReading(key.first,"hc/"+key.second,h.median(),r.median())
    }
    val groups=readings.groupBy{it.source}
    val estimator = Estimator(sleeps,frames,sessions,maximum,groups)
    val restByDate = hc.groupBy { it.cycleDate() }
    return (count-1 downTo 0).map{offset->
        val day=end.minusDays(offset.toLong())
        val sleep=nights[day]?.sleepMinutes()
        val candidates=groups.map{(source,series)->
            val now=series.firstOrNull{it.date==day}
            val base=series.filter{it.date>=day.minusDays(28) && it.date<day}
            val h=if(base.size>=7)base.map{it.hrv}.median() else null
            val r=if(base.size>=7)base.map{it.pulse}.median() else null
            val score=if(now==null || sleep==null || h==null || r==null)null else {
                val rest=(sleep.toDouble()/goal).coerceIn(0.0,1.0)
                val variability=(.70+1.5*ln(now.hrv/h)).coerceIn(0.0,1.0)
                val pulse=(.70-3*(now.pulse/r-1)).coerceIn(0.0,1.0)
                (30*rest+45*variability+25*pulse).roundToInt()
            }
            RecoveryIndex(now,base.size,source,h,r,score)
        }.filter{it.days>0||it.today!=null}
        val selected=candidates.sortedWith(compareByDescending<RecoveryIndex>{it.today!=null}.thenByDescending{it.days}.thenBy{it.source}).firstOrNull()
        val rest = selected?.today?.pulse ?: restByDate[day].orEmpty()
            .groupBy { it.fields.getValue("origin") }.toSortedMap().values
            .firstNotNullOfOrNull { rows -> rows.mapNotNull(Trend.RHR::read).filter { it in 25.0..180.0 }
                .takeIf { it.isNotEmpty() }?.median() }
        val load = measuredLoad(day,byDate[day].orEmpty(),sessions,maximum)
        BodyDay(day,sleep,goal,load,selected ?: RecoveryIndex(null,0,null,null,null,null),
            estimator.estimate(day,selected?.source,goal,rest,load))
    }
}
