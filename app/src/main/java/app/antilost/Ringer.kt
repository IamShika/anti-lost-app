package app.antilost

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri

/**
 * The loud alarm on the left-behind phone: alarm volume at max, plays through Do Not Disturb,
 * loops until stop(). Also shows the red full-screen alarm over the lock screen.
 */
object Ringer {
    const val CHANNEL = "alarm"
    private const val NOTE_ID = 11

    private var player: MediaPlayer? = null
    private var mode: String? = null
    private var oldVolume = -1
    private var oldFilter = -1

    fun isRinging() = player != null

    fun start(ctx: Context, forMode: String) {
        if (player != null && mode == forMode) return
        stop(ctx)
        mode = forMode
        val app = ctx.applicationContext
        val am = app.getSystemService(AudioManager::class.java)
        val nm = app.getSystemService(NotificationManager::class.java)

        // Through Do Not Disturb: switch it off while ringing (needs "Do Not Disturb access").
        if (nm.isNotificationPolicyAccessGranted && nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL) {
            oldFilter = nm.currentInterruptionFilter
            try { nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL) } catch (e: Exception) { oldFilter = -1 }
        }
        oldVolume = am.getStreamVolume(AudioManager.STREAM_ALARM)
        try { am.setStreamVolume(AudioManager.STREAM_ALARM, am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0) } catch (e: Exception) {}

        player = try {
            MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                setDataSource(app, sound(app, forMode))
                isLooping = true
                prepare()
                start()
            }
        } catch (e: Exception) {
            Heartbeat.log(app, "ring-failed")
            null
        }
        showScreen(app, forMode)
    }

    fun stop(ctx: Context) {
        val app = ctx.applicationContext
        player?.let { try { it.stop() } catch (e: Exception) {}; it.release() }
        player = null
        mode = null
        val am = app.getSystemService(AudioManager::class.java)
        val nm = app.getSystemService(NotificationManager::class.java)
        if (oldVolume >= 0) try { am.setStreamVolume(AudioManager.STREAM_ALARM, oldVolume, 0) } catch (e: Exception) {}
        if (oldFilter >= 0) try { nm.setInterruptionFilter(oldFilter) } catch (e: Exception) {}
        oldVolume = -1
        oldFilter = -1
        nm.cancel(NOTE_ID)
        AlarmActivity.current?.finish()
    }

    /**
     * Your own sounds, once they are added as app/src/main/res/raw/lost_device1.wav (Lost)
     * and lost_device2.wav (Stolen). Until then, the phone's default alarm sound.
     */
    private fun sound(ctx: Context, forMode: String): Uri {
        val name = if (forMode == Modes.STOLEN) "lost_device2" else "lost_device1"
        val id = ctx.resources.getIdentifier(name, "raw", ctx.packageName)
        if (id != 0) return Uri.parse("android.resource://${ctx.packageName}/$id")
        return RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
    }

    private fun showScreen(ctx: Context, forMode: String) {
        val open = PendingIntent.getActivity(
            ctx, NOTE_ID,
            Intent(ctx, AlarmActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(if (forMode == Modes.STOLEN) "This phone was reported STOLEN" else "This phone is LOST")
            .setContentText("Anti-Lost alarm")
            .setCategory(Notification.CATEGORY_ALARM)
            .setOngoing(true)
            .setContentIntent(open)
            .setFullScreenIntent(open, true)
            .build()
        try {
            ctx.getSystemService(NotificationManager::class.java).notify(NOTE_ID, n)
        } catch (e: SecurityException) {}
    }

    /** Silent channel: the sound comes from the player, so the notification itself makes none. */
    fun createChannel(ctx: Context) {
        val ch = NotificationChannel(CHANNEL, "Alarm", NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(null, null)
            setBypassDnd(true)
        }
        ctx.getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
    }
}
