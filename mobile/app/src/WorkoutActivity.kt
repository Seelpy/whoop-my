package local.wearable.tracker

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.*
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.WindowInsets
import local.wearable.tracker.diagnostic.BleSession
import local.wearable.tracker.diagnostic.ReadingState
import java.time.LocalDateTime
import java.util.Locale
import kotlin.math.roundToInt

class WorkoutActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private val permissions = arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    private lateinit var connection: BleSession
    private lateinit var titleField: EditText
    private lateinit var maximum: EditText
    private lateinit var timer: TextView
    private lateinit var status: TextView
    private lateinit var pulse: TextView
    private lateinit var zonesText: TextView
    private lateinit var candidates: LinearLayout
    private lateinit var toggle: Button
    private lateinit var finish: Button
    private var start: LocalDateTime? = null
    private var runningSince: Long? = null
    private var elapsed = 0L
    private var sampleTime: Long? = null
    private var latestPulse: Int? = null
    private var coveredSeconds = 0
    private var sum = 0L
    private var minimumBpm = Int.MAX_VALUE
    private var targetSeconds = 0
    private lateinit var goalButton: Button
    private lateinit var progressLabel: TextView
    private var peak = 0
    private var maxPulse: Int? = null
    private val zones = IntArray(6)
    private val ticker = object : Runnable {
        override fun run() {
            if (runningSince != null) {
                val bpm = freshPulse()
                if (bpm != null) {
                    coveredSeconds++
                    sum += bpm
                    peak = maxOf(peak, bpm)
                    minimumBpm = minOf(minimumBpm,bpm)
                    zone(bpm)?.let { zones[it]++ }
                }
            }
            render()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val space = (20 * resources.displayMetrics.density).roundToInt()
            setPadding(space, space, space, space)
        }
        window.setDecorFitsSystemWindows(false)
        setContentView(ScrollView(this).apply {
            setBackgroundColor(Palette.page)
            setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
            addView(layout)
        })
        layout.addView(label("Тренировка", 30))
        titleField = EditText(this).apply { hint = "Название"; setSingleLine(); setText("Тренировка") }
        titleField.minHeight = (50*resources.displayMetrics.density).roundToInt()
        titleField.contentDescription = "Название тренировки"
        layout.addView(titleField)
        maximum = EditText(this).apply { hint = "Макс. пульс для зон, уд/мин"; inputType = android.text.InputType.TYPE_CLASS_NUMBER }
        maximum.minHeight = titleField.minHeight
        LocalHistory(this).use{db->db.list("settings",1).firstOrNull()?.fields?.get("maxPulse")}?.let{maximum.setText(it)}
        layout.addView(maximum)
        val choices = (LocalHistory(this).use { it.list("workout",25) }.map { it.label }.filter { it.isNotBlank() && it!="Тренировка" }
            .distinct().take(4) + listOf("Бег","Ходьба","Велосипед","Плавание","Силовая","Йога","Футбол","Бокс","Эллипс","Гребля","Теннис","Растяжка")).distinct()
        val tools = LinearLayout(this)
        tools.addView(button("Вид занятия") {
            AlertDialog.Builder(this).setTitle("Вид занятия").setItems(choices.toTypedArray()) { _,i ->
                titleField.setText(choices[i])
            }.show()
        },LinearLayout.LayoutParams(0,-2,1f))
        goalButton = button("Цель по времени") {
            val options = listOf(0,5,10,15,20,30,45,60,90,120)
            AlertDialog.Builder(this).setTitle("Активное время")
                .setItems(options.map { if(it==0) "Без цели" else "$it мин" }.toTypedArray()) { _,i ->
                    targetSeconds = options[i]*60
                    render()
                }.show()
        }
        tools.addView(goalButton,LinearLayout.LayoutParams(0,-2,1f).apply { leftMargin=(8*resources.displayMetrics.density).roundToInt() })
        layout.addView(tools)
        timer = label("00:00", 54).apply {
            gravity = android.view.Gravity.CENTER
            setTextColor(Palette.mint)
            setPadding(0,(22*resources.displayMetrics.density).toInt(),0,0)
        }
        layout.addView(timer)
        progressLabel=label("",15).apply { gravity=android.view.Gravity.CENTER;setTextColor(Palette.mint) }
        layout.addView(progressLabel)
        pulse = label("", 18).apply { gravity = android.view.Gravity.CENTER }
        layout.addView(pulse)
        zonesText = label("", 15).apply { gravity = android.view.Gravity.CENTER }
        layout.addView(zonesText)
        status = label("Можно начать без подключения браслета", 15)
        layout.addView(status)
        layout.addView(button("Найти браслет", ::requestSearch))
        layout.addView(label("При выходе с экрана тренировка встанет на паузу.",14).apply {
            setTextColor(Palette.muted)
            val pad = (12*resources.displayMetrics.density).toInt()
            setPadding(0,pad,0,pad)
        })
        candidates = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        layout.addView(candidates)
        toggle = button("Начать", ::toggle)
        finish = button("Сохранить тренировку", ::save).apply { isEnabled = false }
        layout.addView(toggle)
        layout.addView(android.view.View(this),LinearLayout.LayoutParams(-1,(8*resources.displayMetrics.density).toInt()))
        layout.addView(finish)
        connection = Strap.get(this).session
        Strap.get(this).subscribe(::reading)
        if (!Strap.get(this).state.connected && permissions.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) connection.connectSaved()
        if (savedInstanceState != null) restore(savedInstanceState)
        render()
    }

    override fun onResume() {
        super.onResume()
        handler.postDelayed(ticker, 1000)
    }

    override fun onPause() {
        handler.removeCallbacks(ticker)
        pause()
        super.onPause()
    }

    override fun onDestroy() {
        Strap.get(this).unsubscribe(::reading)
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("start", start?.toString())
        outState.putString("name", titleField.text.toString())
        outState.putString("maximumInput", maximum.text.toString())
        outState.putInt("maxPulse", maxPulse ?: 0)
        outState.putLong("elapsed", elapsed + (runningSince?.let { SystemClock.elapsedRealtime() - it } ?: 0))
        outState.putInt("covered", coveredSeconds)
        outState.putLong("sum", sum)
        outState.putInt("minimum",minimumBpm)
        outState.putInt("targetSeconds",targetSeconds)
        outState.putInt("peak", peak)
        outState.putIntArray("zones", zones)
    }

    private fun restore(state: Bundle) {
        start = state.getString("start")?.let(LocalDateTime::parse)
        titleField.setText(state.getString("name"))
        maximum.setText(state.getString("maximumInput"))
        maxPulse = state.getInt("maxPulse").takeIf { it > 0 }
        maximum.isEnabled = start == null
        elapsed = state.getLong("elapsed")
        coveredSeconds = state.getInt("covered")
        sum = state.getLong("sum")
        peak = state.getInt("peak")
        minimumBpm = state.getInt("minimum",Int.MAX_VALUE)
        targetSeconds = state.getInt("targetSeconds")
        state.getIntArray("zones")?.copyInto(zones)
    }

    private fun requestSearch() {
        if (permissions.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) connection.search()
        else requestPermissions(permissions, 1)
    }

    override fun onRequestPermissionsResult(code: Int, requested: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, requested, results)
        if (code == 1 && permissions.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) connection.search()
    }

    private fun reading(state: ReadingState) {
        status.text = state.message
        latestPulse = state.heartRate?.let { reading -> reading.bpm.takeIf { it > 0 && reading.contact != false && state.connected } }
        sampleTime = state.lastHeartRateTime
        candidates.removeAllViews()
        if (!state.connected && !state.busy) state.candidates.forEach { candidate ->
            candidates.addView(button("${candidate.name} · ${candidate.source.label}") { connection.connect(candidate) })
        }
        render()
    }

    private fun toggle() {
        if (runningSince != null) {
            pause()
            return
        }
        if (start == null) {
            val value = maximum.text.toString().trim()
            maxPulse = value.toIntOrNull()?.takeIf { it in 60..250 }
            if (value.isNotEmpty() && maxPulse == null) {
                maximum.error = "Введите значение от 60 до 250 уд/мин"
                return
            }
            start = LocalDateTime.now()
            maximum.isEnabled = false
        }
        runningSince = SystemClock.elapsedRealtime()
        render()
    }

    private fun pause() {
        runningSince?.let { elapsed += SystemClock.elapsedRealtime() - it }
        runningSince = null
        render()
    }

    private fun render() {
        val seconds = (elapsed + (runningSince?.let { SystemClock.elapsedRealtime() - it } ?: 0)) / 1000
        timer.text = String.format(Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60)
        val bpm = freshPulse()
        pulse.text = bpm?.let { "Пульс · $it уд/мин" + (zone(it)?.let { n -> " · зона $n" } ?: "") } ?: "Пульс · нет свежих данных"
        goalButton.text = if (targetSeconds==0) "Цель по времени" else "Цель · ${targetSeconds/60} мин"
        progressLabel.text = when {
            targetSeconds<=0 -> ""
            seconds>=targetSeconds -> "Время цели достигнуто"
            else -> "Осталось %02d:%02d".format(Locale.ROOT,(targetSeconds-seconds)/60,(targetSeconds-seconds)%60)
        }
        val spent = zones.indices.filter { zones[it]>0 }.joinToString("  ·  ") { "З$it  ${zones[it]} с" }
        zonesText.text = if (coveredSeconds > 0) "Пульс · ср. ${(sum.toDouble()/coveredSeconds).roundToInt()} · мин. $minimumBpm · макс. $peak\nСигнал пульса · $coveredSeconds с" +
            (if (spent.isBlank()) "" else "\n$spent") else ""
        finish.alpha = if (seconds > 0) 1f else .5f
        window.decorView.keepScreenOn = runningSince != null
        toggle.text = when {
            runningSince != null -> "Пауза"
            start != null -> "Продолжить"
            else -> "Начать"
        }
        finish.isEnabled = seconds > 0
    }

    private fun freshPulse(): Int? = latestPulse?.takeIf {
        sampleTime?.let { sample -> SystemClock.elapsedRealtime() - sample < 3000 } == true
    }

    private fun zone(bpm: Int): Int? {
        val max = maxPulse ?: return null
        return pulseZone(bpm,max)
    }

    private fun save() {
        val began = start ?: return
        pause()
        if (elapsed < 1000) return
        val end = LocalDateTime.now()
        val name = titleField.text.toString().trim().take(120).ifBlank { "Тренировка" }
        val fields = buildMap {
            put("source", "manual")
            put("Duration (sec)", (elapsed / 1000).toString())
            put("HR observations", coveredSeconds.toString())
            if (targetSeconds>0) put("Time target (min)",(targetSeconds/60).toString())
            if (coveredSeconds > 0) {
                put("Average HR (bpm)", (sum.toDouble() / coveredSeconds).roundToInt().toString())
                put("Max HR (bpm)", peak.toString())
                put("Min HR (bpm)", minimumBpm.toString())
                if (maxPulse != null) {
                    put("HR max setting", maxPulse.toString())
                    for ((zone, count) in zones.withIndex()) put("Zone $zone (sec)", count.toString())
                }
            }
        }
        LocalHistory(this).use { it.save(listOf(Entry("workout", "manual/$began", began, end, name, fields))) }
        setResult(RESULT_OK)
        finish()
    }

    @Deprecated("Platform back callback")
    override fun onBackPressed() {
        if (start == null) { finish(); return }
        AlertDialog.Builder(this).setTitle("Закрыть тренировку?")
            .setMessage("Текущая сессия ещё не сохранена.")
            .setPositiveButton("Закрыть") { _, _ -> finish() }
            .setNegativeButton("Продолжить", null).show()
    }

    private fun label(value: String, size: Int) = TextView(this).apply { text = value; textSize = size.toFloat(); setTextColor(Palette.ink) }
    private fun button(value: String, action: () -> Unit) = Button(this).apply {
        text = value
        isAllCaps = false
        setTextColor(if (value == "Начать") Palette.page else Palette.ink)
        minHeight = (48 * resources.displayMetrics.density).roundToInt()
        stateListAnimator = null
        background = RippleDrawable(ColorStateList.valueOf(0x33ffffff), GradientDrawable().apply {
            setColor(if (value == "Начать") Palette.mint else 0xff242d39.toInt())
            cornerRadius = 12 * resources.displayMetrics.density
        }, null)
        setOnClickListener { action() }
    }
}
