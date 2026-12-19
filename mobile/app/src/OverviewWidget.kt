package local.wearable.tracker

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import java.time.LocalDate
import java.time.format.DateTimeFormatter

internal fun widgetSummary(db: LocalHistory, today: LocalDate): String {
    if (db.list("settings",1).firstOrNull()?.fields?.get("hidden")=="true") return "Показатели скрыты"
    val sleep = mainNights(db.list("sleep",60)).firstOrNull { it.end.toLocalDate()==today }?.sleepMinutes()
    val steps = db.forDay(today).firstNotNullOfOrNull(Trend.STEPS::read)
    val values = listOfNotNull(sleep?.let { "Сон ${it/60} ч ${it%60} мин" },steps?.let { "Шаги ${it.toInt()}" })
    return values.joinToString("   ·   ").ifBlank { "Открыть дневник" }
}

class OverviewWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val today = LocalDate.now()
        val summary = LocalHistory(context).use { widgetSummary(it,today) }
        fun id(key: String,type:String="id") = context.resources.getIdentifier(key,type,context.packageName)
        val view = RemoteViews(context.packageName,id("ritm_today","layout"))
        view.setTextViewText(id("widget_date"),"Ритм    /    ${today.format(DateTimeFormatter.ofPattern("dd.MM"))}")
        view.setTextViewText(id("widget_data"),summary)
        val launch = Intent(context,RitmActivity::class.java).putExtra("open","Сегодня").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        view.setOnClickPendingIntent(id("widget_root"),PendingIntent.getActivity(context,78,launch,PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        manager.updateAppWidget(ids,view)
    }
    companion object {
        fun refresh(context: Context) {
            val manager = AppWidgetManager.getInstance(context) ?: return
            val ids = manager.getAppWidgetIds(ComponentName(context,OverviewWidget::class.java))
            if (ids.isNotEmpty()) OverviewWidget().onUpdate(context,manager,ids)
            listOf(BodyWidget(),LoadWidget(),NowWidget(),WeekWidget(),SleepWidget(),RecoveryWidget(),MotionWidget(),TensionWidget(),MorningWidget(),ThoughtWidget(),BudgetWidget(),ExerciseWidget(),StrapWidget()).forEach {
                val widgetIds=manager.getAppWidgetIds(ComponentName(context,it.javaClass))
                if(widgetIds.isNotEmpty())it.onUpdate(context,manager,widgetIds)
            }
        }
    }
}

private val widgetWorker by lazy {java.util.concurrent.Executors.newSingleThreadExecutor()}
internal fun bodyWidgetText(data:BodyDay,title:String):String{
    val sleep=data.sleepScore?.let{"$it%"}?:"—"
    val recovery=data.recoveryScore?.toString()?:"—"
    val strain=data.loadScore?.let{String.format(java.util.Locale.forLanguageTag("ru"),"%.1f",it)}?:"—"
    return when(title){
        "Восстановление"->if(data.recoveryScore!=null)"Ритм · $recovery из 100" else if(data.recovery.today==null)"Нужны HRV и пульс" else if(data.sleep==null)"Нужен сон" else "Личная база · ${data.recovery.days} из 7"
        "Нагрузка"->if(data.loadScore!=null)"$strain из 21 · ${data.load.seconds/60} мин сигнала" else if(data.load.signalAvailable && data.load.maximum==null)"Задать максимум пульса" else "Недостаточно сигнала"
        else->"Сон $sleep   ·   Нагрузка $strain\nВосстановление $recovery"
    }
}
abstract class LifeWidget(private val title:String, private val target:String): AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        if(title in setOf("Состояние","Нагрузка","Восстановление")){
            val pending=goAsync()
            widgetWorker.execute{
                try { render(context.applicationContext,manager,ids) } finally { pending?.finish() }
            }
        }else render(context,manager,ids)
    }
    private fun render(context:Context,manager:AppWidgetManager,ids:IntArray){
        val today=LocalDate.now()
        val summary=LocalHistory(context).use { db ->
            val settings=db.list("settings",1).firstOrNull()?.fields.orEmpty()
            val hidden=settings["hidden"]=="true"
            if(title=="Деньги" && settings["moneyOn"]=="false" || title=="Тихо" && settings["diaryOn"]=="false")"Раздел скрыт"
            else if(hidden && title in setOf("Состояние","Нагрузка","Сейчас","Неделя","Утро","Зарядка","Сон","Восстановление","Активность","Напряжение")) "Показатели скрыты"
            else when(title){
                "Сейчас" -> {
                    val sleeping=context.getSharedPreferences("sleep_clock",Context.MODE_PRIVATE).contains("start")
                    when(contextualPhase(db,java.time.LocalDateTime.now(),sleeping)){
                        DayPhase.MORNING -> "Утренний ритуал"
                        DayPhase.DAY -> if(db.during(today,today).any{it.kind=="tension"})"Дыхательная пауза" else "Отметить состояние"
                        DayPhase.EVENING -> "Итоги дня"
                        DayPhase.BED -> "Подготовка ко сну"
                        DayPhase.NIGHT -> if(sleeping)"Открыть таймер сна" else "План сна"
                    }
                }
                "Неделя" -> weekWidgetText(db,today)
                "Сон" -> mainNights(db.list("sleep",60)).firstOrNull{it.end.toLocalDate()==today}?.sleepMinutes()?.let{"${it/60} ч ${it%60} мин"}?:"Нет данных о ночи"
                "Восстановление","Состояние","Нагрузка" -> bodyWidgetText(db.bodyDays(today,1).single(),title)
                "Активность" -> db.forDay(today).firstNotNullOfOrNull(Trend.STEPS::read)?.let{"${it.toInt()} шагов"}?:"Открыть активность"
                "Напряжение" -> db.list("tension",1).firstOrNull{it.end.toLocalDate()==today}?.let{"Самооценка · ${it.fields["score"]}/5"}?:"Оценить самочувствие"
                "Утро" -> "Подъём · "+(settings["wake${today.dayOfWeek.value}"]?:settings["target"]?:"05:00")
                "Тихо" -> "Записать мысль"
                "Деньги" -> if(!hidden && settings["moneyOn"]!="false" && settings["privateWidget"]=="true") {
                    val rows=db.during(today,today).filter{it.kind=="money"}
                    rows.map{it.currency()}.distinct().joinToString(" · "){c->money(netExpense(rows,c))+" "+c+(settings["dailyBudget"+c]?.toLongOrNull()?.let{" из "+money(it)}?:"")}.ifBlank{"Нет операций сегодня"}
                } else "Добавить расход"
                "Браслет" -> "Открыть подключение"
                "Зарядка" -> if(db.list("exercise",1).any{it.end.toLocalDate()==today}) "Зарядка записана" else "Выбрать комплекс"
                else -> "Открыть Ритм"
            }
        }
        fun id(key:String,type:String="id")=context.resources.getIdentifier(key,type,context.packageName)
        for(widgetId in ids){
            val view=RemoteViews(context.packageName,id("ritm_today","layout"))
            view.setTextViewText(id("widget_date"),title+"  /  "+today.format(DateTimeFormatter.ofPattern("dd.MM")))
            view.setTextViewText(id("widget_data"),summary)
            val launch=Intent(context,RitmActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra("open",if(summary=="Раздел скрыт")"Сегодня" else target)
            view.setOnClickPendingIntent(id("widget_root"),PendingIntent.getActivity(context,1000+widgetId,launch,PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            manager.updateAppWidget(widgetId,view)
        }
    }
}
class BodyWidget:LifeWidget("Состояние","Сегодня")
class LoadWidget:LifeWidget("Нагрузка","Нагрузка")
class SleepWidget:LifeWidget("Сон","Сон")
class RecoveryWidget:LifeWidget("Восстановление","Восстановление")
class MotionWidget:LifeWidget("Активность","Активность")
class TensionWidget:LifeWidget("Напряжение","Напряжение")
class MorningWidget:LifeWidget("Утро","Утро")
class ThoughtWidget:LifeWidget("Тихо","Новая мысль")
class BudgetWidget:LifeWidget("Деньги","Новый расход")
class ExerciseWidget:LifeWidget("Зарядка","Зарядка")

class StrapWidget:LifeWidget("Браслет","Браслет")

class NowWidget:LifeWidget("Сейчас","Сегодня")
class WeekWidget:LifeWidget("Неделя","Неделя")

internal fun contextualPhase(db:LocalHistory,now:java.time.LocalDateTime,sleeping:Boolean):DayPhase {
    if(sleeping)return DayPhase.NIGHT
    val settings=db.list("settings",1).firstOrNull()?.fields.orEmpty()
    val today=now.toLocalDate()
    val override=settings["phaseOverride"]?.split("|")
    if(override?.firstOrNull()==today.toString())override.getOrNull(1)?.let{runCatching{DayPhase.valueOf(it)}.getOrNull()}?.let{return it}
    fun wake(day:LocalDate)=runCatching{java.time.LocalTime.parse(settings["wake${day.dayOfWeek.value}"]?.takeIf{it.isNotBlank()}?:settings["target"]?:"05:00")}.getOrDefault(java.time.LocalTime.of(5,0))
    val goal=settings["goal"]?.toLongOrNull()?.coerceIn(1,1440)?:480L
    val share=settings["bedShare"]?.toIntOrNull()?.takeIf{it==70 || it==85}?:100
    val latency=settings["latency"]?.toLongOrNull()?:15L
    val bed=wake(today.plusDays(1)).minusMinutes(((goal*share+50)/100).coerceAtLeast(1)+latency)
    val marked=db.list("morning",2).firstOrNull{it.key==today.toString()}?.end
    return dayPhase(now,wake(today),bed,marked,false)
}
internal fun weekWidgetText(db:LocalHistory,today:LocalDate):String{
    val goals=db.list("plan",500).find{it.key=="week/${today.monday()}"}?.let(Goals::from)?:return "Выбрать цель на неделю"
    val rows=db.during(today.monday(),today)
    val counts=weeklyCounts(goals,today,rows.filter{it.kind=="sleep"},rows.filter{it.kind=="workout"},rows.filter{it.kind=="journal"})
    val targets=listOf(goals.nights,goals.activity,goals.habits)
    val i=targets.indexOfFirst{it>0}
    if(i<0)return "Итоги недели"
    return listOf("Сон","Движение","Привычка")[i]+" · ${counts[i]} из ${targets[i]} дн."
}
