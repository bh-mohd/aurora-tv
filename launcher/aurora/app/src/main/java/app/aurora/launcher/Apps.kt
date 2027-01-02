package app.aurora.launcher

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import kotlin.math.abs

/**
 * Opens YouTube and Prime Video.
 *
 * Turning the TV off only puts it to sleep, with the open app still in memory. Prime Video can come back from that with
 * nothing but a black screen, and opening it again only brings the same stuck copy to the front. So the first time it is
 * opened after the TV was off, the old copy is closed first. Nothing of it is deleted: it stays signed in.
 */
object Apps {
    const val YOUTUBE = "com.google.android.youtube.tv"
    const val PRIME = "com.amazon.amazonvideo.livingroom"

    /** Aurora's Home is what you see, so no other app is in front. */
    @Volatile var homeInFront = false

    private val handler = Handler(Looper.getMainLooper())
    private var closing = false

    fun open(c: Context, pkg: String) {
        if (closing) return   // pressed again while the old copy is being closed
        val app = c.applicationContext
        val i = app.packageManager.getLeanbackLaunchIntentForPackage(pkg) ?: app.packageManager.getLaunchIntentForPackage(pkg) ?: return
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (pkg != PRIME || !sleptSince(app, pkg)) { start(app, i); return }
        i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK)
        val fresh = Runnable {
            closing = false
            // closes it only when it is not in front; the system refuses otherwise
            runCatching { app.getSystemService(ActivityManager::class.java).killBackgroundProcesses(pkg) }
            start(app, i)
        }
        if (homeInFront) { fresh.run(); return }
        closing = true
        // the remote's button, perhaps pressed on the black screen itself: Home first, so that it can be closed
        start(app, Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        handler.postDelayed(fresh, 1500)
    }

    private fun start(c: Context, i: Intent) { runCatching { c.startActivity(i) } }

    /** Has the TV been off since this app was last opened from here? The first clock counts that time, the second does not. */
    private fun sleptSince(c: Context, pkg: String): Boolean {
        val asleep = SystemClock.elapsedRealtime() - SystemClock.uptimeMillis()
        val p = c.getSharedPreferences("apps", Context.MODE_PRIVATE)
        val before = p.getLong("asleep:$pkg", -1L)
        p.edit().putLong("asleep:$pkg", asleep).apply()
        return before < 0 || abs(asleep - before) > 1000
    }
}
