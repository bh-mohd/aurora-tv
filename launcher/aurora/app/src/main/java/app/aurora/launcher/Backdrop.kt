package app.aurora.launcher

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import coil.size.Size
import coil.transform.Transformation

/**
 * Bakes the dark gradients and the colour tint into the backdrop picture once, off the main thread.
 * The TV then draws one full-screen layer instead of six, which keeps animations smooth on its weak GPU.
 */
object Backdrop {
    const val W = 1280
    const val H = 720
    private const val INK = 0x05060C

    fun compose(src: Bitmap?, accent: Int): Bitmap {
        val out = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawColor(0xFF000000.toInt() or INK)
        if (src != null) {
            // centre-crop the picture to 16:9
            val sr = src.width.toFloat() / src.height
            val r = W.toFloat() / H
            val crop = if (sr > r) {
                val w = (src.height * r).toInt(); Rect((src.width - w) / 2, 0, (src.width + w) / 2, src.height)
            } else {
                val h = (src.width / r).toInt(); Rect(0, (src.height - h) / 2, src.width, (src.height + h) / 2)
            }
            c.drawBitmap(src, crop, Rect(0, 0, W, H), Paint(Paint.FILTER_BITMAP_FLAG))
        } else {
            // no picture yet: a soft colour field from the title's accent
            val p = Paint()
            p.shader = LinearGradient(0f, 0f, W.toFloat(), H.toFloat(), withAlpha(accent, 0xB0), 0xFF000000.toInt() or INK, Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, W.toFloat(), H.toFloat(), p)
        }
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val ink = { a: Int -> (a shl 24) or INK }
        // left: text side stays dark
        p.shader = LinearGradient(0f, 0f, W.toFloat(), 0f,
            intArrayOf(ink(0xF5), ink(0xC8), ink(0x40), ink(0x1A), ink(0x70)),
            floatArrayOf(0f, 0.3f, 0.62f, 0.8f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, W.toFloat(), H.toFloat(), p)
        // bottom: rows sit on solid dark
        p.shader = LinearGradient(0f, 0f, 0f, H.toFloat(),
            intArrayOf(ink(0x00), ink(0x00), ink(0xD0), ink(0xFF)),
            floatArrayOf(0f, 0.38f, 0.66f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, W.toFloat(), H.toFloat(), p)
        // top: status chips stay readable
        p.shader = LinearGradient(0f, 0f, 0f, H * 0.18f, ink(0x8C), ink(0x00), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, W.toFloat(), H * 0.18f, p)
        // colour tint glowing from the bottom-left corner
        p.shader = RadialGradient(0f, H.toFloat(), W * 0.62f, withAlpha(accent, 0x48), withAlpha(accent, 0), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, W.toFloat(), H.toFloat(), p)
        return out
    }

    /** Dark logos (black lettering) would vanish on the dark backdrop. */
    fun readableLogo(b: Bitmap): Boolean {
        val s = Bitmap.createScaledBitmap(b, 64, 16, true)
        var lum = 0.0
        var n = 0
        for (y in 0 until s.height) for (x in 0 until s.width) {
            val p = s.getPixel(x, y)
            if ((p ushr 24) > 128) {
                lum += 0.299 * ((p shr 16) and 255) + 0.587 * ((p shr 8) and 255) + 0.114 * (p and 255)
                n++
            }
        }
        if (s !== b) s.recycle()
        return n > 20 && lum / n > 90
    }

    class Shade(private val accent: Int) : Transformation {
        override val cacheKey = "shade-v1-$accent"
        override suspend fun transform(input: Bitmap, size: Size): Bitmap = compose(input, accent)
    }
}
