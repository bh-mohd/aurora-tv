package app.aurora.launcher

import android.graphics.drawable.BitmapDrawable
import android.os.Bundle
import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.text.style.ForegroundColorSpan
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A show's seasons as poster tabs, and its episodes as spoiler-free cards with progress and "Up next". */
class EpisodesActivity : ComponentActivity() {

    private lateinit var show: Show
    private lateinit var seasonsRv: RecyclerView
    private lateinit var episodesRv: RecyclerView
    private lateinit var seasonInfo: TextView
    private lateinit var seasonAdapter: SeasonAdapter
    private var current = -1
    private var seasonJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val key = intent.getStringExtra("show")
        show = Current.library?.shows?.find { it.key == key } ?: return finish()
        setContentView(R.layout.activity_episodes)
        seasonsRv = findViewById(R.id.seasons)
        episodesRv = findViewById(R.id.episodes)
        seasonInfo = findViewById(R.id.seasonInfo)
        val art = Art.info(show.key)
        val accent = Palette.accent(show.key)

        // title: logo art when readable, text otherwise
        val titleV = findViewById<TextView>(R.id.title)
        val logoV = findViewById<ImageView>(R.id.logo)
        titleV.text = show.title
        art?.logo?.let { url ->
            logoV.load(url) {
                size(1000, 200)
                allowHardware(false)
                listener(onSuccess = { _, r ->
                    val ok = (r.drawable as? BitmapDrawable)?.bitmap?.let { Backdrop.readableLogo(it) } == true
                    logoV.visibility = if (ok) View.VISIBLE else View.GONE
                    titleV.visibility = if (ok) View.INVISIBLE else View.VISIBLE
                })
            }
        }
        val meta = ArrayList<CharSequence>()
        art?.year?.let { meta += it.toString() }
        meta += "${show.seasons} season${if (show.seasons > 1) "s" else ""}"
        art?.genre?.let { meta += it }
        art?.rating?.let { meta += SpannableString("★ %.1f".format(it)).apply { setSpan(ForegroundColorSpan(0xFFFFC94D.toInt()), 0, 1, 0) } }
        findViewById<TextView>(R.id.meta).text =
            SpannableStringBuilder().apply { meta.forEachIndexed { i, p -> if (i > 0) append("   ·   "); append(p) } }

        // backdrop with the gradients baked in (one layer, cheap to draw)
        val bg = findViewById<ImageView>(R.id.bg)
        if (art?.backdrop != null) bg.load(art.backdrop) {
            size(Backdrop.W, Backdrop.H); transformations(Backdrop.Shade(accent)); allowHardware(false)
            listener(onSuccess = { _, r -> (r.drawable as? BitmapDrawable)?.bitmap?.let { b -> lifecycleScope.launch(Dispatchers.Default) { Frost.set(b) } } })
        } else Backdrop.compose(null, accent).also { bg.setImageBitmap(it); Frost.set(it) }

        val seasons = show.episodes.map { it.season }.distinct().sortedBy { if (it == 0) Int.MAX_VALUE else it }   // specials last
        seasonAdapter = SeasonAdapter(seasons)
        seasonsRv.layoutManager = LinearLayoutManager(this, RecyclerView.HORIZONTAL, false)
        seasonsRv.adapter = seasonAdapter
        seasonsRv.itemAnimator = null
        episodesRv.layoutManager = LinearLayoutManager(this, RecyclerView.HORIZONTAL, false)
        episodesRv.itemAnimator = null

        val next = nextUp(this, show)
        showSeason(next.season, focus = next)

        // season cards wear the show's other posters (no spoilers): one look-up per show, then kept on disk
        lifecycleScope.launch {
            val map = withContext(Dispatchers.IO) { Art.seasonPosters(this@EpisodesActivity, show.key, seasons) }
            if (!map.isNullOrEmpty()) {
                seasonAdapter.posters = map
                seasonAdapter.notifyItemRangeChanged(0, seasonAdapter.itemCount)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // progress may have changed while a video played
        (episodesRv.adapter as? EpisodeAdapter)?.let { it.upNext = nextUp(this, show); it.notifyItemRangeChanged(0, it.itemCount) }
    }

    private fun seasonName(s: Int) = if (s == 0) "Specials" else "Season $s"

    private fun showSeason(s: Int, focus: Episode? = null) {
        if (s != current) {
            current = s
            seasonAdapter.selected = s
            seasonAdapter.notifyItemRangeChanged(0, seasonAdapter.itemCount)
            val eps = show.episodes.filter { it.season == s }
            seasonInfo.text = "${seasonName(s)}  ·  ${eps.size} episode${if (eps.size > 1) "s" else ""}"
            val adapter = EpisodeAdapter(eps)
            episodesRv.adapter = adapter
            seasonJob?.cancel()
            seasonJob = lifecycleScope.launch {
                val info = withContext(Dispatchers.IO) { Art.season(this@EpisodesActivity, show.key, s) }
                if (info != null && current == s) {
                    adapter.meta = info.associateBy { it.number }
                    adapter.notifyItemRangeChanged(0, adapter.itemCount)
                }
            }
        }
        if (focus != null) {
            val list = (episodesRv.adapter as EpisodeAdapter).eps
            val idx = list.indexOf(focus).coerceAtLeast(0)
            episodesRv.scrollToPosition(idx)
            episodesRv.post { episodesRv.layoutManager?.findViewByPosition(idx)?.requestFocus() }
        }
    }

    private fun edgeKeys(v: View, pos: () -> Int, count: () -> Int) {
        v.setOnKeyListener { _, code, e ->
            e.action == KeyEvent.ACTION_DOWN &&
                ((code == KeyEvent.KEYCODE_DPAD_RIGHT && pos() == count() - 1) || (code == KeyEvent.KEYCODE_DPAD_LEFT && pos() == 0))
        }
    }

    // ---------- seasons ----------

    inner class SeasonAdapter(private val seasons: List<Int>) : RecyclerView.Adapter<SeasonAdapter.VH>() {
        var selected = -1
        /** Season number to one of the show's alternative posters, once TMDB has answered (empty without a key). */
        var posters: Map<Int, String> = emptyMap()
        private val accent = Palette.accent(show.key)

        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val art: View = v.findViewById(R.id.art)
            val img: ImageView = v.findViewById(R.id.img)
            val num: TextView = v.findViewById(R.id.num)
            val name: TextView = v.findViewById(R.id.name)
        }

        override fun getItemCount() = seasons.size

        override fun onCreateViewHolder(p: ViewGroup, t: Int): VH {
            val v = LayoutInflater.from(p.context).inflate(R.layout.item_season, p, false)
            val h = VH(v)
            // until a poster arrives (or when there is none): the season number on glass tinted with the show's colour
            val r = dp(10f).toFloat()
            val tint = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR, intArrayOf(withAlpha(accent, 0x4D), 0x0DFFFFFF),
            ).apply { cornerRadius = r }
            val rim = android.graphics.drawable.GradientDrawable().apply { cornerRadius = r; setStroke(dp(1f), 0x47FFFFFF) }
            h.art.background = FrostDrawable(h.art, r, android.graphics.drawable.LayerDrawable(arrayOf(tint, rim)))
            h.art.clipToOutline = true
            return h
        }

        override fun onBindViewHolder(h: VH, pos: Int) {
            val s = seasons[pos]
            val v = h.itemView
            h.name.text = seasonName(s)
            h.num.text = if (s == 0) "SP" else s.toString()
            v.isSelected = s == selected
            h.name.setTextColor(if (s == selected) 0xFFFFFFFF.toInt() else getColor(R.color.text_faint))

            val url = posters[s]
            if (url == null) {
                h.img.dispose()
                h.img.tag = null
                h.img.setImageDrawable(null)
                h.num.visibility = View.VISIBLE
            } else if (h.img.tag != url || h.img.drawable == null) {
                h.img.tag = url
                h.num.visibility = View.VISIBLE
                h.img.load(url) {
                    crossfade(220)
                    listener(onSuccess = { _, _ -> h.num.visibility = View.INVISIBLE })
                }
            }

            v.scaleX = if (v.isFocused) 1.08f else 1f
            v.scaleY = v.scaleX
            v.setOnFocusChangeListener { view, has ->
                val sc = if (has) 1.08f else 1f
                view.animate().scaleX(sc).scaleY(sc).setDuration(230).setInterpolator(EASE).start()
                view.elevation = if (has) 1f else 0f
                if (has) showSeason(s)
            }
            // a poster gives something away? Holding OK puts another one there
            v.setOnLongClickListener {
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) { Art.nextSeasonPoster(this@EpisodesActivity, show.key, seasons, s) }?.let {
                        posters = it
                        notifyItemChanged(h.bindingAdapterPosition)
                    }
                }
                true
            }
            v.setOnClickListener { showSeason(s); episodesRv.post { episodesRv.getChildAt(0)?.requestFocus() } }
            edgeKeys(v, { h.bindingAdapterPosition }, { itemCount })
        }
    }

    // ---------- episodes ----------

    inner class EpisodeAdapter(val eps: List<Episode>) : RecyclerView.Adapter<EpisodeAdapter.VH>() {
        var meta: Map<Int, Art.Ep> = emptyMap()
        var upNext = nextUp(this@EpisodesActivity, show)
        private val accent = Palette.accent(show.key)

        init { setHasStableIds(true) }

        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val num: TextView = v.findViewById(R.id.num)
            val title: TextView = v.findViewById(R.id.title)
            val sub: TextView = v.findViewById(R.id.sub)
            val badge: TextView = v.findViewById(R.id.badge)
            val prog: ProgressBar = v.findViewById(R.id.prog)
            val sheen: View = v.findViewById(R.id.sheen)
        }

        override fun getItemCount() = eps.size
        override fun getItemId(p: Int) = eps[p].file.path.hashCode().toLong()

        override fun onCreateViewHolder(p: ViewGroup, t: Int): VH {
            val v = LayoutInflater.from(p.context).inflate(R.layout.card_episode, p, false)
            v.clipToOutline = true
            return VH(v)
        }

        override fun onBindViewHolder(h: VH, pos: Int) {
            val e = eps[pos]
            val m = if (e.counted) meta[e.number] else null
            val p = Progress.get(this@EpisodesActivity, e.file.path)
            h.num.text = "%02d".format(e.number)
            h.title.text = m?.name ?: e.title ?: "Episode ${e.number}"
            val parts = ArrayList<String>()
            if (e.last > e.number) parts += "Episodes ${e.number}–${e.last}"
            if ((m?.runtime ?: 0) > 0) parts += "${m!!.runtime} min"
            when {
                p != null && p.frac >= Watch.DONE -> parts += "Watched"
                p != null && p.frac >= Watch.STARTED -> parts += minutesLeft(p)
            }
            h.sub.text = parts.joinToString("  ·  ")
            val watched = p != null && p.frac >= Watch.DONE
            h.badge.visibility = if (watched || e == upNext) View.VISIBLE else View.GONE
            h.badge.text = if (watched) "✓" else "Up next"
            h.prog.visibility = if (p != null && p.frac in Watch.STARTED..Watch.DONE) View.VISIBLE else View.GONE
            h.prog.progress = ((p?.frac ?: 0f) * 1000).toInt()
            // no scene pictures (spoilers): the show's colour tints the glass instead
            val tint = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                intArrayOf(withAlpha(accent, if (watched) 0x1A else 0x40), 0x08FFFFFF),
            ).apply { cornerRadius = dp(15f).toFloat() }
            h.itemView.background = FrostDrawable(h.itemView, dp(15f).toFloat(), android.graphics.drawable.LayerDrawable(arrayOf(tint, getDrawable(R.drawable.glass_card))))
            h.num.alpha = if (watched) 0.38f else 1f
            h.title.alpha = if (watched) 0.6f else 1f

            val v = h.itemView
            v.clipToOutline = true
            v.scaleX = if (v.isFocused) 1.08f else 1f
            v.scaleY = v.scaleX
            v.setOnFocusChangeListener { view, has ->
                val sc = if (has) 1.08f else 1f
                view.animate().scaleX(sc).scaleY(sc).setDuration(230).setInterpolator(EASE).start()
                view.elevation = if (has) 1f else 0f
                if (has) {
                    h.sheen.animate().cancel()
                    h.sheen.translationX = -h.sheen.width * 1.6f
                    h.sheen.visibility = View.VISIBLE
                    h.sheen.animate().translationX(view.width + h.sheen.width.toFloat()).setStartDelay(60).setDuration(850)
                        .setInterpolator(EASE).withEndAction { h.sheen.visibility = View.INVISIBLE }.start()
                }
            }
            v.setOnClickListener { PlayerActivity.playEpisode(this@EpisodesActivity, e) }
            edgeKeys(v, { h.bindingAdapterPosition }, { itemCount })
        }
    }
}

/** First episode not watched to the end (or the first one if all are). */
fun nextUp(c: android.content.Context, s: Show): Episode {
    for (e in s.episodes) {
        val p = Progress.get(c, e.file.path)
        if (p == null || p.frac < Watch.DONE) return e
    }
    return s.episodes.first()
}
