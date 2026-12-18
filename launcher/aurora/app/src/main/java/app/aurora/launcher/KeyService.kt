package app.aurora.launcher

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent

/** What the TCL remote's gear, YouTube and Netflix buttons should do now that Google TV's Home is off. */
object RemoteKeys {
    // the TV may know these by name; the remote's scan codes (from mtkinp.kl) are the fallback
    private fun named(n: String) = KeyEvent.keyCodeFromString("KEYCODE_$n").takeIf { it != KeyEvent.KEYCODE_UNKNOWN && it > 0 }
    private val gear = named("TCL_SET")
    private val youtube = named("TCL_YOUTUBE")
    private val netflix = named("TCL_NETFLIX")

    private fun hit(e: KeyEvent, code: Int?, scan: Int) = (code != null && e.keyCode == code) || e.scanCode == scan

    /** The action for this button, or null if it is not one of ours. */
    fun action(c: Context, e: KeyEvent): (() -> Unit)? = when {
        hit(e, gear, 561) -> { { open(c, Intent(Settings.ACTION_SETTINGS)) } }
        hit(e, youtube, 569) -> { { app(c, "com.google.android.youtube.tv") } }
        hit(e, netflix, 566) -> { { app(c, "com.amazon.amazonvideo.livingroom") } }   // Netflix is gone; its button opens Prime Video
        else -> null
    }

    private fun app(c: Context, pkg: String) {
        val i = c.packageManager.getLeanbackLaunchIntentForPackage(pkg) ?: c.packageManager.getLaunchIntentForPackage(pkg) ?: return
        open(c, i)
    }

    private fun open(c: Context, i: Intent) {
        runCatching { c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
}

/**
 * Catches those three buttons everywhere, not only on Aurora's screens.
 * It reads no screen content and ignores every other button.
 */
class KeyService : AccessibilityService() {
    override fun onKeyEvent(event: KeyEvent): Boolean {
        val action = RemoteKeys.action(this, event) ?: return false
        if (event.action == KeyEvent.ACTION_UP) action()
        return true   // swallow both press and release so nothing else reacts
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}
}
