package app.antilost

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Self-updater: reads the newest GitHub Release, downloads anti-lost.apk if it is newer
 * than this app, installs it, and deletes the downloaded file.
 */
object Updater {
    private const val LATEST = "https://api.github.com/repos/IamShika/anti-lost-app/releases/latest"
    private const val EVERY_MS = 6 * 3_600_000L

    /** Called by the heartbeat: at most every 6 hours, and only while the phones are together. */
    fun maybeAuto(ctx: Context) {
        val prefs = ctx.getSharedPreferences("update", Context.MODE_PRIVATE)
        val state = ctx.getSharedPreferences("state", Context.MODE_PRIVATE).getString("result", "TOGETHER")
        if (state != "TOGETHER") return // never restart the app in the middle of an alert
        if (System.currentTimeMillis() - prefs.getLong("lastCheck", 0) < EVERY_MS) return
        prefs.edit().putLong("lastCheck", System.currentTimeMillis()).apply()
        Thread { run(ctx) {} }.start()
    }

    /** Check now (runs on a background thread); report() gets a short status line. */
    fun run(ctx: Context, report: (String) -> Unit) {
        try {
            val json = JSONObject(get(LATEST).bufferedReader().readText())
            val latest = json.getString("tag_name").removePrefix("build-").toLong()
            val current = ctx.packageManager.getPackageInfo(ctx.packageName, 0).longVersionCode
            if (latest <= current) return report("Up to date (build $current).")
            val assets = json.getJSONArray("assets")
            val url = (0 until assets.length()).map { assets.getJSONObject(it) }
                .first { it.getString("name") == "anti-lost.apk" }
                .getString("browser_download_url")
            report("Downloading build $latest…")
            val file = File(ctx.cacheDir, "update.apk")
            get(url).use { input -> file.outputStream().use { input.copyTo(it) } }
            install(ctx, file)
            file.delete() // the installer already has its own copy
            report("Installing build $latest…")
        } catch (e: Exception) {
            report("Update check failed: ${e.message}")
        }
    }

    private fun get(url: String) = (URL(url).openConnection() as HttpURLConnection).run {
        setRequestProperty("Accept", "application/vnd.github+json")
        setRequestProperty("User-Agent", "anti-lost-app")
        connectTimeout = 15_000
        readTimeout = 60_000
        if (responseCode != 200) throw Exception("GitHub answered $responseCode")
        inputStream
    }

    private fun install(ctx: Context, apk: File) {
        val installer = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(ctx.packageName)
        // Android 12+: after the first self-update, later ones can install without a prompt.
        if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite("anti-lost.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val status = PendingIntent.getBroadcast(
                ctx, 3, Intent(ctx, UpdateReceiver::class.java),
                // Mutable: Android adds the install result to this intent.
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            session.commit(status.intentSender)
        }
    }
}

/** Receives the install result. If Android wants a "Update?" tap, show its dialog or a notification. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                try {
                    ctx.startActivity(confirm)
                } catch (e: Exception) {
                    // Android may block a pop-up from the background; a notification always works.
                    Alerts.show(ctx, 4, "Anti-Lost update ready", "Tap to install the new version.", confirm)
                }
            }
            PackageInstaller.STATUS_SUCCESS -> {}
            else -> Alerts.show(
                ctx, 4, "Anti-Lost update failed",
                intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "Unknown error",
            )
        }
    }
}
