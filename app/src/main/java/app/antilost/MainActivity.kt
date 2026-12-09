package app.antilost

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

// Main screen: the heartbeat log on top, then the Setup checks (each row turns green when OK).
class MainActivity : Activity() {
    private lateinit var list: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 64, 40, 64)
        }
        setContentView(ScrollView(this).apply { addView(list) })
    }

    // Runs every time you come back from a Settings page or a permission pop-up.
    override fun onResume() {
        super.onResume()
        Heartbeat.scheduleNext(this) // starts the heartbeat the first time the app is opened
        render()
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        render()
    }

    private fun render() {
        list.removeAllViews()
        val version = packageManager.getPackageInfo(packageName, 0).versionName
        list.addView(text("Anti-Lost setup", 26f, bold = true))
        list.addView(text("Version $version · ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE}", 13f))

        renderHeartbeat()

        list.addView(text("Setup", 22f, bold = true, top = 48))
        val checks = setupChecks(this)
        val missing = checks.count { !it.isOk() }
        list.addView(
            text(
                if (missing == 0) "All set. Every check is green." else "$missing to fix. Tap Fix on each red row.",
                17f, bold = true, color = if (missing == 0) GREEN else RED, top = 32,
            )
        )

        for (c in checks) {
            val ok = c.isOk()
            list.addView(text((if (ok) "✔  " else "✘  ") + c.title, 18f, bold = true, color = if (ok) GREEN else RED, top = 28))
            list.addView(text(c.why, 14f))
            if (!ok) list.addView(Button(this).apply { text = "Fix"; setOnClickListener { c.fix() } })
        }

        // Phone makers like Oppo and realme have extra switches that no app can check.
        list.addView(
            text(
                "Also on Oppo / realme: open App settings below, then Battery usage, and turn on " +
                    "\"Allow background activity\" and \"Allow auto launch\".",
                14f, top = 40,
            )
        )
        list.addView(Button(this).apply {
            text = "App settings"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
        })
    }

    private fun renderHeartbeat() {
        val clock = java.text.SimpleDateFormat("EEE HH:mm", java.util.Locale.getDefault())
        val entries = Heartbeat.entries(this)
        val gap = Heartbeat.longestGapMinutes(entries)
        list.addView(text("Heartbeat", 22f, bold = true, top = 32))
        list.addView(text("Next check: ${clock.format(Heartbeat.nextAt(this))}", 16f))
        list.addView(
            text(
                "Longest gap in the last 24 h: $gap min",
                16f, bold = true, color = if (gap <= Heartbeat.INTERVAL_MIN + 2) GREEN else RED,
            )
        )
        if (entries.isEmpty()) list.addView(text("No wake-ups yet. The first one comes at the next quarter hour.", 14f))
        for (e in entries.takeLast(12).reversed()) {
            list.addView(text("${clock.format(e.time)}   ${e.kind}   battery ${e.battery}%", 14f))
        }
    }

    private fun text(s: String, size: Float, bold: Boolean = false, color: Int = Color.DKGRAY, top: Int = 0) =
        TextView(this).apply {
            text = s
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, top, 0, 0)
        }

    companion object {
        val GREEN = Color.rgb(0, 128, 60)
        val RED = Color.rgb(190, 30, 30)
    }
}
