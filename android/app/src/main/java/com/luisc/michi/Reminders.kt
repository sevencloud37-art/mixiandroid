package com.luisc.michi

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject

// Daily habit reminders. The page sends the next 7 days of reminders (already skipping
// days that are marked or off); here they become alarms that show a notification.

object Reminders {
    private const val PREFS = "michi_rem"
    private const val MAX = 64
    const val ACTION = "com.luisc.michi.REMIND"
    const val CHANNEL = "lembretes"

    /** Replace every scheduled reminder with the list from the page. */
    fun schedule(ctx: Context, json: String) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("plan", json).apply()
        apply(ctx, json)
    }

    /** After a reboot or an app update the alarms are gone: set them again from the saved list. */
    fun restore(ctx: Context) {
        val json = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("plan", null) ?: return
        apply(ctx, json)
    }

    private fun pending(ctx: Context, i: Int, title: String = "", body: String = "", key: String = ""): PendingIntent {
        val intent = Intent(ctx, ReminderReceiver::class.java).setAction(ACTION)
            .putExtra("title", title).putExtra("body", body).putExtra("key", key)
        return PendingIntent.getBroadcast(ctx, 1000 + i, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun apply(ctx: Context, json: String) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        for (i in 0 until MAX) am.cancel(pending(ctx, i))
        val items = try { JSONObject(json).optJSONArray("items") } catch (_: Exception) { null } ?: return
        val now = System.currentTimeMillis()
        var n = 0
        for (i in 0 until items.length()) {
            if (n >= MAX) break
            val it = items.optJSONObject(i) ?: continue
            val at = it.optLong("at", 0L)
            if (at <= now) continue
            val pi = pending(ctx, n, it.optString("title"), it.optString("body"), it.optString("k"))
            // Inexact but battery-friendly: Android may shift it by a few minutes.
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            n++
        }
    }

    fun ensureChannel(ctx: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            val name = when (ctx.resources.configuration.locales[0].language) {
                "en" -> "Habit reminders"; "es" -> "Recordatorios de hábitos"; else -> "Lembretes dos hábitos"
            }
            nm.createNotificationChannel(NotificationChannel(CHANNEL, name, NotificationManager.IMPORTANCE_DEFAULT))
        }
    }

    fun canNotify(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return false
        return NotificationManagerCompat.from(ctx).areNotificationsEnabled()
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED -> { Reminders.restore(ctx); return }
            Reminders.ACTION -> {}
            else -> return
        }
        if (!Reminders.canNotify(ctx)) return
        Reminders.ensureChannel(ctx)
        val open = PendingIntent.getActivity(ctx, 0,
            Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val key = intent.getStringExtra("key") ?: ""
        val n = NotificationCompat.Builder(ctx, Reminders.CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_michi)
            .setColor(0xFFC46A78.toInt())
            .setContentTitle(intent.getStringExtra("title") ?: "Michi")
            .setContentText(intent.getStringExtra("body") ?: "")
            .setStyle(NotificationCompat.BigTextStyle().bigText(intent.getStringExtra("body") ?: ""))
            .setContentIntent(open)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        try { NotificationManagerCompat.from(ctx).notify(key.hashCode(), n) } catch (_: SecurityException) {}
    }
}
