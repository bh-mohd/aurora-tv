package app.aurora.launcher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.View

/** Thin glass seek bar. Focused: thicker with a knob; Left/Right jump back and forward, faster when held. */
class SeekBarView(c: Context, a: AttributeSet?) : View(c, a) {
    var duration = 0L
    var position = 0L
    var buffered = 0L
    var onSeek: ((deltaMs: Long) -> Unit)? = null
    var onCenter: (() -> Unit)? = null

    private val d = resources.displayMetrics.density
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x40FFFFFF }
    private val buf = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x59FFFFFF }
    private val prog = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
    private val knob = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt(); setShadowLayer(8 * d, 0f, 0f, 0x80000000.toInt()) }
    private val r = RectF()

    init {
        isFocusable = true
        setLayerType(LAYER_TYPE_SOFTWARE, null)   // for the knob's soft shadow (tiny view, cheap)
    }

    override fun onDraw(c: Canvas) {
        val h = (if (isFocused) 6f else 4f) * d
        val cy = height / 2f
        val w = width.toFloat()
        fun bar(to: Float, p: Paint) { r.set(0f, cy - h / 2, to, cy + h / 2); c.drawRoundRect(r, h / 2, h / 2, p) }
        bar(w, track)
        if (duration > 0) {
            bar(w * (buffered.coerceAtMost(duration).toFloat() / duration), buf)
            val x = w * (position.coerceIn(0, duration).toFloat() / duration)
            bar(x, prog)
            if (isFocused) c.drawCircle(x.coerceIn(8 * d, w - 8 * d), cy, 8 * d, knob)
        }
    }

    override fun onFocusChanged(gain: Boolean, dir: Int, prev: Rect?) {
        super.onFocusChanged(gain, dir, prev)
        invalidate()
    }

    override fun onKeyDown(code: Int, e: KeyEvent): Boolean {
        val step = when {
            e.repeatCount < 4 -> 10_000L
            e.repeatCount < 12 -> 30_000L
            else -> 60_000L
        }
        return when (code) {
            KeyEvent.KEYCODE_DPAD_LEFT -> { onSeek?.invoke(-step); true }
            KeyEvent.KEYCODE_DPAD_RIGHT -> { onSeek?.invoke(step); true }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> { onCenter?.invoke(); true }
            else -> super.onKeyDown(code, e)
        }
    }
}
