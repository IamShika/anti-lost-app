package app.antilost

import android.app.Notification
import android.app.Service
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.ScanCallback
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.LocationRequest
import android.os.BatteryManager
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
            if (partner == null) return@withPartner partDone()
            scanning = Ble.startScan(this, partner) { rssi -> bestRssi = maxOf(bestRssi ?: rssi, rssi) }
            handler.postDelayed({
                Ble.stopScan(this, scanning)
                scanning = null
                partDone()
            }, SCAN_MS)
        }
        getFix { fix = it; partDone() }
    }

    @Suppress("MissingPermission", "DEPRECATION") // permissions are checked on the setup screen
    private fun getFix(done: (Location?) -> Unit) {
        val lm = getSystemService(LocationManager::class.java)
        val provider = when {
            Build.VERSION.SDK_INT >= 31 && lm.hasProvider(LocationManager.FUSED_PROVIDER) -> LocationManager.FUSED_PROVIDER
            lm.isProviderEnabled(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
            else -> LocationManager.NETWORK_PROVIDER
        }
        var finished = false
        val finish = { loc: Location? ->
            if (!finished) {
                finished = true
                // No fresh fix (e.g. deep indoors): fall back to the newest one Android already has.
                done(loc ?: lm.getProviders(true).mapNotNull { lm.getLastKnownLocation(it) }.maxByOrNull { it.time })
            }
        }
        try {
            if (Build.VERSION.SDK_INT >= 31) {
                // Ask for a precise fix (GPS when possible); the default request gave only ±100 m.
                val request = LocationRequest.Builder(0)
                    .setQuality(LocationRequest.QUALITY_HIGH_ACCURACY)
                    .setDurationMillis(30_000)
                    .build()
                lm.getCurrentLocation(provider, request, null, mainExecutor) { finish(it) }
            } else if (Build.VERSION.SDK_INT >= 30) {
                lm.getCurrentLocation(provider, null, mainExecutor) { finish(it) }
            } else {
                lm.requestSingleUpdate(provider, LocationListener { finish(it) }, Looper.getMainLooper())
            }
        } catch (e: Exception) {
            finish(null)
        }
        handler.postDelayed({ finish(null) }, 40_000)
    }

    private fun upload(uid: String, loc: Location?, rssi: Int?) {
        val pairId = Pairing.pairId(this) ?: return stopSelf()
        val battery = getSystemService(BatteryManager::class.java)
            .getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val report = mutableMapOf<String, Any>(
            "battery" to battery,
            "clientTime" to System.currentTimeMillis(),
            "time" to FieldValue.serverTimestamp(),
            "model" to "${Build.MANUFACTURER} ${Build.MODEL}",
        )
        // null = partner not heard by Bluetooth during this check.
        report["bleRssi"] = rssi ?: FieldValue.delete()
        if (loc == null) Heartbeat.log(this, "no-location")
        if (loc != null) {
            report["lat"] = loc.latitude
            report["lng"] = loc.longitude
            // Some phones report ±0 m when they do not know the accuracy; treat that as ±50 m.
            report["acc"] = if (loc.hasAccuracy() && loc.accuracy > 0) loc.accuracy.toDouble() else 50.0
            report["fixTime"] = loc.time
        }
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
                stopSelf()
            }
    }

    private fun act(outcome: Decision.Outcome) {
        var result = outcome.result
        if (result == Decision.Result.UNSURE) {
            if (!retry) {
                Heartbeat.log(this, "unsure")
                Heartbeat.scheduleRetry(this)
                return
            }
            // Still unsure one minute later: Bluetooth cannot hear the partner well, so treat as apart.
            result = Decision.Result.SEPARATED
        }
        Heartbeat.log(this, result.name.lowercase())
        val prefs = getSharedPreferences("state", MODE_PRIVATE)
        val previous = prefs.getString("result", Decision.Result.TOGETHER.name)
        if (previous == result.name) return
        prefs.edit().putString("result", result.name).apply()
        when (result) {
            Decision.Result.SEPARATED -> Alerts.show(this, 2, "Phones separated", "The other phone is ${outcome.why}.")
            Decision.Result.TOGETHER -> Alerts.show(this, 2, "Phones together again", outcome.why)
            Decision.Result.SILENT -> Alerts.show(this, 2, "Partner phone is quiet", "Its ${outcome.why}.")
            Decision.Result.UNSURE -> {}
        }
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
