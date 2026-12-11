package app.antilost

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions

/** Runs once when the app process starts: connects Firebase and creates notification channels. */
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        // Save any crash to a file, so the next launch can show why (no PC or logcat needed).
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            java.io.File(filesDir, "crash.txt").writeText(
                "${java.util.Date()}\n${android.util.Log.getStackTraceString(error)}"
            )
            previous?.uncaughtException(thread, error)
        }
        // Values from google-services.json, set here so we need no extra Gradle plugin.
        FirebaseApp.initializeApp(
            this,
            FirebaseOptions.Builder()
                .setProjectId("anti-lost-69b25")
                .setApplicationId("1:1031069781371:android:2a5c627ef0f140d0aec1de")
                .setApiKey("AIzaSyAMTqdCKNgLh4VKSzwBfQKO8KSTpKDwa7M")
                .setGcmSenderId("1031069781371")
                .build(),
        )
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHECKS_CHANNEL, "Background checks", NotificationManager.IMPORTANCE_MIN)
        )
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(Alerts.CHANNEL, "Alerts", NotificationManager.IMPORTANCE_HIGH)
        )
        Ringer.createChannel(this)
    }

    companion object {
        const val CHECKS_CHANNEL = "checks"
    }
}
