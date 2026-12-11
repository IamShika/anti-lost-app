package app.antilost

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.ListenerRegistration

// Main screen: partner phone, heartbeat log, then the Setup checks (each row turns green when OK).
class MainActivity : Activity() {
    private lateinit var list: LinearLayout
    private lateinit var codeInput: EditText

    // Live data from Firestore, refreshed by listeners while the screen is open.
    private var myUid: String? = null
    private var members: List<String> = emptyList()
    private var phones: Map<String, DocumentSnapshot> = emptyMap()
    private var message: String? = null
    private var mode = Modes.NORMAL
    private var checking = false
    private var updateStatus: String? = null
    private val listeners = mutableListOf<ListenerRegistration>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 64, 40, 64)
        }
        setContentView(ScrollView(this).apply { addView(list) })
        codeInput = EditText(this).apply {
            hint = "6-digit code"
            inputType = InputType.TYPE_CLASS_NUMBER
        }
    }

    // Live Bluetooth test: both phones broadcast and listen while this screen is open.
    private var bleLive = false
    private var adv: android.bluetooth.le.AdvertiseCallback? = null
    private var scan: android.bluetooth.le.ScanCallback? = null
    private var lastHeard = 0L
    private val bleView by lazy { TextView(this).apply { textSize = 20f; setTextColor(Color.BLACK) } }
    private val ticker = android.os.Handler(android.os.Looper.getMainLooper())

    private fun toggleBleTest() {
        if (bleLive) return stopBleTest().also { render() }
        val me = myUid ?: return
        val partner = Pairing.partnerUid(this) ?: return
        bleLive = true
        bleView.text = "Listening… start the test on the other phone too."
        adv = Ble.startAdvertising(this, me)
        scan = Ble.startScan(this, partner) { rssi ->
            lastHeard = System.currentTimeMillis()
            bleView.text = "Partner signal: $rssi dBm\n${Ble.describe(rssi)}"
        }
        if (adv == null || scan == null) bleView.text = "Bluetooth could not start. Is it switched on?"
        // If nothing is heard for 5 s, say so.
        ticker.post(object : Runnable {
            override fun run() {
                if (!bleLive) return
                if (lastHeard > 0 && System.currentTimeMillis() - lastHeard > 5_000) bleView.text = "Partner not heard for 5 s"
                ticker.postDelayed(this, 1_000)
            }
        })
        render()
    }

    private fun stopBleTest() {
        bleLive = false
        Ble.stopScan(this, scan)
        Ble.stopAdvertising(this, adv)
        scan = null
        adv = null
        lastHeard = 0
    }

    override fun onPause() {
        super.onPause()
        stopBleTest()
        listeners.forEach { it.remove() }
        listeners.clear()
    }

    // Runs every time you come back from a Settings page or a permission pop-up.
    override fun onResume() {
        super.onResume()
        Heartbeat.scheduleNext(this) // starts the heartbeat the first time the app is opened
        render()
        listen()
    }

    /** Watch the pair and both phones' reports, and redraw when they change. */
    private fun listen() {
        val pairId = Pairing.pairId(this) ?: return
        Pairing.withUser { uid ->
            myUid = uid
            val pair = Pairing.db.collection("pairs").document(pairId)
            listeners += pair.addSnapshotListener { snap, _ ->
                @Suppress("UNCHECKED_CAST")
                members = (snap?.get("members") as? List<String>) ?: emptyList()
                mode = snap?.getString("mode") ?: Modes.NORMAL
                if (snap != null && snap.exists()) Modes.react(this, snap)
                if (members.size == 2) {
                    Pairing.forgetCode(this)
                    members.firstOrNull { it != uid }?.let { Pairing.savePartner(this, it) }
                }
                render()
            }
            listeners += pair.collection("phones").addSnapshotListener { snap, _ ->
                phones = snap?.documents?.associateBy { it.id } ?: emptyMap()
                if (snap?.metadata?.hasPendingWrites() == false) checking = false // a fresh report arrived
                render()
            }
        }
    }

    private fun done(error: String?) {
        message = error
        render()
        listen()
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        render()
    }

    private fun render() {
        list.removeAllViews()
        val version = packageManager.getPackageInfo(packageName, 0).versionName
        list.addView(text("Anti-Lost setup", 26f, bold = true))
        list.addView(text("Version $version · ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE}", 13f))
        list.addView(button("Check for update") {
            updateStatus = "Checking…"
            render()
            Thread { Updater.run(this) { msg -> runOnUiThread { updateStatus = msg; render() } } }.start()
        })
        updateStatus?.let { list.addView(text(it, 14f, bold = true)) }

        renderCrash()
        renderPartner()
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

    /** If the app crashed last time, show the reason so it can be sent to Claude. */
    private fun renderCrash() {
        val f = java.io.File(filesDir, "crash.txt")
        if (!f.exists()) return
        list.addView(text("The app crashed last time. Long-press to copy this and send it:", 15f, bold = true, color = RED, top = 24))
        list.addView(text(f.readText().take(3000), 11f).apply { setTextIsSelectable(true) })
        list.addView(button("Clear crash report") { f.delete(); render() })
    }

    private fun renderPartner() {
        list.addView(text("Partner phone", 22f, bold = true, top = 32))
        message?.let { list.addView(text(it, 15f, bold = true, color = RED)) }
        val pairId = Pairing.pairId(this)

        if (pairId == null) {
            list.addView(text("Not paired. On one phone tap Create code; on the other, type that code and tap Join.", 15f))
            list.addView(button("Create code") { Pairing.createCode(this, ::done) })
            list.addView(codeInput)
            list.addView(button("Join") { Pairing.join(this, codeInput.text.toString().trim(), ::done) })
            return
        }

        if (members.size < 2) {
            list.addView(text("Waiting for the other phone. On it, open Anti-Lost and type:", 15f))
            list.addView(text(Pairing.code(this) ?: "…", 40f, bold = true, color = Color.BLACK))
        } else {
            val me = phones[myUid]
            val partner = phones[members.firstOrNull { it != myUid }]
            list.addView(text("This phone: " + describe(me), 15f, top = 8))
            list.addView(text("Partner: " + describe(partner), 15f, top = 8))
            val d = distance(me, partner)
            if (d != null) list.addView(text(d, 17f, bold = true, top = 8))
            val label = mapOf(
                Modes.NORMAL to "Normal", Modes.ASKING to "Asking: leave it behind?", Modes.AWAY to "Still away",
                Modes.ASK_THERE to "Asking: you still there?", Modes.LOST to "LOST", Modes.STOLEN to "STOLEN",
            )
            list.addView(text("Mode: " + (label[mode] ?: mode), 17f, bold = true, color = if (mode == Modes.NORMAL) GREEN else RED))
            val speed = Speed.factor(this)
            if (speed != 1) list.addView(text("TEST SPEED ${speed}x: checks every ${15 * 60 / speed} s", 16f, bold = true, color = RED))
            val speeds = LinearLayout(this)
            for (f in Speed.CHOICES) speeds.addView(button(if (f == speed) "[${f}x]" else "${f}x") {
                Pairing.pairId(this)?.let {
                    Pairing.db.collection("pairs").document(it).update("speed", f)
                        // Usually means the Firebase rules are the old ones.
                        .addOnFailureListener { e -> done("Could not change the speed: ${e.message}") }
                }
            })
            list.addView(text("Test speed (both phones):", 14f, top = 8))
            list.addView(speeds)
            list.addView(button(if (checking) "Checking… (up to 30 s)" else "Check now") {
                if (checking) return@button
                checking = true
                render()
                startForegroundService(Intent(this, CheckService::class.java).putExtra(CheckService.EXTRA_MANUAL, true))
                // Fallback in case no new report arrives (no GPS fix, no internet).
                ticker.postDelayed({ checking = false; render() }, 45_000)
            })
            list.addView(button(if (bleLive) "Stop Bluetooth test" else "Bluetooth test (live)") { toggleBleTest() })
            if (bleLive) list.addView(bleView)
        }
        list.addView(button("Unpair this phone") {
            Pairing.unpair(this)
            onPause()
            members = emptyList()
            phones = emptyMap()
            render()
        })
    }

    private fun describe(p: DocumentSnapshot?): String {
        if (p == null || !p.exists()) return "no report yet."
        val minutes = (System.currentTimeMillis() - (p.getLong("clientTime") ?: 0)) / 60_000
        val acc = p.getDouble("acc")?.let { "location ±${it.toInt()} m" } ?: "no location"
        val ble = p.getLong("bleRssi")?.let { "hears partner at $it dBm" } ?: "does not hear partner by Bluetooth"
        return "${p.getString("model")}, ${minutes} min ago, battery ${p.getLong("battery")}%, $acc, $ble."
    }

    /** Straight-line distance between the two last reports, with the GPS error margin. */
    private fun distance(a: DocumentSnapshot?, b: DocumentSnapshot?): String? {
        val lat1 = a?.getDouble("lat") ?: return null
        val lat2 = b?.getDouble("lat") ?: return null
        val out = FloatArray(1)
        android.location.Location.distanceBetween(lat1, a.getDouble("lng")!!, lat2, b.getDouble("lng")!!, out)
        val margin = (a.getDouble("acc") ?: 0.0) + (b.getDouble("acc") ?: 0.0)
        return "Distance: ${out[0].toInt()} m (GPS error up to ±${margin.toInt()} m)"
    }

    private fun button(label: String, onClick: () -> Unit) =
        Button(this).apply { text = label; setOnClickListener { onClick() } }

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
