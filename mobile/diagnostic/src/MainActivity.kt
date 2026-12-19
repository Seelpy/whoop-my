package local.wearable.tracker.diagnostic

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.WindowInsets
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private val page = 0xff11151c.toInt()
    private val surface = 0xff1b222d.toInt()
    private val ink = 0xffeff3f8.toInt()
    private val muted = 0xffa9b6c7.toInt()
    private val blue = 0xff70c6f0.toInt()
    private val main = Handler(Looper.getMainLooper())
    private lateinit var session: BleSession
    private lateinit var status: TextView
    private lateinit var pulse: TextView
    private lateinit var battery: TextView
    private lateinit var intervals: TextView
    private lateinit var freshness: TextView
    private lateinit var devices: LinearLayout
    private lateinit var search: Button
    private lateinit var disconnect: Button
    private lateinit var sleep: TextView
    private lateinit var importButton: Button
    private val files = Executors.newSingleThreadExecutor()
    private var state = ReadingState()
    private var visibleDevices = emptyList<Pair<String, String>>()
    private val permissions = arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    private val refresh = object : Runnable {
        override fun run() { renderReadings(); main.postDelayed(this, 1000) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val content = column().apply { setPadding(dp(20), dp(18), dp(20), dp(24)) }
        window.setDecorFitsSystemWindows(false)
        setContentView(ScrollView(this).apply {
            setBackgroundColor(page)
            addView(content)
            setOnApplyWindowInsetsListener { _, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
        })

        content.addView(label("Ритм", 42, ink, bold = true))
        content.addView(label("Проверка браслета", 17, muted), space(6))

        val metrics = card(content, 26)
        metrics.addView(label("Пульс", 16, muted))
        pulse = label("—", 54, blue, bold = true)
        metrics.addView(pulse)
        freshness = label("Ожидаем данные по Bluetooth", 14, muted)
        metrics.addView(freshness)
        battery = label("Заряд   —", 18, ink)
        metrics.addView(battery, space(17))
        intervals = label("Интервалы R–R   —", 18, ink)
        metrics.addView(intervals, space(8))

        val connection = card(content, 14)
        status = label("Подключите свой браслет", 16, ink)
        connection.addView(status)
        search = button("Найти браслет", true) { requestSearch() }
        connection.addView(search, space(12))
        disconnect = button("Отключить", false) { session.disconnect() }
        connection.addView(disconnect, space(6))
        devices = column()
        connection.addView(devices)

        content.addView(label("Если пульс недоступен, проверьте передачу пульса в настройках браслета.", 14, muted), space(10))
        val history = card(content, 18)
        history.addView(label("Последняя ночь", 23, ink, bold = true))
        sleep = label("Откройте сохранённый sleeps.csv. Данные берутся из файла WHOOP и доступны, пока открыт экран.", 15, muted)
        history.addView(sleep, space(8))
        importButton = button("Открыть sleeps.csv", false) {
            val picker = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                putExtra(Intent.EXTRA_LOCAL_ONLY, true)
            }
            @Suppress("DEPRECATION")
            startActivityForResult(picker, 2)
        }
        history.addView(importButton, space(8))
        session = BleSession(this, ::render)
        render(state)
    }

    private fun requestSearch() {
        if (permissions.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) session.search()
        else requestPermissions(permissions, 1)
    }

    override fun onRequestPermissionsResult(code: Int, requested: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, requested, results)
        if (code != 1) return
        if (permissions.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) session.search()
        else render(ReadingState("Разрешите «Устройства поблизости» в настройках приложения."))
    }

    override fun onStart() {
        super.onStart()
        main.post(refresh)
    }

    override fun onStop() {
        main.removeCallbacks(refresh)
        super.onStop()
    }

    override fun onDestroy() {
        session.disconnect()
        files.shutdownNow()
        super.onDestroy()
    }

    @Deprecated("Platform file picker callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 2 || resultCode != RESULT_OK) return
        val file = data?.data ?: return
        importButton.isEnabled = false
        sleep.text = "Читаем CSV…"
        files.execute {
            val result = runCatching {
                val stream = contentResolver.openInputStream(file) ?: error("Не удалось открыть файл.")
                stream.use(SleepPreview::read)
            }
            main.post {
                if (isDestroyed) return@post
                importButton.isEnabled = true
                sleep.text = result.fold(::formatNight) { error ->
                    if (error is IllegalArgumentException) error.message ?: "Проверьте CSV."
                    else "Не удалось прочитать файл. Проверьте доступ и формат CSV."
                }
            }
        }
    }

    private fun formatNight(night: ImportedNight?): String {
        if (night == null) return "В CSV нет пригодных записей основного сна."
        val date = DateTimeFormatter.ofPattern("dd.MM HH:mm")
        return buildList {
            add("${night.start.format(date)} → ${night.end.format(date)}")
            night.minutes?.let { add("Сон · ${it / 60} ч ${it % 60} мин") }
            night.score?.let { add("Оценка WHOOP · $it%") }
            add("Источник · файл WHOOP, время из CSV")
        }.joinToString("\n")
    }

    private fun render(value: ReadingState) {
        state = value
        status.text = listOfNotNull(value.message, value.capabilities).joinToString("\n")
        search.isEnabled = !value.scanning && !value.busy && !value.connected
        search.text = if (value.scanning) "Поиск…" else "Найти браслет"
        disconnect.visibility = if (value.scanning || value.connected || value.busy) View.VISIBLE else View.GONE
        disconnect.text = if (value.scanning) "Остановить поиск" else "Отключить"
        val candidates = if (value.connected || value.busy) emptyList() else value.candidates
        val rows = candidates.map { it.device.address to (it.family?.let { family -> "${it.name} · $family" } ?: it.name) }
        if (visibleDevices != rows) {
            visibleDevices = rows
            devices.removeAllViews()
            candidates.zip(rows).forEach { (candidate, row) -> devices.addView(button(row.second, false) { session.connect(candidate) }, space(6)) }
        }
        renderReadings()
    }

    private fun renderReadings() {
        val reading = state.heartRate
        val age = state.lastHeartRateTime?.let { (SystemClock.elapsedRealtime() - it) / 1000 }
        val fresh = age != null && age < 8 && reading?.contact != false && reading?.bpm != 0
        pulse.text = reading?.bpm?.takeIf { it > 0 && reading.contact != false }?.let { "$it уд/мин" } ?: "—"
        pulse.setTextColor(if (fresh) blue else muted)
        freshness.text = when {
            reading?.contact == false -> "Браслет не видит контакта с кожей"
            fresh -> "Живые данные по Bluetooth"
            age != null && reading?.bpm != 0 -> "Последнее значение · $age с назад"
            else -> "Ожидаем данные по Bluetooth"
        }
        battery.text = "Заряд   ${state.battery?.let { "$it%" } ?: "—"}"
        val rr = reading?.intervalsMs.orEmpty().takeLast(5)
        intervals.text = "Интервалы R–R   ${if (fresh && rr.isNotEmpty()) rr.joinToString(" · ") + " мс" else "—"}"
    }

    private fun card(parent: LinearLayout, top: Int): LinearLayout = column().apply {
        setPadding(dp(18), dp(16), dp(18), dp(16))
        background = GradientDrawable().apply { setColor(surface); cornerRadius = dp(18).toFloat() }
        parent.addView(this, space(top))
    }

    private fun label(value: String, size: Int, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = value
        textSize = size.toFloat()
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun button(value: String, primary: Boolean, action: () -> Unit) = Button(this).apply {
        text = value
        isAllCaps = false
        minimumHeight = dp(48)
        setTextColor(if (primary) Color.BLACK else ink)
        backgroundTintList = ColorStateList.valueOf(if (primary) blue else 0xff334154.toInt())
        setOnClickListener { action() }
    }

    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun space(top: Int) = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(top) }
    private fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()
}
