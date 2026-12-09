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
                .setProjectId("anti-lost-770cc")
                .setApplicationId("1:895359800239:android:30bfc1c1bcc3b74be5555a")
                .setApiKey("AIzaSyC2nsdJtxC76SRkM1zDTpr5hNweffhvfdo")
                .setGcmSenderId("895359800239")
                .build(),
        )
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHECKS_CHANNEL, "Background checks", NotificationManager.IMPORTANCE_MIN)
        )
    }

    companion object {
        const val CHECKS_CHANNEL = "checks"
    }
}
