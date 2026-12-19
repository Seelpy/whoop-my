package local.wearable.tracker

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.Looper
import local.wearable.tracker.diagnostic.*
import java.time.LocalDateTime
import java.util.concurrent.Executors

internal class Strap private constructor(private val context: Context) {
    private val callbacks = mutableSetOf<(ReadingState) -> Unit>()
    private val handler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val recorder = HeartRecorder()
    private var tick: Long? = null
    private var retries = 0
    var monitoring = false
        private set
    var state = ReadingState()
        private set
    val session = BleSession(context, ::accept)
    private val retry = object : Runnable {
        override fun run() {
            if (!monitoring || state.busy || state.ready || state.scanning) return
            if (!session.connectSaved()) scheduleRetry()
        }
    }

    fun subscribe(listener: (ReadingState) -> Unit) {
        callbacks.add(listener)
        listener(state)
    }

    fun unsubscribe(listener: (ReadingState) -> Unit) {
        callbacks.remove(listener)
        if (callbacks.isEmpty() && !monitoring) session.disconnect()
    }

    private fun scheduleRetry() {
        handler.removeCallbacks(retry)
        val delay = 2_000L shl minOf(5, retries++)
        handler.postDelayed(retry, delay)
    }

    private fun accept(value: ReadingState) {
        state = value
        val reading = value.heartRate
        val timestamp = value.lastHeartRateTime
        if (monitoring) {
            if (value.ready) retries = 0
            if (value.error && !value.connected && !value.scanning && !value.busy) scheduleRetry()
            if (!value.connected || reading?.contact == false) {
                recorder.gap()
                save(recorder.flush())
            } else if (reading != null && timestamp != null && timestamp != tick) {
                tick = timestamp
                save(recorder.sample(LocalDateTime.now(), timestamp, reading.bpm, reading.intervalsMs))
            }
        }
        callbacks.toList().forEach { it(value) }
    }

    private fun save(record: Entry?) {
        if (record == null) return
        worker.execute {
            try {
                LocalHistory(context).use { it.save(listOf(record)) }
            } catch (_: android.database.SQLException) {
                handler.post {
                    context.stopService(Intent(context, PulseService::class.java))
                    session.disconnect("Запись остановлена. Проверьте свободное место на телефоне.", error = true)
                }
            }
        }
    }

    fun start() {
        if (monitoring) return
        monitoring = true
        if (!state.connected && !state.busy && !session.connectSaved()) scheduleRetry()
        accept(state)
    }

    fun stop() {
        monitoring = false
        tick = null
        handler.removeCallbacks(retry)
        save(recorder.flush())
        if (callbacks.isEmpty()) session.disconnect() else accept(state)
    }

    companion object {
        private var shared: Strap? = null
        fun get(context: Context): Strap = shared ?: Strap(context.applicationContext).also { shared = it }
    }
}

class PulseService : Service() {
    override fun onBind(intent: Intent?) = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "stop") { stopSelf(); return START_NOT_STICKY }
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel("monitor", "Запись пульса", NotificationManager.IMPORTANCE_LOW)
        manager.createNotificationChannel(channel)
        val stop = PendingIntent.getService(this, 7, Intent(this, PulseService::class.java).setAction("stop"), PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 8, Intent(this, RitmActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        val notice = Notification.Builder(this, channel.id).setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("Ритм · запись пульса").setContentText("Сохраняем измерения при наличии сигнала")
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, "Остановить", stop).build()).build()
        try {
            startForeground(17, notice, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            Strap.get(this).start()
        } catch (_: SecurityException) { stopSelf() }
        return START_NOT_STICKY
    }
    override fun onDestroy() { Strap.get(this).stop(); super.onDestroy() }
}
