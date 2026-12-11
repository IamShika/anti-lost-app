package app.antilost

import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.ScanCallback
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.SetOptions

/**
 * Runs only while the pair is in an alert mode (not NORMAL). It keeps a live connection to
 * Firestore so a "No!", a "Sound alarm" or a timeout on one phone reaches the other in seconds.
 * It also plays the alarm, and in Stolen mode runs the tracking:
 *   stolen phone: rings, broadcasts its Bluetooth ID nonstop, uploads its location every 30 s;
 *   owner phone: listens for it, and 3 readings in a row under 2 m end Stolen mode.
 */
class AlertService : Service() {
    private var listener: ListenerRegistration? = null
    private val handler = Handler(Looper.getMainLooper())
    private var last: DocumentSnapshot? = null
    private var wake: PowerManager.WakeLock? = null
    private var advertising: AdvertiseCallback? = null
    private var scanning: ScanCallback? = null
    private var tracking = false
    private var nearCount = 0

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
                if (snap != null && snap.exists()) onSnap(snap)
            }
        }
        return START_STICKY
    }

    private fun onSnap(s: DocumentSnapshot) {
        last = s
        Modes.react(this, s)
        val mode = s.getString("mode")
        val me = Modes.myUid()
        val forMe = s.getString("alarmFor") == me && me.isNotEmpty()
        val until = s.getLong("alarmUntil") ?: 0
        val now = System.currentTimeMillis()

        handler.removeCallbacks(recheck)
        when {
            mode == Modes.STOLEN && forMe -> Ringer.start(this, Modes.STOLEN)
            mode == Modes.LOST && forMe && until > now -> Ringer.start(this, Modes.LOST)
            else -> Ringer.stop(this)
        }
        // Lost alarm (and the owner's "Stop alarm" button) ends by itself at alarmUntil.
        if (mode == Modes.LOST && until > now) handler.postDelayed(recheck, until - now + 500)

        if (mode == Modes.STOLEN) startStolen(forMe) else stopStolen()
        holdWake(Ringer.isRinging() || mode == Modes.STOLEN)
    }

    private val recheck = Runnable { last?.let { onSnap(it) } }

    private fun startStolen(stolenPhone: Boolean) {
        if (stolenPhone) {
            if (advertising == null) advertising = Ble.startAdvertising(this, Modes.myUid())
            if (!tracking) {
                tracking = true
                handler.post(track)
            }
        } else if (scanning == null) {
            val partner = Pairing.partnerUid(this) ?: return
            nearCount = 0
            scanning = Ble.startScan(this, partner) { rssi ->
                nearCount = if (rssi >= Modes.NEAR_RSSI) nearCount + 1 else 0
                if (nearCount == 3) Modes.backTogether(this)
            }
        }
    }

    private fun stopStolen() {
        Ble.stopAdvertising(this, advertising)
        advertising = null
        Ble.stopScan(this, scanning)
        scanning = null
        tracking = false
        handler.removeCallbacks(track)
    }

    /** Stolen phone: send a fresh location every 30 s. */
    private val track = object : Runnable {
        override fun run() {
            if (!tracking) return
            val pairId = Pairing.pairId(this@AlertService) ?: return
            val me = Modes.myUid()
            Locate.once(this@AlertService) { loc ->
                Pairing.db.collection("pairs").document(pairId).collection("phones").document(me)
                    .set(Locate.report(this@AlertService, loc), SetOptions.merge())
            }
            handler.postDelayed(this, 30_000)
        }
    }

    /** Keep the CPU awake while ringing or tracking, so timers and uploads are not delayed. */
    private fun holdWake(on: Boolean) {
        if (on && wake?.isHeld != true) {
            wake = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "antilost:alert")
                .apply { acquire(60 * 60_000L) } // safety limit; taken again on the next update after it runs out
        } else if (!on) {
            wake?.let { if (it.isHeld) it.release() }
            wake = null
        }
    }

    override fun onDestroy() {
        listener?.remove()
        handler.removeCallbacksAndMessages(null)
        stopStolen()
        Ringer.stop(this)
        holdWake(false)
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
