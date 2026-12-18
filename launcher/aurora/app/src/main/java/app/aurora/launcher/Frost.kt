package app.aurora.launcher

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.View
import java.lang.ref.WeakReference

/**
 * Frosted glass on Android 11, which has no live blur: we keep a small blurred copy of the current backdrop
 * and every glass element paints the patch that sits behind it, then its glass tint and rim on top.
 */
object Frost {
    @Volatile var bitmap: Bitmap? = null
        private set
    private val users = ArrayList<WeakReference<FrostDrawable>>()

    /** Make the blurred copy from a full-screen backdrop picture. */
    fun set(src: Bitmap) {
        bitmap = blur(src)
        main.post { refresh() }
    }
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    fun refresh() {
        synchronized(users) {
            users.removeAll { it.get() == null }
            users.forEach { it.get()?.invalidateSelf() }
        }
    }

    internal fun track(d: FrostDrawable) = synchronized(users) { users += WeakReference(d) }

    private fun blur(src: Bitmap): Bitmap {
        val w = 128; val h = 72
        val small = Bitmap.createScaledBitmap(src.copy(Bitmap.Config.ARGB_8888, false), w, h, true)
        val px = IntArray(w * h)
        small.getPixels(px, 0, w, 0, 0, w, h)
        repeat(3) { boxBlur(px, w, h, 3) }   // three box passes look like a smooth gaussian blur
        // a touch brighter and richer, like frosted glass catching light
        for (i in px.indices) {
            val p = px[i]
            var r = (p shr 16) and 255; var g = (p shr 8) and 255; var b = p and 255
            val l = (r + g + b) / 3
            r = (l + (r - l) * 1.25f + 10).toInt().coerceIn(0, 255)
            g = (l + (g - l) * 1.25f + 10).toInt().coerceIn(0, 255)
            b = (l + (b - l) * 1.25f + 10).toInt().coerceIn(0, 255)
            px[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        small.setPixels(px, 0, w, 0, 0, w, h)
        return small
    }

    private fun boxBlur(px: IntArray, w: Int, h: Int, r: Int) {
        val tmp = IntArray(px.size)
        for (pass in 0..1) {
            val (src, dst) = if (pass == 0) px to tmp else tmp to px
            val len = if (pass == 0) w else h
            val lines = if (pass == 0) h else w
            for (line in 0 until lines) {
                for (i in 0 until len) {
                    var rs = 0; var gs = 0; var bs = 0; var n = 0
                    for (k in -r..r) {
                        val j = (i + k).coerceIn(0, len - 1)
                        val p = if (pass == 0) src[line * w + j] else src[j * w + line]
                        rs += (p shr 16) and 255; gs += (p shr 8) and 255; bs += p and 255; n++
                    }
                    val out = (0xFF shl 24) or ((rs / n) shl 16) or ((gs / n) shl 8) or (bs / n)
                    if (pass == 0) dst[line * w + i] = out else dst[i * w + line] = out
                }
            }
        }
    }
}

/** Background for a glass element: the blurred backdrop behind it, clipped to its shape, then [overlay]. */
class FrostDrawable(private val view: View, private val radius: Float, private val overlay: Drawable) : Drawable() {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val rect = RectF()
    private val src = Rect()
    private val loc = IntArray(2)

    init { Frost.track(this); overlay.callback = null }

    override fun draw(c: Canvas) {
        val b = Frost.bitmap
        val bw = bounds.width(); val bh = bounds.height()
        if (b != null && bw > 0 && bh > 0) {
            view.getLocationOnScreen(loc)
            var scale = 1f
            var v: View? = view
            while (v != null) { scale *= v.scaleX; v = v.parent as? View }
            val root = view.rootView
            if (root.width > 0 && root.height > 0) {
                val sx = b.width.toFloat() / root.width
                val sy = b.height.toFloat() / root.height
                src.set((loc[0] * sx).toInt(), (loc[1] * sy).toInt(),
                    ((loc[0] + bw * scale) * sx).toInt().coerceAtLeast((loc[0] * sx).toInt() + 1),
                    ((loc[1] + bh * scale) * sy).toInt().coerceAtLeast((loc[1] * sy).toInt() + 1))
                rect.set(bounds)
                val r = radius.coerceAtMost(bh / 2f)
                path.reset(); path.addRoundRect(rect, r, r, Path.Direction.CW)
                c.save(); c.clipPath(path)
                c.drawBitmap(b, src, bounds, paint)
                c.restore()
            }
        }
        overlay.bounds = bounds
        overlay.draw(c)
    }

    // the glass shape needs its size before the first draw, or the card's rounded clip (outline) is empty
    override fun onBoundsChange(b: Rect) { overlay.bounds = b }
    override fun isStateful() = overlay.isStateful
    override fun onStateChange(state: IntArray): Boolean {
        val changed = overlay.setState(state)
        if (changed) invalidateSelf()
        return changed
    }
    override fun getOutline(outline: android.graphics.Outline) = overlay.getOutline(outline)
    override fun setAlpha(a: Int) { overlay.alpha = a }
    override fun setColorFilter(cf: ColorFilter?) { overlay.colorFilter = cf }
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/** Give this view frosted glass behind its glass drawable. */
fun View.frost(overlay: Drawable, radiusDp: Float = 100f) {
    background = FrostDrawable(this, radiusDp * resources.displayMetrics.density, overlay)
}
