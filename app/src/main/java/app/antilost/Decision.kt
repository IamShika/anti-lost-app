package app.antilost

import android.location.Location
import com.google.firebase.firestore.DocumentSnapshot

/** Decides, after a check, whether the two phones are together or separated. */
object Decision {
    /** The "separated" distance from your plan. */
    const val RANGE_M = 10.0

    /**
     * Bluetooth signal at least this strong counts as together.
     * shortcut: first guess from tests (-37 to -60 dBm side by side); set it from the walk test.
     */
    const val TOGETHER_RSSI = -80

    /** A partner report older than this means the partner has gone quiet. */
    const val SILENT_MS = 20 * 60_000L

    enum class Result { TOGETHER, SEPARATED, UNSURE, SILENT }

    class Outcome(val result: Result, val why: String, val bestRssi: Int? = null)

    fun decide(myRssi: Int?, myLoc: Location?, partner: DocumentSnapshot?, now: Long): Outcome {
        val partnerTime = partner?.getLong("clientTime") ?: 0
        if (now - partnerTime > SILENT_MS) {
            return Outcome(Result.SILENT, "last report ${(now - partnerTime) / 60_000} min ago")
        }

        // What either phone heard in this round (the partner's value only if from the last 3 minutes).
        val partnerRssi = partner?.getLong("bleRssi")?.toInt()?.takeIf { now - partnerTime < 3 * 60_000 }
        val best = listOfNotNull(myRssi, partnerRssi).maxOrNull()
        if (best != null && best >= TOGETHER_RSSI) return Outcome(Result.TOGETHER, "Bluetooth $best dBm", best)

        val lat = partner?.getDouble("lat")
        val lng = partner?.getDouble("lng")
        if (myLoc != null && lat != null && lng != null) {
            val out = FloatArray(1)
            Location.distanceBetween(myLoc.latitude, myLoc.longitude, lat, lng, out)
            val myAcc = if (myLoc.hasAccuracy() && myLoc.accuracy > 0) myLoc.accuracy.toDouble() else 50.0
            val margin = myAcc + (partner.getDouble("acc") ?: 50.0)
            // Only trust GPS when the distance is beyond the range even after the error margin.
            if (out[0] - margin > RANGE_M) return Outcome(Result.SEPARATED, "about ${out[0].toInt()} m apart")
        }
        return Outcome(Result.UNSURE, if (best == null) "not heard by Bluetooth" else "weak Bluetooth $best dBm")
    }
}
