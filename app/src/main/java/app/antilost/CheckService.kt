package app.antilost

import android.app.Notification
import android.app.Service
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
            startForeground(1, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } else {
            startForeground(1, note)
        }
        if (!running) {
            running = true
            handler.postDelayed({ stopSelf() }, 90_000) // never run longer than 90 s
            getFix { upload(it) }
        }
        return START_NOT_STICKY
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

    private fun upload(loc: Location?) {
        val pairId = Pairing.pairId(this) ?: return stopSelf()
        val battery = getSystemService(BatteryManager::class.java)
            .getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val report = mutableMapOf<String, Any>(
            "battery" to battery,
            "clientTime" to System.currentTimeMillis(),
            "time" to FieldValue.serverTimestamp(),
            "model" to "${Build.MANUFACTURER} ${Build.MODEL}",
        )
        if (loc != null) {
            report["lat"] = loc.latitude
            report["lng"] = loc.longitude
            report["acc"] = loc.accuracy.toDouble()
            report["fixTime"] = loc.time
        }
        Pairing.withUser { uid ->
            if (uid == null) return@withUser stopSelf()
            Pairing.db.collection("pairs").document(pairId).collection("phones").document(uid)
                .set(report, SetOptions.merge())
                .addOnCompleteListener {
                    Heartbeat.log(this, if (it.isSuccessful) "sent" else "send-failed")
                    stopSelf()
                }
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
