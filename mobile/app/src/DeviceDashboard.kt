package local.wearable.tracker

import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import local.wearable.tracker.diagnostic.Candidate
import local.wearable.tracker.diagnostic.DeviceSource
import local.wearable.tracker.diagnostic.ReadingState

internal class DeviceDashboard(
    context: Context,
    private val search: () -> Unit,
    private val stopSearch: () -> Unit,
    private val connect: (Candidate) -> Unit,
    private val reconnect: () -> Unit,
    private val forget: () -> Unit,
    private val bluetoothSettings: () -> Unit,
) : LinearLayout(context) {
    private val night = Palette.panel
    private val raised = 0xff212a36.toInt()
    private val line = 0xff303c4b.toInt()
    private val ink = 0xfff1f5fb.toInt()
    private val subdued = 0xffadb9ca.toInt()
    private val lime = Palette.mint
    private val amber = 0xfff1cc89.toInt()
    private val connection = label(13, subdued, true)
    private val title = label(25, ink, true)
    private val hint = label(14, subdued)
    private val reading = label(49, lime, true)
    private val units = label(14, subdued)
    private val battery = label(14, subdued)
    private val traceCaption = label(12, subdued).apply { text = "Пульс за последнюю минуту" }
    private val pulsePanel = column()
    private val pulse = PulseTrace(context)
    private val buttons = column()
    private val choices = column()
    private var rows: List<Choice>? = null
    private var actionKey: String? = null
    private var showOther = false
    private var lastState = ReadingState()
    private var saved = false

    init {
        orientation = VERTICAL
        background = box(night, 24, line)
        setPadding(dp(18), dp(17), dp(18), dp(18))
        addView(connection)
        addView(title, margin(8))
        addView(hint, margin(6))
        val values = LinearLayout(context).apply { gravity = Gravity.BOTTOM }
        values.addView(reading)
        units.setPadding(dp(8), 0, 0, dp(9))
        values.addView(units)
        pulsePanel.addView(values, margin(4))
        pulsePanel.addView(pulse, LinearLayout.LayoutParams(-1, dp(64)))
        pulsePanel.addView(traceCaption)
        pulsePanel.addView(battery, margin(6))
        addView(pulsePanel, margin(8))
        addView(choices)
        addView(buttons)
    }

    fun render(state: ReadingState, hasSaved: Boolean) {
        lastState = state
        saved = hasSaved
        val now = SystemClock.elapsedRealtime()
        val timestamp = state.lastHeartRateTime
        val bpm = state.heartRate?.bpm?.takeIf { it > 0 && state.heartRate.contact != false }
        val fresh = bpm != null && timestamp != null && now - timestamp < 8_000
        val status = when {
            fresh -> "●  Пульс в реальном времени"
            state.ready -> "●  Bluetooth подключён"
            state.busy -> "◌  Устанавливаем связь"
            state.scanning -> "◌  Идёт поиск"
            state.error -> "●  Требуется действие"
            else -> "○  Браслет отключён"
        }
        if (connection.text != status) {
            connection.text = status
            connection.setTextColor(if (fresh || state.ready) lime else if (state.error) amber else subdued)
        }
        title.text = when {
            state.deviceName != null -> listOfNotNull(state.deviceName, state.capabilities?.takeUnless { state.deviceName.contains(it) }).joinToString(" · ")
            state.candidates.isNotEmpty() -> "Выберите браслет"
            else -> "WHOOP"
        }
        hint.text = when {
            state.candidates.isNotEmpty() && !state.error && !state.ready && !state.busy ->
                "Нажмите на устройство, чтобы проверить передачу пульса."
            fresh -> buildString {
                append("Bluetooth · ")
                if (state.heartRate?.intervalsMs.isNullOrEmpty()) append("пульс без R–R")
                else append("пульс и R–R")
                state.heartRate?.energyKj?.let { append(" · счётчик " + it + " кДж") }
            }
            state.ready && !state.error && !state.hasPulseService -> "В настройках устройства в WHOOP включите «Трансляция пульса» (Broadcast Heart Rate), затем переподключитесь."
            state.ready && !state.error && state.heartRate?.contact == false -> "Поправьте браслет, чтобы сенсор прилегал к коже."
            state.ready && !state.error && bpm != null && timestamp != null -> "Последний пульс получен ${(now - timestamp) / 1000} с назад."
            state.ready && !state.error -> "Ждём пульс. Если он не появится, проверьте трансляцию пульса в настройках WHOOP."
            state.message in setOf("Подключите свой браслет","Браслет отключён") -> "«Ритм» проверит устройства, которые Samsung уже видит, и поищет браслет рядом."
            else -> state.message
        }
        pulsePanel.visibility = if (state.ready && (bpm != null || state.battery != null)) View.VISIBLE else GONE
        reading.visibility = if (bpm != null) VISIBLE else GONE
        units.visibility = reading.visibility
        reading.text = bpm?.toString().orEmpty()
        reading.setTextColor(if (fresh) lime else subdued)
        units.text = "уд/мин"
        battery.text = state.battery?.let { "Заряд · $it%" }.orEmpty()
        battery.visibility = if (state.battery == null) GONE else VISIBLE
        if (!state.ready) pulse.reset()
        if (bpm != null && timestamp != null) pulse.sample(timestamp, bpm)
        pulse.advance(now)
        pulse.visibility = if (pulse.hasTrace()) VISIBLE else GONE
        traceCaption.visibility = pulse.visibility
        renderActions(state, hasSaved)
        renderChoices(state)
    }

    private fun renderActions(state: ReadingState, hasSaved: Boolean) {
        val key = when {
            state.ready -> "linked/$hasSaved"
            state.busy -> "pending"
            state.scanning -> "searching"
            state.message == "Bluetooth выключен." -> "disabled"
            else -> "idle/$hasSaved"
        }
        if (key == actionKey) return
        actionKey = key
        buttons.removeAllViews()
        when {
            state.ready && hasSaved -> addAction("Управление браслетом", false) {
                val actions = listOf("Переподключиться" to reconnect, "Сменить браслет" to search, "Забыть в «Ритме»" to forget)
                AlertDialog.Builder(context).setTitle("Браслет").setItems(actions.map { it.first }.toTypedArray()) { _, index ->
                    actions[index].second()
                }.show()
            }
            state.ready -> addAction("Найти браслет", false, search)
            state.busy -> addAction("Отменить", false, stopSearch)
            state.scanning -> addAction("Остановить поиск", false, stopSearch)
            key == "disabled" -> {
                addAction("Настройки Bluetooth", true, bluetoothSettings)
                addAction("Повторить поиск", false, search)
            }
            hasSaved -> {
                addAction("Подключить сохранённый", true, reconnect)
                addAction("Найти браслет", false, search)
            }
            else -> addAction("Найти браслет", true, search)
        }
    }

    private data class Choice(val address: String, val title: String, val detail: String, val verified: Boolean)

    private fun renderChoices(state: ReadingState) {
        val candidates = if (state.busy || state.ready) emptyList() else state.candidates
        val incoming = candidates.map {
            Choice(it.device.address, listOfNotNull(it.name, it.family).joinToString(" · "),
                if (!it.known && it.advertisesHeartRate) "Транслирует пульс" else it.source.label, it.known)
        }
        if (incoming == rows) return
        rows = incoming
        choices.removeAllViews()
        if (incoming.isEmpty()) return
        val confirmed = incoming.any { it.verified }
        for ((index, item) in incoming.withIndex()) {
            if (!item.verified && confirmed && !showOther) continue
            if (!item.verified && !showOther && !candidates[index].advertisesHeartRate &&
                candidates[index].source != DeviceSource.CONNECTED) continue
            val row = column().apply {
                setPadding(dp(13), dp(10), dp(13), dp(10))
                background = ripple(raised, 12, line)
                isFocusable = true
                isClickable = true
                contentDescription = "${item.title}, ${item.detail}, подключить"
                addView(label(15, ink, true).apply { text = item.title })
                addView(label(12, subdued).apply { text = item.detail }, margin(3))
                setOnClickListener {
                    val candidate = lastState.candidates.firstOrNull { it.device.address == item.address }
                    if (candidate != null) connect(candidate)
                }
            }
            choices.addView(row, margin(8))
        }
        if (choices.childCount < incoming.size) {
            choices.addView(button("Показать другие устройства", false) {
                showOther = true
                rows = null
                render(lastState, saved)
            }, margin(6))
        }
    }

    private fun addAction(value: String, primary: Boolean, click: () -> Unit) =
        buttons.addView(button(value, primary, click), margin(8))

    private fun button(value: String, primary: Boolean, click: () -> Unit) = Button(context).apply {
        text = value
        setTextColor(if (primary) 0xff141c0a.toInt() else ink)
        textSize = 14f
        isAllCaps = false
        minHeight = dp(48)
        stateListAnimator = null
        background = ripple(if (primary) lime else raised, 12)
        setOnClickListener { click() }
    }

    private fun label(size: Int, color: Int, strong: Boolean = false) = TextView(context).apply {
        textSize = size.toFloat()
        setTextColor(color)
        if (strong) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private fun column() = LinearLayout(context).apply { orientation = VERTICAL }
    private fun margin(top: Int) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(top) }
    private fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()
    private fun box(color: Int, radius: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        stroke?.let { setStroke(dp(1), it) }
    }
    private fun ripple(color: Int, radius: Int, stroke: Int? = null) =
        RippleDrawable(ColorStateList.valueOf(0x33ffffff), box(color, radius, stroke), null)

    private class PulseTrace(context: Context) : View(context) {
        private data class Point(val time: Long, val bpm: Int)
        private val points = ArrayDeque<Point>()
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var windowEnd = 0L

        init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

        fun sample(time: Long, bpm: Int) {
            if (points.lastOrNull()?.time == time) return
            points.addLast(Point(time, bpm))
            while (points.size > 240) points.removeFirst()
        }

        fun advance(now: Long) {
            windowEnd = now
            while (points.firstOrNull()?.time?.let { it < now - 60_000 } == true) points.removeFirst()
            invalidate()
        }

        fun hasTrace(): Boolean = points.size >= 2
        fun reset() { points.clear(); invalidate() }

        override fun onDraw(canvas: Canvas) {
            if (points.size < 2) return
            val plot = Path()
            val lower = (points.minOf { it.bpm } - 5).toFloat()
            val span = (points.maxOf { it.bpm } + 5 - lower).coerceAtLeast(10f)
            val limit = windowEnd - 60_000
            var previous: Point? = null
            paint.color = 0xff303c4b.toInt()
            paint.strokeWidth = resources.displayMetrics.density
            paint.style = Paint.Style.STROKE
            canvas.drawLine(0f, height * .5f, width.toFloat(), height * .5f, paint)
            for (point in points) {
                val x = ((point.time - limit) / 60_000f * width).coerceIn(0f, width.toFloat())
                val y = height * (0.90f - 0.80f * (point.bpm - lower) / span)
                if (previous?.let { point.time - it.time <= 8_000 } == true) plot.lineTo(x, y)
                else plot.moveTo(x, y)
                previous = point
            }
            paint.color = Palette.mint
            paint.strokeWidth = resources.displayMetrics.density * 2
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeJoin = Paint.Join.ROUND
            canvas.drawPath(plot, paint)
        }
    }
}
