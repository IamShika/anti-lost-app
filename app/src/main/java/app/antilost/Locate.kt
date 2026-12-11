package app.antilost

import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.LocationRequest
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.google.firebase.firestore.FieldValue

/** Location helpers shared by the 15-minute check and Stolen mode's 30-second tracking. */
object Locate {
    private val handler = Handler(Looper.getMainLooper())

    /** One fresh location fix, or the newest known one if no fix comes within 40 s. */
    @Suppress("MissingPermission", "DEPRECATION") // permissions are checked on the setup screen
    fun once(ctx: Context, done: (Location?) -> Unit) {
        val lm = ctx.getSystemService(LocationManager::class.java)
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
                lm.getCurrentLocation(provider, request, null, ctx.mainExecutor) { finish(it) }
            } else if (Build.VERSION.SDK_INT >= 30) {
                lm.getCurrentLocation(provider, null, ctx.mainExecutor) { finish(it) }
            } else {
                lm.requestSingleUpdate(provider, LocationListener { finish(it) }, Looper.getMainLooper())
            }
        } catch (e: Exception) {
            finish(null)
        }
        handler.postDelayed({ finish(null) }, 40_000)
    }

    /** The fields of this phone's report at pairs/{pairId}/phones/{uid}. */
    fun report(ctx: Context, loc: Location?): MutableMap<String, Any> {
        val battery = ctx.getSystemService(BatteryManager::class.java)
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
            // Some phones report ±0 m when they do not know the accuracy; treat that as ±50 m.
            report["acc"] = if (loc.hasAccuracy() && loc.accuracy > 0) loc.accuracy.toDouble() else 50.0
            report["fixTime"] = loc.time
        }
        return report
    }
}
