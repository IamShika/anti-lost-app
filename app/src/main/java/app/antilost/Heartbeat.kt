package app.antilost

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.BatteryManager
import android.os.Build
import java.io.File

/** Wakes the app at :00, :15, :30 and :45 and writes one log line per wake-up. */
object Heartbeat {
    const val INTERVAL_MIN = 15
    private const val MAX_LINES = 500

    /** Set the exact alarm for the next quarter hour. Safe to call many times: it replaces the old one. */
    fun scheduleNext(ctx: Context) {
        val step = Speed.ms(ctx, INTERVAL_MIN * 60_000L)
        // Same clock boundary on both phones, so they check at the same moment.
        // Small head start: Oppo/realme sometimes fire a few seconds early; without it we'd check twice.
        val next = ((System.currentTimeMillis() + step / 4) / step + 1) * step
        val pi = PendingIntent.getBroadcast(
            ctx, 0, Intent(ctx, HeartbeatReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val am = ctx.getSystemService(AlarmManager::class.java)
        if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) {
            // Alarm-clock alarms are never delayed by Android or by Oppo/realme battery saving
            // (plain exact alarms arrived up to 7 min late in testing). Shows an alarm icon.
            val open = PendingIntent.getActivity(
                ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
            )
            am.setAlarmClock(AlarmManager.AlarmClockInfo(next, open), pi)
        } else {
            // Without the exact-alarm permission Android may run this late; the setup screen shows it red.
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pi)
        }
        ctx.getSharedPreferences("heartbeat", Context.MODE_PRIVATE).edit().putLong("next", next).apply()
    }

    const val ACTION_RETRY = "app.antilost.RETRY"

    /** One quick re-check in 1 minute, when a check could not decide. */
    fun scheduleRetry(ctx: Context) {
        val pi = PendingIntent.getBroadcast(
            ctx, 1, Intent(ctx, HeartbeatReceiver::class.java).setAction(ACTION_RETRY),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val am = ctx.getSystemService(AlarmManager::class.java)
        val at = System.currentTimeMillis() + Speed.ms(ctx, 60_000)
        if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        } else {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        }
    }

    fun nextAt(ctx: Context): Long =
        ctx.getSharedPreferences("heartbeat", Context.MODE_PRIVATE).getLong("next", 0)

    private fun file(ctx: Context) = File(ctx.filesDir, "heartbeat.log")

    /** One line: time in milliseconds, what woke us, battery percent. */
    fun log(ctx: Context, kind: String) {
        val battery = ctx.getSystemService(BatteryManager::class.java)
            .getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val f = file(ctx)
        val lines = (if (f.exists()) f.readLines() else emptyList()) + "${System.currentTimeMillis()} $kind $battery"
        f.writeText(lines.takeLast(MAX_LINES).joinToString("\n", postfix = "\n"))
    }

    data class Entry(val time: Long, val kind: String, val battery: Int)

    fun entries(ctx: Context): List<Entry> {
        val f = file(ctx)
        if (!f.exists()) return emptyList()
        return f.readLines().mapNotNull { line ->
            val p = line.split(" ")
            if (p.size == 3) Entry(p[0].toLong(), p[1], p[2].toInt()) else null
        }
    }

    /** Longest time between two wake-ups in the last 24 hours, in minutes. */
    fun longestGapMinutes(entries: List<Entry>): Long {
        val since = System.currentTimeMillis() - 24 * 3_600_000L
        val recent = entries.filter { it.time >= since }
        return recent.zipWithNext { a, b -> (b.time - a.time) / 60_000 }.maxOrNull() ?: 0
    }
}

/** Runs on each alarm, after a reboot, and after the app is updated. */
class HeartbeatReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val kind = when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED -> "boot"
            Intent.ACTION_MY_PACKAGE_REPLACED -> "update"
            Heartbeat.ACTION_RETRY -> "retry"
            else -> "check"
        }
        Heartbeat.log(ctx, kind)
        Heartbeat.scheduleNext(ctx)
        if (kind == "update") remindFullScreen(ctx)
        if (kind == "check") Updater.maybeAuto(ctx)
        if ((kind == "check" || kind == "retry") && Pairing.pairId(ctx) != null) {
            try {
                ctx.startForegroundService(
                    Intent(ctx, CheckService::class.java).putExtra(CheckService.EXTRA_RETRY, kind == "retry")
                )
            } catch (e: Exception) {
                // Android refused to start the check in the background. Logged so we can see it.
                Heartbeat.log(ctx, "blocked")
            }
        }
    }

    /** Android 14+ switches the full-screen permission off after each sideloaded update. */
    private fun remindFullScreen(ctx: Context) {
        if (Build.VERSION.SDK_INT < 34) return
        if (ctx.getSystemService(android.app.NotificationManager::class.java).canUseFullScreenIntent()) return
        Alerts.show(
            ctx, 9, "Switch the full-screen alarm back on",
            "Android turned it off after the update. Tap to fix.",
            Intent(android.provider.Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, android.net.Uri.parse("package:${ctx.packageName}")),
        )
    }
}
