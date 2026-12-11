package app.antilost

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import com.google.firebase.firestore.DocumentSnapshot

/**
 * The shared mode of the pair, stored in Firestore at pairs/{pairId}:
 *   mode  NORMAL | ASKING | AWAY | ASK_THERE | LOST | STOLEN
 *   since when the current mode started (ms)
 *   alarmFor / alarmUntil  which phone should ring, and until when (Lost only; Stolen rings until together)
 * Both phones change it only inside transactions, so if they act at the same moment
 * the first change wins and the second one sees it and does nothing.
 */
object Modes {
    const val NORMAL = "NORMAL"
    const val ASKING = "ASKING"       // "Leave the other phone behind?" 60 s
    const val AWAY = "AWAY"           // "oh okay, you're still away"
    const val ASK_THERE = "ASK_THERE" // "You still there?" 5 min
    const val LOST = "LOST"
    const val STOLEN = "STOLEN"

    const val ASK_MS = 60_000L
    const val AWAY_MS = 35 * 60_000L
    const val THERE_MS = 5 * 60_000L
    const val RING_MS = 10 * 60_000L

    /** Bluetooth this strong counts as "under 2 m" (ends Stolen mode). shortcut: set from walk test. */
    const val NEAR_RSSI = -55

    private const val NOTE_ID = 10

    private fun ref(ctx: Context) = Pairing.pairId(ctx)?.let { Pairing.db.collection("pairs").document(it) }

    private fun now() = System.currentTimeMillis()

    private fun enter(mode: String, extra: Map<String, Any> = emptyMap()) =
        mapOf("mode" to mode, "since" to now()) + extra

    /** Change the mode in a transaction. change() returns the fields to write, or null for no change. */
    fun update(ctx: Context, change: (DocumentSnapshot) -> Map<String, Any>?, done: () -> Unit = {}) {
        val ref = ref(ctx) ?: return done()
        Pairing.db.runTransaction { tx ->
            val snap = tx.get(ref)
            change(snap)?.let { tx.update(ref, it) }
            null
        }.addOnCompleteListener {
            // Read the result back and update this phone's notifications right away.
            ref.get().addOnCompleteListener { t ->
                if (t.isSuccessful) react(ctx, t.result)
                done()
            }
        }
    }

    private fun mode(s: DocumentSnapshot) = s.getString("mode") ?: NORMAL
    private fun since(s: DocumentSnapshot) = s.getLong("since") ?: 0

    /** Called after every check that reached a decision. */
    fun onDecision(ctx: Context, result: Decision.Result, bestRssi: Int?, done: () -> Unit) = update(ctx, { s ->
        val mode = mode(s)
        when {
            mode == NORMAL && result == Decision.Result.SEPARATED -> enter(ASKING)
            mode in listOf(ASKING, AWAY, ASK_THERE, LOST) && result == Decision.Result.TOGETHER -> enter(NORMAL)
            mode == STOLEN && bestRssi != null && bestRssi >= NEAR_RSSI -> enter(NORMAL)
            else -> null
        }
    }, done)

    /** Show the right notification for the current mode, and arm its timeout. Runs on both phones. */
    fun react(ctx: Context, s: DocumentSnapshot) {
        Speed.save(ctx, (s.getLong("speed") ?: 1).toInt())
        val mode = mode(s)
        val since = since(s)
        val prefs = ctx.getSharedPreferences("mode", Context.MODE_PRIVATE)
        val previous = prefs.getString("mode", NORMAL)
        prefs.edit().putString("mode", mode).apply()
        val nm = ctx.getSystemService(NotificationManager::class.java)

        when (mode) {
            NORMAL -> {
                nm.cancel(NOTE_ID)
                if (previous != NORMAL) Alerts.show(ctx, NOTE_ID, "Phones together again", "Back to normal checks.")
                AlertService.stop(ctx)
                return
            }
            ASKING -> {
                notify(ctx, "Phones separated", "Leave the other phone behind? No answer in 60 s counts as Yes.",
                    answer(ctx, ASKING, since, true, "Yes, leave it"), answer(ctx, ASKING, since, false, "No!"))
                timeout(ctx, ASKING, since, since + ASK_MS)
            }
            AWAY -> {
                notify(ctx, "Oh okay, you're still away", "Anti-Lost keeps checking quietly.")
                timeout(ctx, AWAY, since, since + Speed.ms(ctx, AWAY_MS))
            }
            ASK_THERE -> {
                notify(ctx, "Hey! You've been away for a while", "You still there? No answer in 5 min marks the phone lost.",
                    answer(ctx, ASK_THERE, since, true, "Yes"), answer(ctx, ASK_THERE, since, false, "No"))
                timeout(ctx, ASK_THERE, since, since + Speed.ms(ctx, THERE_MS))
            }
            LOST -> if ((s.getLong("alarmUntil") ?: 0) > now()) {
                notify(ctx, "Phone marked LOST", "The lost phone is ringing.", answer(ctx, LOST, since, false, "Stop alarm"))
            } else {
                notify(ctx, "Phone marked LOST", "Sound the alarm on the lost phone for 10 minutes?",
                    answer(ctx, LOST, since, true, "Sound alarm"))
            }
            STOLEN -> if (s.getString("alarmFor") == myUid()) {
                notify(ctx, "This phone was reported STOLEN", "It rings until it is back next to the other phone.")
            } else {
                notify(ctx, "STOLEN mode", "The other phone rings and sends its location every 30 s. Bring the phones under 2 m apart to stop it.")
            }
        }
        AlertService.start(ctx)
    }

    private fun notify(ctx: Context, title: String, text: String, vararg actions: Notification.Action) {
        val open = PendingIntent.getActivity(ctx, NOTE_ID, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(ctx, Alerts.CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setOnlyAlertOnce(true) // re-shown on every update, but only buzzes the first time
            .setActions(*actions)
            .build()
        try {
            ctx.getSystemService(NotificationManager::class.java).notify(NOTE_ID, n)
        } catch (e: SecurityException) {}
    }

    private fun answer(ctx: Context, question: String, since: Long, yes: Boolean, label: String): Notification.Action {
        val i = Intent(ctx, ModeReceiver::class.java).setAction(ACTION_ANSWER)
            .putExtra("question", question).putExtra("since", since).putExtra("yes", yes)
        val code = (question.hashCode() * 31 + if (yes) 1 else 0)
        val pi = PendingIntent.getBroadcast(ctx, code, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Action.Builder(null, label, pi).build()
    }

    private fun timeout(ctx: Context, mode: String, since: Long, at: Long) {
        val i = Intent(ctx, ModeReceiver::class.java).setAction(ACTION_TIMEOUT)
            .putExtra("mode", mode).putExtra("since", since)
        val pi = PendingIntent.getBroadcast(ctx, 20, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val am = ctx.getSystemService(AlarmManager::class.java)
        if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        } else {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        }
    }

    const val ACTION_ANSWER = "app.antilost.ANSWER"
    const val ACTION_TIMEOUT = "app.antilost.TIMEOUT"

    /** A Yes/No tap. Only counts if the question is still open (same mode, same start time). */
    fun onAnswer(ctx: Context, question: String, since: Long, yes: Boolean, done: () -> Unit) {
        val me = myUid()
        val partner = Pairing.partnerUid(ctx) ?: ""
        update(ctx, { s ->
            if (mode(s) != question || since(s) != since) return@update null
            when (question) {
                ASKING -> if (yes) enter(AWAY) else enter(STOLEN, mapOf("alarmFor" to partner, "answeredBy" to me))
                ASK_THERE -> if (yes) enter(AWAY) else enter(LOST)
                // The phone you tap on is the one you have, so the partner rings.
                LOST -> if (yes) mapOf("alarmFor" to partner, "alarmUntil" to now() + Speed.ms(ctx, RING_MS))
                else mapOf("alarmUntil" to 0L)
                else -> null
            }
        }, done)
    }

    fun myUid() = com.google.firebase.auth.FirebaseAuth.getInstance().currentUser?.uid ?: ""

    /** "Stop alarm" on the lost phone's red screen. */
    fun stopAlarm(ctx: Context) = update(ctx, { s -> if (mode(s) == LOST) mapOf("alarmUntil" to 0L) else null })

    /** Stolen mode ends when the owner's phone hears the other one under 2 m away. */
    fun backTogether(ctx: Context) = update(ctx, { s -> if (mode(s) == STOLEN) enter(NORMAL) else null })

    /** A question's time ran out, or 35 minutes away have passed. */
    fun onTimeout(ctx: Context, mode: String, since: Long, done: () -> Unit) = update(ctx, { s ->
        if (mode(s) != mode || since(s) != since) return@update null
        when (mode) {
            ASKING -> enter(AWAY) // your choice: no answer counts as "Yes, leave it"
            AWAY -> enter(ASK_THERE)
            ASK_THERE -> enter(LOST)
            else -> null
        }
    }, done)
}

class ModeReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val pending = goAsync()
        val since = intent.getLongExtra("since", 0)
        val finish = { pending.finish() }
        when (intent.action) {
            Modes.ACTION_ANSWER -> {
                ctx.getSystemService(NotificationManager::class.java).cancel(10)
                Modes.onAnswer(ctx, intent.getStringExtra("question") ?: "", since, intent.getBooleanExtra("yes", true), finish)
            }
            Modes.ACTION_TIMEOUT -> Modes.onTimeout(ctx, intent.getStringExtra("mode") ?: "", since, finish)
            else -> finish()
        }
    }
}
