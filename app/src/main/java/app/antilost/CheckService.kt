package app.antilost

import android.app.Notification
import android.app.Service
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.ScanCallback
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Location
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.SetOptions
import com.google.firebase.firestore.Source

/**
 * One background check: get a location fix and the battery level, upload them, stop.
 * Runs as a foreground service because Android only allows background location that way.
 */
class CheckService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var running = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val note = Notification.Builder(this, App.CHECKS_CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle("Anti-Lost is checking")
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(
                1, note,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
            )
        } else {
            startForeground(1, note)
        }
        if (!running) {
            running = true
            retry = intent?.getBooleanExtra(EXTRA_RETRY, false) == true
            manual = intent?.getBooleanExtra(EXTRA_MANUAL, false) == true
            handler.postDelayed({ stopSelf() }, 120_000) // never run longer than 2 minutes
            Pairing.withUser { uid -> if (uid == null) stopSelf() else check(uid) }
        }
        return START_NOT_STICKY
    }

    private var retry = false
    private var manual = false
    private var partnerUid: String? = null
    private var advertising: AdvertiseCallback? = null
    private var scanning: ScanCallback? = null

    /**
     * Both phones check at the same quarter hour, so each broadcasts its ID while it listens
     * for the partner's. Location and Bluetooth run side by side; we upload when both finish.
     */
    private fun check(myUid: String) {
        advertising = Ble.startAdvertising(this, myUid)
        var bestRssi: Int? = null
        var fix: Location? = null
        var waiting = 2
        val partDone = {
            waiting -= 1
            if (waiting == 0) upload(myUid, fix, bestRssi)
        }
        Pairing.withPartner(this, myUid) { partner ->
            partnerUid = partner
            // Check now: the partner is not broadcasting, so listening would only waste 15 s.
            if (partner == null || manual) return@withPartner partDone()
            scanning = Ble.startScan(this, partner) { rssi -> bestRssi = maxOf(bestRssi ?: rssi, rssi) }
            handler.postDelayed({
                Ble.stopScan(this, scanning)
                scanning = null
                partDone()
            }, SCAN_MS)
        }
        Locate.once(this) { fix = it; partDone() }
    }

    private fun upload(uid: String, loc: Location?, rssi: Int?) {
        val pairId = Pairing.pairId(this) ?: return stopSelf()
        val report = Locate.report(this, loc)
        // null = partner not heard by Bluetooth during this check.
        report["bleRssi"] = rssi ?: FieldValue.delete()
        if (loc == null) Heartbeat.log(this, "no-location")
        Pairing.db.collection("pairs").document(pairId).collection("phones").document(uid)
            .set(report, SetOptions.merge())
            .addOnCompleteListener {
                Heartbeat.log(this, if (it.isSuccessful) "sent" else "send-failed")
                // Check now runs on one phone only (the partner is not broadcasting), so it only reports.
                if (manual) return@addOnCompleteListener stopSelf()
                // Give the partner phone time to upload its own report from this round.
                handler.postDelayed({ decide(pairId, rssi, loc) }, 20_000)
            }
    }

    private fun decide(pairId: String, rssi: Int?, loc: Location?) {
        val partner = partnerUid ?: return stopSelf()
        Pairing.db.collection("pairs").document(pairId).collection("phones").document(partner)
            .get(Source.SERVER)
            .addOnCompleteListener { t ->
                if (!t.isSuccessful) {
                    Heartbeat.log(this, "offline")
                    return@addOnCompleteListener stopSelf()
                }
                act(Decision.decide(rssi, loc, t.result, System.currentTimeMillis()))
            }
    }

    private fun act(outcome: Decision.Outcome) {
        var result = outcome.result
        if (result == Decision.Result.UNSURE) {
            if (!retry) {
                Heartbeat.log(this, "unsure")
                Heartbeat.scheduleRetry(this)
                return stopSelf()
            }
            // Still unsure one minute later: Bluetooth cannot hear the partner well, so treat as apart.
            result = Decision.Result.SEPARATED
        }
        Heartbeat.log(this, result.name.lowercase())
        getSharedPreferences("state", MODE_PRIVATE).edit().putString("result", result.name).apply()
        if (result == Decision.Result.SILENT) {
            Alerts.show(this, 2, "Partner phone is quiet", "Its ${outcome.why}.")
            return stopSelf()
        }
        Modes.onDecision(this, result, outcome.bestRssi) { stopSelf() }
    }

    companion object {
        const val SCAN_MS = 15_000L
        const val EXTRA_RETRY = "retry"
        const val EXTRA_MANUAL = "manual"
    }

    override fun onDestroy() {
        Ble.stopScan(this, scanning)
        Ble.stopAdvertising(this, advertising)
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
