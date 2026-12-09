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

// Milestone 1: the Setup check screen. Each row turns green when its permission or setting is OK.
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
