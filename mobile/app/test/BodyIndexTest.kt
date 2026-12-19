package local.wearable.tracker
import java.time.*
fun main(){
    var count=0
    fun verify(v:Boolean){check(v){"BodyIndex assertion ${count+1}"};count++}
    val d=LocalDate.of(2026,12,19)
    val t=d.atTime(7,0)
    fun night(i:Int=0,min:Int=480)=Entry("sleep","n$i",t.minusDays(i.toLong()).minusMinutes(min.toLong()),t.minusDays(i.toLong()),"false",mapOf(Trend.SLEEP.field to "$min"))
    fun sample(i:Int,h:Int=55,r:Int=60,origin:String="sample")=Entry("cycle","v$i",t.minusDays(i.toLong()),t.minusDays(i.toLong()),"",
        mapOf("source" to "hc","origin" to origin,Trend.HRV.field to "$h",Trend.RHR.field to "$r"))
    val baseline=(1..7).map{sample(it)}
    fun score(samples:List<Entry>,sleep:List<Entry> =listOf(night()))=bodySeries(d,1,480,200,sleep,samples,emptyList(),emptyList()).single()
    val normal=score(baseline+sample(0))
    verify(normal.sleepScore==100 && normal.recovery.score==79)
    verify(score(baseline).recovery.score==null)
    verify(score(baseline+sample(0),emptyList()).recovery.score==null)
    verify(score(baseline+sample(0),listOf(night().copy(label="true"))).sleepScore==null)
    verify(score(baseline+sample(0),listOf(night(min=479))).sleepScore==99)
    verify(score(baseline+sample(0),listOf(night(min=600))).sleepScore==100)
    verify(score(baseline+sample(0),listOf(night(min=240))).recovery.score!!<79)
    verify(score(baseline+sample(0,40,75)).recovery.score!!<79)
    verify(score(baseline+sample(0,72,48)).recovery.score!!>79)
    verify(score(baseline+sample(0,origin="other")).recovery.score==null)
    verify(score(baseline.take(6)+sample(6)+sample(0)).recovery.days==6)
    verify(score(baseline.take(6)+sample(29)+sample(0)).recovery.score==null)
    verify(score(baseline.take(6)+sample(28)+sample(0)).recovery.score==79)
    verify(score(baseline+sample(0).copy(fields=mapOf("Recovery score %" to "98"))).recovery.score==null)
    val nights=(0..7).map{night(it)}
    val raw=nights.flatMap{n->(0..239).map{PulseMinute(n.start.plusMinutes(it.toLong()),58,50,45)}}
    fun ble(frames:List<PulseMinute>)=bodySeries(d,1,480,null,nights,emptyList(),frames,emptyList()).single().recovery
    verify(ble(raw).score==79)
    verify(ble(raw.drop(1)).score==null)
    verify(ble(raw+raw).today?.covered==240)
    verify(ble(raw.map{it.copy(rr=null)}).score==null)
    val ticks=(0L..59).map{PulseMinute(t.plusMinutes(it),140,60)}
    fun load(frames:List<PulseMinute>,max:Int?=200,sessions:List<Entry> =emptyList())=measuredLoad(d,frames,sessions,max)
    verify(load(emptyList()).score==null)
    verify(load(ticks,null).score==null)
    verify(load(ticks).points==180.0)
    verify(load(ticks+ticks.map{it.copy(ble=false)}).seconds==3600)
    verify(load(ticks.map{it.copy(bpm=90)}).score==0.0)
    verify(load(ticks.map{it.copy(bpm=180)}).score!!>load(ticks).score!!)
    verify(load(ticks.map{it.copy(at=it.at.plusDays(1))}).score==null)
    val workout=Entry("workout","w",t,t.plusHours(1),"Run",mapOf("HR max setting" to "200","HR observations" to "3600","Zone 2 (sec)" to "3600"))
    verify(load(ticks,200,listOf(workout,workout)).points==120.0)
    verify(load(emptyList(),null,listOf(workout)).seconds==3600)
    verify(load(ticks,200,listOf(workout.copy(end=t.plusSeconds(5)))).points==180.0)
    val bucket=HeartBuckets()
    for(i in 0L..59){bucket.add("test",t.plusSeconds(i),130);bucket.add("test",t.plusSeconds(i),155)}
    bucket.add("test",t.plusHours(3),180)
    val hc=bucket.entries().single().hcMinutes().single()
    verify(hc.seconds==59 && hc.bpm==130 && !hc.ble)
    verify(load(listOf(hc)).score==null)
    verify(pulseZone(100,200)==1 && pulseZone(180,200)==5 && pulseZone(99,200)==0)
    fun last(frames:List<PulseMinute>, events:List<Entry> = emptyList(), pairs:List<Entry> = baseline+sample(0)) =
        bodySeries(d,7,480,200,nights,pairs,frames,events).last().estimates
    val personal = RitmLab.available()
    verify((last(ticks).sleep!=null)==personal)
    verify(last(ticks).reserve!=null)
    verify((last(ticks).recovery!=null)==personal)
    verify(last(ticks, pairs=baseline+sample(0, origin="different")).recovery==null)
    verify((last(raw,pairs=emptyList()).recovery!=null)==personal)
    verify(last(raw.drop(1),pairs=emptyList()).recovery==null)
    val cycle = (0L until 1440).map { PulseMinute(night(1).start.plusMinutes(it),80,59) }
    verify((last(cycle).lastCycle!=null)==personal)
    verify((last(cycle).sleepNeed!=null)==personal)
    verify(last(cycle.take(1200)).lastCycle==null)
    val one=bodySeries(d,1,480,200,nights,baseline+sample(0),ticks,emptyList()).last()
    val week=bodySeries(d,7,480,200,nights,baseline+sample(0),ticks,emptyList()).last()
    verify(one==week && one.sleepScore!=null && one.loadScore!=null && one.recoveryScore!=null)
    verify(one.sleepScore==(one.estimates.sleep ?: 100))
    verify(one.recoveryScore==(one.estimates.recovery ?: 79))
    verify(one.loadScore==one.estimates.reserve)
    val extra = mapOf("Duration (sec)" to "3600","Average HR (bpm)" to "125","Max HR (bpm)" to "155") +
        (0..5).associate { "Zone $it (sec)" to if (it==2) "3600" else "0" }
    val recorded=workout.copy(fields=workout.fields+extra)
    verify((last(emptyList(),listOf(recorded)).workout!=null)==personal)
    verify(last(emptyList(),listOf(recorded,recorded)).workout==null)
    println("$count checks passed: recovery calibration, load coverage, overlaps and sleep")
}
