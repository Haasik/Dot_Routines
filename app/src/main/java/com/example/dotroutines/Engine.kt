package com.example.dotroutines

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.provider.Settings
import android.media.AudioManager
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

/* ---------------- Data ----------------
 * Trigger types: "time" (hour, minute, days), "charge_on", "charge_off"
 * Action types:  "dnd_on", "dnd_off", "ringer" (value 0 silent, 1 vibrate, 2 normal),
 *                "volume" (value = percent, text = stream), "notify" (text), "brightness" (percent),
 *                "auto_brightness", "rotate", "torch" (value 1 = on, 0 = off), "timeout" (seconds),
 *                "app" (text = package|label), "url" (text)
 * days is a bit mask: bit 0 = Monday ... bit 6 = Sunday. */
data class Trigger(val type: String, val hour: Int = 8, val minute: Int = 0, val days: Int = 127)
data class Action(val type: String, val value: Int = 0, val text: String = "")
data class Routine(val id: Long, val name: String, val enabled: Boolean, val trigger: Trigger, val actions: List<Action>)

object Store {
    private fun sp(c: Context) = c.getSharedPreferences("routines", Context.MODE_PRIVATE)

    fun load(c: Context): List<Routine> {
        val a = JSONArray(sp(c).getString("list", "[]"))
        return (0 until a.length()).map { i ->
            val o = a.getJSONObject(i); val t = o.getJSONObject("t"); val acts = o.getJSONArray("a")
            Routine(o.getLong("id"), o.getString("n"), o.getBoolean("e"),
                Trigger(t.getString("type"), t.getInt("h"), t.getInt("m"), t.getInt("d")),
                (0 until acts.length()).map { j ->
                    val x = acts.getJSONObject(j); Action(x.getString("type"), x.getInt("v"), x.getString("s"))
                })
        }
    }

    fun save(c: Context, l: List<Routine>) {
        val a = JSONArray()
        l.forEach { r ->
            a.put(JSONObject().put("id", r.id).put("n", r.name).put("e", r.enabled)
                .put("t", JSONObject().put("type", r.trigger.type).put("h", r.trigger.hour)
                    .put("m", r.trigger.minute).put("d", r.trigger.days))
                .put("a", JSONArray().apply {
                    r.actions.forEach { x -> put(JSONObject().put("type", x.type).put("v", x.value).put("s", x.text)) }
                }))
        }
        sp(c).edit().putString("list", a.toString()).apply()
    }
}

/* ---------------- Engine ---------------- */
object Engine {
    const val CH_MSG = "routines_msg"
    const val CH_RUN = "routines_run"

    fun channels(c: Context) {
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_MSG, "Routine messages", NotificationManager.IMPORTANCE_DEFAULT))
        nm.createNotificationChannel(NotificationChannel(CH_RUN, "Routines running", NotificationManager.IMPORTANCE_MIN))
    }

    /** Does what the routine says. Every action is separate, so one failing does not stop the others. */
    fun run(c: Context, r: Routine) {
        val am = c.getSystemService(AudioManager::class.java)
        val nm = c.getSystemService(NotificationManager::class.java)
        r.actions.forEach { a ->
            try {
                when (a.type) {
                    "dnd_on" -> nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
                    "dnd_off" -> nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
                    "ringer" -> am.ringerMode = when (a.value) {
                        0 -> AudioManager.RINGER_MODE_SILENT
                        1 -> AudioManager.RINGER_MODE_VIBRATE
                        else -> AudioManager.RINGER_MODE_NORMAL
                    }
                    "volume" -> {
                        val st = when (a.text) {
                            "ring" -> AudioManager.STREAM_RING
                            "notification" -> AudioManager.STREAM_NOTIFICATION
                            "alarm" -> AudioManager.STREAM_ALARM
                            "system" -> AudioManager.STREAM_SYSTEM
                            else -> AudioManager.STREAM_MUSIC
                        }
                        am.setStreamVolume(st, am.getStreamMaxVolume(st) * a.value / 100, 0)
                    }
                    "brightness" -> if (Settings.System.canWrite(c)) {
                        Settings.System.putInt(c.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE,
                            Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
                        Settings.System.putInt(c.contentResolver, Settings.System.SCREEN_BRIGHTNESS,
                            (a.value * 255 / 100).coerceAtLeast(1))
                    }
                    "auto_brightness" -> if (Settings.System.canWrite(c))
                        Settings.System.putInt(c.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE,
                            if (a.value == 1) Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
                            else Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
                    "timeout" -> if (Settings.System.canWrite(c))
                        Settings.System.putInt(c.contentResolver, Settings.System.SCREEN_OFF_TIMEOUT, a.value * 1000)
                    "rotate" -> if (Settings.System.canWrite(c))
                        Settings.System.putInt(c.contentResolver, Settings.System.ACCELEROMETER_ROTATION, a.value)
                    "torch" -> {
                        val cm = c.getSystemService(CameraManager::class.java)
                        val id = cm.cameraIdList.firstOrNull {
                            cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                        }
                        if (id != null) cm.setTorchMode(id, a.value == 1)
                    }
                    "app" -> c.packageManager.getLaunchIntentForPackage(a.text.substringBefore('|'))?.let {
                        c.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                    "url" -> c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(a.text)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    "notify" -> {
                        channels(c)
                        val n = Notification.Builder(c, CH_MSG).setSmallIcon(android.R.drawable.ic_dialog_info)
                            .setContentTitle(r.name).setContentText(a.text).setAutoCancel(true).build()
                        nm.notify((System.nanoTime() and 0x7FFFFFFF).toInt(), n)
                    }
                }
            } catch (e: Exception) { /* missing permission etc. */ }
        }
    }

    /** Next moment (after "from") that matches the time and days, or null when no day is selected. */
    fun nextTime(t: Trigger, from: Long = System.currentTimeMillis()): Long? {
        if (t.days == 0) return null
        for (d in 0..7) {
            val cal = Calendar.getInstance().apply {
                timeInMillis = from; add(Calendar.DAY_OF_YEAR, d)
                set(Calendar.HOUR_OF_DAY, t.hour); set(Calendar.MINUTE, t.minute)
                set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            }
            val bit = (cal.get(Calendar.DAY_OF_WEEK) + 5) % 7   // Monday = 0
            if (cal.timeInMillis > from && ((t.days shr bit) and 1) == 1) return cal.timeInMillis
        }
        return null
    }

    private fun pending(c: Context, id: Long): PendingIntent = PendingIntent.getBroadcast(
        c, (id and 0x7FFFFFFF).toInt(), Intent(c, AlarmReceiver::class.java).putExtra("id", id),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    fun cancel(c: Context, id: Long) { c.getSystemService(AlarmManager::class.java).cancel(pending(c, id)) }

    fun scheduleAlarms(c: Context) {
        val am = c.getSystemService(AlarmManager::class.java)
        Store.load(c).forEach { r ->
            val pi = pending(c, r.id)
            am.cancel(pi)
            if (r.enabled && r.trigger.type == "time") nextTime(r.trigger)?.let { at ->
                if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms())
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
                else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            }
        }
    }

    /** Sets the alarms and starts or stops the background service, depending on the enabled routines. */
    fun sync(c: Context) {
        scheduleAlarms(c)
        val needsService = Store.load(c).any { it.enabled && it.trigger.type.startsWith("charge") }
        val i = Intent(c, RoutineService::class.java)
        try { if (needsService) ContextCompat.startForegroundService(c, i) else c.stopService(i) } catch (e: Exception) {}
    }
}

/* ---------------- Time triggers ---------------- */
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val id = i.getLongExtra("id", -1)
        Store.load(c).firstOrNull { it.id == id && it.enabled }?.let { Engine.run(c, it) }
        Engine.scheduleAlarms(c)   // plan the next time
    }
}

/** After a restart or an app update, plan everything again. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) { Engine.sync(c) }
}

/* ---------------- Event triggers (charger) ----------------
 * Android only delivers these events to an app that is running, so this small service keeps
 * Dot Routines alive and shows a quiet notification while any such routine is on. */
class RoutineService : Service() {
    private val rx = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val type = if (i.action == Intent.ACTION_POWER_CONNECTED) "charge_on" else "charge_off"
            Store.load(c).filter { it.enabled && it.trigger.type == type }.forEach { Engine.run(c, it) }
        }
    }

    override fun onCreate() {
        super.onCreate()
        Engine.channels(this)
        val n = Notification.Builder(this, Engine.CH_RUN).setSmallIcon(android.R.drawable.ic_menu_rotate)
            .setContentTitle("Dot Routines is running").setContentText("Watching for your triggers")
            .setOngoing(true).build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(1, n)
        ContextCompat.registerReceiver(this, rx, IntentFilter().apply {
            addAction(Intent.ACTION_POWER_CONNECTED); addAction(Intent.ACTION_POWER_DISCONNECTED)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_STICKY
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onDestroy() { unregisterReceiver(rx); super.onDestroy() }
}