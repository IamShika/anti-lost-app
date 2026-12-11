package app.antilost

import android.content.Context

/**
 * Test speed, for trying the app without waiting. 5x = checks every 3 min, "still there?" after
 * 7 min, etc. Shared by both phones through the pair document (field "speed"), cached here.
 * The 60 s "Leave it behind?" window is never sped up, so there is still time to tap.
 */
object Speed {
    val CHOICES = listOf(1, 3, 5, 10)

    fun factor(ctx: Context) = ctx.getSharedPreferences("speed", Context.MODE_PRIVATE).getInt("factor", 1)

    /** Remember the shared value; reschedule the heartbeat if it changed. */
    fun save(ctx: Context, factor: Int) {
        if (factor == factor(ctx) || factor !in CHOICES) return
        ctx.getSharedPreferences("speed", Context.MODE_PRIVATE).edit().putInt("factor", factor).apply()
        Heartbeat.scheduleNext(ctx)
    }

    fun ms(ctx: Context, normal: Long) = normal / factor(ctx)
}
