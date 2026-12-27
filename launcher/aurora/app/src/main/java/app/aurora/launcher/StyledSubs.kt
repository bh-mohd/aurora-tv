package app.aurora.launcher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Handler
import android.os.HandlerThread
import android.system.Os
import android.view.View
import io.github.peerless2012.ass.Ass
import io.github.peerless2012.ass.AssFrame
import io.github.peerless2012.ass.AssRender
import io.github.peerless2012.ass.AssTexType
import io.github.peerless2012.ass.AssTrack
import java.io.File

/**
 * Draws .ass subtitles the way their makers designed them, but with smaller speech (`Subs.smallerSpeech`): signs in the place and style of the original, coloured
 * and moving song lines. libass (the engine VLC uses) works out each picture on its own thread; this view, laid
 * exactly over the film, draws the pieces. Fonts come from the TV and from a "Fonts" folder inside Movies.
 */
class StyledSubs(c: Context) : View(c) {

    /** The engine is slow to start (it looks through every font), so one is kept for the life of the app. */
    private companion object {
        val thread = HandlerThread("styled-subs").apply { start() }
        val worker = Handler(thread.looper)
        var ass: Ass? = null
        var render: AssRender? = null

        fun engine(c: Context): AssRender {
            render?.let { return it }
            // where the font list is remembered, and where extra fonts are looked for (<here>/fonts)
            Os.setenv("XDG_CACHE_HOME", File(c.cacheDir, "fontlist").apply { mkdirs() }.path, true)
            Scanner.volumes(c).firstOrNull()?.let { Os.setenv("XDG_DATA_HOME", File(it, "Movies").path, true) }
            val a = Ass().also { ass = it }
            return a.createRender().also { it.setCacheLimit(4000, 48); render = it }
        }
    }

    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var frame: AssFrame? = null
    private var turn = 0              // counts opened files; answers for an older one are dropped
    private var busy = false
    private var lastMs = -1L
    private var track: AssTrack? = null   // used on the engine's thread only
    @Volatile private var frameW = 0
    @Volatile private var frameH = 0

    /** Ready to draw: plain subtitles can be hidden. */
    var active = false
        private set

    // how long pictures take, for the log
    @Volatile private var count = 0
    @Volatile private var drawn = 0
    @Volatile private var sum = 0L
    @Volatile private var worst = 0L

    /** Loads a subtitle file, with speech at most [speech] of the screen's height. [done] says whether it can be shown; until then keep showing the plain text. */
    fun open(file: File, videoW: Int, videoH: Int, speech: Float, done: (Boolean, String) -> Unit) {
        close()
        val my = turn
        worker.post {
            val t0 = System.currentTimeMillis()
            val problem = runCatching {
                val r = engine(context.applicationContext)
                val t1 = System.currentTimeMillis()
                val (text, note) = Subs.smallerSpeech(Subs.text(file) ?: error("unreadable"), speech)
                val t = ass!!.createTrack()
                t.readBuffer(text.toByteArray(Charsets.UTF_8))
                track = t
                r.setTrack(t)
                if (videoW > 0 && videoH > 0) r.setStorageSize(videoW, videoH)
                frameW = 0
                "engine ${t1 - t0} ms, file ${System.currentTimeMillis() - t1} ms, $note"
            }
            post {
                if (my != turn) return@post
                active = problem.isSuccess
                done(active, problem.getOrElse { "failed: $it" })
            }
        }
    }

    fun close() {
        turn++
        active = false
        lastMs = -1L
        frame = null
        invalidate()
        worker.post {
            render?.setTrack(null)
            track?.release()
            track = null
        }
    }

    /** Asks for the picture at [ms]; skipped while the one before is still being made. */
    fun show(ms: Long) {
        val w = width
        val h = height
        if (!active || busy || w == 0 || h == 0 || (ms == lastMs && w == frameW && h == frameH)) return
        busy = true
        lastMs = ms
        val my = turn
        worker.post {
            val r = render
            val t0 = System.nanoTime()
            val f = if (r == null || track == null) null else runCatching {
                if (w != frameW || h != frameH) { r.setFrameSize(w, h); frameW = w; frameH = h }
                r.renderFrame(ms, AssTexType.BITMAP_ALPHA)
            }.getOrNull()
            val us = (System.nanoTime() - t0) / 1000
            count++
            sum += us
            if (us > worst) worst = us
            val same = f != null && f.changed == 0
            if (!same) f?.images?.forEach { it.bitmap?.prepareToDraw() }
            post {
                busy = false
                if (my != turn || same || (f == null && frame == null)) return@post
                frame = f
                drawn++
                invalidate()
            }
        }
    }

    /** "n pictures, average, worst" since the last call. */
    fun stats(): String? {
        if (count == 0) return null
        return "styled subtitles: $count looked up, $drawn drawn, average ${sum / count / 1000.0} ms, worst ${worst / 1000} ms, pieces ${frame?.images?.size ?: 0}"
            .also { count = 0; drawn = 0; sum = 0; worst = 0 }
    }

    override fun onDraw(canvas: Canvas) {
        val images = frame?.images ?: return
        val fit = frameW > 0 && (frameW != width || frameH != height)
        if (fit) { canvas.save(); canvas.scale(width / frameW.toFloat(), height / frameH.toFloat()) }
        for (i in images) {
            val b = i.bitmap ?: continue
            // the engine gives RRGGBB and how see-through it is; Android wants how solid it is, then RRGGBB
            paint.color = ((255 - (i.color and 0xFF)) shl 24) or (i.color ushr 8)
            canvas.drawBitmap(b, i.x.toFloat(), i.y.toFloat(), paint)
        }
        if (fit) canvas.restore()
    }
}
