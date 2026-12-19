package local.wearable.tracker

import android.content.Context
import android.graphics.*
import android.graphics.drawable.Drawable
import android.view.View
import kotlin.math.*

internal object Palette {
    val page = 0xff101518.toInt()
    val panel = 0xff1a2226.toInt()
    val ink = 0xfff3f5ee.toInt()
    val muted = 0xffa5b6b4.toInt()
    val mint = 0xffc5edb5.toInt()
    val blue = 0xff99c8ec.toInt()
    val peach = 0xffefd295.toInt()
    val line = 0xff303b40.toInt()
}

internal class Horizon(private val dawn: Boolean = false, private val highSun: Boolean = false) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun draw(canvas: Canvas) {
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        if (w == 0f || h == 0f) return
        val radius = minOf(w, h) * .125f
        val x = w * if (highSun) .86f else .81f
        val y = h * if (highSun) .235f else .53f
        canvas.save()
        val clip = Path().apply { addRoundRect(0f,0f,w,h,radius,radius,Path.Direction.CW) }
        canvas.clipPath(clip)
        paint.shader = LinearGradient(0f,0f,w,h,0xff14263f.toInt(),if (dawn) 0xff559eaa.toInt() else 0xff505483.toInt(),Shader.TileMode.CLAMP)
        canvas.drawRect(0f,0f,w,h,paint)
        paint.shader = RadialGradient(x, y, w * .43f, intArrayOf(0xffffc98c.toInt(),if (dawn) 0x998acabf.toInt() else 0xaac08391.toInt(),0x0039577d), floatArrayOf(0f,.52f,1f), Shader.TileMode.CLAMP)
        canvas.drawRect(0f,0f,w,h,paint)
        paint.shader = null
        paint.color = 0x66ffffff
        for (i in 1..19) {
            val sx = (.51f + (i*37%47)/100f)*w
            val sy = (.05f + (i*17%32)/100f)*h
            canvas.drawCircle(sx,sy,h*(if(i%4==0) .005f else .0027f),paint)
        }
        val sun = minOf(w*(if (highSun) .065f else .081f),h*.155f)
        for (i in 1..3) {
            paint.color = 0x0effe0ae
            canvas.drawCircle(x,y,sun*(1f+i*.32f),paint)
        }
        paint.color = 0xffffe8be.toInt()
        canvas.drawCircle(x,y,sun,paint)
        fun ridge(color: Int, path: Path) {
            path.lineTo(w,h)
            path.lineTo(0f,h)
            path.close()
            paint.color = color
            canvas.drawPath(path,paint)
        }
        ridge(if (dawn) 0xff3d6575.toInt() else 0xff515177.toInt(),Path().apply {
            moveTo(0f,h*.87f)
            cubicTo(w*.37f,h*.94f,w*.52f,h*.41f,w*.77f,h*.6f)
            cubicTo(w*.85f,h*.67f,w*.91f,h*.44f,w,h*.48f)
        })
        ridge(if (dawn) 0xff24445d.toInt() else 0xff303e62.toInt(),Path().apply {
            moveTo(0f,h*.67f)
            cubicTo(w*.3f,h*.5f,w*.54f,h*.96f,w*.77f,h*.71f)
            cubicTo(w*.86f,h*.62f,w*.95f,h*.69f,w,h*.56f)
        })
        ridge(0xff11243a.toInt(),Path().apply {
            moveTo(0f,h*.75f)
            cubicTo(w*.44f,h*.64f,w*.56f,h*1.12f,w,h*.70f)
        })
        paint.shader = LinearGradient(0f,0f,w*.78f,0f,intArrayOf(0xf0122033.toInt(),0xbf122033.toInt(),0x00122033),floatArrayOf(0f,.52f,1f),Shader.TileMode.CLAMP)
        canvas.drawRect(0f,0f,w,h,paint)
        if (highSun) {
            paint.shader = LinearGradient(0f,h*.28f,0f,h*.58f,0x00122033,0xcf122033.toInt(),Shader.TileMode.CLAMP)
            canvas.drawRect(0f,0f,w,h,paint)
        }
        paint.shader = null
        canvas.restore()
    }
    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter }
    @Deprecated("Drawable opacity") override fun getOpacity() = PixelFormat.TRANSLUCENT
}

internal class NavMark(context: Context, private val name: String, color: Int) : View(context) {
    private val brush = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 1.8f
    }
    override fun onDraw(canvas: Canvas) {
        val scale = minOf(width-paddingLeft-paddingRight,height-paddingTop-paddingBottom)/24f
        canvas.save()
        canvas.translate((width - scale*24)/2,(height-scale*24)/2)
        canvas.scale(scale,scale)
        fun stroke(vararg xy: Int) {
            val path = Path()
            path.moveTo(xy[0].toFloat(),xy[1].toFloat())
            for (i in 2 until xy.size step 2) path.lineTo(xy[i].toFloat(),xy[i+1].toFloat())
            canvas.drawPath(path,brush)
        }
        when (name) {
            "История" -> { canvas.drawCircle(12f,12f,9f,brush);stroke(12,7,12,12,16,14) }
            "Неделя" -> { canvas.drawRoundRect(3f,5f,21f,21f,3f,3f,brush);stroke(7,3,7,7);stroke(17,3,17,7);stroke(3,10,21,10);stroke(8,15,12,15) }
            "cash" -> { canvas.drawRoundRect(2f,5f,22f,20f,3f,3f,brush);stroke(3,10,22,10);stroke(15,15,18,15) }
            "gear" -> { canvas.drawCircle(12f,12f,7f,brush);canvas.drawCircle(12f,12f,2.4f,brush);repeat(8){stroke(12,2,12,5);canvas.rotate(45f,12f,12f)} }
            "next" -> stroke(9,5,16,12,9,19)
            "recovery" -> {
                canvas.drawPath(Path().apply {
                    moveTo(12f,21f); cubicTo(-6f,10f,4f,-2f,12f,6f)
                    cubicTo(20f,-2f,30f,10f,12f,21f); close()
                },brush)
                stroke(2,12,8,12,10,9,13,15,15,12,22,12)
            }
            "motion" -> stroke(14,2,4,14,11,14,10,22,20,10,13,10,14,2)
            "weights" -> {
                canvas.rotate(-38f,12f,12f)
                stroke(2,12,4,12); stroke(8,12,16,12); stroke(20,12,22,12)
                for (x in listOf(4f,16f)) canvas.drawRoundRect(x,6f,x+4f,18f,1f,1f,brush)
            }
            "breath" -> {
                canvas.drawArc(8f,3f,14f,9f,200f,250f,false,brush)
                stroke(3,9,11,9)
                canvas.drawArc(16f,7f,22f,13f,215f,235f,false,brush)
                stroke(2,13,19,13)
                canvas.drawArc(9f,17f,14f,22f,-90f,240f,false,brush)
                canvas.drawLine(5f,17f,11.5f,17f,brush)
            }
            "journal" -> {
                canvas.drawRoundRect(5f,3f,20f,21f,2f,2f,brush)
                for (y in 7..17 step 5) stroke(3,y,7,y)
                stroke(11,8,16,8); stroke(11,12,14,12)
            }
            "devices" -> {
                stroke(6,14,11,6,18,14,6,14)
                brush.style = Paint.Style.FILL
                for ((x,y) in listOf(6f to 14f,11f to 6f,18f to 14f))
                    canvas.drawCircle(x,y,3.2f,brush)
                brush.style = Paint.Style.STROKE
            }
            "timer" -> {
                canvas.drawCircle(12f,13.5f,8f,brush)
                stroke(9,2,15,2); stroke(12,2,12,5); stroke(18,7,20,5); stroke(12,14,15,10)
            }
            "bluetooth" -> stroke(5,6,18,17,11,22,11,2,18,7,5,18)
            "privacy" -> {
                stroke(12,2,20,5,20,13,18,17,12,22,6,17,4,13,4,5,12,2)
                stroke(8,12,11,15,16,9)
            }
            "chart" -> {
                stroke(4,4,4,20,21,20)
                stroke(8,14,12,10,15,13,21,6)
            }
            "copy", "restore" -> {
                stroke(3,15,3,20,21,20,21,15)
                stroke(12,3,12,15)
                if (name == "copy") stroke(7,8,12,3,17,8) else stroke(7,10,12,15,17,10)
            }
            "Сегодня" -> canvas.drawPath(Path().apply {
                moveTo(3f,11f); lineTo(12f,3f); lineTo(21f,11f); lineTo(21f,20f)
                lineTo(14.5f,20f); lineTo(14.5f,14f); lineTo(9.5f,14f); lineTo(9.5f,20f); lineTo(3f,20f); close()
            }, brush)
            "Сон" -> canvas.drawPath(Path().apply {
                moveTo(13f,3f); cubicTo(0f,2f,0f,21f,12f,21f)
                quadTo(19f,21f,21f,14f); cubicTo(14f,16f,9f,10f,13f,3f); close()
            },brush)
            "Утро" -> {
                canvas.drawArc(6f,9f,18f,21f,180f,180f,false,brush)
                canvas.drawLine(2f,16f,22f,16f,brush)
                canvas.drawLine(6f,20f,18f,20f,brush)
                for (i in 0..4) {
                    val angle = PI + i*PI/4
                    val dx = cos(angle).toFloat()
                    val dy = sin(angle).toFloat()
                    canvas.drawLine(12+dx*9,15+dy*9,12+dx*11,15+dy*11,brush)
                }
            }
            else -> for (x in listOf(4f,14f)) for(y in listOf(4f,14f))
                canvas.drawRoundRect(x,y,x+6f,y+6f,1.5f,1.5f,brush)
        }
        canvas.restore()
    }
}

internal class SleepWeek(context: Context, private val values: List<Int?>, private val goal: Int) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(canvas: Canvas) {
        val unit = width / 7f
        val max = maxOf(goal, values.filterNotNull().maxOrNull() ?: goal) * 1.1f
        val bottom = height * .92f
        val range = height * .86f
        values.forEachIndexed { index, value ->
            val start = unit * (index + .25f)
            val r = unit * .09f
            paint.color = if (value == null) Palette.line else if (index == 6) Palette.mint else Palette.blue
            canvas.drawRoundRect(start, bottom - (value?.let { it / max * range } ?: r), start+unit*.5f,bottom,r,r,paint)
        }
        paint.strokeWidth = resources.displayMetrics.density
        paint.pathEffect = DashPathEffect(floatArrayOf(paint.strokeWidth*4,paint.strokeWidth*3),0f)
        paint.color = 0xccffffff.toInt()
        val y = bottom - goal / max * range
        canvas.drawLine(0f,y,width.toFloat(),y,paint)
        paint.pathEffect = null
    }
}

/** A decorative companion to a visible, accessible progress label. */
internal class Meter(context: Context, value: Int, max: Int, private val tint: Int) : View(context) {
    private val fraction = (value.toFloat() / max.coerceAtLeast(1)).coerceIn(0f,1f)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(canvas: Canvas) {
        val h = height.toFloat()
        paint.color = Palette.line
        canvas.drawRoundRect(0f,0f,width.toFloat(),h,h/2,h/2,paint)
        paint.color = tint
        canvas.drawRoundRect(0f,0f,width*fraction,h,h/2,h/2,paint)
    }
}
