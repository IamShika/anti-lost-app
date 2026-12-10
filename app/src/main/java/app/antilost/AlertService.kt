package app.antilost

import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import com.google.firebase.firestore.ListenerRegistration

/**
 * Runs only while the pair is in an alert mode (not NORMAL). It keeps a live connection to
 * Firestore so a "No!", a "Sound alarm" or a timeout on one phone reaches the other in seconds.
 */
class AlertService : Service() {
    private var listener: ListenerRegistration? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val note = Notification.Builder(this, App.CHECKS_CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle("Anti-Lost alert mode is on")
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(
                5, note,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
            )
        } else {
            startForeground(5, note)
        }
        if (listener == null) {
            val pairId = Pairing.pairId(this) ?: return START_NOT_STICKY.also { stopSelf() }
            listener = Pairing.db.collection("pairs").document(pairId).addSnapshotListener { snap, _ ->
                if (snap != null && snap.exists()) Modes.react(this, snap)
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        listener?.remove()
        super.onDestroy()
    }

    companion object {
        fun start(ctx: Context) {
            try {
                ctx.startForegroundService(Intent(ctx, AlertService::class.java))
            } catch (e: Exception) {
                Heartbeat.log(ctx, "alert-blocked")
            }
        }

        fun stop(ctx: Context) = ctx.stopService(Intent(ctx, AlertService::class.java))
    }
}
