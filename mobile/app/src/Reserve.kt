package local.wearable.tracker

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

internal class Reserve(private val context: Context) {
    private val store = context.getSharedPreferences("reserve", Context.MODE_PRIVATE)
    private val alarms = context.getSystemService(AlarmManager::class.java)
    fun allowed() = alarms.canScheduleExactAlarms()
    fun scheduled(): Long = store.getLong("scheduled", 0)
    fun ringing() = store.getBoolean("ringing", false)
    fun fired(day: LocalDate) = store.getLong("fired/$day", 0)
    private fun dayOf(at: Long) = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).toLocalDate()

    // Old planned/<date> booleans survived cancellation. Only use actual alarm state.
    fun planned(day: LocalDate): Boolean {
        val at = scheduled()
        return fired(day) > 0 || (at > 0 && dayOf(at) == day && allowed())
    }

    fun plannedAtWake(day: LocalDate, wake: Long): Boolean {
        if (fired(day) > 0) return true
        val at = scheduled()
        if (at > 0 && dayOf(at) == day && allowed() &&
            store.getLong("scheduledSince",0) <= wake + 59_999) return true
        // A person who woke early may have cancelled before filling in the form.
        val cancelled = store.getLong("cancelledAt",0)
        return cancelled >= wake && dayOf(cancelled) == day &&
            store.getLong("cancelledSince",0) <= wake + 59_999
    }

    private fun rememberCancellation(edit: android.content.SharedPreferences.Editor, at: Long, since: Long) {
        val now = System.currentTimeMillis()
        if (at > now && dayOf(at) == dayOf(now)) {
            edit.putLong("cancelledAt",now).putLong("cancelledSince",since)
        }
    }

    fun set(at: Long): Boolean {
        if (at <= System.currentTimeMillis() || !allowed()) return false
        val old = scheduled()
        val since = store.getLong("scheduledSince",0)
        val newSince = if (old == at) since else System.currentTimeMillis()
        val saved = store.edit().putLong("scheduled",at).putLong("scheduledSince",newSince).commit()
        if (!saved) return false
        return try {
            alarms.setAlarmClock(AlarmManager.AlarmClockInfo(at, open()), trigger())
            if (old != at) store.edit().also { rememberCancellation(it,old,since) }.apply()
            true
        } catch (_: SecurityException) {
            store.edit().putLong("scheduled",old).putLong("scheduledSince",since).commit()
            false
        }
    }

    fun restore() {
        val at = scheduled()
        if (at > System.currentTimeMillis() && allowed()) set(at)
        else if (at != 0L) cancel()
    }

    fun cancel() {
        val edit = store.edit()
        if (allowed()) rememberCancellation(edit,scheduled(),store.getLong("scheduledSince",0))
        edit.remove("scheduled").remove("scheduledSince").commit()
        alarms.cancel(trigger())
    }

    fun fire(): Boolean {
        val at = scheduled()
        val now = System.currentTimeMillis()
        if (at == 0L || now < at || now - at > 10 * 60_000) return false
        return store.edit().remove("scheduled").remove("scheduledSince").putBoolean("ringing", true).commit()
    }

    fun started() {
        val now = System.currentTimeMillis()
        val day = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDate()
        store.edit().putLong("fired/$day", now).apply()
    }

    fun stopped() { store.edit().putBoolean("ringing", false).apply() }

    fun open(): PendingIntent = PendingIntent.getActivity(context, 1, Intent(context, RitmActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        .putExtra("morning", true), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun trigger() = PendingIntent.getBroadcast(context, 2, Intent(context, ReserveReceiver::class.java)
        .setAction("local.wearable.tracker.RING"), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
}

class ReserveReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val reserve = Reserve(context)
        when (intent.action) {
            "local.wearable.tracker.RING" -> if (reserve.fire()) {
                try { context.startForegroundService(Intent(context, ReserveService::class.java)) }
                catch (_: IllegalStateException) { reserve.stopped() }
            }
            "local.wearable.tracker.STOP" -> {
                reserve.stopped()
                context.stopService(Intent(context, ReserveService::class.java))
            }
            Intent.ACTION_BOOT_COMPLETED -> { reserve.stopped(); reserve.restore() }
            Intent.ACTION_MY_PACKAGE_REPLACED, Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED -> reserve.restore()
        }
    }
}

class ReserveService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var tone: Ringtone? = null
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel("reserve", "Резервный сигнал", NotificationManager.IMPORTANCE_HIGH)
        channel.setSound(null, null)
        channel.lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        manager.createNotificationChannel(channel)
        val stop = PendingIntent.getBroadcast(this, 3, Intent(this, ReserveReceiver::class.java)
            .setAction("local.wearable.tracker.STOP"), PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(this, channel.id)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("Резервный сигнал")
            .setContentText("Откройте «Ритм» или остановите сигнал")
            .setCategory(Notification.CATEGORY_ALARM)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setContentIntent(Reserve(this).open())
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Остановить", stop).build())
            .build()
        startForeground(9, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        if (!Reserve(this).ringing()) { stopSelf(); return START_NOT_STICKY }
        if (tone == null) {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            tone = RingtoneManager.getRingtone(this, uri)?.apply {
                audioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build()
                isLooping = true
                play()
            }
            if (tone == null) { stopSelf(); return START_NOT_STICKY }
            Reserve(this).started()
        }
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({ stopSelf() }, 120_000)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        tone?.stop()
        Reserve(this).stopped()
        super.onDestroy()
    }
}
