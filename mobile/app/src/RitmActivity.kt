package local.wearable.tracker

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.content.res.ColorStateList
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.speech.SpeechRecognizer
import android.graphics.Typeface
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.WindowInsets
import android.view.Gravity
import android.view.View
import android.widget.*
import local.wearable.tracker.diagnostic.BleSession
import local.wearable.tracker.diagnostic.ReadingState
import org.json.JSONArray
import org.json.JSONObject
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs

class RitmActivity : Activity() {
    private val page = Palette.page
    private val surface = Palette.panel
    private val ink = Palette.ink
    private val muted = Palette.muted
    private val accent = Palette.mint
    private val strap by lazy { Strap.get(this) }
    private var strapBadge: Button? = null
    private var pairAction: Button? = null
    private var wakeAction: Button? = null
    private var monitorButton: Button? = null
    private var monitorHint: TextView? = null
    private val observe: (ReadingState) -> Unit = {
        deviceState = it
        dashboard?.render(it, ble.hasSavedDevice())
        updateBadge()
        updateMonitoring()
    }
    private val worker = Executors.newSingleThreadExecutor()
    private val db by lazy { LocalHistory(applicationContext) }
    private fun setting(key: String) = db.list("settings", 1).firstOrNull()?.fields?.get(key)

    private fun configure(fields: Map<String, String>) {
        val now = LocalDateTime.now()
        val old = db.list("settings", 1).firstOrNull()?.fields.orEmpty()
        db.save(listOf(Entry("settings", "program", now, now, "", old + fields)))
    }
    private val dateFormat = DateTimeFormatter.ofPattern("dd.MM.yyyy")
    private val timeFormat = DateTimeFormatter.ofPattern("HH:mm")
    private lateinit var body: LinearLayout
    private lateinit var ble: BleSession
    private var dashboard: DeviceDashboard? = null
    private var deviceState = ReadingState()
    private var trySavedOnResume = true
    private var actionAfterPermission = false
    private val handler = Handler(Looper.getMainLooper())
    private var modalCount=0
    private var lastPhaseCheck=0L
    private val refresh = object : Runnable {
        override fun run() {
            val now = android.os.SystemClock.elapsedRealtime()
            if(modalCount==0 && (now-lastPhaseCheck>=30_000 || lastPhaseCheck==0L)){
                lastPhaseCheck=now
                if(scoreRevision>=0 && scoreRevision!=LocalHistory.revision.get())reloadIndices?.invoke()
                if(shownDay!=LocalDate.now()){
                    if(bodyDate==shownDay && screen in setOf("Нагрузка","Восстановление","Сон за день")){
                        bodyDate=LocalDate.now();show(screen,0)
                    }
                    if(historyDay==shownDay)historyDay=LocalDate.now()
                    if(weekCursor==shownDay.monday())weekCursor=LocalDate.now().monday()
                }
                if (screen in tabs && (shownDay != LocalDate.now() ||
                    (screen == "Сегодня" && shownPhase != currentPhase()))) show(screen)
            }
            dashboard?.render(deviceState, ble.hasSavedDevice())
            updateBadge()
            handler.postDelayed(this, 1_000)
        }
    }
    private val bluetoothPermissions = arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    private fun bluetoothAllowed() = bluetoothPermissions.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
    private val tabs = listOf("Сегодня","История","Неделя")
    private var screen = "Сегодня"
    private val parents = arrayListOf<String>()
    private val offsets = arrayListOf<Int>()
    private var viewport: ScrollView? = null
    private var restoredY = 0
    private var shownDay = LocalDate.now()
    private var foreground=false
    private var shownPhase = DayPhase.NIGHT
    private var afternoon = LocalTime.now().hour >= 12
    private var selected = LocalDate.now()
    private var historyDay = LocalDate.now()
    private var weekStart = LocalDate.now().monday()
    private var hideReadings = false
    private var reportDays = 30
    private var reportDate = LocalDate.now()
    private var pdfNote: String? = null
    private var importing = false
    private var feedback: String? = null
    private var trend = Trend.SLEEP
    private var trendDays = 30
    private var ritual: List<String> = emptyList()
    private var phraseIndex = 0
    private var startMic: Button? = null
    private var speaker: LocalSpeech? = null
    private var manualRitual = false
    private var ritualStart: LocalDateTime? = null
    private var ritualId: String? = null
    private val reserve by lazy { Reserve(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        ble = strap.session
        strap.subscribe(observe)
        trendDays=savedInstanceState?.getInt("trendDays",30)?:30
        trend=savedInstanceState?.getString("trendMetric")?.let(Trend::valueOf)?:Trend.SLEEP
        selected = savedInstanceState?.getString("day")?.let(LocalDate::parse) ?: LocalDate.now()
        reportDays = savedInstanceState?.getInt("reportDays") ?: 30
        reportDate = savedInstanceState?.getString("reportDate")?.let(LocalDate::parse) ?: LocalDate.now()
        bodyDate=savedInstanceState?.getString("bodyDate")?.let(LocalDate::parse)?:LocalDate.now()
        historyDay = savedInstanceState?.getString("historyDay")?.let(LocalDate::parse) ?: LocalDate.now()
        weekStart = savedInstanceState?.getString("weekStart")?.let(LocalDate::parse) ?: LocalDate.now().monday()
        ritual = savedInstanceState?.getStringArrayList("ritual").orEmpty()
        phraseIndex = savedInstanceState?.getInt("phraseIndex") ?: 0
        ritualId = savedInstanceState?.getString("ritualId")
        ritualStart = savedInstanceState?.getString("ritualStart")?.let(LocalDateTime::parse)
        manualRitual = savedInstanceState?.getBoolean("manualRitual") ?: false
        savedInstanceState?.getStringArrayList("parents")?.let(parents::addAll)
        savedInstanceState?.getIntegerArrayList("offsets")?.let(offsets::addAll)
        restoredY = savedInstanceState?.getInt("scroll") ?: 0
        savedInstanceState?.getString("entryDay")?.let{entryDay=it.let(LocalDate::parse)}
        savedInstanceState?.getString("weekCursor")?.let{weekCursor=it.let(LocalDate::parse)}
        savedInstanceState?.getString("moneyDay")?.let{moneyDay=it.let(LocalDate::parse)}
        savedInstanceState?.getString("moneyPeriod")?.let{moneyPeriod=it}
        savedInstanceState?.getString("moneyUnit")?.let{moneyUnit=it}
        savedInstanceState?.getString("historyFilter")?.let{historyFilter=it}
        savedInstanceState?.getString("categoryFilter")?.let{categoryFilter=it}
        savedInstanceState?.getInt("overviewStep")?.let{overviewStep=it}
        savedInstanceState?.getBoolean("flow")?.let{flow=it}
        screen = savedInstanceState?.getString("screen") ?: if (intent.getBooleanExtra("morning", false)) "Утро" else widgetTarget(intent) ?: "Сегодня"
        show(screen)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        bodyDate=LocalDate.now()
        entryDay=LocalDate.now();weekCursor=entryDay.monday();moneyDay=entryDay;moneyPeriod="День";categoryFilter=null
        if (intent.getBooleanExtra("morning", false)) show("Утро") else widgetTarget(intent)?.let { show(it) }
    }

    override fun onResume() {
        super.onResume()
        foreground=true
        if(scoreRevision>=0 && scoreRevision!=LocalHistory.revision.get())reloadIndices?.invoke()
        if (screen == "Утро" || screen=="Режим и мантры" || (screen == "Чтение" && speaker == null) || screen == "Источники данных") show(screen)
        if (trySavedOnResume && bluetoothAllowed() && ble.hasSavedDevice()) {
            trySavedOnResume = false
            ble.connectSaved()
        }
        handler.post(refresh)
    }

    override fun onPause() {
        foreground=false
        handler.removeCallbacks(refresh)
        pauseExercise()
        runCatching { sessionNotice();OverviewWidget.refresh(this) }
        super.onPause()
    }

    override fun onStop() {
        closeSpeech()
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("entryDay",entryDay.toString())
        outState.putString("weekCursor",weekCursor.toString())
        outState.putString("moneyDay",moneyDay.toString())
        outState.putString("moneyPeriod",moneyPeriod)
        outState.putString("moneyUnit",moneyUnit)
        outState.putString("historyFilter",historyFilter)
        outState.putString("categoryFilter",categoryFilter)
        outState.putInt("overviewStep",overviewStep)
        outState.putBoolean("flow",flow)
        outState.putInt("trendDays",trendDays)
        outState.putString("trendMetric",trend.name)
        outState.putString("day", selected.toString())
        outState.putInt("reportDays",reportDays)
        outState.putString("reportDate",reportDate.toString())
        outState.putString("bodyDate",bodyDate.toString())
        outState.putString("historyDay",historyDay.toString())
        outState.putString("weekStart",weekStart.toString())
        outState.putString("screen", screen)
        outState.putStringArrayList("parents", ArrayList(parents))
        outState.putIntegerArrayList("offsets", ArrayList(offsets))
        outState.putInt("scroll", currentY())
        outState.putStringArrayList("ritual", ArrayList(ritual))
        outState.putInt("phraseIndex", phraseIndex)
        outState.putBoolean("manualRitual", manualRitual)
        outState.putString("ritualId",ritualId)
        outState.putString("ritualStart",ritualStart?.toString())
    }

    override fun onDestroy() {
        dashboard = null
        strap.unsubscribe(observe)
        worker.execute { db.close() }
        worker.shutdown()
        super.onDestroy()
    }

    private fun currentY() = viewport?.takeIf { it.isLaidOut }?.scrollY ?: restoredY

    private fun previous() {
        if (parents.isEmpty()) return show("Сегодня")
        val target = parents.removeAt(parents.lastIndex)
        show(target, offsets.removeAt(offsets.lastIndex))
    }

    private fun show(tab: String, backY: Int? = null) {
        if (screen == "Зарядка" && tab != screen) pauseExercise()
        closeSpeech()
        startMic = null
        val same = tab == screen
        if(backY==null && screen=="Чтение" && tab=="Утро" && parents.lastOrNull()=="Утро")return previous()
        if(!same && tab in listOf("Напряжение","Новая мысль") && screen!="История")entryDay=LocalDate.now()
        if (backY == null && !same) {
            if (tab in tabs || (tab in listOf("Тихо","Деньги") && screen in listOf("Новая мысль","Новый расход"))) {
                parents.clear()
                offsets.clear()
            } else {
                parents.add(screen)
                offsets.add(currentY())
            }
        }
        restoredY = backY ?: if (same && tab != "Чтение") currentY() else 0
        shownDay = LocalDate.now()
        afternoon = LocalTime.now().hour >= 12
        if(tab in tabs)flow=false
        screen = tab
        runCatching { sessionNotice() }
        dashboard = null
        monitorButton = null
        monitorHint = null
        strapBadge = null
        pairAction = null
        wakeAction = null
        window.setDecorFitsSystemWindows(false)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(page)
            setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
        }
        requestSerial++;reloadIndices=null
        body = column().apply { setPadding(dp(20), dp(16), dp(20), dp(24)) }
        val position = restoredY
        val scroll = object : ScrollView(this@RitmActivity) {
            private var pending = true
            override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
                super.onLayout(changed, l, t, r, b)
                if (pending && height > 0) {
                    pending = false
                    scrollTo(0, position)
                }
            }
        }
        scroll.addView(body)
        viewport = scroll
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        if (tab != "Чтение") {
            val bar = LinearLayout(this).apply {
                setPadding(dp(8), dp(6), dp(8), dp(6))
                setBackgroundColor(0xff151c20.toInt())
            }
            val group = parents.firstOrNull() ?: tab
            tabs.forEach { name ->
                val color = if (name == group) accent else muted
                val item = column().apply {
                    isSelected = name == group
                    gravity = Gravity.CENTER
                    isFocusable = true
                    background = RippleDrawable(ColorStateList.valueOf(0x22ffffff),null,
                        GradientDrawable().apply { setColor(ink); cornerRadius = dp(20).toFloat() })
                    if(isSelected) background=rounded(0xff26372e.toInt(),18)
                    minimumHeight = dp(56)
                    contentDescription = name
                    setOnClickListener {
                        if (name == screen) viewport?.smoothScrollTo(0,0) else show(name)
                    }
                    addView(NavMark(this@RitmActivity,name,color),LinearLayout.LayoutParams(-1,dp(22)))
                    addView(text(name,12,color,name == group).apply { gravity = Gravity.CENTER },spacing(3))
                }
                bar.addView(item,LinearLayout.LayoutParams(0,-2,1f))
            }
            root.addView(bar)
        }
        setContentView(root)
        if (tab !in tabs && tab != "Чтение") {
            val parent = parents.lastOrNull() ?: "Сегодня"
            body.addView(text("‹  $parent",16,accent,true).apply {
                gravity = Gravity.CENTER_VERTICAL
                minHeight = dp(48)
                setOnClickListener { previous() }
            })
        }
        if (tab != "Сегодня") heading(tab)
        when (tab) {
            "Сегодня" -> today()
            "История" -> history()
            "Неделя" -> weekScreen()
            "Настройки денег" -> financeSettings()
            "Режим и мантры" -> morningSettings()
            "Намерение" -> intention()
            "Обзор дня" -> reflection()
            "План недели" -> weekPlan()
            "Связи привычек" -> patterns()
            "Рекорды" -> personalRecords()
            "Отчёт" -> healthReport()
            "Браслет" -> strapScreen()
            "Источники данных" -> sources()
            "Восстановление" -> {indexDetail(2);if(bodyDate==LocalDate.now())recovery()}
            "Нагрузка" -> indexDetail(1)
            "Сон за день" -> indexDetail(0)
            "Сон" -> sleep()
            "Утро" -> morning()
            "Чтение" -> readPhrase()
            "Активность" -> entries("workout", "Здесь появятся сохранённые тренировки.")
            "Журнал" -> entries("journal", "Добавьте первую отметку о привычке или событии.")
            "Здоровье" -> entries("cycle", "Сохранённых показателей здоровья пока нет.")
            "Тренды" -> trends()
            "Сравнение недель" -> coach()
            "Тихо" -> thoughts()
            "Новая мысль" -> thoughtEditor()
            "Деньги" -> finances()
            "Новый расход" -> { finances();if(accounts().isNotEmpty())transactionEditor() }
            "Напряжение" -> tension()
            "Зарядка" -> exercise()
            "Мои мантры" -> mantraList()
            "Виджеты" -> widgets()
            else -> more()
        }
    }

    private fun plan(day:LocalDate? = LocalDate.now()) = DayPlan(
        (day?.let { setting("wake${it.dayOfWeek.value}")?.takeIf(String::isNotBlank) } ?: setting("target"))?.let { runCatching { LocalTime.parse(it) }.getOrNull() } ?: LocalTime.of(5,0),
        setting("goal")?.toIntOrNull()?.coerceIn(1,1440) ?: 480,
        setting("latency")?.toIntOrNull() ?: 15, setting("radius")?.toIntOrNull() ?: 15)

    private fun bedShare() = setting("bedShare")?.toIntOrNull()?.takeIf { it==70 || it==85 } ?: 100
    private fun plannedMinutes(goal:Int) = ((goal * bedShare()+50L)/100L).coerceAtLeast(1L)

    private fun widgetTarget(intent: Intent): String? = intent.getStringExtra("open")?.takeIf {
        it in setOf("Сегодня","Неделя","Сон","Утро","Нагрузка","Восстановление","Напряжение","Активность","Тихо","Деньги","Зарядка","Новая мысль","Новый расход","Браслет")
    }

    private fun currentPhase()=contextualPhase(db,LocalDateTime.now(),activeSleep()!=null)

    private fun chooseTime(initial: LocalTime, title:String, changed:(LocalTime)->Unit) {
        val input = column().apply { setPadding(dp(20),dp(8),dp(20),dp(12)) }
        val row = LinearLayout(this).apply { gravity=Gravity.CENTER_VERTICAL }
        val h = column(); val m = column()
        val hour = edit(h,"Часы",initial.hour.toString().padStart(2,'0'),numeric=true).apply { textSize=36f; gravity=Gravity.CENTER }
        val minute = edit(m,"Минуты",initial.minute.toString().padStart(2,'0'),numeric=true).apply { textSize=36f; gravity=Gravity.CENTER }
        row.addView(h,LinearLayout.LayoutParams(0,-2,1f))
        row.addView(text(" : ",32,accent,true))
        row.addView(m,LinearLayout.LayoutParams(0,-2,1f))
        input.addView(row)
        fun shift(value:Long) {
            val t=runCatching { LocalTime.of(hour.text.toString().toInt(),minute.text.toString().toInt()) }.getOrDefault(initial).plusMinutes(value)
            hour.setText(t.hour.toString().padStart(2,'0')); minute.setText(t.minute.toString().padStart(2,'0'))
        }
        val buttons=LinearLayout(this)
        buttons.addView(button("− 5 мин"){shift(-5)},LinearLayout.LayoutParams(0,-2,1f))
        buttons.addView(button("+ 5 мин"){shift(5)},LinearLayout.LayoutParams(0,-2,1f))
        input.addView(buttons,spacing(12))
        dialog(title,input,"Выбрать") { changed(LocalTime.of(hour.text.toString().toInt(),minute.text.toString().toInt())) }
    }

    private val lifePrefs by lazy { getSharedPreferences("life_drafts",MODE_PRIVATE) }
    private var thoughtQuery=""
    private var thoughtFavorites=false
    private fun thoughts() {
        action("Записать мысль",primary=true){show("Новая мысль")}
        val all=db.list("thought",100000)
        val filter=edit(body,"Поиск по тексту и тегам",thoughtQuery)
        action("Найти"){thoughtQuery=filter.text.toString().trim();show("Тихо")}
        action(if(thoughtFavorites) "Все мысли" else "Избранное"){thoughtFavorites=!thoughtFavorites;show("Тихо")}
        note("За неделю · ${all.count { it.end.toLocalDate() >= LocalDate.now().minusDays(6) }} записей")
        val rows=all.filter { (!thoughtFavorites || it.fields["favorite"]=="true") &&
            thoughtQuery.lowercase().split(Regex("\\s+")).all { token -> (it.label+" "+it.fields.values.joinToString(" ")).lowercase().contains(token) } }
        if(rows.isEmpty()) note(if(all.isEmpty()) "Здесь будут ваши мысли. Запишите то, что сейчас важно." else "Ничего не найдено.")
        rows.take(100).forEach { entry ->
            val panel=card(entry.end.format(dateFormat)+" · "+entry.end.format(timeFormat))
            note(entry.label.take(300),panel)
            entry.fields["tags"]?.takeIf{it.isNotBlank()}?.let{note(it,panel)}
            action("Открыть мысль",panel){thoughtEditor(entry)}
            action("Удалить мысль",panel){remove(entry)}
        }
        if(rows.size>100) note("Показаны 100 последних записей. Поиск работает по всей истории.")
        val patterns=thoughtPatterns(all)
        if(patterns.isNotEmpty()){
            val p=card("Повторяющиеся темы")
            patterns.forEach{note("В ${it.hits} из ${it.total} наблюдений после «${it.trigger}» на следующий день появлялась тема «${it.outcome}».",p)}
            note("Это совпадения в записях, а не причинная связь.",p)
        }
    }
    private fun thoughtEditor(original:Entry?=null) {
        val input=if(original==null) body else column().apply{setPadding(dp(20),0,dp(20),dp(12))}
        val value=edit(input,"Мысль",original?.label ?: lifePrefs.getString("thought","").orEmpty(),multiline=true).apply{
            minLines=5; gravity=Gravity.TOP; hint="О чём я сейчас думаю?"
        }
        if(original==null) value.addTextChangedListener(object:android.text.TextWatcher {
            override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int)=Unit
            override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){ lifePrefs.edit().putString("thought",s.toString()).apply() }
            override fun afterTextChanged(s:android.text.Editable?)=Unit
        })
        action("Продиктовать",input) {
            when {
                speaker!=null -> {closeSpeech();toast("Микрофон выключен")}
                !SpeechRecognizer.isOnDeviceRecognitionAvailable(this) -> toast("Локальная диктовка недоступна")
                checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED -> requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO),82)
                else -> runCatching {
                    speaker=LocalSpeech(this){ words,final ->
                        if(final && speaker!=null) {
                            closeSpeech()
                            val spoken=words?.firstOrNull()
                            if(spoken.isNullOrBlank()) toast("Не удалось распознать речь")
                            else value.append((if(value.length()>0) "\n" else "")+spoken)
                        }
                    }
                    speaker?.start();toast("Слушаем…")
                }.onFailure{closeSpeech();toast("Не удалось включить микрофон")}
            }
        }
        val details=column()
        val tags=edit(details,"Теги",original?.fields?.get("tags").orEmpty())
        val decision=edit(details,"Решение или следующий шаг",original?.fields?.get("decision").orEmpty(),true)
        val expectation=edit(details,"Какой результат ожидаю",original?.fields?.get("expectation").orEmpty(),true)
        val outcome=edit(details,"Что получилось",original?.fields?.get("outcome").orEmpty(),true)
        val favorite=CheckBox(this).apply{text="В избранное";isChecked=original?.fields?.get("favorite")=="true"}
        details.addView(favorite)
        fun save() {
            val label=value.text.toString().trim()
            require(label.isNotBlank() && label.length<=50000){"Введите мысль длиной до 50 000 символов."}
            val fields=mapOf("tags" to tags.text.toString(),"decision" to decision.text.toString(),"expectation" to expectation.text.toString(),"outcome" to outcome.text.toString(),"favorite" to favorite.isChecked.toString())
            val entry=original?.copy(label=label,fields=original.fields+fields) ?: freshEntry("thought",label,fields,entryDay.atTime(LocalTime.now()))
            entry.validateLife();db.save(listOf(entry));closeSpeech()
            if(original==null) lifePrefs.edit().remove("thought").apply()
            if(screen=="Новая мысль"&&parents.isNotEmpty()) previous() else show(if(screen=="Новая мысль")"Тихо" else screen)
        }
        if(original==null) {
            action("Сохранить мысль",primary=true) { try{save()}catch(e:IllegalArgumentException){toast(e.message.orEmpty())} }
            val reveal=button("Добавить решение и теги"){details.visibility=if(details.visibility==View.GONE)View.VISIBLE else View.GONE}
            input.addView(reveal,spacing(8));details.visibility=View.GONE
            input.addView(details)
        } else {
            input.addView(details)
            val related=relatedThoughts(db.list("thought",10000),original)
            if(related.isNotEmpty()){ note("Похожие мысли",input); related.forEach{note(it.label.take(160),input)} }

            dialog("Редактирование мысли",input){save()}
        }
    }

    private val moneyTypes=listOf("expense","income","refund","fee","transfer")
    private val moneyLabels=listOf("Расход","Доход","Возврат","Комиссия","Перевод")
    private val currencies=listOf("RUB","EUR","USD")
    private fun cashValue(value:String):Long = runCatching { cents(value) }.getOrElse { throw IllegalArgumentException("Введите сумму с точностью до копеек.") }
    private fun moneyRows()=db.list("money",100000)
    private fun accounts()=db.list("account",10000)
    private fun financeSettings(){
        val rows=moneyRows()
        val accounts=accounts()
        action("Дневной лимит"){
            form("Лимит на день",currencies.map{it to (setting("dailyBudget"+it)?.toLongOrNull()?.let(::money)?:"")}){v->
                configure(currencies.mapIndexed{i,u->"dailyBudget"+u to v[i].trim().let{if(it.isEmpty())"" else cashValue(it).also{n->require(n>=0)}.toString()}}.toMap())
                show(screen)
            }
        }
        action("Добавить счёт"){accountEditor()}
        action("Бюджет на месяц"){budgetEditor()}
        action("Запланировать платёж"){billEditor()}
        section("Счета")
        if(accounts.isEmpty()) note("Добавьте счёт: наличные, карта или накопления.")
        accounts.forEach { a ->
            val p=card(a.label)
            metric(p,money(balance(a,rows))+" "+a.currency())
            note(a.fields["type"].orEmpty(),p)
            action("Редактировать счёт",p){accountEditor(a)}
            if(rows.none{it.fields["account"]==a.key||it.fields["to"]==a.key}) action("Удалить счёт",p){remove(a)}
        }
        section("Запланированные платежи")
        val bills=db.list("bill",1000).sortedBy{it.end}
        if(bills.isEmpty())note("Нет запланированных платежей.")
        bills.forEach{b->
            val p=card(b.label)
            note(b.end.format(dateFormat)+" · "+money(b.amount())+" "+b.currency(),p)
            action("Изменить платёж",p){billEditor(b)}
            action("Удалить план",p){remove(b)}
        }
    }
    private fun accountEditor(original:Entry?=null) {
        val input=column().apply{setPadding(dp(20),0,dp(20),dp(12))}
        val name=edit(input,"Название счёта",original?.label.orEmpty())
        val types=listOf("Наличные","Карта","Накопления","Кредитный счёт","Другой")
        val type=spinner(input,"Тип",types,types.indexOf(original?.fields?.get("type")).coerceAtLeast(0))
        val cur=spinner(input,"Валюта",currencies,currencies.indexOf(original?.currency()).coerceAtLeast(0))
        val initial=edit(input,"Начальный остаток",original?.amount()?.let(::money)?:"0")
        dialog("Счёт",input){
            val label=name.text.toString().trim();require(label.isNotBlank()){"Введите название счёта."}
            val c=currencies[cur.selectedItemPosition]
            require(original==null || original.currency()==c || moneyRows().none{it.fields["account"]==original.key||it.fields["to"]==original.key}){"Нельзя менять валюту счёта с операциями."}
            val fields=mapOf("type" to types[type.selectedItemPosition],"currency" to c,"amount" to cashValue(initial.text.toString()).toString())
            val e=original?.copy(label=label,fields=fields)?:freshEntry("account",label,fields)
            e.validateLife();db.save(listOf(e));show(if(screen=="Новый расход")"Деньги" else screen)
        }
    }
    private fun transactionEditor(original:Entry?=null,dateForNew:LocalDate=LocalDate.now()) {
        val accounts=accounts()
        if(accounts.isEmpty()){toast("Сначала создайте счёт");show("Настройки денег");return}
        val input=column().apply{setPadding(dp(20),0,dp(20),dp(12))}
        val type=spinner(input,"Операция",moneyLabels,moneyTypes.indexOf(original?.fields?.get("type")).coerceAtLeast(0))
        val sum=edit(input,"Сумма",original?.amount()?.let(::money).orEmpty()).apply{
            inputType=InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        }
        val labels=accounts.map{it.label+" · "+it.currency()}
        val from=spinner(input,"Счёт",labels,accounts.indexOfFirst{
            if(original==null && screen=="Деньги")it.currency()==moneyUnit else it.key==original?.fields?.get("account")
        }.coerceAtLeast(0))
        val destination=column();input.addView(destination)
        val to=spinner(destination,"Куда перевести",labels,accounts.indexOfFirst{it.key==original?.fields?.get("to")}.coerceAtLeast(0))
        destination.visibility=if(original?.fields?.get("type")=="transfer")View.VISIBLE else View.GONE
        type.onItemSelectedListener=object:AdapterView.OnItemSelectedListener{
            override fun onNothingSelected(parent:AdapterView<*>?)=Unit
            override fun onItemSelected(parent:AdapterView<*>?,v:View?,position:Int,id:Long){
                destination.visibility=if(moneyTypes[position]=="transfer")View.VISIBLE else View.GONE
            }
        }
        val category=edit(input,"Категория",original?.fields?.get("category").orEmpty())
        chips(listOf("Продукты","Кафе","Транспорт","Дом","Досуг","Здоровье"),"",input){category.setText(it)}
        val label=edit(input,"Комментарий",original?.label.orEmpty())
        val date=edit(input,"Дата",(original?.end?.toLocalDate()?:dateForNew).toString()).apply{
            isFocusable=false
            setOnClickListener{dayPicker(LocalDate.parse(text.toString())){d->setText(d.toString())}}
        }
        dialog("Операция",input) {
            val a=accounts[from.selectedItemPosition];val b=accounts[to.selectedItemPosition]
            val t=moneyTypes[type.selectedItemPosition]
            val day=LocalDate.parse(date.text.toString().trim())
            require(day<=LocalDate.now()){"Операция не может быть в будущем."}
            require(t!="transfer" || (a.key!=b.key && a.currency()==b.currency())){"Выберите разные счета в одной валюте."}
            val amount=cashValue(sum.text.toString())
            require(amount>0){"Введите положительную сумму."}
            val fields=mapOf("amount" to amount.toString(),"currency" to a.currency(),"type" to t,"account" to a.key,"to" to (if(t=="transfer")b.key else ""),"category" to category.text.toString().trim())
            val whenAt=day.atTime(original?.end?.toLocalTime()?:LocalTime.now())
            val entry=freshEntry("money",label.text.toString(),fields,whenAt,original?.key?:java.util.UUID.randomUUID().toString())
            entry.validateLife();db.save(listOf(entry))
            if(screen=="Деньги"||screen=="Новый расход"){
                moneyUnit=a.currency();moneyDay=day
                if(categoryFilter!=entry.categoryName())categoryFilter=null
            }
            show(if(screen=="Новый расход")"Деньги" else screen)
        }
    }
    private fun billEditor(original:Entry?=null){
        val input=column().apply{setPadding(dp(20),0,dp(20),dp(12))}
        val name=edit(input,"Название",original?.label.orEmpty())
        val sum=edit(input,"Сумма",original?.amount()?.let(::money).orEmpty())
        val cur=spinner(input,"Валюта",currencies,currencies.indexOf(original?.currency()).coerceAtLeast(0))
        val date=edit(input,"Дата · ГГГГ-ММ-ДД",(original?.end?.toLocalDate()?:LocalDate.now().plusDays(1)).toString())
        note("План не списывает деньги со счёта. Фактический платёж запишите как операцию.",input)
        dialog("Платёж",input){
            val e=freshEntry("bill",name.text.toString().trim(),mapOf("currency" to currencies[cur.selectedItemPosition],"amount" to cashValue(sum.text.toString()).toString()),LocalDate.parse(date.text.toString()).atStartOfDay(),original?.key?:java.util.UUID.randomUUID().toString())
            e.validateLife();db.save(listOf(e));show(if(screen=="Новый расход")"Деньги" else screen)
        }
    }

    private fun budgetEditor() {
        val input=column().apply{setPadding(dp(20),0,dp(20),dp(12))}
        val fields=currencies.map{c->c to edit(input,"Месячный лимит · $c",setting("budget"+c)?.toLongOrNull()?.let(::money).orEmpty())}
        note("Пустое поле отключает лимит.",input)
        dialog("Бюджет",input) {
            val result=fields.associate{(c,f)->"budget"+c to f.text.toString().trim().let{if(it.isEmpty())"" else cashValue(it).also{v->require(v>=0)}.toString()}}
            configure(result);show(if(screen=="Новый расход")"Деньги" else screen)
        }
    }
    private fun tension(){
        val panel=card("Как вы себя чувствуете?")
        note("Самооценка, а не измеренный браслетом стресс.",panel)
        (1..5).forEach{n->action("$n · "+listOf("Спокойно","Лёгкое напряжение","Умеренно","Высокое","Очень высокое")[n-1],panel){
            val e=freshEntry("tension","Самооценка",mapOf("score" to n.toString()),entryDay.atTime(LocalTime.now()))
            db.save(listOf(e))
            if(parents.lastOrNull() in tabs)previous() else show("Напряжение")
        }}
        action("Дыхательная пауза"){intervals(true)}
        section("История")
        db.list("tension",30).forEach{note(it.end.format(dateFormat)+" · "+it.end.format(timeFormat)+" · "+it.fields["score"]+"/5")}
    }

    private val movements=listOf("Спокойная ходьба на месте","Круги плечами","Мягкие наклоны в стороны","Подъёмы на носки","Медленные приседания без веса","Спокойное дыхание")
    private var running=false
    private var exerciseStatus:TextView?=null
    private var exerciseButton:Button?=null
    private var exerciseStart=0L
    private var exerciseLength=0
    private var exerciseStep=0
    private var exerciseRemaining=0
    private var exerciseDone=0
    private var exerciseSkipped=0
    private val exerciseTick=object:Runnable{
        override fun run(){
            if(!running)return
            val elapsed=((android.os.SystemClock.elapsedRealtime()-exerciseStart)/1000).toInt()
            if(elapsed>=exerciseRemaining){
                exerciseDone+=exerciseRemaining;running=false
                nextExercise(false);return
            }
            exerciseStatus?.text="${movements[exerciseStep]}\n${exerciseRemaining-elapsed} с"
            handler.postDelayed(this,200)
        }
    }
    private fun saveExerciseState(){
        lifePrefs.edit().putInt("exLength",exerciseLength).putInt("exStep",exerciseStep).putInt("exRemaining",exerciseRemaining).putInt("exDone",exerciseDone).putInt("exSkipped",exerciseSkipped).apply()
    }
    private fun pauseExercise(){
        if(!running)return
        val elapsed=((android.os.SystemClock.elapsedRealtime()-exerciseStart)/1000).toInt().coerceIn(0,exerciseRemaining)
        exerciseDone+=elapsed;exerciseRemaining-=elapsed;running=false
        handler.removeCallbacks(exerciseTick);saveExerciseState()
        exerciseButton?.text="Продолжить"
        exerciseStatus?.text="${movements[exerciseStep]}\n${exerciseRemaining} с"
    }
    private fun nextExercise(skip:Boolean){
        pauseExercise()
        if(skip)exerciseSkipped++
        exerciseStep++
        if(exerciseStep<movements.size)exerciseRemaining=exerciseLength/movements.size
        saveExerciseState()
        show("Зарядка")
    }
    private fun exercise(){
        if(exerciseLength==0){
            exerciseLength=lifePrefs.getInt("exLength",0)
            exerciseStep=lifePrefs.getInt("exStep",0); exerciseRemaining=lifePrefs.getInt("exRemaining",0)
            exerciseDone=lifePrefs.getInt("exDone",0); exerciseSkipped=lifePrefs.getInt("exSkipped",0)
        }
        if(exerciseLength==0){
            note("Выберите мягкий комплекс без оборудования. Двигайтесь в комфортном темпе; при боли остановитесь.")
            listOf(3,5,10).forEach{m->action(if(m==3)"3 минуты" else "$m минут"){exerciseLength=m*60;exerciseRemaining=exerciseLength/movements.size;exerciseStep=0;exerciseDone=0;exerciseSkipped=0;saveExerciseState();show("Зарядка")}}
            if(flow)action("Пропустить и выбрать намерение"){show("Намерение")}
            db.list("exercise",5).forEach{note(it.end.format(dateFormat)+" · "+it.fields["seconds"]+" с")}
            return
        }
        if(exerciseStep>=movements.size){
            val p=card("Комплекс завершён")
            metric(p,"${exerciseDone} с")
            note("Пропущено упражнений · $exerciseSkipped",p)
            action("Сохранить зарядку",primary=true){
                db.save(listOf(freshEntry("exercise","Утренняя зарядка",mapOf("seconds" to exerciseDone.toString(),"skipped" to exerciseSkipped.toString()))))
                exerciseLength=0;saveExerciseState();show(if(flow)"Намерение" else "Зарядка")
            }
        }else{
            val p=card("Упражнение ${exerciseStep+1} из ${movements.size}")
            p.addView(Meter(this,exerciseStep,movements.size,accent),spacing(12).apply{height=dp(6)})
            exerciseStatus=text("${movements[exerciseStep]}\n$exerciseRemaining с",32,ink,true)
            p.addView(exerciseStatus,spacing(20))
            exerciseButton=button(if(running)"Пауза" else "Начать",true){
                if(running)pauseExercise()
                else {running=true;exerciseStart=android.os.SystemClock.elapsedRealtime();exerciseButton?.text="Пауза";handler.post(exerciseTick)}
            }
            p.addView(exerciseButton,spacing(18))
            action("Пропустить упражнение",p){nextExercise(true)}
        }
        action("Завершить без сохранения"){pauseExercise();exerciseLength=0;saveExerciseState();show("Зарядка")}
    }

    private fun sessionNotice(){
        val manager=getSystemService(android.app.NotificationManager::class.java)
        val sleeping=activeSleep()!=null
        if(setting("lockNotice")!="true" || (!sleeping && exerciseLength==0)){
            manager.cancel(96);return
        }
        if(Build.VERSION.SDK_INT>=33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED)return
        val channel=android.app.NotificationChannel("ritm-session","Активный ритуал",android.app.NotificationManager.IMPORTANCE_LOW)
        channel.lockscreenVisibility=android.app.Notification.VISIBILITY_PRIVATE
        manager.createNotificationChannel(channel)
        val open=android.app.PendingIntent.getActivity(this,96,Intent(this,RitmActivity::class.java).putExtra("open",if(sleeping)"Сон" else "Зарядка").addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
        val public=android.app.Notification.Builder(this,channel.id).setSmallIcon(android.R.drawable.ic_lock_idle_alarm).setContentTitle("Ритм · активный ритуал").build()
        val builder=android.app.Notification.Builder(this,channel.id).setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(if(sleeping)"Сон начат" else "Утренняя зарядка")
            .setContentText(if(sleeping)"Открыть таймер сна" else "Открыть текущий этап")
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true).setVisibility(android.app.Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(public).addAction(android.app.Notification.Action.Builder(null,"Открыть",open).build())
        if(sleeping)activeSleep()?.let{builder.setWhen(it.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()).setUsesChronometer(true)}
        manager.notify(96,builder.build())
    }

    private fun widgets(){
        val p=card("Виджеты Ритма")
        note("«Состояние» покажет три оценки Ритма. Для нагрузки и восстановления есть отдельные виджеты.",p)
        note("«Сейчас» подскажет ближайшее действие. «Неделя» покажет прогресс по первой активной цели.",p)
        note("На рабочем столе удерживайте свободную область → Виджеты → Ритм. Каждый виджет открывает свой раздел.",p)
        note("Экран блокировки и Always On Display зависят от Android и оболочки. Ритм не подменяет системный медиаплеер.",p)
        action(if(setting("lockNotice")=="true")"Выключить карточку сессии" else "Включить карточку сессии",p){
            val enable=setting("lockNotice")!="true"
            configure(mapOf("lockNotice" to enable.toString()))
            if(enable && Build.VERSION.SDK_INT>=33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED)
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS),83)
            show("Виджеты")
        }
        action(if(setting("privateWidget")=="true")"Скрыть личные суммы на виджете" else "Разрешить личные суммы на виджете",p){
            configure(mapOf("privateWidget" to (setting("privateWidget")!="true").toString()));OverviewWidget.refresh(this);show("Виджеты")
        }
    }

    private val purple=0xffc9bce9.toInt()
    private var historyFilter="Все"
    private var moneyPeriod="День"
    private var moneyDay=LocalDate.now()
    private var moneyUnit="RUB"
    private var categoryFilter:String?=null
    private var overviewStep=0
    private var entryDay=LocalDate.now()
    private var weekCursor=LocalDate.now().monday()
    private var flow=false
    private fun moneyOn()=setting("moneyOn")!="false"
    private fun diaryOn()=setting("diaryOn")!="false"
    private fun rounded(color:Int,r:Int=20)=GradientDrawable().apply{setColor(color);cornerRadius=dp(r).toFloat()}
    private fun inset(color:Int=surface):LinearLayout=column().apply{
        background=rounded(color);setPadding(dp(15),dp(14),dp(15),dp(15))
    }
    private fun rowGroup(parent:LinearLayout=body)=LinearLayout(this).also{parent.addView(it,spacing(10))}
    private fun slot(row:LinearLayout,v:View,height:Int=-2){
        row.addView(v,LinearLayout.LayoutParams(0,height,1f).apply{if(row.childCount>0)marginStart=dp(8)})
    }
    private fun segments(items:List<String>,active:String,choose:(String)->Unit){
        val row=rowGroup()
        items.forEach{name->slot(row,button(name,name==active){choose(name)}.apply{
            textSize=13f;setPadding(dp(2),dp(6),dp(2),dp(6));minWidth=0
        })}
    }
    private fun chips(items:List<String>,active:String,parent:LinearLayout=body,choose:(String)->Unit){
        val scroller=HorizontalScrollView(this).apply{isHorizontalScrollBarEnabled=false}
        val row=LinearLayout(this)
        for(name in items){
            val b=button(name,name==active){choose(name)}.apply{textSize=13f;minWidth=0}
            row.addView(b,LinearLayout.LayoutParams(-2,-2).apply{marginEnd=dp(6)})
            if(name==active) b.post{scroller.scrollTo(maxOf(0,b.left-scroller.width/3),0)}
        }
        scroller.addView(row);parent.addView(scroller,spacing(8))
    }
    private fun tile(row:LinearLayout,title:String,value:String,caption:String,tint:Int,icon:String,parts:List<Long> =emptyList(),tap:()->Unit){
        val stacked=resources.configuration.screenWidthDp<355 || resources.configuration.fontScale>1.18
        if(stacked)row.orientation=LinearLayout.VERTICAL
        val box=inset().apply{minimumHeight=dp(116);isFocusable=true;setOnClickListener{tap()}}
        val label=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL}
        label.addView(NavMark(this,icon,tint),LinearLayout.LayoutParams(dp(18),dp(18)))
        label.addView(text(title,13,ink,true),LinearLayout.LayoutParams(0,-2,1f).apply{marginStart=dp(6)})
        label.addView(NavMark(this,"next",muted),LinearLayout.LayoutParams(dp(13),dp(13)))
        box.addView(label)
        box.addView(text(value,if(value.length>11)17 else 23,tint,true),spacing(8))
        box.addView(text(caption,12,muted).apply{maxLines=3;ellipsize=android.text.TextUtils.TruncateAt.END},spacing(4))
        if(parts.isNotEmpty())box.addView(BreakdownView(this,parts,false),spacing(9).apply{height=dp(6)})
        if(stacked)row.addView(box,spacing(if(row.childCount==0)0 else 8)) else slot(row,box,-1)
    }
    private fun moneyText(n:Long,c:String)=money(n)+" "+if(c=="RUB")"₽" else c
    private fun accountCurrency(rows:List<Entry>)=rows.firstOrNull{it.kind=="money"}?.currency()?:accounts().firstOrNull()?.currency()?:"RUB"
    private fun openMoney(day:LocalDate,period:String="День",unit:String="RUB"){
        moneyDay=day;moneyPeriod=period;categoryFilter=null;moneyUnit=unit;show("Деньги")
    }
    private fun nextAction(day:LocalDate,rows:List<Entry>){
        val actions=mutableListOf<Pair<String,()->Unit>>()
        if(diaryOn())actions+="Мысль" to {entryDay=day;show("Новая мысль")}
        if(moneyOn())actions+="Расход или доход" to {transactionEditor(dateForNew=day)}
        actions+="Самочувствие" to {entryDay=day;show("Напряжение")}
        actions+="Привычка" to {habitDialog(day)}
        actions+="Событие" to {form("Событие",listOf("Что произошло" to "")){v->
            require(v[0].isNotBlank()){"Введите название."}
            db.save(listOf(freshEntry("journal",v[0],mapOf("source" to "manual"),day.atTime(LocalTime.now()))));show(screen)
        }}
        if(day==LocalDate.now()){
            actions+="Тренировка" to {show("Активность")}
            actions+="Дыхательная пауза" to {intervals(true)}
        }
        action("＋   Записать событие"){sheet("Что записать?",actions)}
    }
    private var bodyDate=LocalDate.now()
    private var scoreRevision=-1L
    private var cachedDays=emptyList<BodyDay>()
    private var reloadIndices:(()->Unit)?=null
    private var requestSerial=0L
    private fun indices(end:LocalDate,render:(List<BodyDay>)->Unit){
        val page=body
        val task={
            val revision=LocalHistory.revision.get()
            val token=++requestSerial
            if(cachedDays.lastOrNull()?.day==end && scoreRevision==revision)render(cachedDays)
            else worker.execute{
                val result=runCatching{db.bodyDays(end)}
                runOnUiThread{
                    if(!isDestroyed && page===body && token==requestSerial){
                        result.onSuccess{
                            scoreRevision=revision;cachedDays=it;render(it)
                        }.onFailure{
                            toast("Не удалось рассчитать показатели. Проверьте записи в истории.")
                        }
                    }
                }
            }
        }
        reloadIndices=task
        task()
    }
    private fun openIndex(name:String,day:LocalDate=LocalDate.now()){
        bodyDate=day
        show(name)
    }
    private val metrics=listOf("Сон","Нагрузка","Восстановление")
    private val metricColors=listOf(Palette.blue,Palette.peach,Palette.mint)
    private fun BodyDay.value(id:Int):Double?=when(id){
        0->sleepScore?.toDouble()
        1->loadScore
        else->recoveryScore?.toDouble()
    }
    private fun displayScore(id:Int,n:Double?)=when{
        n==null->"—"
        id==0->"${n.toInt()}%"
        id==1->number(n)
        else->n.toInt().toString()
    }
    private fun BodyDay.shortHint(id:Int)=when(id){
        0->sleep?.let(::duration)?:"Нет ночи"
        1->when{
            loadScore!=null->"из 21"
            load.signalAvailable && load.maximum==null->"Задать макс."
            load.seconds>0->"Мало данных"
            else->"Нет пульса"
        }
        else->when{
            recoveryScore!=null->"из 100"
            recovery.today==null->"Нет данных"
            sleep==null->"Нужен сон"
            else->"База ${recovery.days}/7"
        }
    }
    private fun scoreStrip(target:LinearLayout,day:LocalDate,privateMode:Boolean=false,after:(BodyDay)->Unit={}){
        val wide=resources.configuration.screenWidthDp>=360 && resources.configuration.fontScale<=1.13
        val holder=LinearLayout(this).apply{
            orientation=if(wide)LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            background=rounded(surface,23);setPadding(dp(6),dp(10),dp(6),dp(10))
        }
        val rings=mutableListOf<ScoreDial>()
        val hints=mutableListOf<TextView>()
        val slots=mutableListOf<View>()
        metrics.forEachIndexed{i,name->
            val row=LinearLayout(this).apply{
                gravity=Gravity.CENTER_VERTICAL
                orientation=if(wide)LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
                isFocusable=true;setOnClickListener{openIndex(if(i==0 && day!=LocalDate.now())"Сон за день" else name,day)}
            }
            val ring=ScoreDial(this,metricColors[i])
            ring.update("—",null)
            row.addView(ring,LinearLayout.LayoutParams(if(wide)-1 else dp(65),dp(if(wide)90 else 63)))
            val labels=column()
            val title=text(name,if(wide)12 else 15,ink,true).apply{gravity=if(wide)Gravity.CENTER else Gravity.START}
            val hint=text(if(privateMode)"Скрыто" else "…",if(wide)12 else 14,muted).apply{gravity=title.gravity}
            labels.addView(title);labels.addView(hint,spacing(2))
            if(wide)row.addView(labels,spacing(0)) else {
                row.addView(labels,LinearLayout.LayoutParams(0,-2,1f).apply{marginStart=dp(12)})
                row.addView(NavMark(this,"next",muted),LinearLayout.LayoutParams(dp(18),dp(18)))
            }
            if(wide)holder.addView(row,LinearLayout.LayoutParams(0,-2,1f)) else holder.addView(row,spacing(0))
            rings+=ring;hints+=hint;slots+=row
        }
        target.addView(holder,spacing(12))
        if(!privateMode)indices(day){days->
            val a=days.last()
            for(i in 0..2){
                val v=a.value(i)
                val label=displayScore(i,v)
                rings[i].update(label,v?.div(if(i==1)21.0 else 100.0))
                hints[i].text=a.shortHint(i)
                slots[i].contentDescription="${metrics[i]} · $label · ${hints[i].text}"
            }
            after(a)
        }
    }
    private fun maxPulseEditor(){
        val form=column().apply{setPadding(dp(20),dp(8),dp(20),dp(15))}
        val field=edit(form,"Максимальный пульс, уд/мин",setting("maxPulse").orEmpty(),numeric=true)
        note("Введите известный вам максимум. Оставьте поле пустым, если он неизвестен. Приложение пересчитает минуты с пульсом. Сохранённые зоны тренировок останутся прежними.",form)
        dialog("Пульсовые зоны",form){
            val value=field.text.toString().trim()
            require(value.isEmpty()||value.toIntOrNull() in 60..250){"Проверьте значение. Поддерживаются числа от 60 до 250."}
            configure(mapOf("maxPulse" to value));show(screen,0)
        }
    }
    private fun scoreChart(panel:LinearLayout,days:List<BodyDay>,id:Int){
        val values=days.map{it.value(id)}
        if(values.none{it!=null})return
        val label=text("За 7 дней · записей ${values.count{it!=null}}",14,muted)
        val graph=JourneyChart(this,values,metricColors[id],if(id==1)21.0 else 100.0){index->
            val day=days[index]
            label.text=day.day.format(dateFormat)+" · "+(if(day.value(id)==null)"нет оценки" else displayScore(id,day.value(id))+" · "+day.shortHint(id))
        }
        panel.addView(label,spacing(15));panel.addView(graph,spacing(6).apply{height=dp(93)})
        val line=LinearLayout(this)
        for(d in days)line.addView(text(d.day.format(DateTimeFormatter.ofPattern("EE",Locale.forLanguageTag("ru"))),12,muted).apply{
            gravity=Gravity.CENTER
        },LinearLayout.LayoutParams(0,-2,1f))
        panel.addView(line)
    }
    private fun indexDetail(id:Int){
        val d=bodyDate
        action(d.format(dateFormat)+"   ▾"){dayPicker(d){bodyDate=it;show(screen,0)}}
        val box=inset();body.addView(box,spacing(12))
        val ring=ScoreDial(this,metricColors[id]);ring.update("—",null)
        val caption=text("Ритм · расчёт на устройстве",16,ink,true).apply{gravity=Gravity.CENTER}
        box.addView(ring,LinearLayout.LayoutParams(-1,dp(135)))
        box.addView(caption)
        val breakdown=column();box.addView(breakdown)
        indices(d){days->
            breakdown.removeAllViews()
            val a=days.last()
            val n=a.value(id)
            ring.update(displayScore(id,n),n?.div(if(id==1)21.0 else 100.0))
            caption.text=when(id){
                0->if(n==null)"Нет длительности сна" else if (a.estimates.sleep != null) "Сон и режим" else "Доля цели сна"
                1->if(n==null)"Нагрузка пока неизвестна" else "Нагрузка Ритма · из 21"
                else->if(n==null)"Пока нет оценки" else "Восстановление Ритма · из 100"
            }
            fun fact(label:String,value:String,tint:Int=ink){
                val row=rowGroup(breakdown).apply{gravity=Gravity.CENTER_VERTICAL}
                slot(row,text(label,14,muted))
                slot(row,text(value,15,tint,true).apply{gravity=Gravity.END})
            }
            fun explain(s:String)=note(s,breakdown)
            when(id){
                0->{
                    fact("Основной сон",a.sleep?.let(::duration)?:"Нет записи")
                    fact("Цель",duration(a.goal))
                    a.estimates.sleepNeed?.let { fact("Потребность во сне",duration(it),Palette.blue) }
                    if (a.estimates.sleep != null) explain("Учитываем длительность сна, время в постели и регулярность за последние ночи.")
                    else if (a.sleep != null) explain("Показана доля цели за основной сон. Дневной сон в неё не входит.")
                }
                1->{
                    a.estimates.lastCycle?.let { fact("Прошлый цикл",number(it)+" из 21",Palette.peach) }
                    val l=a.load
                    if(l.seconds>0){
                        fact("Сигнал пульса",if(l.seconds<60)"${l.seconds} с" else duration(l.seconds/60),Palette.peach)
                        explain(when {
                            a.estimates.reserve != null -> "По резерву пульса за время записи. Пропуски исключены."
                            a.estimates.workout != null -> "По пульсу и зонам записанных тренировок."
                            else -> "По времени в пульсовых зонах. Пропуски исключены."
                        })
                        for(i in 5 downTo 0)if(l.zones[i]>0){
                            val pct=when(i){0->"до 50%";5->"от 90%";else->"${40+i*10}–${50+i*10}%"}
                            fact("Зона $i · $pct",if(l.zones[i]<60)"${l.zones[i]} с" else duration(l.zones[i]/60))
                            breakdown.addView(Meter(this,l.zones[i],l.seconds,Palette.peach),spacing(4).apply{height=dp(5)})
                        }
                        explain(l.sources.joinToString(" · "))
                    }
                    if(l.maximum==null)explain("Для дневного пульса укажите свой максимум. Тренировки с записанными зонами учитываются отдельно.")
                    else fact("Максимум","${l.maximum} уд/мин")
                    if(n==null)explain("Нужна хотя бы минута сигнала. Включите фоновую запись на экране браслета или обновите пульс через Health Connect. Одиночные замеры не учитываются.")
                    else if(l.points==0.0)explain("За время записи пульс не достигал первой зоны.")
                }
                else->{
                    val r=a.recovery
                    val m=r.today
                    fact("Сон / цель",(a.sleep?.let(::duration)?:"—")+" / "+duration(a.goal),Palette.blue)
                    if(a.sleep==null)explain("Добавьте основной сон с длительностью за эту дату.")
                    if(m!=null){
                        fact("HRV · RMSSD",number(m.hrv)+" мс",accent)
                        r.hrvBase?.let{fact("Обычно",number(it)+" мс")}
                        fact(if(m.source=="ble")"Пульс во сне" else "Пульс в покое",number(m.pulse)+" уд/мин",accent)
                        r.pulseBase?.let{fact("Обычно",number(it)+" уд/мин")}
                        explain(if(m.source=="ble")"Браслет · ${m.covered} мин с интервалами R–R" else "Health Connect · один источник")
                    }else explain("Нет пары HRV и пульса за эту дату. Нужны оба показателя от одного источника.")
                    if (a.estimates.recovery != null) fact("Ночей со всеми данными","${a.estimates.nights} из 28")
                    else fact("Личная база","${r.days} из 28 дн.")
                    if(r.days<7){
                        breakdown.addView(Meter(this,r.days,7,accent),spacing(7).apply{height=dp(6)})
                        explain("Для первой оценки нужно ещё ${7-r.days} дн. с парой измерений до выбранной даты.")
                    }
                    if(m==null)explain("Обновите сон, HRV и пульс покоя через Health Connect. Для записи через Bluetooth нужны сон и ночной сигнал с интервалами R–R.")
                }
            }
            if (id==2 && n!=null) explain(if (a.estimates.recovery!=null)
                "Персональная оценка по сну, HRV и пульсу за 7, 14 и 28 дней."
                else "Базовая оценка по сну, HRV и пульсу относительно личной нормы.")
            scoreChart(breakdown,days,id)
        }
        if(id==1){
            action("Настроить максимум пульса",primary=setting("maxPulse").isNullOrEmpty()){maxPulseEditor()}
            action("Открыть тренировки"){show("Активность")}
        }
        if(id==2)action("Открыть сон"){show("Сон")}
        if(id!=0)action("Браслет"){show("Браслет")}
        action("Источники данных"){show("Источники данных")}
        action("Как считается оценка"){
            val info=column().apply{setPadding(dp(20),dp(10),dp(20),dp(10))}
            val personal = RitmLab.available()
            note(when (id) {
                0 -> (if (personal) "После трёх записанных ночей за 28 дней модель учитывает длительность сна, время в постели и режим. При нехватке истории показываем долю цели. " else "") +
                    "Доля цели — минуты основного сна относительно вашей цели, максимум 100%. Время в постели без записи сна не засчитывается."
                1 -> "При наличии пульса покоя или ночного пульса, максимума и пяти минут сигнала учитывается резерв пульса. Чем выше интенсивность и дольше нагрузка, тем больше баллов. " +
                    (if (personal) "При неполной записи дня можно оценить нагрузку по подробным тренировкам. Прошлый цикл считается от начала одного сна до следующего при покрытии от 90%. " else "") +
                    "Запасной способ — время в зонах пульса от 50% максимума. Пропуски исключены. Силовая работа без пульса не учитывается."
                else -> (if (personal) "При наличии семи полных ночей модель сравнивает HRV и пульс с предыдущими 7, 14 и 28 днями. Для браслета больший вес получают поздние минуты сна и известные интервалы глубокого сна. " else "") +
                    "Для базовой оценки сон даёт до 30 баллов, HRV — до 45, пульс — до 25. Нужны сон и семь дней с парой измерений от одного источника за предыдущие 28 дней."
            },info)
            note("Локальные оценки Ритма не заменяют медицинскую консультацию.",info)
            dialog("Метод Ритма",info,"Понятно"){}
        }
    }

    private fun today(){
        val d=LocalDate.now()
        entryDay=d
        hideReadings=setting("hidden")=="true"
        val rows=db.during(d,d)
        val events=dailyEvents(rows,d,moneyOn(),diaryOn())
        val vitals=db.forDay(d)
        val night=mainNights(rows.filter{it.kind=="sleep"}).firstOrNull()
        val record=rows.find{it.kind=="morning"}
        val phase=currentPhase().also{shownPhase=it}
        val plan=plan(if(phase==DayPhase.NIGHT && !afternoon && record==null)d else d.plusDays(1))
        val bed=plan.wake.minusMinutes(plannedMinutes(plan.goal)+plan.latency)
        val header=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL}
        val compact=resources.configuration.screenWidthDp<355 || resources.configuration.fontScale>1.18
        val left=column()
        left.addView(text(d.format(DateTimeFormatter.ofPattern("EEEE, d MMMM",Locale.forLanguageTag("ru"))).replaceFirstChar{it.uppercase()},13,muted))
        left.addView(text("Сегодня",30,ink,true))
        header.addView(left,LinearLayout.LayoutParams(0,-2,1f))
        strapBadge=button("Браслет"){show("Браслет")}.apply{textSize=12f;setPadding(dp(7),0,dp(7),0)}
        if(!compact)header.addView(strapBadge)
        header.addView(NavMark(this,"gear",ink).apply{
            setPadding(dp(12),dp(12),dp(12),dp(12));background=rounded(surface,15)
            contentDescription="Настройки";isFocusable=true;setOnClickListener{show("Настройки")}
        },LinearLayout.LayoutParams(dp(48),dp(48)).apply{marginStart=dp(6)})
        body.addView(header)
        if(compact)body.addView(strapBadge,spacing(8))
        pairAction=button("Подключить WHOOP"){show("Браслет");requestBluetooth(false)}
        updateBadge()
        if(reserve.ringing())stopAlarmButton()
        val score=vitals.firstNotNullOfOrNull(Trend.RECOVERY::read)?.toInt()
        val tension=rows.firstOrNull{it.kind=="tension"}
        val nightValue=night?.sleepMinutes()?.let(::duration)
        val movement=dailyWorkouts(rows.filter{it.kind=="workout"})
        val report=DayReport(night,plan,movement)
        val completed=rows.any{it.kind=="intention"}
        val reviewed=rows.any{it.kind=="reflection"}
        val hero=inset(when(phase){
            DayPhase.MORNING->0xff263b31.toInt()
            DayPhase.DAY->0xff22383e.toInt()
            DayPhase.EVENING->0xff363729.toInt()
            else->0xff2b3045.toInt()
        }).apply{background=(background as GradientDrawable).apply{cornerRadius=dp(26).toFloat()};setPadding(dp(18),dp(18),dp(18),dp(16))}
        body.addView(hero,spacing(15))
        val sleeping=activeSleep()!=null
        val eyebrow=when(phase){
            DayPhase.MORNING->"Доброе утро"
            DayPhase.DAY->"В течение дня"
            DayPhase.EVENING->"Итоги дня"
            DayPhase.BED->"Подготовка ко сну"
            DayPhase.NIGHT->if(sleeping)"Таймер сна" else "Ночное время"
        }
        hero.addView(text(eyebrow,14,ink,true))
        val main=when(phase){
            DayPhase.MORNING->when{hideReadings->"Ваше утро";score!=null->"$score%";nightValue!=null->nightValue;else->"Как спалось?"}
            DayPhase.DAY->if(tension!=null&&!hideReadings)"${tension.fields["score"]} из 5" else "Как вы сейчас?"
            DayPhase.EVENING->if(reviewed)"День подведён" else "Как прошёл день?"
            DayPhase.BED->bed.format(clockFormat)
            DayPhase.NIGHT->if(sleeping)"Сон начат" else "План сна"
        }
        val desc=when(phase){
            DayPhase.MORNING->when{hideReadings->"Показатели скрыты";score!=null->"Восстановление WHOOP"+(nightValue?.let{"  ·  Сон $it"}?:"");nightValue!=null->"Основной сон  ·  ${source(night!!)}";else->"Можно начать утро без браслета"}
            DayPhase.DAY->if(tension==null||hideReadings)"Отметьте напряжение или сделайте паузу" else "Напряжение  ·  самооценка в ${tension.end.format(clockFormat)}"
            DayPhase.EVENING->if(hideReadings)"Обзор дня" else "Тренировок · ${movement.size}    Событий · ${events.size}"
            else->"Подъём в ${plan.wake.format(clockFormat)}  ·  Цель ${duration(plan.goal)}"
        }
        val big=text(main,if(main.length<=6)44 else 26,if(phase==DayPhase.BED)Palette.blue else ink,true)
        hero.addView(big,spacing(7))
        val description=text(desc,14,ink)
        hero.addView(description,spacing(5))
        when(phase){
            DayPhase.MORNING->action(if(completed)"Посмотреть утро" else "Начать утренний ритуал",hero,true){show("Утро")}
            DayPhase.DAY->action(if(tension==null)"Отметить состояние" else "Дыхательная пауза",hero,true){if(tension==null)show("Напряжение") else intervals(true)}
            DayPhase.EVENING->action(if(reviewed)"Посмотреть итог" else "Вечерний обзор",hero,true){overviewStep=0;show("Обзор дня")}
            else->action(if(sleeping)"К таймеру сна" else "Начать сон",hero,true){if(sleeping)show("Сон") else beginSleep()}
        }
        scoreStrip(body,d,hideReadings){a->
            if(phase==DayPhase.MORNING && !hideReadings && a.recoveryScore!=null){
                big.text="${a.recoveryScore} / 100"
                big.textSize=38f
                description.text="Восстановление Ритма"+(nightValue?.let{"  ·  Сон $it"}?:"")
            }
        }
        val r=rowGroup()
        val morning=phase==DayPhase.MORNING
        val alert=record?.fields?.get("alertness")
        val steps=vitals.firstNotNullOfOrNull(Trend.STEPS::read)?.toInt()
        val active=report.trainingSeconds + rows.filter{it.kind=="exercise"}.sumOf{it.fields["seconds"]?.toLongOrNull()?:0L}
        if(morning)tile(r,"Бодрость",if(hideReadings)"Скрыто" else alert?.let{"$it / 5"}?:"Отметить",
            "При пробуждении",Palette.blue,"recovery"){recordMorning()}
        else tile(r,"Состояние",if(hideReadings)"Скрыто" else tension?.fields?.get("score")?.let{"$it / 5"}?:"Отметить",
            "Самооценка стресса",purple,"breath"){show("Напряжение")}
        tile(r,"Активность",when{hideReadings->"Скрыто";steps!=null->"$steps";active>0->if(active<60)"$active с" else duration((active/60).toInt());else->"Начать"},
            if(steps!=null&&!hideReadings)"Шаги за день" else "Тренировки и зарядка",accent,"motion"){show("Активность")}
        if(moneyOn()||diaryOn()){
            val lower=rowGroup()
            if(moneyOn()){
                val unit=accountCurrency(rows)
                val a=Ledger(rows,unit)
                val limit=setting("dailyBudget$unit")?.toLongOrNull()
                val summary=when{hideReadings->"Личные данные";limit!=null&&a.spent>limit->"Сверх лимита "+moneyText(a.spent-limit,unit);limit!=null->"Осталось "+moneyText(limit-a.spent,unit);else->a.breakdown.firstOrNull()?.first?:"Расходы сегодня"}
                tile(lower,"Деньги",if(hideReadings)"Скрыто" else if(a.items.isEmpty())"Нет записей" else moneyText(a.spent,unit),summary,Palette.peach,"cash",
                    if(a.canDrawRing&&!hideReadings)a.breakdown.map{it.second} else emptyList()){openMoney(d,"День",unit)}
            }
            if(diaryOn()){
                val thoughts=rows.filter{it.kind=="thought"}
                val important=thoughts.find{it.fields["favorite"]=="true"}?:thoughts.firstOrNull()
                tile(lower,"Тихо",if(hideReadings)"Скрыто" else if(important==null)"Записать" else "Записей · ${thoughts.size}",
                    if(hideReadings)"Личный дневник" else important?.label?.take(64)?:"Мысли и решения",purple,"journal"){show("Тихо")}
            }
        }
        nextAction(d,rows)
        val cue=if(diaryOn()&&!hideReadings)db.list("thought",200).find{!it.fields["decision"].isNullOrBlank()&&it.fields["outcome"].isNullOrBlank()} else null
        val intention=if(!hideReadings)rows.find{it.kind=="intention"&&it.label.isNotBlank()}?:db.during(d.minusDays(1),d.minusDays(1)).find{it.kind=="reflection"&&it.label.isNotBlank()} else null
        val focus=setting("step/"+d.monday())?.takeIf{!hideReadings && it.isNotBlank()}
        if(focus!=null)link("Шаг недели",focus.take(70),accent,"Неделя"){weekCursor=d.monday();show("Неделя")}
        if(cue!=null||intention!=null){
            val insight=inset(0xff252f2c.toInt())
            insight.addView(text(if(intention!=null)"Намерение на сегодня" else "Вернуться к решению",13,accent,true))
            insight.addView(text((intention?.label?:cue?.fields?.get("decision")).orEmpty().take(170),16,ink),spacing(5))
            insight.setOnClickListener{if(intention!=null)editDayText(intention) else thoughtEditor(cue)}
            body.addView(insight,spacing(14))
        }
        if(!hideReadings){
            val choices=setting("overview").orEmpty().split(',')
            for(m in Trend.entries.filter{it.name in choices}){
                val v=vitals.firstNotNullOfOrNull(m::read)
                link(m.label,v?.let{"${number(it).removeSuffix(",0")} ${m.unit}"}?:"Нет данных",Palette.blue,"chart"){
                    if(v==null)show("Источники данных") else {trend=m;selected=d;show("Тренды")}
                }
            }
        } else note("Показатели скрыты на главной")
        section("События дня")
        timeline(events.takeLast(4).reversed(),d)
        link("Вся история","По дням",icon="История"){historyDay=d;historyFilter="Все";show("История")}
        section("Режим дня")
        body.addView(pairAction,spacing(10))
        if(score!=null && !hideReadings)link("Архив WHOOP · $score%","Восстановление",accent,"recovery"){openIndex("Восстановление")}
        link("Утро",if(record!=null&&!hideReadings)"Подъём в ${record.end.format(clockFormat)}" else "Ритуал",Palette.peach,"Утро"){show("Утро")}
        if(phase!=DayPhase.EVENING)link("Вечерний обзор","Итоги дня",purple,"journal"){overviewStep=0;show("Обзор дня")}
        link("Настройки","Режим и виджеты",icon="gear"){show("Настройки")}
    }

    private fun sheet(title:String,options:List<Pair<String,()->Unit>>){
        val modal=android.app.Dialog(this)
        val frame=inset()
        frame.addView(text(title,21,ink,true),spacing(6))
        for((name,run) in options)action(name,frame){modal.dismiss();run()}
        action("Отмена",frame){modal.dismiss()}
        modal.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        modal.setContentView(ScrollView(this).apply{addView(frame)})
        modal.window?.apply{setGravity(Gravity.BOTTOM);setBackgroundDrawableResource(android.R.color.transparent)}
        modalCount++;modal.setOnDismissListener{modalCount--};modal.show()
        modal.window?.setLayout(-1,-2)
    }
    private fun dayPicker(date:LocalDate,chosen:(LocalDate)->Unit){
        val modal=android.app.Dialog(this)
        val layout=inset()
        var month=java.time.YearMonth.from(date)
        fun redraw(){
            layout.removeAllViews()
            val controls=rowGroup(layout)
            controls.addView(button("‹"){month=month.minusMonths(1);redraw()}.apply{minWidth=dp(48)})
            slot(controls,text(month.atDay(1).format(DateTimeFormatter.ofPattern("LLLL yyyy",Locale.forLanguageTag("ru"))),17,ink,true).apply{gravity=Gravity.CENTER},dp(50))
            controls.addView(button("›"){month=month.plusMonths(1);redraw()}.apply{
                minWidth=dp(48);isEnabled=month<java.time.YearMonth.now()
            })
            val names=listOf("Пн","Вт","Ср","Чт","Пт","Сб","Вс")
            val top=rowGroup(layout)
            names.forEach{top.addView(text(it,12,muted).apply{gravity=Gravity.CENTER},LinearLayout.LayoutParams(0,-2,1f))}
            val offset=month.atDay(1).dayOfWeek.value-1
            for(week in 0..((offset+month.lengthOfMonth()-1)/7)){
                val row=LinearLayout(this)
                layout.addView(row)
                for(i in 0..6){
                    val n=7*week+i+1-offset
                    val item=if(n in 1..month.lengthOfMonth()){
                        val day=month.atDay(n)
                        button("$n",day==date){modal.dismiss();chosen(day)}.apply{
                            minWidth=0;setPadding(0,0,0,0);textSize=14f
                            isEnabled=day<=LocalDate.now();if(!isEnabled)alpha=.32f
                            contentDescription=day.format(dateFormat)
                            if(day!=date)background=null
                        }
                    }else View(this)
                    row.addView(item,LinearLayout.LayoutParams(0,dp(48),1f))
                }
            }
            action("Сегодня",layout){modal.dismiss();chosen(LocalDate.now())}
            action("Отмена",layout){modal.dismiss()}
        }
        redraw();modal.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        modal.setContentView(ScrollView(this).apply{addView(layout)})
        modal.window?.apply{setGravity(Gravity.BOTTOM);setBackgroundDrawableResource(android.R.color.transparent)}
        modalCount++;modal.setOnDismissListener{modalCount--};modal.show();modal.window?.setLayout(-1,-2)
    }

    private fun timeline(events:List<Entry>,day:LocalDate){
        if(events.isEmpty()){note("Пока нет событий за этот день.");return}
        val hidden=setting("hidden")=="true"
        for((index,item) in events.withIndex()){
            val fields=item.fields
            val title=when(item.kind){
                "money"->if(hidden)"Операция" else item.label.ifBlank{item.categoryName()}
                "thought"->"Мысль"
                "sleep"->if(isNap(item))"Дневной сон" else "Основной сон"
                "morning"->"Пробуждение"
                "tension"->"Самочувствие"
                "ritual"->"Чтение мантр"
                "exercise"->"Утренняя зарядка"
                "intention"->"Утренний ритуал"
                "reflection"->"Итог дня"
                "journal"->if(hidden)"Запись" else item.label+(item.fields["Answer"]?.let{" · $it"}?:"")
                else->item.label.ifBlank{"Тренировка"}
            }
            val description=if(hidden)"Данные скрыты" else when(item.kind){
                "money"->moneyLabels.getOrNull(moneyTypes.indexOf(fields["type"])).orEmpty()+" · "+moneyText(item.amount(),item.currency())
                "thought","reflection","intention"->item.label.ifBlank{"Завершено"}
                "morning"->morningFrom(item).cause.title+(fields["alertness"]?.let{" · Бодрость $it из 5"}?:"")
                "sleep"->(item.sleepMinutes()?.let(::duration)?:"Интервал "+duration(item.elapsedMinutes()))+" · "+source(item)
                "tension"->"Напряжение ${fields["score"]}/5 · самооценка"
                "ritual"->"${item.label} · ${fields["done"]?:"–"} из ${fields["total"]?:"–"}"
                "workout"->DayReport(null,plan(),listOf(item)).trainingSeconds.let{if(it<60)"$it с" else duration((it/60).toInt())}
                "exercise"->"${fields["seconds"]} с"
                else->fields["Answer"]?:fields["Answered yes"]?:"Вручную"
            }
            val (icon,tint)=when(item.kind){
                "money"->"cash" to Palette.peach
                "sleep"->"Сон" to Palette.blue
                "thought","reflection","intention","journal"->"journal" to purple
                "morning","ritual"->"Утро" to Palette.peach
                "tension"->"recovery" to Palette.blue
                else->"motion" to accent
            }
            val line=LinearLayout(this).apply{minimumHeight=dp(74);isFocusable=true}
            val rail=column().apply{gravity=Gravity.CENTER_HORIZONTAL}
            rail.addView(NavMark(this,icon,tint).apply{
                background=rounded((tint and 0xffffff) or 0x21000000,13);setPadding(dp(8),dp(8),dp(8),dp(8))
            },LinearLayout.LayoutParams(dp(36),dp(36)))
            if(index<events.lastIndex)rail.addView(View(this).apply{setBackgroundColor(Palette.line)},LinearLayout.LayoutParams(dp(2),0,1f))
            line.addView(rail,LinearLayout.LayoutParams(dp(40),-1))
            val labels=column().apply{setPadding(dp(10),0,dp(6),dp(15))}
            labels.addView(text(item.eventTime().format(clockFormat),12,muted))
            labels.addView(text(title.take(70),16,ink,true))
            labels.addView(text(description,14,muted).apply{maxLines=2;ellipsize=android.text.TextUtils.TruncateAt.END},spacing(2))
            line.addView(labels,LinearLayout.LayoutParams(0,-2,1f))
            line.addView(NavMark(this,"next",muted),LinearLayout.LayoutParams(dp(16),dp(16)).apply{topMargin=dp(20)})
            line.setOnClickListener {
                when(item.kind){
                    "money"->operationOptions(item)
                    "thought"->thoughtEditor(item)
                    "reflection","intention"->editDayText(item)
                    "sleep"->if(fields["source"]=="manual")manualSleep(item) else sheet("$title · ${day.format(dateFormat)}",listOf("${item.start.format(clockFormat)} – ${item.end.format(clockFormat)}  ·  ${source(item)}" to {show("Сон")}))
                    "morning"->if(day==LocalDate.now())recordMorning() else sheet("Пробуждение · ${day.format(dateFormat)}",listOf("Статистика подъёмов" to {show("Утро")}))
                    "workout"->show("Активность")
                    "journal"->if(item.answer()!=null)habitDialog(day,item.label) else sheet(title,listOf("Удалить запись" to {remove(item)}))
                    "ritual"->show("Утро")
                    else->sheet("$title · $description",listOf("Удалить запись" to {remove(item)}))
                }
            }
            body.addView(line)
        }
    }

    private fun history(){
        hideReadings=setting("hidden")=="true"
        val day=historyDay
        val week=day.monday()
        action(day.format(DateTimeFormatter.ofPattern("d MMMM yyyy",Locale.forLanguageTag("ru")))+"   ▾"){
            dayPicker(day){historyDay=it;show("История",0)}
        }
        val browse=rowGroup()
        slot(browse,button("День назад"){historyDay=day.minusDays(1);show(screen,0)})
        slot(browse,button("День вперёд"){historyDay=day.plusDays(1);show(screen,0)}.apply{isEnabled=day<LocalDate.now();if(!isEnabled)alpha=.35f})
        val stripe=rowGroup()
        for(i in 0..6){
            val date=week.plusDays(i.toLong())
            stripe.addView(button(date.format(DateTimeFormatter.ofPattern("EE\nd",Locale.forLanguageTag("ru"))),date==day){
                historyDay=date;show("История",0)
            }.apply{isEnabled=date<=LocalDate.now();if(!isEnabled)alpha=.3f;textSize=13f;minWidth=0;setPadding(0,dp(8),0,dp(8));if(day!=date)background=null},LinearLayout.LayoutParams(0,-2,1f))
        }
        if(day!=LocalDate.now())action("Вернуться к текущему дню"){historyDay=LocalDate.now();show("История",0)}
        val rows=db.during(day,day)
        val list=dailyEvents(rows,day,moneyOn(),diaryOn())
        val sleep=mainNights(list.filter{it.kind=="sleep"}).firstOrNull()
        val p=card("Сводка дня")
        if(!hideReadings){
            if(sleep==null)note("Основной сон не записан",p) else {
                metric(p,sleep.sleepMinutes()?.let(::duration)?:"Интервал "+duration(sleep.elapsedMinutes()))
                note("${sleep.start.format(clockFormat)} – ${sleep.end.format(clockFormat)} · ${source(sleep)}",p)
            }
            list.filter{it.kind=="money"}.groupBy{it.currency()}.forEach{(u,a)->
                action("Расходы · "+moneyText(netExpense(a,u),u),p){openMoney(day,"День",u)}
            }
            val values=db.forDay(day)
            for((key,name) in cycleFields)values.firstOrNull{key in it.fields}?.let{note("$name · ${it.fields[key]} · ${source(it)}",p)}
        }else note("Показатели скрыты",p)
        note("Событий · ${list.size}",p)
        if(!hideReadings)scoreStrip(body,day)
        nextAction(day,rows)
        val filters=mutableListOf("Все","Сон","Движение","Состояние")
        if(moneyOn())filters.add("Деньги")
        if(diaryOn())filters.add("Мысли")
        if(historyFilter !in filters)historyFilter="Все"
        chips(filters,historyFilter){historyFilter=it;show(screen)}
        val filtered=list.filter{when(historyFilter){
            "Сон"->it.kind in setOf("sleep","morning")
            "Движение"->it.kind in setOf("workout","exercise","ritual")
            "Состояние"->it.kind=="tension"
            "Деньги"->it.kind=="money"
            "Мысли"->it.kind in setOf("thought","reflection","intention")
            else->true
        }}
        body.addView(View(this),spacing(15))
        timeline(filtered,day)
        link("Журнал","Привычки",icon="journal"){show("Журнал")}
        action("Отметить привычку"){habitDialog(day)}
    }

    private fun editDayText(item:Entry){
        form(if(item.kind=="reflection")"Намерение на завтра" else "Намерение дня",listOf("Запись" to item.label),multiline=true){v->
            db.save(listOf(item.copy(label=v[0])));show(screen)
        }
    }
    private fun reflection(){
        val d=LocalDate.now()
        val rows=db.during(d,d)
        val steps=buildList{add("Самочувствие");if(moneyOn())add("Деньги");add(if(diaryOn())"Мысли и завтра" else "Завтра")}
        overviewStep=overviewStep.coerceIn(steps.indices)
        note("Шаг ${overviewStep+1} из ${steps.size}")
        body.addView(Meter(this,overviewStep+1,steps.size,accent),spacing(12).apply{height=dp(6)})
        val p=card(steps[overviewStep])
        when(steps[overviewStep]){
            "Самочувствие"->{
                if(setting("hidden")!="true")scoreStrip(p,d)
                val sleep=mainNights(rows.filter{it.kind=="sleep"}).firstOrNull()
                metric(p,sleep?.sleepMinutes()?.let(::duration)?:"Сон не записан")
                rows.find{it.kind=="morning"}?.let{note("Подъём в ${it.end.format(clockFormat)}",p)}
                val a=rows.find{it.kind=="tension"}
                if(a!=null)note("Самооценка напряжения · ${a.fields["score"]} / 5",p)
                note("Тренировок · ${dailyWorkouts(rows.filter{it.kind=="workout"}).size}",p)
            }
            "Деньги"->{
                val grouped=rows.filter{it.kind=="money"}.groupBy{it.currency()}
                if(grouped.isEmpty())note("Сегодня нет операций.",p)
                grouped.forEach{(unit,items)->
                    val ledger=Ledger(items,unit)
                    metric(p,moneyText(ledger.spent,unit))
                    ledger.breakdown.take(3).forEach{(cat,amount)->note("$cat · "+moneyText(amount,unit),p)}
                    action("Посмотреть операции · $unit",p){openMoney(d,"День",unit)}
                }
            }
            else->{
                if(diaryOn()){
                    val items=rows.filter{it.kind=="thought"}
                    note("Мыслей за день · ${items.size}",p)
                    (items.find{it.fields["favorite"]=="true"}?:items.firstOrNull())?.let{action(it.label.take(120),p){thoughtEditor(it)}}
                }
                val prev=rows.firstOrNull{it.kind=="reflection"}
                val input=edit(p,"Одно намерение на завтра",prev?.label.orEmpty(),true)
                action("Завершить день",primary=true){
                    db.save(listOf(freshEntry("reflection",input.text.toString().trim(),emptyMap(),key=d.toString())))
                    show("Сегодня")
                }
                action("Вернуться к началу"){overviewStep=0;show(screen,0)}
                return
            }
        }
        action("Дальше",primary=true){overviewStep++;show(screen,0)}
        if(overviewStep>0)action("Назад"){overviewStep--;show(screen,0)}
    }

    private fun weekScreen(){
        val monday=weekCursor
        val end=minOf(LocalDate.now(),monday.plusDays(6))
        val days=end.dayOfWeek.value
        val rows=db.during(monday,end)
        val past=db.during(monday.minusWeeks(1),end.minusWeeks(1))
        val df=DateTimeFormatter.ofPattern("d MMM",Locale.forLanguageTag("ru"))
        val n=mainNights(rows.filter{it.kind=="sleep"}).mapNotNull{it.sleepMinutes()}
        val before=mainNights(past.filter{it.kind=="sleep"}).mapNotNull{it.sleepMinutes()}
        val mornings=rows.filter{it.kind=="morning"}.map(::morningFrom).filter{it.confirmed}
        val workouts=rows.filter{it.kind=="workout"}.map{it.start.toLocalDate()}.distinct()
        val exercises=rows.filter{it.kind=="exercise"&&(it.fields["seconds"]?.toIntOrNull()?:0)>0}.map{it.end.toLocalDate()}.distinct()
        val bar=rowGroup()
        bar.addView(button("‹"){weekCursor=monday.minusWeeks(1);show(screen,0)}.apply{minWidth=dp(48);contentDescription="Предыдущая неделя"})
        slot(bar,button("${monday.format(df)} – ${end.format(df)}"){dayPicker(end){weekCursor=it.monday();show(screen,0)}}.apply{textSize=14f})
        bar.addView(button("›"){weekCursor=monday.plusWeeks(1);show(screen,0)}.apply{minWidth=dp(48);isEnabled=monday<LocalDate.now().monday();contentDescription="Следующая неделя"})
        val summary=inset(0xff263b31.toInt());body.addView(summary,spacing(12))
        summary.addView(text("Средний сон · ${n.size} из $days ночей",14,ink,true))
        summary.addView(text(if(n.isEmpty())"Нет записей" else duration(n.average().toInt()),32,accent,true),spacing(6))
        if(before.size>=3&&n.size>=3){
            val delta=(n.average()-before.average()).toInt()
            note((if(delta>0)"+" else "")+"$delta мин к тем же дням прошлой недели",summary)
        }else note("Для сравнения нужно по три ночи за каждый период.",summary)
        action("Тренды",summary){trend=Trend.SLEEP;trendDays=7;selected=end;show("Тренды")}
        if(setting("hidden")!="true"){
            val daily=card("Показатели недели")
            val result=text("Рассчитываем…",15,muted)
            daily.addView(result,spacing(8))
            indices(end){rows->
                val active=rows.filter{it.day>=monday}
                result.text=metrics.indices.joinToString("\n"){id->
                    val values=active.mapNotNull{it.value(id)}
                    metrics[id]+"  ·  "+if(values.isEmpty())"нет оценки" else {
                        val avg=values.average()
                        (if(id==1)number(avg) else displayScore(id,Math.round(avg).toDouble()))+"   ·   ${values.size} из $days дн."
                    }
                }
            }
            note("Средние только по дням с оценкой",daily)
            action("Открыть показатели дня",daily){historyDay=end;historyFilter="Все";show("История")}
        }
        val top=rowGroup()
        tile(top,"Подъём",if(mornings.isEmpty())"—" else "${mornings.count{it.success}} из ${mornings.size}","Самостоятельно в окне",Palette.peach,"Утро"){show("Утро")}
        tile(top,"Движение","${workouts.size} дн.","Зарядка · ${exercises.size} дн.",accent,"motion"){show("Активность")}
        if(moneyOn()){
            val units=rows.filter{it.kind=="money"}.map{it.currency()}.distinct().ifEmpty{listOf(accountCurrency(rows))}
            units.forEach{u->
                val a=Ledger(rows,u);val b=Ledger(past,u)
                val p=card("Деньги · $u")
                if(a.items.isEmpty())note("За неделю нет операций",p) else{
                    metric(p,moneyText(a.spent,u))
                    if(a.canDrawRing)p.addView(BreakdownView(this,a.breakdown.map{it.second},false),spacing(10).apply{height=dp(9)})
                    a.breakdown.take(3).forEach{(cat,sum)->note("$cat · "+moneyText(sum,u),p)}
                    if(b.items.isNotEmpty())note("Те же дни прошлой недели · "+moneyText(b.spent,u),p)
                }
                action("Открыть аналитику",p){openMoney(end,"Неделя",u)}
            }
        }
        if(diaryOn()){
            val a=rows.filter{it.kind=="thought"}
            val p=card("Мысли · ${a.size}")
            val tags=a.flatMap{it.fields["tags"].orEmpty().split(',', ';')}.map{it.trim().lowercase()}.filter{it.isNotBlank()}.groupingBy{it}.eachCount()
            tags.entries.sortedByDescending{it.value}.take(3).forEach{note("${it.key} · ${it.value}",p)}
            val pending=a.filter{!it.fields["decision"].isNullOrEmpty()&&it.fields["outcome"].isNullOrEmpty()}
            if(pending.isNotEmpty())action("Решения без итога · ${pending.size}",p){thoughtEditor(pending.first())}
            action("Открыть дневник",p){show("Тихо")}
        }
        section("Наблюдения")
        val habits=db.list("journal",10000).filter{it.answer()!=null}
        val values=nights().dailyValues(Trend.SLEEP)
        val match=habits.map{it.label}.distinct().firstNotNullOfOrNull{name->
            contrasts(habits,name,values,end,1).delta?.let{name to it}
        }
        if(match!=null)note("${match.first} · разница сна ${match.second.toInt()} мин")
        link("Связи привычек","Сон и бодрость",purple,"chart"){show("Связи привычек")}
        link("Сравнить недели","По показателям",accent,"Неделя"){selected=end;show("Сравнение недель")}
        if(db.list("cycle",1).isNotEmpty())link("Здоровье","Все измерения",Palette.blue,"recovery"){show("Здоровье")}
        link("План недели","Цели и прогресс",Palette.peach,"chart"){weekStart=monday;show("План недели")}
        val goalKey="step/"+monday.plusWeeks(1)
        val reviewKey="weeklyReview/"+monday
        setting("step/"+monday)?.takeIf{it.isNotBlank()}?.let{note("Шаг этой недели · $it")}
        val review=setting(reviewKey).orEmpty()
        if(review.isNotBlank())note("Итог недели · $review")
        val next=setting(goalKey).orEmpty()
        if(next.isNotBlank())note("На следующую неделю · $next")
        action("Выбрать следующий шаг",primary=true){
            form("Итоги недели",listOf("Что получилось" to review,"Одно изменение на следующую неделю" to next),true){values->
                configure(mapOf(reviewKey to values[0],goalKey to values[1]));show(screen)
            }
        }
        link("Отчёт","PDF",icon="journal"){reportDate=end;pdfNote=null;show("Отчёт")}
    }
    private fun operationOptions(item:Entry) {
        sheet(item.label.ifBlank{item.categoryName()}+" · "+moneyText(item.amount(),item.currency()),
            listOf("Изменить операцию" to {transactionEditor(item)},"Удалить операцию" to {remove(item)}))
    }
    private fun finances(){
        val d=moneyDay.coerceAtMost(LocalDate.now())
        val start=when(moneyPeriod){"Неделя"->d.monday();"Месяц"->d.withDayOfMonth(1);else->d}
        val end=when(moneyPeriod){"Неделя"->start.plusDays(6);"Месяц"->d.withDayOfMonth(d.lengthOfMonth());else->d}.coerceAtMost(LocalDate.now())
        val rows=db.during(start,end).filter{it.kind=="money" && it.eventDate() in start..end}
        val units=(rows.map{it.currency()}+accounts().map{it.currency()}).distinct().ifEmpty{listOf("RUB")}
        if(moneyUnit !in units)moneyUnit=units.first()
        val u=moneyUnit
        val ledger=Ledger(rows,u)
        segments(listOf("День","Неделя","Месяц"),moneyPeriod){moneyPeriod=it;categoryFilter=null;show(screen,0)}
        action(if(start==end)start.format(dateFormat) else "${start.format(dateFormat)} – ${end.format(dateFormat)}"){
            dayPicker(d){moneyDay=it;categoryFilter=null;show(screen,0)}
        }
        if(units.size>1)chips(units,u){moneyUnit=it;categoryFilter=null;show(screen)}
        val p=card("Расходы за период")
        metric(p,if(ledger.items.isEmpty())"Нет записей" else moneyText(ledger.spent,u))
        if(ledger.items.isNotEmpty())note("Доходы · "+moneyText(ledger.earned,u),p)
        val limit=when(moneyPeriod){"День"->setting("dailyBudget$u");"Месяц"->setting("budget$u");else->null}?.toLongOrNull()
        if(limit!=null) {
            val left=limit-ledger.spent
            note((if(left<0)"Сверх лимита · " else "Осталось · ")+moneyText(kotlin.math.abs(left),u),p)
        }
        if(accounts().isEmpty()) {
            note("Выберите счёт для первой операции в настройках.",p)
            action("Настройки денег",p,true){show("Настройки денег")}
        } else action("Добавить операцию",p,true){transactionEditor(dateForNew=d)}
        fun filter(name:String?){categoryFilter=name;show(screen,0)}
        if(categoryFilter!=null && ledger.breakdown.none{it.first==categoryFilter})categoryFilter=null
        val cat=categoryFilter
        if(cat!=null)ledger.breakdown.find{it.first==cat}?.let{note("$cat · "+moneyText(it.second,u),p)}
        if(cat==null){
            if(ledger.canDrawRing){
                p.addView(BreakdownView(this,ledger.breakdown.map{it.second},true){filter(ledger.breakdown[it].first)}.apply{
                    contentDescription="Структура расходов по категориям"
                },LinearLayout.LayoutParams(-1,dp(155)).apply{topMargin=dp(12)})
            }
            ledger.breakdown.forEachIndexed{i,(name,sum)->
                val share=if(ledger.canDrawRing)"   ${Math.round(sum.toDouble()*100/ledger.spent)}%" else ""
                val line=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL;minimumHeight=dp(48);isFocusable=true;setOnClickListener{filter(name)}}
                line.addView(View(this).apply{background=rounded(shades[i%shades.size],6)},LinearLayout.LayoutParams(dp(10),dp(10)))
                slot(line,text(name,15,ink,true))
                line.addView(text(moneyText(sum,u)+share,14,muted))
                p.addView(line)
            }
        } else action("$cat  ×   Все категории",p){filter(null)}
        val list=ledger.items.filter{cat==null || it.categoryName()==cat && it.fields["type"] in setOf("expense","fee","refund")}.sortedByDescending{it.end}
        if(end>start && list.isNotEmpty()){
            val days=generateSequence(start){it.plusDays(1)}.takeWhile{it<=end}.toList()
            val points=days.map{day->list.filter{it.eventDate()==day}.takeIf{it.isNotEmpty()}?.let{netExpense(it,u)}}
            val graph=card("Расходы по дням")
            val hint=text("Выберите день на графике",14,muted)
            graph.addView(JourneyChart(this,points.map{it?.toDouble()},Palette.peach,null){i->
                hint.text=days[i].format(dateFormat)+" · "+(points[i]?.let{moneyText(it,u)}?:"нет записей")
            },LinearLayout.LayoutParams(-1,dp(112)))
            graph.addView(hint)
        }
        if(list.isNotEmpty())section(cat?:"Операции")
        val names=accounts().associate{it.key to it.label}
        list.take(150).forEach{r->
            val type=moneyLabels.getOrNull(moneyTypes.indexOf(r.fields["type"]))?:"Операция"
            val c=card(r.label.ifBlank{r.categoryName()})
            note("$type · ${moneyText(r.amount(),u)}",c)
            note("${r.end.format(dateFormat)} · ${r.categoryName()} · ${names[r.fields["account"]]?:"Счёт недоступен"}",c)
            c.isFocusable=true;c.setOnClickListener{operationOptions(r)}
        }
        if(list.size>150)note("Показаны 150 последних операций. Выберите день для подробностей.")
    }
    private fun intention(){
        val day=LocalDate.now()
        val prev=db.during(day,day).find{it.kind=="intention"}
        val p=card("Что сегодня главное?")
        val input=edit(p,"Намерение на день",prev?.label.orEmpty(),true)
        action("Сохранить намерение",primary=true){
            val label=input.text.toString().trim()
            if(label.isBlank())toast("Напишите одно намерение") else {
                db.save(listOf(freshEntry("intention",label,emptyMap(),key=day.toString())))
                flow=false;show("Сегодня")
            }
        }
        action("Пропустить"){flow=false;show("Сегодня")}
    }
    private fun trends(){
        action(trend.label+"   ⌄"){sheet("Показатель",Trend.entries.map{m->m.label to {trend=m;show(screen,0)}})}
        segments(listOf("7","30","90","180").map{"$it дн."},"$trendDays дн."){trendDays=it.substringBefore(" ").toInt();show(screen,0)}
        action("По "+selected.format(dateFormat)){dayPicker(selected){selected=it;show(screen,0)}}
        val values=series(trend,trendDays*2)
        val period=values.takeLast(trendDays)
        val now=period.mapNotNull{it.second}
        val before=values.take(trendDays).mapNotNull{it.second}
        val p=card("В среднем за $trendDays дн.")
        if(now.isEmpty()){note("Нет записей за этот период.",p);return}
        fun fmt(v:Double)=if(trend==Trend.SLEEP)duration((v+0.5).toInt()) else number(v)+" "+trend.unit
        metric(p,fmt(now.average()))
        note("Дней с данными · ${now.size} из $trendDays",p)
        if(now.size>=3&&before.size>=3){
            val delta=now.average()-before.average()
            note((if(delta<0)"−" else "+")+fmt(kotlin.math.abs(delta))+" к прошлому периоду",p)
        } else note("Для сравнения нужно по три дня с данными в каждом периоде.",p)
        val goal=if(trend==Trend.SLEEP)plan(selected).goal.toDouble() else null
        if(goal!=null)note("Цель · "+fmt(goal),p)
        val hint=text("Коснитесь графика, чтобы выбрать день",14,muted)
        p.addView(JourneyChart(this,period.map{it.second},Palette.blue,goal){i->
            hint.text=period[i].first.format(dateFormat)+" · "+(period[i].second?.let(::fmt)?:"нет записей")
        },LinearLayout.LayoutParams(-1,dp(155)))
        if(period.size==7){
            val labels=LinearLayout(this)
            for((day,_) in period)labels.addView(text(day.format(DateTimeFormatter.ofPattern("EE",Locale.forLanguageTag("ru"))),12,muted).apply{
                gravity=Gravity.CENTER
            },LinearLayout.LayoutParams(0,-2,1f))
            p.addView(labels)
        }
        p.addView(hint,spacing(10))
        note("${period.first().first.format(dateFormat)} – ${selected.format(dateFormat)}")
        note("От ${fmt(now.min())} до ${fmt(now.max())}",p)
        action("Сравнить недели"){show("Сравнение недель")}
    }
    private fun beginSleep(){
        sheet("Что записать?",listOf("Ночной сон","Дневной сон").mapIndexed{i,n->n to {
            sleepClock.edit().putString("start",LocalDateTime.now().withSecond(0).withNano(0).toString()).putBoolean("nap",i==1).apply()
            show(screen)
        }})
    }
    private fun stopAlarmButton() {
        action("Остановить сигнал",primary=true) {
            reserve.stopped()
            stopService(Intent(this,ReserveService::class.java))
            show(screen)
        }
    }

    private fun updateBadge() {
        val badge = strapBadge ?: return
        val known = ble.hasSavedDevice() || deviceState.ready
        val visible = known || deviceState.busy || deviceState.scanning || deviceState.candidates.isNotEmpty()
        badge.visibility = if (visible) View.VISIBLE else View.GONE
        pairAction?.visibility = if (visible) View.GONE else View.VISIBLE
        wakeAction?.let { if (it.tag != visible) styleButton(it,visible) }
        val reading = deviceState.heartRate
        val fresh = deviceState.lastHeartRateTime?.let { android.os.SystemClock.elapsedRealtime() - it < 8000 } == true
        val caption = when {
            !hideReadings && fresh && reading != null && reading.contact != false && reading.bpm > 0 -> "♥  ${reading.bpm} уд/мин"
            deviceState.ready -> "●  На связи"
            deviceState.busy -> "Подключаем…"
            deviceState.scanning -> "Поиск…"
            deviceState.candidates.isNotEmpty() -> "Выбрать  ›"
            else -> "Браслет  ›"
        }
        if (badge.text != caption) {
            badge.text = caption
            badge.contentDescription = "Браслет. " + caption.trim('♥','●','›',' ')
        }
        val tint = if (deviceState.ready) accent else ink
        if (badge.currentTextColor != tint) badge.setTextColor(tint)
    }

    private fun strapScreen() {
        val device = DeviceDashboard(this,
            search = { requestBluetooth(false) },
            stopSearch = { if (deviceState.scanning) ble.stopSearch() else ble.disconnect() },
            connect = ble::connect,
            reconnect = { requestBluetooth(true) },
            forget = {
                AlertDialog.Builder(this).setTitle("Забыть браслет в «Ритме»?")
                    .setMessage("Системное сопряжение и история сохранятся.")
                    .setPositiveButton("Забыть") { _, _ ->
                        stopService(Intent(this,PulseService::class.java))
                        ble.forget()
                        show("Браслет")
                    }.setNegativeButton("Отмена", null).show()
            },
            bluetoothSettings = { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) },
        )
        dashboard = device
        body.addView(device, spacing(16))
        device.render(deviceState, ble.hasSavedDevice())
        monitorButton = button("",true) {
            if (strap.monitoring) stopService(Intent(this,PulseService::class.java))
            else beginMonitoring()
        }
        body.addView(monitorButton,spacing(12))
        monitorHint = text("Фоновая запись сохраняет средний пульс за каждую минуту, даже когда экран выключен.",15,muted)
        body.addView(monitorHint,spacing(8))
        updateMonitoring()
        val pulses = db.list("pulse",60)
        if (pulses.isNotEmpty()) {
            section("Последние измерения")
            note("Браслет · средний пульс за минуту и время с сигналом")
            pulses.take(12).forEach {
                val rr = it.fields["rmssd"]?.let { value -> " · RMSSD $value мс" }.orEmpty()
                note("${it.start.format(clockFormat)}    ${it.fields["avg"]} уд/мин · ${(it.fields["ms"]?.toLongOrNull() ?: 0)/1000} с$rr")
            }
        }
        if (pulses.isNotEmpty() || strap.monitoring) action("Обновить историю") { show("Браслет") }
    }

    private fun beginMonitoring() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 52)
            return
        }
        if (!bluetoothAllowed() || !deviceState.ready) { toast("Сначала подключите браслет"); return }
        runCatching { startForegroundService(Intent(this,PulseService::class.java)) }
            .onFailure { toast("Android не разрешил фоновую запись") }
    }

    private fun updateMonitoring() {
        monitorButton?.apply {
            visibility = if (strap.monitoring || (deviceState.ready && deviceState.hasPulseService && ble.hasSavedDevice())) View.VISIBLE else View.GONE
            monitorHint?.visibility = visibility
            text = if (strap.monitoring) "Остановить фоновую запись" else "Записывать пульс в фоне"
        }
    }

    private fun recovery() {
        val records = db.list("cycle",2000)
        val nights = mainNights(nights())
        val recent = nights.filter { it.end.toLocalDate() in LocalDate.now().minusDays(6)..LocalDate.now() }
        val durations = recent.mapNotNull { it.sleepMinutes() }
        section("Сон и исходные измерения")
        val panel = card("Сон за неделю")
        if (durations.isNotEmpty()) {
            metric(panel, duration(durations.average().toInt()))
            note("Цель · ${duration(plan().goal)}. Учтено ночей · ${durations.size} из 7",panel)
        } else note("Пока нет записей с длительностью сна.",panel)
        val morning = db.list("morning",30).filter { it.end.toLocalDate() in LocalDate.now().minusDays(6)..LocalDate.now() }
        val energy = morning.mapNotNull { it.fields["alertness"]?.toIntOrNull() }
        if (energy.isNotEmpty()) note("Бодрость утром · ${number(energy.average())} из 5. Отметок · ${energy.size}",panel)
        for ((key,name) in cycleFields.filter { it.first in listOf(Trend.RECOVERY.field,Trend.HRV.field,Trend.RHR.field,Trend.SPO2.field,Trend.RESP.field) }) {
            val series = records.filter { it.fields[key]?.toDoubleOrNull() != null }.distinctBy { it.fields["origin"] to it.cycleDate() }
            val latest = series.firstOrNull() ?: continue
            val tile = card(if(key==Trend.RECOVERY.field)"Архив WHOOP · восстановление, %" else name)
            metric(tile,latest.fields.getValue(key))
            note("${latest.start.format(dateFormat)} · ${source(latest)}",tile)
            val history = series.filter { it.fields["origin"] == latest.fields["origin"] &&
                it.start.toLocalDate() in latest.start.toLocalDate().minusDays(28)..latest.start.toLocalDate().minusDays(1) }
                .distinctBy { it.start.toLocalDate() }
            if (history.size >= 7) {
                val average = history.map { it.fields.getValue(key).toDouble() }.average()
                val delta = latest.fields.getValue(key).toDouble() - average
                note("Среднее за ${history.size} дней · ${number(average)}",tile)
                note("Разница со средним · ${if (delta>0) "+" else ""}${number(delta)}",tile)
            }
            else note("Для сравнения с личной базой нужно ещё ${7-history.size} дней измерений.",tile)
        }
        if (energy.isEmpty()) action("Отметить бодрость") { recordMorning() }
    }

    private fun requestBluetooth(saved: Boolean) {
        trySavedOnResume = false
        if (!bluetoothAllowed()) {
            actionAfterPermission = saved
            requestPermissions(bluetoothPermissions, 41)
            return
        }
        val adapter = getSystemService(BluetoothManager::class.java)?.adapter
        if (runCatching { adapter?.isEnabled }.getOrNull() == false) {
            actionAfterPermission = saved
            startActivityForResult(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), 42)
            return
        }
        if (saved && deviceState.ready) ble.disconnect()
        if (!saved || !ble.connectSaved()) ble.search()
    }

    override fun onRequestPermissionsResult(code: Int, requested: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, requested, results)
        if (code == 83) { sessionNotice();return }
        if (code == 21 && screen == "Чтение") {
            if (results.firstOrNull() == PackageManager.PERMISSION_GRANTED) startMic?.performClick()
            else toast("Можно отметить чтение вручную")
            return
        }
        if (code == 22) {
            if (results.firstOrNull() == PackageManager.PERMISSION_GRANTED) chooseAlarm()
            else toast("Резерв выключен. Для управления сигналом разрешите уведомления.")
            return
        }
        if (code == 51) {
            if (healthPermissions.any { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) syncHealth()
            else { syncNote = "Выберите данные в настройках Health Connect."; show("Источники данных") }
            return
        }
        if (code == 52) {
            if (results.firstOrNull() == PackageManager.PERMISSION_GRANTED) beginMonitoring()
            else toast("Запись не запущена. Разрешите уведомления для управления записью.")
            return
        }
        if (code != 41) return
        if (bluetoothAllowed()) requestBluetooth(actionAfterPermission)
        else AlertDialog.Builder(this).setTitle("Нужен доступ к Bluetooth")
            .setMessage("В разрешениях «Ритма» включите «Устройства поблизости», чтобы найти браслет.")
            .setPositiveButton("Открыть настройки") { _, _ ->
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }.setNegativeButton("Позже", null).show()
    }

    private fun sleep() {
        if (activeSleep()!=null) sleepTimer()
        val history = nights()
        val main = mainNights(history)
        val plan = plan(if (afternoon) LocalDate.now().plusDays(1) else LocalDate.now())
        val last = main.firstOrNull()
        val panel = card(if (last == null) "План на ночь" else "Последняя запись · ${last.end.format(dateFormat)}")
        if (last == null) {
            metric(panel, "${plan.wake.minusMinutes(plannedMinutes(plan.goal)+plan.latency).format(clockFormat)} → ${plan.wake.format(clockFormat)}")
            note("Цель сна · ${duration(plan.goal)}",panel)
            if (bedShare()<100) note("Время отбоя рассчитано на ${bedShare()}% цели",panel)
            if (plan.latency > 0) note("На засыпание · ${plan.latency} мин",panel)
            action("Изменить план",panel,run=::editPlan)
        } else {
            val report = DayReport(last,plan,emptyList())
            metric(panel,report.slept?.let(::duration) ?: "Интервал ${duration(last.elapsedMinutes())}")
            note("${last.start.format(clockFormat)} – ${last.end.format(clockFormat)} · ${source(last)}",panel)
            if (report.slept != null) {
                panel.addView(Meter(this,report.slept,plan.goal,accent),spacing(14).apply { height = dp(6) })
                note("${report.goalPercent}% от цели ${duration(plan.goal)}",panel)
                if (report.deficit!! > 0) note("До цели не хватило ${duration(report.deficit)}",panel)
                else note("Цель достигнута",panel)
            } else note("Известны только границы записи. Фактическое время сна не указано.",panel)
            fields(panel,last,sleepFields)
        }
        action("Цель сна за 7 дней"){openIndex("Сон за день")}
        if (Build.VERSION.SDK_INT >= 34) action("Сон из Health Connect",primary=last == null) { show("Источники данных") }
        action("Записать сон",primary=last != null || Build.VERSION.SDK_INT < 34) { manualSleep() }
        if (activeSleep()==null) sleepTimer()
        val dates = (6 downTo 0).map { LocalDate.now().minusDays(it.toLong()) }
        val points = dates.map { day -> main.firstOrNull { it.end.toLocalDate() == day }?.sleepMinutes() }
        if (points.any { it != null }) {
            val week = card("Сон за 7 дней")
            val plot = SleepWeek(this,points,plan.goal)
            plot.contentDescription = dates.zip(points).joinToString(", ") { (day, value) ->
                "${day.format(dateFormat)} · ${value?.let(::duration) ?: "нет данных"}"
            }
            week.addView(plot, LinearLayout.LayoutParams(-1, dp(115)))
            val labels = LinearLayout(this)
            dates.forEach { day ->
                labels.addView(text(day.format(DateTimeFormatter.ofPattern("EE",Locale.forLanguageTag("ru"))),12,muted)
                    .apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(0,-2,1f))
            }
            week.addView(labels)
            val values = points.filterNotNull()
            note("Средний сон · ${duration(values.average().toInt())}",week)
            note("Пунктир — цель ${duration(plan.goal)}" +
                if (values.size < 7) ". Серым отмечены пропуски." else ".",week)
        }
        sleepStats()
        if (history.isNotEmpty()) section("История сна")
        history.take(45).forEach { night ->
            val kind = if (isNap(night)) "Дневной сон" else "Сон"
            val detail = minutes(night)?.let(::duration) ?: "Интервал ${duration(night.elapsedMinutes())}"
            val breakdown = sleepFields.mapNotNull { (key,title) -> night.fields[key]?.let { "\n$title · $it" } }.joinToString("")
            link("$kind · ${night.end.format(dateFormat)}",detail,Palette.blue) {
                val options = if (night.fields["source"] == "manual") arrayOf("Изменить","Удалить") else arrayOf("Удалить")
                AlertDialog.Builder(this).setTitle("$kind · ${night.end.format(dateFormat)}")
                    .setMessage("${night.start.format(clockFormat)} – ${night.end.format(clockFormat)}\n${source(night)}\n$detail$breakdown")
                    .setNegativeButton("Закрыть",null)
                    .setPositiveButton(options.first()) { _,_ -> if (options.size == 2) manualSleep(night) else remove(night) }
                    .apply { if (options.size == 2) setNeutralButton("Удалить") { _,_ -> remove(night) } }.show()
            }
        }
    }

    private fun remove(record: Entry) {
        AlertDialog.Builder(this).setTitle("Удалить запись с телефона?")
            .setPositiveButton("Удалить") { _,_ -> db.delete(record); show(screen) }
            .setNegativeButton("Отмена",null).show()
    }

    private fun manualSleep(original: Entry? = null, timer: LocalDateTime? = null) {
        val input = column().apply { setPadding(dp(18),0,dp(18),dp(10)) }
        val today = LocalDate.now()
        val plan = plan()
        var day = if (timer != null) today else original?.end?.toLocalDate() ?: if (LocalTime.now() < plan.wake) today.minusDays(1) else today
        var start = timer?.toLocalTime() ?: original?.start?.toLocalTime() ?: plan.wake.minusMinutes(plannedMinutes(plan.goal))
        var end = if (timer != null) LocalTime.now().withSecond(0).withNano(0) else original?.end?.toLocalTime() ?: plan.wake
        val date = button("Пробуждение · ${day.format(dateFormat)}") {}
        date.setOnClickListener {
            dayPicker(day){d->day=d;date.text="Пробуждение · ${day.format(dateFormat)}"}
        }
        input.addView(date,spacing(8))
        fun clock(title: String, initial: LocalTime, changed: (LocalTime) -> Unit) {
            var value = initial
            val field = button("$title · ${value.format(clockFormat)}") {}
            field.setOnClickListener {
                chooseTime(value,title) { chosen ->
                    value = chosen
                    field.text = "$title · ${value.format(clockFormat)}"
                    changed(value)
                }
            }
            input.addView(field,spacing(6))
        }
        clock("Заснул",start) { start = it }
        clock("Проснулся",end) { end = it }
        val nap = CheckBox(this).apply { text = "Дневной сон"; isChecked = original?.isDaySleep() == true || (timer!=null && sleepClock.getBoolean("nap",false)) }
        input.addView(nap)
        val awake = edit(input,"Бодрствование внутри сна, мин",original?.let { night ->
            night.sleepMinutes()?.let { (night.elapsedMinutes()-it).coerceAtLeast(0).toString() }
        } ?: "0",numeric=true)
        dialog("Сон",input) {
            val finish = day.atTime(end)
            require(finish <= LocalDateTime.now()) { "Пробуждение ещё впереди. Проверьте дату и время." }
            require(start != end) { "Время начала и конца совпадает." }
            val begin = (if (start > end) day.minusDays(1) else day).atTime(start)
            val elapsed = Duration.between(begin,finish).toMinutes().toInt()
            val awakeMinutes = optionalInt(awake,0 until elapsed) ?: 0
            val fields = mapOf("source" to "manual", "Asleep duration (min)" to (elapsed-awakeMinutes).toString(),
                "Awake duration (min)" to awakeMinutes.toString(), "Sleep efficiency %" to ((elapsed-awakeMinutes)*100/elapsed).toString())
            db.saveManualSleep(original,begin,finish,nap.isChecked,fields)
            if (timer!=null) sleepClock.edit().clear().apply()
            show("Сон")
        }
    }

    private val healthPermissions = arrayOf("android.permission.health.READ_SLEEP",
        "android.permission.health.READ_RESTING_HEART_RATE","android.permission.health.READ_HEART_RATE_VARIABILITY",
        "android.permission.health.READ_HEART_RATE","android.permission.health.READ_STEPS",
        "android.permission.health.READ_DISTANCE",
        "android.permission.health.READ_TOTAL_CALORIES_BURNED",
        "android.permission.health.READ_WEIGHT",
        "android.permission.health.READ_BODY_FAT",
        "android.permission.health.READ_RESPIRATORY_RATE",
        "android.permission.health.READ_OXYGEN_SATURATION",
        "android.permission.health.READ_VO2_MAX",
        "android.permission.health.READ_HYDRATION",
        "android.permission.health.READ_ACTIVE_CALORIES_BURNED",
        "android.permission.health.READ_ELEVATION_GAINED",
        "android.permission.health.READ_HEIGHT",
        "android.permission.health.READ_LEAN_BODY_MASS","android.permission.health.READ_EXERCISE")
    private var syncing = false
    private var syncNote: String? = null
    private fun sources() {
        val panel = card("Health Connect")
        if (Build.VERSION.SDK_INT < 34) {
            note("Для системного чтения данных нужен Android 14 или новее.",panel)
        } else {
            note("Для восстановления выберите сон, пульс покоя и HRV. Для нагрузки нужен пульс с частыми измерениями.",panel)
            note("Выберите, какие данные читать за последние 29 дней. Включите передачу в Health Connect в приложении-источнике.",panel)
            val names = listOf("Сон","Пульс покоя","HRV","Пульс для нагрузки","Шаги","Дистанция","Расход энергии","Масса тела","Доля жира","Частота дыхания","SpO₂","VO₂ max","Вода","Активная энергия","Набор высоты","Рост","Безжировая масса","Тренировки")
            val available = healthPermissions.filter { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
            val granted = names.filterIndexed { i,_ -> healthPermissions[i] in available }
            note(if (granted.isEmpty()) "Доступ пока не предоставлен." else "Доступ открыт · " + granted.joinToString(", "),panel)
            val missing = names.filterIndexed { i,_ -> healthPermissions[i] !in available }
            if (missing.isNotEmpty()) note("Нет доступа · " + missing.joinToString(", "),panel)
            syncNote?.let { note(it,panel) }
            if (syncing) note("Читаем данные…",panel)
            else {
                if (available.isNotEmpty()) action("Обновить данные",panel,true,::syncHealth)
                if (available.size < healthPermissions.size) action("Выбрать разрешения",panel,available.isEmpty()) {
                    requestPermissions(healthPermissions.filterNot { it in available }.toTypedArray(),51)
                }
                action("Настройки Health Connect",panel) {
                    runCatching { startActivity(Intent("android.health.connect.action.HEALTH_HOME_SETTINGS")) }
                        .onFailure { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:$packageName"))) }
                }
                if (db.hasHealthCopy()) action("Удалить локальные записи Health Connect",panel) {
                    AlertDialog.Builder(this).setTitle("Удалить копии данных Health Connect из «Ритма»?")
                        .setPositiveButton("Удалить") { _,_ -> db.removeHealth(); syncNote = "Локальные записи удалены."; show(screen) }
                        .setNegativeButton("Отмена",null).show()
                }
            }
        }
        link("Браслет","Bluetooth",icon="bluetooth") { show("Браслет") }
        link("О данных","Приватность",Palette.blue,"privacy") { startActivity(Intent(this,PrivacyActivity::class.java)) }
    }

    private fun syncHealth() {
        if (syncing || Build.VERSION.SDK_INT < 34) return
        syncing = true
        syncNote = null
        show("Источники данных")
        fun complete(message: String) {
            syncing = false
            syncNote = message
            if (!isDestroyed && screen == "Источники данных") show(screen)
        }
        try {
            val reader = HealthReader(applicationContext, healthWorker)
            reader.read { result -> runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                val records = result.getOrNull()
                when {
                    records == null || (records.isEmpty() && reader.missed>0) -> complete("Не удалось прочитать данные. Проверьте разрешения Health Connect.")
                    records.isEmpty() -> complete("За 29 дней доступных записей нет. Проверьте источник в Health Connect.")
                    else -> worker.execute {
                        val ok = runCatching { db.save(records) }.isSuccess
                        runOnUiThread { complete(if (ok) "Обновлено записей · ${records.size}, из них о сне · ${records.count { it.kind == "sleep" }}" + (if(reader.missed>0) ". Не удалось прочитать категорий · ${reader.missed}" else "") else "Не удалось сохранить данные.") }
                    }
                }
            }}
        } catch (_: Exception) { complete("Служба Health Connect недоступна на этом телефоне.") }
    }

    private fun morningSettings(){
        val marked = db.list("morning",2).firstOrNull { it.key == LocalDate.now().toString() }
        val (target,sleepGoal,latency,radius) = plan(if (afternoon || marked!=null) LocalDate.now().plusDays(1) else LocalDate.now())
        val panel = card("Подъём в ${target.format(timeFormat)}")
        if (resources.configuration.fontScale <= 1.4f)
            panel.background = Horizon(dawn = true, highSun = true)
        panel.addView(text("Окно подъёма",14,ink),spacing(12))
        panel.addView(text("${target.minusMinutes(radius.toLong()).format(timeFormat)}–${target.plusMinutes(radius.toLong()).format(timeFormat)}",22,ink,true))
        panel.addView(text("Цель сна ${duration(sleepGoal)} · в кровать в ${target.minusMinutes(plannedMinutes(sleepGoal)+latency).format(timeFormat)}",15,ink),spacing(12))
        if (bedShare()<100) note("Отбой по ${bedShare()}% цели",panel)
        if (latency > 0) panel.addView(text("Засыпание в ${target.minusMinutes(plannedMinutes(sleepGoal)).format(timeFormat)}",15,ink),spacing(3))
        action("Изменить план сна",panel,run=::editPlan)
        action("Расписание по дням",run=::schedule)
        if (!reserve.ringing()) reservePanel()
        action(if (phrases().isEmpty()) "Добавить мантры" else "Изменить мантры") {
            form("Мантры",listOf("Одна фраза на строку" to phrases().joinToString("\n")),multiline=true) { values ->
                val items = values[0].lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
                require(items.size <= 100 && items.all { it.length <= 500 && words(it).isNotEmpty() })
                configure(mapOf("phrases" to JSONArray(items).toString()))
                show(screen)
            }
        }
        link("Мои мантры","Редактировать и менять порядок",Palette.peach,"journal") { show("Мои мантры") }
    }
    private fun morning() {
        val marked = db.list("morning",2).firstOrNull { it.key == LocalDate.now().toString() }
        val (target,sleepGoal,latency,radius) = plan(if (afternoon || marked!=null) LocalDate.now().plusDays(1) else LocalDate.now())
        if (reserve.ringing()) stopAlarmButton()
        if (marked != null) {
            val value = morningFrom(marked)
            val summary = card("Подъём в ${value.wake.format(clockFormat)}")
            note("${value.cause.title} · ${if (value.success) "в целевом окне" else "цель ${value.target.format(clockFormat)}"}",summary)
            if (value.cause == Cause.SELF && value.reserveFiredBeforeWake) note("Сигнал сработал до отметки. Уточните причину и время.",summary)
            action("Изменить отметку",summary,run=::recordMorning)
            if (value.alertAfter == null) action("Я взбодрился",summary) {
                val minutes = Duration.between(marked.end,LocalDateTime.now()).toMinutes()
                if (minutes !in 0..1440) toast("Проверьте время пробуждения")
                else { db.save(listOf(marked.copy(fields = marked.fields + ("alertAfter" to minutes.toString())))); show("Утро") }
            }
        } else action("Отметить пробуждение",primary=true,run=::recordMorning)
        val paused=db.list("ritual",1).firstOrNull{it.eventDate()==LocalDate.now() && it.label=="Не завершено" && it.key==lifePrefs.getString("readingId",null)}
        if(paused!=null && phrases().isNotEmpty() && lifePrefs.getInt("readingVersion",0)==phrases().hashCode()){
            val done=paused.fields["done"]?.toIntOrNull()?:0
            if(done in phrases().indices)action("Продолжить чтение · ${done+1} из ${phrases().size}",primary=true){
                ritual=phrases();phraseIndex=done;ritualStart=paused.start;ritualId=paused.key;flow=true
                manualRitual=lifePrefs.getBoolean("readingManual",false);show("Чтение")
            }
        }
        if (phrases().isNotEmpty()) action("Читать мантры",primary=marked!=null) {
            flow=true
            ritual = phrases()
            phraseIndex = 0
            manualRitual = false
            ritualId = "ritual/${java.util.UUID.randomUUID()}"
            ritualStart = LocalDateTime.now()
            saveRitual()
            show("Чтение")
        }
        link("Утренняя зарядка","Мягкие упражнения",Palette.peach,"motion") { flow=true;show("Зарядка") }
        action("Намерение на день"){show("Намерение")}
        link("Режим и мантры","Настройки",icon="gear"){show("Режим и мантры")}
        baseline()
        val attempts = db.list("ritual",3)
        if (attempts.isNotEmpty()) {
            val reading = card("Последнее чтение")
            for (attempt in attempts) {
                val total = attempt.fields["total"]
                val progress = if (total == null) "" else " · ${attempt.fields["done"]} из $total"
                note("${attempt.end.format(dateFormat)} · ${attempt.end.format(clockFormat)}\n${attempt.label}$progress",reading)
            }
        }
        val history = db.list("morning", 90).associateBy { it.end.toLocalDate() }
        val current = LocalDate.now()
        if (history.isEmpty()) return
        val observations = history.mapValues { morningFrom(it.value) }
        for (days in listOf(7,30)) {
            val result = WeekSummary(observations,current,days)
            val stats = card("Последние $days дней")
            if (result.confirmed.isEmpty()) note("Пока нет подтверждённых пробуждений.",stats)
            else {
                metric(stats,"${result.successes} из ${result.confirmed.size}")
                note("Самостоятельные подъёмы в окне",stats)
                note("До резерва · ${result.confirmed.count { it.beforeReserve }}   Без будильника · ${result.confirmed.count { it.withoutAlarm }}",stats)
                result.medianDeviation?.let { note("Медианное отклонение · ${number(it)} мин",stats) }
            }
            if (result.missing + result.excluded > 0) note("Без подтверждения · ${result.missing}   Вне программы · ${result.excluded}",stats)
        }
        val journal = card("Отметки пробуждений")
        history.values.take(14).forEach { item ->
            val observation = morningFrom(item)
            val date = item.end.toLocalDate()
            val shift = if (observation.offset >= 0) "+${observation.offset}" else observation.offset.toString()
            note(buildString {
                append("${date.format(dateFormat)} · ${observation.wake.format(timeFormat)} · ${observation.cause.title}")
                append(if (observation.excluded) " · вне программы" else " · $shift мин")
                observation.alertness?.let { append("\nБодрость $it/5") }
                observation.alertAfter?.let { append(" · взбодрился через $it мин") }
            }, journal)
        }
    }

    private fun schedule() {
        val fields = column().apply { setPadding(dp(18),0,dp(18),dp(10)) }
        val default = plan(null).wake.format(clockFormat)
        note("Общий подъём в $default. Оставьте день пустым для общего времени. Расписание меняет план сна, разовый сигнал выставляется отдельно.",fields)
        val entries = listOf("Понедельник","Вторник","Среда","Четверг","Пятница","Суббота","Воскресенье")
            .mapIndexed { i,title -> edit(fields,title,setting("wake${i+1}").orEmpty()).apply { hint=default } }
        dialog("Подъём по дням",fields) {
            val values = entries.mapIndexed { i,field ->
                val value = field.text.toString().trim()
                require(value.isEmpty() || (value.length==5 && runCatching { LocalTime.parse(value) }.isSuccess)) { "Введите время в формате ЧЧ:ММ." }
                "wake${i+1}" to value
            }.toMap()
            configure(values)
            show(screen)
        }
    }

    private fun editPlan() {
        val (target,sleepGoal,latency,radius) = plan(null)
        val input = column().apply { setPadding(dp(18),0,dp(18),dp(10)) }
        var wake = target
        val clock = button("Подъём · ${wake.format(clockFormat)}") {}
        clock.setOnClickListener {
            chooseTime(wake,"Подъём") { chosen ->
                wake = chosen
                clock.text = "Подъём · ${wake.format(clockFormat)}"
            }
        }
        input.addView(clock,spacing(8))
        if ((1..7).any { !setting("wake$it").isNullOrEmpty() }) note("Для некоторых дней задано отдельное время. Измените его в разделе «Утро» → «Расписание по дням».",input)
        val hours = edit(input,"Цель сна · часы",(sleepGoal/60).toString(),numeric=true)
        val minutes = edit(input,"Дополнительно · минуты",(sleepGoal%60).toString(),numeric=true)
        val before = edit(input,"На засыпание · минуты",latency.toString(),numeric=true)
        val tolerance = edit(input,"Допуск до и после подъёма · минуты",radius.toString(),numeric=true)
        val options = listOf(100,85,70)
        val fraction = spinner(input,"Доля цели для времени отбоя",options.map { "$it%" },options.indexOf(setting("bedShare")?.toIntOrNull()).coerceAtLeast(0))
        note("Меняет только время отбоя. Дефицит считается от полной цели.",input)
        dialog("План сна",input) {
            val time = wake.format(clockFormat)
            val window = optionalInt(tolerance,0..180) ?: 0
            val goal = (optionalInt(hours,0..23) ?: 0)*60 + (optionalInt(minutes,0..59) ?: 0)
            val delay = optionalInt(before,0..360) ?: 0
            require(goal > 0 && goal+delay < 1440) { "Время в кровати должно быть меньше суток и больше нуля." }
            configure(mapOf("bedShare" to options[fraction.selectedItemPosition].toString(),"target" to time, "radius" to window.toString(), "goal" to goal.toString(), "latency" to delay.toString()))
            show(screen)
        }
    }

    private fun recordMorning() {
        val day = LocalDate.now()
        val savedMorning = db.list("morning", 1000).find { it.key == day.toString() }
        val existing = savedMorning?.let(::morningFrom)
        val night = mainNights(nights()).firstOrNull { it.end.toLocalDate() == day }
        val input = column().apply { setPadding(dp(18), 0, dp(18), dp(12)) }
        val wake = edit(input, "Пробуждение · ЧЧ:ММ", (existing?.wake ?: night?.end?.toLocalTime() ?: LocalTime.now()).format(timeFormat))
        wake.isFocusable = false
        wake.setOnClickListener {
            val old = LocalTime.parse(wake.text.toString())
            chooseTime(old,"Пробуждение") { wake.setText(it.format(clockFormat)) }
        }
        val causes = Cause.entries
        val cause = spinner(input, "Причина", causes.map { it.title }, causes.indexOf(existing?.cause ?: Cause.UNKNOWN))
        val external = spinner(input, "Ставили внешний будильник?", listOf("Не помню", "Да", "Нет"), when (existing?.externalAlarm) { true -> 1; false -> 2; else -> 0 })
        val alert = edit(input, "Бодрость при подъёме · 1–5", existing?.alertness?.toString().orEmpty(), numeric = true)
        val elapsed = edit(input, "Взбодрился через · мин", existing?.alertAfter?.toString().orEmpty(), numeric = true)
        val exclude = CheckBox(this).apply { text = "День вне программы"; isChecked = existing?.excluded == true }
        input.addView(exclude)
        dialog("Пробуждение", input) {
            val time = LocalTime.parse(wake.text.toString())
            val alertness = optionalInt(alert, 1..5)
            val after = optionalInt(elapsed, 0..1440)
            val target = existing?.target ?: plan().wake
            val data = mutableMapOf(
                "cause" to causes[cause.selectedItemPosition].name,
                "target" to target.toString(),
                "radius" to (existing?.radius ?: (setting("radius")?.toIntOrNull() ?: 15)).toString(),
                "excluded" to exclude.isChecked.toString(),
            )
            if (external.selectedItemPosition > 0) data["external"] = (external.selectedItemPosition == 1).toString()
            alertness?.let { data["alertness"] = it.toString() }
            after?.let { data["alertAfter"] = it.toString() }
            val dateTime = day.atTime(time)
            require(dateTime <= LocalDateTime.now()) { "Пробуждение ещё впереди." }
            val wokeAt = dateTime.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
            // The original phone's event is authoritative after a restore.
            val sameWake = existing?.wake == time
            val storedMinute = savedMorning?.fields?.get("reserveMinute")?.toIntOrNull()
            val eventMinute = storedMinute ?: reserve.fired(day).takeIf { it > 0 }?.let {
                Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).toLocalTime().toSecondOfDay() / 60
            }
            val firedBefore = when {
                existing != null && sameWake -> existing.reserveFiredBeforeWake
                eventMinute != null -> eventMinute <= time.toSecondOfDay() / 60
                else -> existing?.reserveFiredBeforeWake == true
            }
            val planned = existing?.reservePlanned ?: reserve.plannedAtWake(day,wokeAt)
            data["reservePlanned"] = (planned || firedBefore).toString()
            data["reserveFired"] = firedBefore.toString()
            if (eventMinute != null) data["reserveMinute"] = eventMinute.toString()
            db.save(listOf(Entry("morning", day.toString(), dateTime, dateTime, "", data)))
            show("Утро")
        }
    }

    private fun morningFrom(record: Entry) = Morning(
        record.end.toLocalTime(), Cause.valueOf(record.fields.getValue("cause")),
        LocalTime.parse(record.fields.getValue("target")), record.fields.getValue("radius").toInt(),
        record.fields["alertness"]?.toIntOrNull(), record.fields["alertAfter"]?.toIntOrNull(),
        record.fields["external"]?.toBooleanStrictOrNull(), record.fields["excluded"] == "true",
        record.fields["reservePlanned"] == "true", record.fields["reserveFired"] == "true",
    )

    private fun chooseAlarm() {
        val plan = plan(if(afternoon) LocalDate.now().plusDays(1) else LocalDate.now())
        val suggested = plan.wake.plusMinutes(plan.radius.toLong())
        chooseTime(suggested,"Резервный сигнал") { chosen ->
            val now = LocalDateTime.now()
            val today = now.toLocalDate().atTime(chosen)
            val next = if (today > now) today else today.plusDays(1)
            val instant = next.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
            if (!reserve.set(instant)) toast("Android не поставил точный сигнал.")
            else toast("Резерв · ${next.format(dateFormat)} в ${next.format(timeFormat)}")
            show("Утро")
        }
    }

    private fun reservePanel() {
        val panel = card("Резервный сигнал")
        val at = reserve.scheduled()
        when {
            reserve.ringing() -> {
                note("Сигнал запущен", panel)
                action("Остановить сигнал", panel) {
                    reserve.stopped()
                    stopService(Intent(this, ReserveService::class.java))
                    show("Утро")
                }
            }
            at > System.currentTimeMillis() && reserve.allowed() -> {
                val local = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).toLocalDateTime()
                note("Samsung · ${local.format(dateFormat)} в ${local.format(timeFormat)}", panel)
                action("Отменить резерв", panel) { reserve.cancel(); show(screen) }
            }
            else -> {
                note(if (at > 0 && !reserve.allowed()) "Точный сигнал недоступен: Android отозвал разрешение." else "Резерв выключен", panel)
                action("Поставить разовый резерв", panel) {
                    when {
                        !reserve.allowed() -> startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName")))
                        Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED ->
                            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 22)
                        else -> chooseAlarm()
                    }
                }
            }
        }
        reserve.fired(LocalDate.now()).takeIf { it > 0 }?.let {
            note("Последнее срабатывание сегодня в ${Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).format(timeFormat)}", panel)
        }
    }

    private fun readPhrase() {
        if (phraseIndex >= ritual.size) {
            body.addView(Meter(this,ritual.size,ritual.size,accent),spacing(14).apply { height = dp(5) })
            body.addView(text("Ритуал завершён",25,accent,true),spacing(24))
            note("${if (manualRitual) "Вручную" else "С распознаванием"} · ${ritual.size} из ${ritual.size}")
            action("К зарядке",primary=true){flow=true;show("Зарядка")}
            action("К утру") { show("Утро") }
            return
        }
        note("Фраза ${phraseIndex + 1} из ${ritual.size}")
        body.addView(Meter(this,phraseIndex,ritual.size,accent),spacing(12).apply { height = dp(5) })
        val phrase = text(ritual[phraseIndex], if (ritual[phraseIndex].length > 100) 24 else 32, ink, true).apply {
            setLineSpacing(0f,1.10f)
            minimumHeight = dp(184)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0,dp(16),0,dp(16))
        }
        body.addView(phrase, spacing(12))
        val status = text("Микрофон выключен", 15, muted)
        body.addView(status, spacing(12))
        action("Включить микрофон", primary = true) {
            when {
                speaker != null -> closeSpeech().also { status.text = "Микрофон выключен"; phrase.text = ritual[phraseIndex] }
                !SpeechRecognizer.isOnDeviceRecognitionAvailable(this) -> status.setText("В системе нет локального распознавания. Отметьте чтение вручную.")
                checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED ->
                    requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 21)
                else -> {
                    val original = ritual[phraseIndex]
                    val expected = words(original)
                    if (expected.isEmpty()) {
                        status.text = "В этой фразе нет слов для распознавания."
                        return@action
                    }
                    val result = runCatching {
                        speaker = LocalSpeech(this) { hypotheses, final ->
                            if (speaker != null) {
                                val matched = hypotheses.orEmpty().maxOfOrNull { candidate ->
                                    expected.zip(words(candidate)).takeWhile { it.first == it.second }.size
                                } ?: 0
                                if (final && matched == expected.size) advance(false)
                                else if (final) {
                                    closeSpeech()
                                    phrase.text = original
                                    status.text = "Фраза не подтверждена. Повторите или отметьте чтение вручную."
                                } else {
                                    val visibleWords = Regex("[\\p{L}\\p{N}]+").findAll(original).toList()
                                    val next = visibleWords.getOrNull(matched)
                                    phrase.text = android.text.SpannableString(original).apply {
                                        val end = next?.range?.first ?: original.length
                                        if(end>0) setSpan(android.text.style.ForegroundColorSpan(android.graphics.Color.TRANSPARENT),0,end,android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                                    }
                                }
                            }
                        }
                        speaker?.start()
                    }
                    status.text = if (result.isSuccess) "Слушаем…" else "Локальное распознавание недоступно."
                    if (result.isFailure) closeSpeech() else startMic?.text = "Остановить микрофон"
                }
            }
        }
        startMic = body.getChildAt(body.childCount - 1) as Button
        action("Отметить вручную") { advance(true) }
        body.addView(text("Выйти из чтения",15,muted,true).apply {
            minHeight = dp(50)
            gravity = Gravity.CENTER
            isFocusable = true
            setOnClickListener { show("Утро") }
        },spacing(8))
    }

    private fun words(value: String) = Regex("[\\p{L}\\p{N}]+").findAll(value.lowercase().replace('ё', 'е'))
        .map { it.value }.toList()

    private fun mantraList(){
        val items=phrases()
        fun saveList(next:List<String>){configure(mapOf("phrases" to JSONArray(next).toString()));show("Мои мантры")}
        fun editItem(index:Int?){
            form(if(index==null)"Новая мантра" else "Редактирование",listOf("Фраза" to (index?.let{items[it]}?:"")),multiline=true){values->
                val phrase=values[0].trim()
                require(phrase.length in 1..500 && words(phrase).isNotEmpty()){"Введите фразу до 500 символов."}
                val next=items.toMutableList()
                if(index==null){require(next.size<100);next.add(phrase)}else next[index]=phrase
                saveList(next)
            }
        }
        action("Новая мантра",primary=true){editItem(null)}
        items.forEachIndexed{index,item->
            val p=card("Фраза ${index+1}")
            p.addView(text(item,24,ink,true),spacing(10))
            action("Редактировать",p){editItem(index)}
            if(index>0)action("Выше",p){val next=items.toMutableList();java.util.Collections.swap(next,index,index-1);saveList(next)}
            if(index<items.lastIndex)action("Ниже",p){val next=items.toMutableList();java.util.Collections.swap(next,index,index+1);saveList(next)}
            action("Удалить фразу",p){AlertDialog.Builder(this).setTitle("Удалить мантру?").setNegativeButton("Отмена",null).setPositiveButton("Удалить"){_,_->saveList(items.filterIndexed{i,_->i!=index})}.show()}
        }
    }

    private fun advance(manual: Boolean) {
        manualRitual = manualRitual || manual
        phraseIndex++
        saveRitual()
        show("Чтение")
        if(!manual && phraseIndex<ritual.size) handler.postDelayed({if(foreground && screen=="Чтение" && speaker==null)startMic?.performClick()},400)
    }

    // Checkpoint once per phrase. Back, screen lock and process death need no exit callback.
    private fun saveRitual() {
        val id = ritualId ?: return
        val label = when {
            phraseIndex < ritual.size -> "Не завершено"
            manualRitual -> "Вручную"
            else -> "С распознаванием"
        }
        val now = LocalDateTime.now()
        val progress = mapOf("done" to phraseIndex.toString(), "total" to ritual.size.toString())
        db.save(listOf(Entry("ritual",id,ritualStart ?: now,now,label,progress)))
        lifePrefs.edit().putString("readingId",id).putBoolean("readingManual",manualRitual).putInt("readingVersion",ritual.hashCode()).apply()
    }

    private fun closeSpeech() {
        val active = speaker
        speaker = null
        active?.close()
        startMic?.text = "Включить микрофон"
    }

    private fun phrases(): List<String> {
        return runCatching { Backup.parsePhrases(setting("phrases") ?: "[]") }.getOrDefault(emptyList())
    }

    private val sleepClock by lazy { getSharedPreferences("sleep_clock",MODE_PRIVATE) }

    private fun activeSleep() = sleepClock.getString("start",null)?.let { LocalDateTime.parse(it) }

    private fun sleepTimer() {
        val start = activeSleep()
        if (start == null) {
            action("Начать сон",run=::beginSleep)
            return
        }
        val panel = card(if (sleepClock.getBoolean("nap",false)) "Идёт дневной сон" else "Идёт ночной сон")
        note("Начало · ${start.format(dateFormat)} в ${start.format(clockFormat)}",panel)
        note("После пробуждения уточните время засыпания и перерывы.",panel)
        action("Завершить сон",panel,true) {
            val minutes = Duration.between(start,LocalDateTime.now()).toMinutes()
            if (minutes !in 1..1439) toast(if (minutes < 1) "Прошло меньше минуты" else "Прошли сутки. Отмените таймер и запишите сон вручную.")
            else manualSleep(timer = start)
        }
        action("Отменить таймер",panel) {
            AlertDialog.Builder(this).setTitle("Отменить таймер без записи?")
                .setPositiveButton("Отменить таймер") { _,_ -> sleepClock.edit().clear().apply(); show(screen) }
                .setNegativeButton("Продолжить",null).show()
        }
    }

    private fun sleepStats() {
        val summary = sleepBalance(nights(),plan().goal,LocalDate.now())
        if (summary.valid == 0) return
        val panel = card("Баланс за 7 дней")
        metric(panel,if (summary.shortfall > 0) "−${duration(summary.shortfall)}" else "Без дефицита")
        note("Сумма недосыпа по основной ночи · данных за ${summary.valid} из 7 дней",panel)
        note("Ночей в пределах цели · ${summary.goalNights} из ${summary.valid}. Серия по сегодня · ${summary.streak}",panel)
        if (summary.napMinutes > 0) note("Дневной сон отдельно · ${duration(summary.napMinutes)}",panel)
        summary.deviation?.let { note("Разница во времени подъёма · в среднем $it мин. Пар соседних дней · ${summary.pairs}",panel) }
        note("Сравнение с текущей целью. Пропуски исключены, более долгие ночи не вычитаются.",panel)
    }

    private fun chooseHome() {
        val input = column().apply { setPadding(dp(20),0,dp(20),0) }
        val hidden = CheckBox(this).apply {
            text = "Скрыть показатели на главной и в виджете"
            isChecked = setting("hidden") == "true"
            minHeight = dp(52)
        }
        input.addView(hidden)
        note("На других экранах значения останутся доступны. Для главной можно выбрать до четырёх показателей.",input)
        val current = setting("overview").orEmpty().split(',')
        val checks = Trend.entries.filter { it.kind == "cycle" && it !in listOf(Trend.RECOVERY,Trend.STRAIN) }.associateWith { metric ->
            CheckBox(this).apply {
                text = metric.label
                minHeight = dp(48)
                isChecked = metric.name in current
                input.addView(this)
            }
        }
        dialog("Главный экран",input) {
            val chosen = checks.filterValues { it.isChecked }.keys
            require(chosen.size <= 4) { "Оставьте до четырёх показателей." }
            configure(mapOf("overview" to chosen.joinToString(",") { it.name }, "hidden" to hidden.isChecked.toString()))
            runCatching { OverviewWidget.refresh(this) }
            show("Сегодня")
        }
    }

    private fun weekPlan() {
        val monday = weekStart
        val saved = db.list("plan",500).find { it.key=="week/$monday" }
        val previous = db.list("plan",500).find { it.key=="week/${monday.minusWeeks(1)}" }
        val now = LocalDate.now()
        val current = monday == now.monday()
        action("${monday.format(dateFormat)} – ${monday.plusDays(6).format(dateFormat)}") {
            dayPicker(minOf(now,monday.plusDays(6))) { weekStart=it.monday();show(screen) }
        }
        if (!current) action("Текущая неделя") { weekStart=now.monday();show(screen) }
        val goals = saved?.let(Goals::from)
        if (goals == null) note(if (current) "Выберите, сколько дней хотите выполнить каждую цель. Дни засчитываются по вашим записям." else "На эту неделю целей нет.")
        else {
            val values = weeklyCounts(goals,minOf(now,monday.plusDays(6)),nights(),db.list("workout",5000),db.list("journal",10000))
            val labels = listOf("Сон от ${duration(goals.sleep)}","Дни с тренировкой",goals.habit)
            val targets = listOf(goals.nights,goals.activity,goals.habits)
            val colors = listOf(Palette.blue,Palette.peach,accent)
            targets.forEachIndexed { index,total ->
                if (total > 0) {
                    val panel = card(labels[index])
                    val done = values[index]
                    panel.addView(text("$done из $total дн.",25,colors[index],true),spacing(6))
                    panel.addView(Meter(this,done,total,colors[index]),spacing(9).apply { height = dp(6) })
                    note(if (done >= total) "Цель достигнута" else if (current) "Осталось дней · ${total-done}" else "Неделя завершена",panel)
                }
            }
            if (current && goals.habits>0) action("Отметить привычку",primary=true) { habitDialog(now,goals.habit) }
        }
        if (current) action(if (saved==null) "Создать план" else "Изменить цели",primary=saved==null) {
            val base = goals ?: previous?.let(Goals::from) ?: Goals(5,3,5,"Прогулка",plan().goal)
            val input = column().apply { setPadding(dp(20),0,dp(20),0) }
            val threshold = goals?.sleep ?: plan().goal
            note("0 выключает цель. За день можно зачесть каждую цель один раз.",input)
            val n = edit(input,"Сон от ${duration(threshold)} · ночей",base.nights.toString(),numeric=true)
            val w = edit(input,"Тренировки · дней",base.activity.toString(),numeric=true)
            val h = edit(input,"Привычка",base.habit)
            val a = edit(input,"Привычка · дней",base.habits.toString(),numeric=true)
            dialog("Цели недели",input) {
                val targets = Goals(n.text.toString().toInt(),w.text.toString().toInt(),a.text.toString().toInt(),h.text.toString().trim(),threshold)
                db.save(listOf(targets.entry(monday)))
                show(screen)
            }
        }
        if (saved!=null && current) action("Удалить план") { remove(saved) }
        if (current) action("Прошлая неделя") { weekStart=monday.minusWeeks(1);show(screen) }
    }

    private fun habitDialog(day: LocalDate, label: String = "") {
        val input = column().apply { setPadding(dp(20),0,dp(20),0) }
        val name = edit(input,"Привычка",label)
        val choices = (db.list("journal",100).filter { it.key.startsWith("habit/") }.map { it.label } +
            listOf("Прогулка","Кофе после обеда","Чтение перед сном","Поздний ужин","Алкоголь","Дыхание")).distinct()
        input.addView(button("Выбрать из списка") {
            AlertDialog.Builder(this).setItems(choices.toTypedArray()) { _,i -> name.setText(choices[i]) }.show()
        },spacing(6))
        val answer = spinner(input,"Ответ",listOf("Выберите ответ","Да","Нет"),0)
        val notes = edit(input,"Заметка или количество с единицей","",multiline=true)
        fun populate() {
            val old = db.list("journal",10000).find { it.start.toLocalDate()==day && it.key.startsWith("habit/") && it.label.equals(name.text.toString().trim(),true) }
            answer.setSelection(when (old?.answer()) { true -> 1;false -> 2;else -> 0 })
            notes.setText(old?.fields?.get("Notes").orEmpty())
        }
        name.addTextChangedListener(object: android.text.TextWatcher {
            override fun afterTextChanged(v: android.text.Editable?) = populate()
            override fun beforeTextChanged(v: CharSequence?,s:Int,c:Int,a:Int) {}
            override fun onTextChanged(v: CharSequence?,s:Int,b:Int,c:Int) {}
        })
        populate()
        dialog(day.format(dateFormat),input) {
            val habit = name.text.toString().trim()
            require(habit.length in 1..90 && notes.length()<=1000) { "Укажите привычку до 90 символов и заметку до 1000." }
            require(answer.selectedItemPosition in 1..2) { "Отметьте «Да» или «Нет»." }
            val time=day.atTime(LocalTime.now())
            val key="habit/$day/${habit.lowercase()}"
            db.save(listOf(Entry("journal",key,time,time,habit,mapOf("source" to "manual",
                "Answer" to answer.selectedItem.toString(),"Notes" to notes.text.toString().trim()))))
            show(screen)
        }
    }

    private fun patterns() {
        val rows=db.list("journal",10000)
        val habits=rows.filter { it.answer()!=null }.distinctBy { it.label.lowercase() }.map { it.label }
        note("За 90 дней сравниваем утро после «Да» с утром после «Нет». Дни без ответа или измерения пропускаем.")
        if (habits.isEmpty()) { action("Отметить привычку",primary=true) { habitDialog(LocalDate.now()) }; return }
        val sleep=nights().dailyValues(Trend.SLEEP)
        val energy=db.list("morning",500).mapNotNull { r -> r.fields["alertness"]?.toDoubleOrNull()?.let { r.end.toLocalDate() to it } }.toMap()
        val selected = spinner(body,"Привычка",habits,0)
        val details=column()
        body.addView(details)
        fun render(i: Int) {
            details.removeAllViews()
            for ((label,data,unit) in listOf(Triple("Основной сон",sleep,"мин"),Triple("Бодрость",energy,"из 5"))) {
                val c=contrasts(rows,habits[i],data,LocalDate.now(),1)
                details.addView(text(label,21,ink,true),spacing(18))
                fun group(values: List<Double>) = if (values.isEmpty()) "нет данных" else (if(unit=="мин")duration(values.average().toInt()) else "${number(values.average())} $unit")+" · дней ${values.size}"
                note("После «Да» · ${group(c.yes)}",details)
                if(c.yes.isNotEmpty())details.addView(Meter(this,(c.yes.average()*10).toInt(),if(unit=="мин")6000 else 50,accent),LinearLayout.LayoutParams(-1,dp(9)))
                note("После «Нет» · ${group(c.no)}",details)
                if(c.no.isNotEmpty())details.addView(Meter(this,(c.no.average()*10).toInt(),if(unit=="мин")6000 else 50,purple),LinearLayout.LayoutParams(-1,dp(9)))
                val difference=c.delta
                if (difference==null) note("Для сравнения нужно по 5 дней. Ещё «Да» · ${(5-c.yes.size).coerceAtLeast(0)}, «Нет» · ${(5-c.no.size).coerceAtLeast(0)}.",details)
                else details.addView(text("Разница ${if (difference>0) "+" else ""}${number(difference)} $unit",20,accent,true),spacing(8))
            }
            note("Это наблюдение. Разница может зависеть от расписания, нагрузки и других привычек.",details)
        }
        render(0)
        selected.onItemSelectedListener=object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent:AdapterView<*>?) {}
            override fun onItemSelected(parent:AdapterView<*>?,v:View?,position:Int,id:Long) = render(position)
        }
    }

    private fun healthReport() {
        val report = Report(db,reportDate,reportDays)
        action(if (reportDays==30) "Выбрать 180 дней" else "Выбрать 30 дней") {
            reportDays = if (reportDays==30) 180 else 30
            pdfNote = null
            show(screen)
        }
        val panel = card("Средние за $reportDays дней")
        note(report.period,panel)
        if (report.summary.isEmpty()) note("Нет данных для отчёта. Добавьте сон или подключите Health Connect.",panel)
        else {
            for (line in report.summary) note(line,panel)
            note("В PDF будут дневные значения и пропуски. Файл без пароля. Сохраняйте его в личной папке.",panel)
            action("Предпросмотр") {
                val pages = column()
                val image = ImageView(this)
                val pageLabel = text("",16,ink,true).apply { gravity = Gravity.CENTER }
                val controls = LinearLayout(this)
                val previous = button("Назад") {}
                val next = button("Далее") {}
                controls.addView(previous,LinearLayout.LayoutParams(0,-2,1f))
                controls.addView(next,LinearLayout.LayoutParams(0,-2,1f))
                val bitmap = android.graphics.Bitmap.createBitmap(1190,1684,android.graphics.Bitmap.Config.ARGB_8888)
                var page = 0
                fun render() {
                    val canvas = Canvas(bitmap)
                    canvas.scale(2f,2f)
                    report.draw(canvas,page)
                    image.setImageBitmap(bitmap)
                    image.invalidate()
                    previous.isEnabled = page>0
                    next.isEnabled = page+1<report.pageCount
                    pageLabel.text = "Страница ${page+1} из ${report.pageCount}"
                }
                next.setOnClickListener { if(page+1<report.pageCount) { page++; render() } }
                previous.setOnClickListener { if(page>0) { page--; render() } }
                pages.addView(pageLabel)
                if (report.pageCount>1) pages.addView(controls,spacing(6))
                image.adjustViewBounds = true
                pages.addView(image,spacing(8))
                render()
                AlertDialog.Builder(this).setView(ScrollView(this).apply { addView(pages) })
                    .setPositiveButton("Закрыть",null).show()
            }
            action("Сохранить PDF",primary=true) {
                val picker = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    type = "application/pdf"
                    addCategory(Intent.CATEGORY_OPENABLE)
                    putExtra(Intent.EXTRA_LOCAL_ONLY,true)
                    putExtra(Intent.EXTRA_TITLE,"ritm-$reportDate-$reportDays.pdf")
                }
                runCatching { startActivityForResult(picker,61) }.onFailure { toast("Не удалось открыть выбор файла") }
            }
        }
        pdfNote?.let { note(it) }
    }

    private fun more(){
        link("Режим и мантры","Будильник и план сна",Palette.peach,"Утро"){show("Режим и мантры")}
        link("Настройки денег","Счета, лимиты и платежи",accent,"cash"){show("Настройки денег")}
        link("Виджеты","Главный экран Android",accent,"devices"){show("Виджеты")}
        section("Главная")
        action("Настроить главную"){chooseHome()}
        action("Период дня"){sheet("Выбор до конца дня",listOf("Автоматически","Утро","День","Вечер","Перед сном","Ночь").mapIndexed{i,name->
            name to {configure(mapOf("phaseOverride" to (if(i==0)"" else "${LocalDate.now()}|${DayPhase.entries[i-1].name}")));show("Сегодня")}
        })}
        action(if(diaryOn())"Скрыть дневник" else "Показывать дневник"){configure(mapOf("diaryOn" to (!diaryOn()).toString()));show(screen)}
        action(if(moneyOn())"Скрыть деньги" else "Показывать деньги"){configure(mapOf("moneyOn" to (!moneyOn()).toString()));show(screen)}
        action("Настроить максимум пульса"){maxPulseEditor()}
        section("Подключения")
        link("Браслет","WHOOP",icon="bluetooth") { show("Браслет") }
        link("Источники данных",if (Build.VERSION.SDK_INT >= 34) "Health Connect" else "Доступ",Palette.blue,"devices") { show("Источники данных") }
        section("Резервная копия")
        link("Создать копию","",icon="copy") { chooseBackup(true) }
        link("Восстановить из копии","",Palette.blue,"restore") { chooseBackup(false) }
        feedback?.let { note(it) }
        body.addView(text("Ритм  3.2.0   ·   Данные на устройстве",14,muted),spacing(22))
    }

    private fun baseline() {
        val recent = mainNights(nights()).filter { !isNap(it) && it.end.toLocalDate() in LocalDate.now().minusDays(13)..LocalDate.now() }
            .distinctBy { it.end.toLocalDate() }
        val midpoint = recent.map { night -> night.end.toLocalTime().toSecondOfDay() / 60 }
            .map { if (it >= 18 * 60) it - 24 * 60 else it }.sorted()
        if (midpoint.isEmpty()) return
        val panel = card("За последние 14 дней")
        val middle = (midpoint[midpoint.size / 2] + midpoint[(midpoint.size - 1) / 2]) / 2
        val typical = LocalTime.MIDNIGHT.plusMinutes(middle.toLong()).format(timeFormat)
        val durations = recent.mapNotNull(::minutes)
        note("Типичный подъём · $typical",panel)
        if (durations.isNotEmpty()) note("Средний сон · ${duration(durations.average().toInt())}",panel)
        note("Ночей с данными · ${recent.size} из 14. С длительностью · ${durations.size}",panel)
    }

    private fun series(metric: Trend, days: Int): List<Pair<LocalDate, Double?>> {
        val records = (if (metric == Trend.SLEEP) mainNights(nights()) else db.cycles(selected,days))
            .filter { metric != Trend.SLEEP || !isNap(it) }
            .groupBy { if (metric == Trend.SLEEP) it.end.toLocalDate() else it.cycleDate() }
        return (days - 1 downTo 0).map { offset ->
            val day = selected.minusDays(offset.toLong())
            day to records[day]?.firstNotNullOfOrNull(metric::read)
        }
    }

    private fun coach() {
        note("Сравнение двух недель по ${selected.format(dateFormat)}.")
        for (metric in Trend.entries) {
            action("Как изменился показатель «${metric.label}»?") {
                val points = series(metric, 14)
                val older = points.take(7).mapNotNull { it.second }
                val newer = points.takeLast(7).mapNotNull { it.second }
                val answer = if (older.size >= 3 && newer.size >= 3) {
                    val first = number(older.average())
                    val second = number(newer.average())
                    "С ${points.first().first.format(dateFormat)} по ${points[6].first.format(dateFormat)} · среднее $first ${metric.unit} по ${older.size} дням.\n\n" +
                        "С ${points[7].first.format(dateFormat)} по ${points.last().first.format(dateFormat)} · среднее $second ${metric.unit} по ${newer.size} дням."
                } else "Для сравнения нужно минимум по три дня с измерениями в каждой неделе. Сейчас ${older.size} и ${newer.size}."
                AlertDialog.Builder(this).setTitle(metric.label).setMessage(answer)
                    .setPositiveButton("Открыть тренд") { _, _ ->
                        trend = metric
                        trendDays = 30
                        show("Тренды")
                    }.setNegativeButton("Закрыть", null).show()
            }
        }
    }

    private fun number(value: Double) = String.format(java.util.Locale.forLanguageTag("ru"), "%.1f", value)

    private fun personalRecords() {
        val history = db.list("workout",5000).filter { it.fields["source"]=="strength" }
        val lifts = history.flatMap { row -> row.fields["sets"].orEmpty().lines().mapNotNull { line ->
            runCatching { Lift.parse(line) to row.start.toLocalDate() }.getOrNull()
        } }
        for (items in lifts.groupBy { it.first.name.lowercase() }.values) {
            val panel = card(items.first().first.name)
            val best = items.maxBy { it.first.kg }
            val high = items.maxBy { it.first.repeats }
            if (best.first.kg>0) note("Максимальный вес · ${number(best.first.kg)} кг · ${best.second.format(dateFormat)}",panel)
            note("Больше всего повторений · ${high.first.repeats} · ${high.second.format(dateFormat)}",panel)
            val day = items.groupBy { it.second }.mapValues { it.value.sumOf { p -> p.first.volume } }.maxBy { it.value }
            if (day.value>0) note("Объём за день · ${number(day.value)} кг · ${day.key.format(dateFormat)}",panel)
        }
    }

    private fun strength(previous: Entry? = null) {
        val content = column().apply { setPadding(dp(18),0,dp(18),dp(10)) }
        val name = edit(content,"Тренировка", previous?.label ?: "Силовая")
        val duration = edit(content,"Длительность, мин",previous?.fields?.get("Duration (min)").orEmpty(),numeric=true)
        val rows = column()
        val sets = mutableListOf<Triple<EditText,EditText,EditText>>()
        fun add(lift: Lift? = null) {
            val row = column()
            val exercise = edit(row,"Упражнение",lift?.name.orEmpty())
            val numbers = LinearLayout(this)
            val left = column()
            val right = column()
            val reps = edit(left,"Повторы", lift?.repeats?.toString().orEmpty(),numeric=true)
            val mass = edit(right,"Вес, кг",lift?.kg?.toString() ?: "0")
            mass.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            numbers.addView(left,LinearLayout.LayoutParams(0,-2,1f))
            numbers.addView(right,LinearLayout.LayoutParams(0,-2,1f))
            row.addView(numbers)
            val fields = Triple(exercise,reps,mass)
            sets.add(fields)
            action("Убрать подход",row) { sets.remove(fields); rows.removeView(row) }
            rows.addView(row,spacing(8))
        }
        note("По одному подходу на строку. Для упражнений со своим весом укажите 0 кг.",content)
        content.addView(rows)
        val template = previous?.fields?.get("sets")?.lines().orEmpty()
        if (template.isEmpty()) add() else template.forEach { add(Lift.parse(it)) }
        action("Добавить подход",content) {
            val previousSet = sets.lastOrNull()
            add()
            previousSet?.let {
                sets.last().first.setText(it.first.text)
                sets.last().second.setText(it.second.text)
                sets.last().third.setText(it.third.text)
            }
        }
        dialog("Силовая тренировка",content) {
            require(sets.isNotEmpty()) { "Добавьте хотя бы один подход" }
            val mins = duration.text.toString().toLongOrNull()
            require(mins != null && mins in 1..1440) { "Укажите длительность тренировки в минутах" }
            val values = sets.map { (exercise,count,kg) -> Lift.parse("${exercise.text}|${count.text}|${kg.text}") }
            val end = LocalDateTime.now()
            val fields = mapOf("sets" to values.joinToString("\n") { "${it.name}|${it.repeats}|${it.kg}" },
                "volume" to values.sumOf { it.volume }.toString(), "Duration (min)" to mins.toString(), "source" to "strength")
            val title = name.text.toString().trim().ifEmpty { "Силовая" }
            db.save(listOf(Entry("workout","strength/$end",end.minusMinutes(mins),end,title,fields)))
            show("Активность")
        }
    }

    private fun intervals(breathing: Boolean) {
        val fields = if (breathing) listOf("Вдох, с" to "4","Выдох, с" to "6","Циклы" to "6")
            else listOf("Работа, с" to "30","Отдых, с" to "15","Раунды" to "6")
        form(if (breathing) "Дыхание" else "Интервалы",fields,positive="Начать") { input ->
            val seconds = input.map { it.toInt() }
            require(seconds.all { it in 1..3600 } && seconds[2] <= 100) { "Проверьте длительность и число повторов" }
            val plan = IntervalPlan(seconds[0],seconds[1],seconds[2],breathing)
            val content = column().apply { setPadding(dp(24),dp(20),dp(24),dp(20)); keepScreenOn = true }
            val title = text("",25,ink,true)
            val counter = text("",56,accent,true)
            val progress = text("",16,muted)
            content.addView(title)
            content.addView(counter)
            content.addView(progress)
            val start = android.os.SystemClock.elapsedRealtime()
            val modal = AlertDialog.Builder(this).setView(content).setNegativeButton("Завершить",null).create()
            val timer = object: Runnable {
                override fun run() {
                    if (!modal.isShowing) return
                    val elapsed = ((android.os.SystemClock.elapsedRealtime()-start)/1000).toInt()
                    val current = plan.at(elapsed)
                    title.text = current?.name ?: "Готово"
                    counter.text = current?.let { "${it.remaining} с" }.orEmpty()
                    progress.text = "${current?.round ?: plan.rounds} из ${plan.rounds}"
                    if (current != null) handler.postDelayed(this,200) else content.keepScreenOn = false
                }
            }
            modal.setOnDismissListener { handler.removeCallbacks(timer) }
            modal.show()
            timer.run()
        }
    }

    private fun entries(kind: String, empty: String) {
        if (kind == "workout") action("Начать тренировку", primary = true) {
            startActivityForResult(Intent(this, WorkoutActivity::class.java), 17)
        }
        if (kind == "workout") {
            action("Записать силовую") { strength() }
            if (db.list("workout",5000).any { it.fields["source"]=="strength" })
                link("Рекорды","По упражнениям",Palette.peach,"weights") { show("Рекорды") }
            link("Интервалы","Таймер",icon="timer") { intervals(false) }
        }
        if (kind=="journal") {
            action("Отметить привычку",primary=true) { habitDialog(LocalDate.now()) }
            action("За прошлый день") { dayPicker(LocalDate.now().minusDays(1)) { habitDialog(it) } }
            link("Связи привычек","90 дней",Palette.blue,"chart") { show("Связи привычек") }
        }
        if (kind == "journal") action("Добавить запись") {
            form("Запись в журнал", listOf("Привычка или событие" to "", "Отметка" to "")) { values ->
                require(values[0].isNotBlank() && values[0].length <= 250 && values[1].length <= 1000)
                val now = LocalDateTime.now()
                db.save(listOf(Entry(kind, "manual/$now", now, now, values[0], mapOf("source" to "manual", "Answer" to values[1]))))
                show(screen)
            }
        }
        val rows = db.list(kind, 50)
        if (rows.isEmpty()) note(empty)
        for (entry in rows) {
            val panel = card(listOf(entry.label.takeIf { kind != "cycle" }.orEmpty(), entry.start.format(dateFormat))
                .filter(String::isNotBlank).joinToString(" · "))
            fields(panel, entry, when (kind) {
                "cycle" -> cycleFields
                "workout" -> workoutFields
                else -> listOf("Answered yes" to "Ответ", "Answer" to "Отметка", "Notes" to "Заметка")
            })
            if (kind=="workout" && entry.fields["source"]=="hc") note("Длительность по границам сессии, включая возможные паузы.",panel)
            if (entry.fields["source"] == "strength") {
                entry.fields["sets"]?.lines()?.forEach { note(Lift.parse(it).summary,panel) }
                note("Объём · ${entry.fields.getValue("volume").removeSuffix(".0").replace('.',',')} кг",panel)
                action("Повторить тренировку",panel) { strength(entry) }
            }
            if (entry.key.startsWith("habit/")) action("Изменить ответ",panel) { habitDialog(entry.start.toLocalDate(),entry.label) }
            note(source(entry), panel)
            action("Удалить запись", panel) {
                AlertDialog.Builder(this).setTitle("Удалить запись?")
                    .setMessage("Запись исчезнет из истории на этом устройстве.")
                    .setPositiveButton("Удалить") { _, _ -> db.delete(entry); show(screen) }
                    .setNegativeButton("Отмена", null).show()
            }
        }
    }

    private fun fields(panel: LinearLayout, entry: Entry, captions: List<Pair<String, String>>) {
        for ((key, label) in captions) entry.fields[key]?.takeIf { it.isNotBlank() }?.let { note("$label · $it", panel) }
    }

    private fun nights(): List<Entry> = db.list("sleep", 1000)
    private fun isNap(entry: Entry) = entry.label.lowercase() in setOf("true", "yes", "1")
    private fun minutes(entry: Entry) = entry.fields["Asleep duration (min)"]?.toIntOrNull()?.takeIf { it in 1..1440 }
    private fun source(entry: Entry) = when (entry.fields["source"]) {
        "manual" -> "Вручную"
        "hc" -> when(entry.fields["origin"]){
            packageName -> "Ритм"
            "com.sec.android.app.shealth" -> "Samsung Health"
            "com.whoop.android","com.whoop" -> "WHOOP"
            else -> "Health Connect"
        }
        "ble" -> "Bluetooth"
        "strength" -> "Силовая тренировка"
        else -> "Архив WHOOP"
    }
    private fun duration(minutes: Int) = when {
        minutes < 60 -> "$minutes мин"
        minutes % 60 == 0 -> "${minutes / 60} ч"
        else -> "${minutes / 60} ч ${minutes % 60} мин"
    }

    @Deprecated("Platform activity result callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 42) {
            if (resultCode == RESULT_OK) requestBluetooth(actionAfterPermission)
            else ble.disconnect("Bluetooth выключен.", error = true)
            return
        }
        if (resultCode != RESULT_OK || importing) return
        if (requestCode == 17) { show("Активность"); return }
        val uri = data?.data ?: return
        if (requestCode==61) {
            val end=reportDate
            val days=reportDays
            worker.execute {
                val message = runCatching {
                    val report = Report(db,end,days)
                    checkNotNull(contentResolver.openOutputStream(uri,"wt")).use { report.writeTo(it) }
                    "Отчёт сохранён · $days дн."
                }.getOrElse { "Не удалось записать PDF. Выберите другую папку." }
                runOnUiThread {
                    if (!isDestroyed) {
                        pdfNote=message
                        if (screen=="Отчёт") show(screen) else toast(message)
                    }
                }
            }
            return
        }
        if (requestCode == 31 || requestCode == 32) backupPassword(uri, requestCode == 31)
    }

    private fun chooseBackup(export: Boolean) {
        if (importing) return
        val picker = Intent(if (export) Intent.ACTION_CREATE_DOCUMENT else Intent.ACTION_OPEN_DOCUMENT).apply {
            type = if (export) "application/octet-stream" else "*/*"
            addCategory(Intent.CATEGORY_OPENABLE)
            putExtra(Intent.EXTRA_LOCAL_ONLY, true)
            if (export) putExtra(Intent.EXTRA_TITLE, "ritm-${LocalDate.now()}.ritm")
        }
        startActivityForResult(picker, if (export) 31 else 32)
    }

    private fun backupPassword(uri: Uri, export: Boolean) {
        val content = column().apply { setPadding(dp(18), 0, dp(18), dp(12)) }
        note(if (export) "В копию попадут история, настройки программы и мантры. Пароль потребуется при восстановлении."
            else "Записи с одинаковыми ключами и настройки программы будут обновлены данными из копии. Остальная история будет сохранена.", content)
        val sensitive = if(export) CheckBox(this).apply { text="Включить личные мысли и финансы"; isChecked=false; content.addView(this) } else null
        val first = edit(content, "Пароль · от 8 символов", "").apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            isSaveEnabled = false
        }
        val confirmation = if (export) edit(content, "Повторите пароль", "").apply {
            inputType = first.inputType
            isSaveEnabled = false
        } else null
        dialog(if (export) "Резервная копия" else "Восстановление", content) {
            require(first.length() in 8..256) { "Пароль должен содержать от 8 до 256 символов." }
            require(confirmation == null || first.text.toString() == confirmation.text.toString()) { "Пароли не совпадают." }
            val password = CharArray(first.length()) { first.text[it] }
            first.text.clear()
            confirmation?.text?.clear()
            val includePrivate = sensitive?.isChecked == true
            importing = true
            feedback = if (export) "Шифруем копию…" else "Проверяем копию…"
            show("Настройки")
            worker.execute {
                val result = runCatching {
                    if (export) {
                        val entries = db.all().filter { includePrivate || it.kind !in setOf("thought","account","money","bill","reflection","intention") }.map{
                            if(it.kind=="settings")it.copy(fields=it.fields.filterKeys{k->k !in setOf("privateWidget","lockNotice") && (includePrivate || !k.startsWith("budget") && !k.startsWith("dailyBudget") && !k.startsWith("step/") && !k.startsWith("weeklyReview/"))}) else it
                        }
                        requireNotNull(contentResolver.openOutputStream(uri, "wt")).use { Backup.write(it, password, entries) }
                        entries.size
                    } else {
                        val entries = requireNotNull(contentResolver.openInputStream(uri)).use { Backup.read(it, password) }
                        db.save(entries.map { e -> if(e.kind=="settings")e.copy(fields=e.fields - "privateWidget" - "lockNotice") else e })
                        entries.size
                    }
                }
                password.fill(0.toChar())
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    importing = false
                    feedback = result.fold(
                        { if (export) "Защищённая копия сохранена · $it записей." else "Копия восстановлена · $it записей." },
                        { error -> when {
                            export -> "Не удалось записать копию."
                            error is Backup.InvalidContents -> "В копии есть некорректные записи. Данные на телефоне не изменены."
                            else -> "Восстановление не выполнено. Проверьте пароль и файл."
                        } },
                    )
                    if (screen == "Настройки") show(screen) else toast(feedback.orEmpty())
                }
            }
        }
    }

    private fun form(title: String, fields: List<Pair<String, String>>, multiline: Boolean = false, positive: String = "Сохранить", save: (List<String>) -> Unit) {
        val input = column().apply { setPadding(dp(18), 0, dp(18), dp(12)) }
        val views = fields.map { (label, value) -> edit(input, label, value, multiline = multiline) }
        dialog(title, input, positive) { save(views.map { it.text.toString().trim() }) }
    }

    private fun dialog(title: String, input: LinearLayout, positive: String = "Сохранить", save: () -> Unit) {
        val message = text("",14,Palette.peach).apply {
            visibility = View.GONE
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        input.addView(message,spacing(8))
        val scroll = ScrollView(this).apply { addView(input) }
        fun showError(value: String) {
            message.text = value
            message.visibility = View.VISIBLE
            scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        }
        val modal = AlertDialog.Builder(this).setTitle(title).setView(scroll)
            .setNegativeButton("Отмена", null).setPositiveButton(positive, null).create()
        modal.setOnShowListener {
            for(id in listOf(AlertDialog.BUTTON_POSITIVE,AlertDialog.BUTTON_NEGATIVE)){
                val btn=modal.getButton(id)
                btn.isAllCaps=false;btn.minHeight=dp(48);btn.setPadding(dp(16),0,dp(16),0)
                styleButton(btn,id==AlertDialog.BUTTON_POSITIVE)
            }
            modal.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                try { save(); modal.dismiss() }
                catch (e: IllegalArgumentException) { showError(e.message?.takeIf { it.firstOrNull() in 'А'..'Я' } ?: "Проверьте формат и диапазон значений.") }
                catch (_: java.time.DateTimeException) { showError("Проверьте дату и время.") }
            }
        }
        modalCount++
        modal.setOnDismissListener { modalCount=(modalCount-1).coerceAtLeast(0) }
        modal.show()
        modal.window?.apply{setGravity(Gravity.BOTTOM);setBackgroundDrawable(rounded(surface,25));setLayout(-1,-2)}
    }

    private fun edit(parent: LinearLayout, title: String, initial: String, multiline: Boolean = false, numeric: Boolean = false): EditText {
        val field = EditText(this).apply {
            minHeight = dp(48)
            if (multiline) inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            else if (numeric) inputType = InputType.TYPE_CLASS_NUMBER
            else setSingleLine()
            minHeight = dp(52)
            minimumHeight = dp(52)
            setPadding(dp(12),dp(10),dp(12),dp(10))
            background=GradientDrawable().apply { setColor(surface); cornerRadius=dp(12).toFloat(); setStroke(dp(1),Palette.line) }
            setTextColor(ink)
            setHintTextColor(muted)
            setText(initial)
            id = android.view.View.generateViewId()
        }
        parent.addView(text(title, 14, muted).apply { labelFor = field.id }, spacing(8))
        parent.addView(field)
        return field
    }

    private fun spinner(parent: LinearLayout, title: String, values: List<String>, index: Int): Spinner {
        val field = object:Spinner(this@RitmActivity){
            override fun performClick():Boolean{
                sheet(title,values.mapIndexed{i,name->name to {setSelection(i)}})
                return true
            }
        }.apply {
            background=rounded(0xff293338.toInt(),14)
            id = android.view.View.generateViewId()
            adapter = object:ArrayAdapter<String>(this@RitmActivity,android.R.layout.simple_spinner_item,values){
                override fun getView(position:Int,convertView:View?,parent:android.view.ViewGroup):View{
                    return text(getItem(position).orEmpty()+"   ⌄",15,ink).apply{
                        gravity=Gravity.CENTER_VERTICAL;setPadding(dp(13),0,dp(8),0)
                        maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.END
                    }
                }
            }
            setSelection(index)
        }
        parent.addView(text(title, 14, muted).apply { labelFor = field.id }, spacing(8))
        parent.addView(field, LinearLayout.LayoutParams(-1, dp(48)))
        return field
    }

    private fun optionalInt(field: EditText, range: IntRange) =
        field.text.toString().trim().takeIf(String::isNotEmpty)?.toInt()?.also { require(it in range) }

    @Deprecated("Compatibility with Android 12")
    override fun onBackPressed() {
        when (screen) {
            "Сегодня" -> super.onBackPressed()
            "Чтение" -> show("Утро")
            in tabs -> show("Сегодня")
            else -> previous()
        }
    }

    private fun section(name: String) = body.addView(text(name,21,ink,true),spacing(22))
    private fun link(name: String, detail: String, color: Int = accent, icon: String = "Сон",
                     open: () -> Unit) {
        val row = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(67)
            isFocusable = true
            setPadding(0,dp(9),0,dp(9))
            background = RippleDrawable(ColorStateList.valueOf(0x20ffffff),null,
                GradientDrawable().apply { setColor(ink); cornerRadius = dp(12).toFloat() })
            setOnClickListener { open() }
            contentDescription = listOf(name,detail).filter(String::isNotBlank).joinToString(". ")
        }
        val mark = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                setColor((color and 0xffffff) or 0x1d000000)
                cornerRadius = dp(13).toFloat()
            }
            addView(NavMark(this@RitmActivity,icon,color),FrameLayout.LayoutParams(dp(21),dp(21),Gravity.CENTER))
        }
        row.addView(mark,LinearLayout.LayoutParams(dp(38),dp(38)))
        val title = text(name,16,ink,true)
        val info = text(detail,14,muted)
        val labels = object : LinearLayout(this) {
            override fun onMeasure(w: Int,h: Int) {
                val needed = title.paint.measureText(name) + info.paint.measureText(detail) + dp(20)
                val stacked = detail.isNotEmpty() && needed > MeasureSpec.getSize(w)
                val direction = if (stacked) VERTICAL else HORIZONTAL
                if (orientation != direction) orientation = direction
                val lp = title.layoutParams as LayoutParams
                lp.width = if (stacked) -1 else 0
                lp.weight = if (stacked) 0f else 1f
                (info.layoutParams as LayoutParams).topMargin = if (stacked) dp(3) else 0
                super.onMeasure(w,h)
            }
        }.apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(title,LinearLayout.LayoutParams(0,-2,1f))
            addView(info,LinearLayout.LayoutParams(-2,-2))
            if (detail.isBlank()) info.visibility = View.GONE
        }
        row.addView(labels,LinearLayout.LayoutParams(0,-2,1f).apply {
            leftMargin = dp(12)
            rightMargin = dp(7)
        })
        row.addView(NavMark(this,"next",muted),LinearLayout.LayoutParams(dp(15),dp(15)))
        body.addView(row)
        body.addView(View(this).apply { setBackgroundColor(Palette.line) },
            LinearLayout.LayoutParams(-1,dp(1)).apply { leftMargin = dp(50) })
    }

    private fun action(title: String, parent: LinearLayout = body, primary: Boolean = false, run: () -> Unit) {
        parent.addView(button(title, primary, run), spacing(8))
    }
    private fun button(title: String, primary: Boolean = false, run: () -> Unit) = Button(this).apply {
        text = title
        isAllCaps = false
        minHeight = dp(50)
        textSize = 15f
        setPadding(dp(12),dp(10),dp(12),dp(10))
        styleButton(this,primary)
        setOnClickListener { run() }
    }

    private fun styleButton(button: Button, primary: Boolean) = with(button) {
        tag = primary
        setTextColor(if (primary) page else ink)
        stateListAnimator = null
        background = RippleDrawable(ColorStateList.valueOf(0x33ffffff), GradientDrawable().apply {
            setColor(if (primary) accent else 0xff293338.toInt())
            cornerRadius = dp(12).toFloat()
        }, null)
    }
    private fun note(value: String, parent: LinearLayout = body) = parent.addView(text(value, 15, muted), spacing(6))
    private fun heading(value: String) = body.addView(text(value, 31, ink, true), spacing(4))
    private fun metric(parent: LinearLayout, value: String) = parent.addView(text(value, 33, accent, true))
    private fun card(title: String) = column().also { panel ->
        panel.setPadding(dp(16), dp(14), dp(16), dp(15))
        panel.background = GradientDrawable().apply { setColor(surface); cornerRadius = dp(20).toFloat(); setStroke(dp(1), 0xff293443.toInt()) }
        panel.addView(text(title, 19, ink, true))
        body.addView(panel, spacing(12))
    }
    private fun text(value: String, size: Int, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = value
        textSize = size.toFloat()
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }
    private fun toast(value: String) = Toast.makeText(this, value, Toast.LENGTH_SHORT).show()
    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun spacing(top: Int) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(top) }
    private fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()

    private companion object {
        val sleepFields = listOf(
            "In bed duration (min)" to "В кровати, мин", "Awake duration (min)" to "Бодрствование, мин",
            "Light sleep duration (min)" to "Лёгкий сон, мин", "Deep (SWS) duration (min)" to "Глубокий сон, мин",
            "REM duration (min)" to "REM, мин", "Sleep performance %" to "Оценка WHOOP, %",
            "Sleep efficiency %" to "Эффективность сна, %", "Respiratory rate (rpm)" to "Дыхание, вдохов/мин"
        )
        val cycleFields = listOf(
            "Recovery score %" to "Восстановление, %", "Resting heart rate (bpm)" to "Пульс покоя, уд/мин",
            "Heart rate variability (ms)" to "HRV, мс", "Blood oxygen %" to "SpO₂, %",
            "Skin temp (celsius)" to "Температура кожи, °C", "Day Strain" to "Дневная нагрузка"
        ) + Trend.entries.filter { it.kind=="cycle" && it !in listOf(Trend.RHR,Trend.HRV,Trend.SPO2,Trend.RECOVERY,Trend.STRAIN) }.map { it.field to "${it.label}, ${it.unit}" }
        val workoutFields = listOf(
            "Time target (min)" to "Цель, мин", "Min HR (bpm)" to "Минимальный пульс, уд/мин",
            "Duration (min)" to "Длительность, мин", "Activity Strain" to "Нагрузка",
            "Average HR (bpm)" to "Средний пульс, уд/мин", "Max HR (bpm)" to "Пиковый пульс, уд/мин",
            "Duration (sec)" to "Время тренировки, с", "HR observations" to "Наблюдения пульса, с",
            "HR max setting" to "Максимальный пульс для зон, уд/мин"
        ) + (0..5).map { "Zone $it (sec)" to "Зона $it, с" }
    }
}
