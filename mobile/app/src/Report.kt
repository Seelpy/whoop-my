package local.wearable.tracker

import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import java.io.OutputStream
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

internal class Report(db: LocalHistory,val day: LocalDate,val length: Int) {
    private val metrics = listOf(Trend.SLEEP,Trend.RHR,Trend.HRV,Trend.SPO2,Trend.RESP,Trend.STEPS,Trend.DISTANCE)
    private val titles = listOf("Сон, мин","Покой, уд/м","HRV, мс","SpO₂, %","Вдох/мин","Шаги","Км")
    private val days = (length-1 downTo 0).map { day.minusDays(it.toLong()) }
    private val cycles = db.cycles(day,length)
    private val data = metrics.associateWith { metric ->
        (if (metric==Trend.SLEEP) db.list("sleep",2000) else cycles).dailyValues(metric)
    }
    private fun fmt(v: Double) = String.format(Locale.forLanguageTag("ru"),"%.1f",v).removeSuffix(",0")
    private val date = DateTimeFormatter.ofPattern("dd.MM.yyyy")
    val period = "${days.first().format(date)} – ${day.format(date)}"
    val summary = metrics.mapNotNull { metric ->
        val values = days.mapNotNull { data.getValue(metric)[it] }
        if (values.isEmpty()) null else "${metric.label} · ${fmt(values.average())} ${metric.unit} · ${values.size} из $length дн."
    }
    fun writeTo(stream: OutputStream) {
        require(summary.isNotEmpty())
        val pdf=PdfDocument()
        try {
            for (index in 0 until pageCount) {
                val page=pdf.startPage(PdfDocument.PageInfo.Builder(595,842,index+1).create())
                try { draw(page.canvas,index) } finally { pdf.finishPage(page) }
            }
            pdf.writeTo(stream)
        } finally { pdf.close() }
    }

    val pageCount: Int get() = length/30
    fun draw(canvas: android.graphics.Canvas,index: Int) {
        require(index in 0 until pageCount)
        val dates=days.subList(index*30,index*30+30)
        val paint=Paint(Paint.ANTI_ALIAS_FLAG)
        fun text(s:String,x:Int,y:Int,size:Int=10,bold:Boolean=false) {
            paint.color=if(bold) 0xff116356.toInt() else 0xff16253a.toInt()
            paint.textSize=size.toFloat()
            paint.isFakeBoldText=bold
            canvas.drawText(s,x.toFloat(),y.toFloat(),paint)
        }
        canvas.drawColor(Color.WHITE)
        text("Ритм   /   Показатели по дням",26,40,19,true)
        text(period,26,62,12)
        text("${index+1} / ${length/30}",527,40,11)
        val x=listOf(98,163,237,304,371,446,519)
        text("Дата",26,96,10,true)
        titles.forEachIndexed { i,t -> text(t,x[i],96,10,true) }
        dates.forEachIndexed { row,d ->
            val y=120+row*20
            if(row%2==0) {
                paint.color=0xffedf5f5.toInt()
                canvas.drawRect(20f,y-14f,575f,y+5f,paint)
            }
            text(d.format(date),26,y)
            metrics.forEachIndexed { i,metric -> text(data.getValue(metric)[d]?.let(::fmt) ?: "—",x[i],y) }
        }
        text("Среднее",26,730,10,true)
        metrics.forEachIndexed { i,metric ->
            val points=dates.mapNotNull { data.getValue(metric)[it] }
            text(if(points.isEmpty()) "—" else fmt(points.average()),x[i],730,10,true)
        }
        text("Средние рассчитаны по дням этой страницы. Прочерк означает, что записи нет.",26,759)
        text("Сон — основная ночь по дате пробуждения. Шаги и дистанция — дневные суммы.",26,777)
        text("Для остальных показателей взято последнее значение за день. Источники — локальная история и Health Connect.",26,795,9)
        text("Личная сводка. Не для диагностики.",26,815,9,true)
    }
}
