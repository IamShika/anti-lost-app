package app.antilost

import android.content.Context
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import java.security.SecureRandom

/**
 * Links two phones. Phone A creates a 6-digit code; phone B types it in.
 * Firestore layout:
 *   codes/{code}            -> { owner, pairId }   (deleted once B has joined)
 *   pairs/{pairId}          -> { members: [uidA, uidB] }
 *   pairs/{pairId}/phones/{uid} -> this phone's latest report
 */
object Pairing {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("pair", Context.MODE_PRIVATE)
    val db: FirebaseFirestore get() = FirebaseFirestore.getInstance()

    fun pairId(ctx: Context): String? = prefs(ctx).getString("pairId", null)
    fun code(ctx: Context): String? = prefs(ctx).getString("code", null)

    fun partnerUid(ctx: Context): String? = prefs(ctx).getString("partnerUid", null)
    fun savePartner(ctx: Context, uid: String) = prefs(ctx).edit().putString("partnerUid", uid).apply()

    /** Partner's user id, from the phone's memory or else read once from Firestore. */
    fun withPartner(ctx: Context, myUid: String, done: (String?) -> Unit) {
        partnerUid(ctx)?.let { return done(it) }
        val pairId = pairId(ctx) ?: return done(null)
        db.collection("pairs").document(pairId).get().addOnCompleteListener { t ->
            @Suppress("UNCHECKED_CAST")
            val other = (t.result?.takeIf { t.isSuccessful }?.get("members") as? List<String>)?.firstOrNull { it != myUid }
            if (other != null) savePartner(ctx, other)
            done(other)
        }
    }

    fun unpair(ctx: Context) = prefs(ctx).edit().clear().apply()

    /** Why the last sign-in failed, shown on screen. */
    var signInError: String? = null

    /** Gives the Firebase user id of this phone, signing in anonymously the first time. */
    fun withUser(done: (String?) -> Unit) {
        val auth = FirebaseAuth.getInstance()
        auth.currentUser?.let { return done(it.uid) }
        auth.signInAnonymously().addOnCompleteListener {
            // it.result throws if sign-in failed, so check first.
            signInError = it.exception?.message
            done(if (it.isSuccessful) it.result.user?.uid else null)
        }
    }

    fun createCode(ctx: Context, done: (String?) -> Unit) = withUser { uid ->
        if (uid == null) return@withUser done("Could not sign in: $signInError")
        val code = "%06d".format(SecureRandom().nextInt(1_000_000))
        val pair = db.collection("pairs").document()
        pair.set(mapOf("members" to listOf(uid)))
            .continueWithTask {
                db.collection("codes").document(code)
                    .set(mapOf("owner" to uid, "pairId" to pair.id, "created" to FieldValue.serverTimestamp()))
            }
            .addOnSuccessListener {
                prefs(ctx).edit().putString("pairId", pair.id).putString("code", code).apply()
                done(null)
            }
            .addOnFailureListener { done("Could not create a code: ${it.message}") }
    }

    fun join(ctx: Context, code: String, done: (String?) -> Unit) = withUser { uid ->
        if (uid == null) return@withUser done("Could not sign in: $signInError")
        db.collection("codes").document(code).get()
            .addOnSuccessListener { snap ->
                val pairId = snap.getString("pairId") ?: return@addOnSuccessListener done("No such code. Check the 6 digits.")
                db.collection("pairs").document(pairId).update("members", FieldValue.arrayUnion(uid))
                    .addOnSuccessListener {
                        prefs(ctx).edit().putString("pairId", pairId).remove("code").apply()
                        done(null)
                    }
                    .addOnFailureListener { done("Could not join: ${it.message}") }
            }
            .addOnFailureListener { done("Could not read the code: ${it.message}") }
    }

    /** Called by phone A once the partner has joined: the code is no longer needed. */
    fun forgetCode(ctx: Context) {
        val code = code(ctx) ?: return
        db.collection("codes").document(code).delete()
        prefs(ctx).edit().remove("code").apply()
    }
}
