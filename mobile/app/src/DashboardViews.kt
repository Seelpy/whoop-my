package local.wearable.tracker

import android.content.Context
import android.widget.FrameLayout
import android.graphics.*
import android.view.*
import kotlin.math.*

internal val shades=listOf(Palette.mint, Palette.blue,Palette.peach,0xffc9bce9.toInt(),0xffdb9c95.toInt(),0xff86bfbc.toInt())
internal class BreakdownView(ctx:Context, private val values:List<Long>, private val ring:Boolean, private val select:((Int)->Unit)?=null):View(ctx) {
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
    private val total=values.sum().toFloat().coerceAtLeast(1f)
    override fun onDraw(canvas:Canvas){
        var pos=0f
        val w=width.toFloat(); val h=height.toFloat()
        val r=min(w,h)*.48f
        for((i,n) in values.withIndex()){
            val amount=n/total
            paint.color=shades[i%shades.size]
            if(ring){
                paint.style=Paint.Style.STROKE;paint.strokeWidth=r*.26f
                val radius=r-paint.strokeWidth/2
                canvas.drawArc(w/2-radius,h/2-radius,w/2+radius,h/2+radius,pos*360-90,(amount*360-if(values.size>1)min(2f,amount*100) else 0f),false,paint)
            } else canvas.drawRoundRect(pos*w,0f,(pos+amount)*w-2,h,4f,4f,paint)
            pos+=amount
        }
    }
    override fun onTouchEvent(event:MotionEvent):Boolean{
        if(select==null)return false
        if(event.action==MotionEvent.ACTION_UP){
            val pos=((atan2(event.y-height/2,event.x-width/2)+PI*2.5)%(PI*2))/(PI*2)
            var cursor=0L
            values.indexOfFirst { cursor+=it;cursor>=pos*total }.takeIf{it>=0}?.let(select)
            performClick()
        }
        return true
    }
    override fun performClick():Boolean { super.performClick();return true }
}

// Null means there was no measurement. A gap must never become a zero.
internal class JourneyChart(ctx:Context, private val points:List<Double?>,private val tint:Int,
                            private val goal:Double?, private val pick:(Int)->Unit):View(ctx){
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
    private val hi=maxOf(points.filterNotNull().maxOrNull()?:1.0,goal?:0.0,1.0)
    private val lo=minOf(points.filterNotNull().minOrNull()?:0.0,0.0)
    private var chosen=points.indexOfLast{it!=null}
    private fun y(v:Double)=(height*.93f-(v-lo)/(hi-lo)*height*.83).toFloat()
    override fun onDraw(canvas:Canvas) {
        val step=width.toFloat()/points.size.coerceAtLeast(1)
        paint.strokeWidth=resources.displayMetrics.density
        paint.color=Palette.line
        for(i in 0..3){val y=y(lo+(hi-lo)*i/3);canvas.drawLine(0f,y,width.toFloat(),y,paint)}
        val zero=y(0.0)
        points.forEachIndexed{i,v->
            val x=(i+.5f)*step
            if(v==null) {paint.color=Palette.muted; canvas.drawCircle(x,zero+4,2f,paint)}
            else {
                paint.color=if(v<0)0xffffab9b.toInt() else tint
                paint.alpha=if(i==chosen)255 else 145
                val top=y(v)
                val half=min(step*.35f,resources.displayMetrics.density*18)
                canvas.drawRoundRect(x-half,min(top,zero),x+half,max(top,zero)+1f,half*.32f,half*.32f,paint)
            }
        }
        goal?.let {
            paint.color=Palette.peach
            paint.pathEffect=DashPathEffect(floatArrayOf(11f,8f),0f)
            canvas.drawLine(0f,y(it),width.toFloat(),y(it),paint)
            paint.pathEffect=null
        }
    }
    init {isFocusable=true;isClickable=true}
    override fun onTouchEvent(e:MotionEvent):Boolean{
        if(e.action==MotionEvent.ACTION_UP && points.isNotEmpty()){
            chosen=(e.x*points.size/width.coerceAtLeast(1)).toInt().coerceIn(points.indices)
            performClick()
        }
        return true
    }
    override fun performClick():Boolean{
        super.performClick()
        if(chosen in points.indices) pick(chosen)
        invalidate();return true
    }
}

/** One shared scale for the home strip and metric detail. Missing values have a dashed track. */
internal class ScoreDial(ctx:Context,private val color:Int):FrameLayout(ctx){
    private val pen=Paint(Paint.ANTI_ALIAS_FLAG).apply{style=Paint.Style.STROKE;strokeCap=Paint.Cap.ROUND}
    private var fraction:Float?=null
    private val label=android.widget.TextView(ctx).apply{
        gravity=android.view.Gravity.CENTER
        setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
        setTextColor(color);setSingleLine()
        setAutoSizeTextTypeUniformWithConfiguration(11,28,1,android.util.TypedValue.COMPLEX_UNIT_SP)
    }
    init {setWillNotDraw(false);addView(label,LayoutParams(-1,-1))}
    fun update(value:String,level:Double?){
        label.text=value;fraction=level?.coerceIn(0.0,1.0)?.toFloat()
        label.setTextColor(if(level==null)Palette.muted else color)
        invalidate()
    }
    override fun onSizeChanged(w:Int,h:Int,ow:Int,oh:Int){
        super.onSizeChanged(w,h,ow,oh)
        val pad=(min(w,h)*.15f).roundToInt();label.setPadding(pad,0,pad,0)
    }
    override fun onDraw(canvas:Canvas){
        val size=min(width,height).toFloat()
        val r=size*.435f
        val cx=width/2f;val cy=height/2f
        pen.strokeWidth=size*.078f;pen.color=0xff344147.toInt()
        if(fraction==null)pen.pathEffect=DashPathEffect(floatArrayOf(size*.085f,size*.12f),0f)
        canvas.drawArc(cx-r,cy-r,cx+r,cy+r,128f,284f,false,pen)
        pen.pathEffect=null
        fraction?.let{v->
            pen.color=color
            if(v>0)canvas.drawArc(cx-r,cy-r,cx+r,cy+r,128f,284f*v,false,pen)
        }
    }
}
