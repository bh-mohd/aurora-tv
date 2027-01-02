package app.aurora.launcher

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings

/** Opens YouTube and Prime Video. */
object Apps {
    const val YOUTUBE = "com.google.android.youtube.tv"
    const val PRIME = "com.amazon.amazonvideo.livingroom"

    fun open(c: Context, pkg: String) {
        val i = c.packageManager.getLeanbackLaunchIntentForPackage(pkg) ?: c.packageManager.getLaunchIntentForPackage(pkg) ?: return
        start(c, i)
    }

    /**
     * The TV's own page for this app, with "Force stop" on it.
     * Turning the TV off only puts it to sleep, and Prime Video can come back from that as a black screen; opening it again shows
     * the same stuck copy. Force stop ends it and keeps the sign-in. This TV does not let Aurora do that itself (tried: the call
     * killBackgroundProcesses is refused, and a fresh window keeps the same running engine), so Aurora brings you to the button.
     */
    fun page(c: Context, pkg: String) = start(c, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg")))

    private fun start(c: Context, i: Intent) { runCatching { c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
}
