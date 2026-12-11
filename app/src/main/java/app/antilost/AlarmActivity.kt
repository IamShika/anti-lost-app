package app.antilost

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/** Red full-screen alarm, shown over the lock screen while Ringer plays. */
class AlarmActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        current = this

        val stolen = getSharedPreferences("mode", MODE_PRIVATE).getString("mode", "") == Modes.STOLEN
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.rgb(200, 0, 0))
            setPadding(48, 48, 48, 48)
        }
        layout.addView(TextView(this).apply {
            text = if (stolen) "THIS PHONE WAS REPORTED STOLEN" else "THIS PHONE IS LOST"
            textSize = 34f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        })
        layout.addView(TextView(this).apply {
            text = if (stolen) "\nPlease return it to its owner." else "\nThe owner is looking for it."
            textSize = 20f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        })
        // Lost: whoever finds it may stop the alarm. Stolen: no button, only the owner's phone nearby stops it.
        if (!stolen) layout.addView(Button(this).apply {
            text = "Stop alarm"
            setOnClickListener { Modes.stopAlarm(this@AlarmActivity); finish() }
        })
        setContentView(layout)
        if (!Ringer.isRinging()) finish()
    }

    override fun onDestroy() {
        if (current === this) current = null
        super.onDestroy()
    }

    companion object {
        var current: AlarmActivity? = null
    }
}
