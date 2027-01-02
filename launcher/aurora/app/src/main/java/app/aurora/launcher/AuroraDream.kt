package app.aurora.launcher

import android.graphics.drawable.BitmapDrawable
import android.service.dreams.DreamService
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import coil.load
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Aurora's screensaver: slow cross-fades through your Refract favorites and everything you rated,
 * with each title's logo, a small glass label and a big thin clock. Falls back to the SSD library.
 */
class AuroraDream : DreamService() {
    private var scope: CoroutineScope? = null
    private lateinit var a: ImageView
    private lateinit var b: ImageView
    private lateinit var info: View
    private lateinit var tag: TextView
    private lateinit var title: TextView
    private lateinit var logo: ImageView
    private lateinit var meta: TextView
    private lateinit var source: TextView
    private var front = true

    private data class Show(val art: Art.Slide, val reason: String, val key: String)

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isInteractive = false
        isFullscreen = true
        setContentView(R.layout.dream)
        a = findViewById(R.id.a); b = findViewById(R.id.b); info = findViewById(R.id.info)
        tag = findViewById(R.id.tag); title = findViewById(R.id.title); logo = findViewById(R.id.logo)
        meta = findViewById(R.id.meta); source = findViewById(R.id.source)
        tag.frost(getDrawable(R.drawable.glass_pill)!!)
    }

    override fun onDreamingStarted() {
        super.onDreamingStarted()
        val s = CoroutineScope(Dispatchers.Main + SupervisorJob())
        scope = s
        s.launch {
            val app = applicationContext
            // the list of titles first (fast), artwork fetched one slide at a time so the first appears right away
            val (picks, from) = withContext(Dispatchers.IO) {
                Art.load(app)
                val refract = Refract.picks(app)
                if (refract.isNotEmpty()) refract.map { Triple(it.tv, it.tmdbId, it.reason) } to "From your Refract ratings and favorites"
                else emptyList<Triple<Boolean, Int, String>>() to "From your SSD"
            }
            source.text = from
            val slides: suspend () -> List<suspend () -> Show?> = {
                if (picks.isNotEmpty()) picks.map { (tv, id, reason) -> suspend { withContext(Dispatchers.IO) { Art.slide(app, tv, id) }?.let { Show(it, reason, "$tv:$id") } } }
                else {
                    // no Refract backup yet: what's on the SSD
                    val lib = Current.library ?: withContext(Dispatchers.IO) { Scanner.cached(app) }
                    val keys = (lib?.shows?.map { it.key to it.title } ?: emptyList()) + (lib?.movies?.map { it.key to it.title } ?: emptyList())
                    keys.map { (k, t) -> suspend { Art.info(k)?.let { i -> i.backdrop?.let { bd -> Show(Art.Slide(t, i.year, i.genre, bd, i.logo), "On your SSD", k) } } } }
                }
            }
            val all = slides()
            if (all.isEmpty()) return@launch
            while (isActive) {
                var shown = 0
                for (next in all.shuffled()) {
                    if (!isActive) break
                    val show = next() ?: continue
                    show(show)
                    shown++
                    delay(40_000)   // each picture stays 40 s
                }
                if (shown == 0) delay(60_000)   // nothing has artwork (no internet yet): try again in a minute
            }
        }
    }

    private fun show(s: Show) {
        val next = if (front) b else a
        val prev = if (front) a else b
        next.load(s.art.backdrop) {
            size(Backdrop.W, Backdrop.H)
            transformations(Backdrop.Shade(Palette.accent(s.key)))
            allowHardware(false)
            listener(onSuccess = { _, r ->
                (r.drawable as? BitmapDrawable)?.bitmap?.let { bmp -> scope?.launch(Dispatchers.Default) { Frost.set(bmp) } }
                next.animate().alpha(1f).setDuration(1800).start()
                prev.animate().alpha(0f).setDuration(1800).start()
                front = !front
                info.animate().alpha(0f).setDuration(500).withEndAction {
                    tag.text = when { s.reason == "Favorite" -> "♥  Favorite"; s.reason.startsWith("You rated") -> "★  ${s.reason}"; else -> s.reason }
                    title.text = s.art.title
                    meta.text = listOfNotNull(s.art.year?.toString(), s.art.genre).joinToString("   ·   ")
                    title.visibility = View.VISIBLE
                    logo.visibility = View.GONE
                    s.art.logo?.let { url ->
                        logo.load(url) {
                            size(1000, 220)
                            allowHardware(false)
                            listener(onSuccess = { _, lr ->
                                val ok = (lr.drawable as? BitmapDrawable)?.bitmap?.let { Backdrop.readableLogo(it) } == true
                                logo.visibility = if (ok) View.VISIBLE else View.GONE
                                title.visibility = if (ok) View.INVISIBLE else View.VISIBLE
                            })
                        }
                    }
                    info.animate().alpha(1f).setDuration(900).start()
                }.start()
            })
        }
    }

    override fun onDreamingStopped() {
        scope?.cancel()
        scope = null
        super.onDreamingStopped()
    }
}
