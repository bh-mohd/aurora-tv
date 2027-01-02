package app.aurora.launcher

import android.content.Context
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load
import java.io.File

val EASE = PathInterpolator(0.2f, 0.8f, 0.2f, 1f)
fun Context.dp(v: Float): Int = (v * resources.displayMetrics.density + 0.5f).toInt()
fun withAlpha(c: Int, a: Int) = (c and 0x00FFFFFF) or (a shl 24)

object Palette {
    private val accents = intArrayOf(
        0xFFFF7A59.toInt(), 0xFF1FD1F9.toInt(), 0xFFF9D423.toInt(), 0xFF43E97B.toInt(), 0xFFFF9A9E.toInt(), 0xFFF6D365.toInt(),
        0xFFA18CD1.toInt(), 0xFFFF512F.toInt(), 0xFF00C6FF.toInt(), 0xFFE0C3FC.toInt(), 0xFFFC466B.toInt(), 0xFFC6EA8D.toInt()
    )
    private val deeps = intArrayOf(
        0xFF3B0D3A.toInt(), 0xFF0B1A4A.toInt(), 0xFF3A1C71.toInt(), 0xFF06283D.toInt(), 0xFF2B1055.toInt(), 0xFF1D2B64.toInt(),
        0xFF16121F.toInt(), 0xFF16222A.toInt(), 0xFF1A1A2E.toInt(), 0xFF2C3E50.toInt(), 0xFF0F0C29.toInt(), 0xFF1E3C2F.toInt()
    )
    private fun idx(key: String) = (key.hashCode() and 0x7fffffff) % accents.size
    fun accent(key: String) = accents[idx(key)]
    fun placeholder(key: String): Drawable = GradientDrawable(
        GradientDrawable.Orientation.TL_BR, intArrayOf(accents[idx(key)], deeps[idx(key)], 0xFF05060C.toInt())
    )
}

enum class Kind { CONTINUE, POSTER, APP }

class Card(
    val kind: Kind,
    val id: String,
    val title: String,
    val sub: String,
    val movie: Movie? = null,
    val show: Show? = null,
    val episode: Episode? = null,
    val progress: Float = -1f,
    val corner: String? = null,
    val badge: String? = null,
    val pkg: String? = null,
    val appColor: Int = 0,
) {
    val artKey: String? get() = movie?.key ?: show?.key ?: episode?.show?.key
    val video: File? get() = episode?.file ?: movie?.file ?: show?.episodes?.firstOrNull()?.file
}

class Row(val title: String, val sub: String, val cards: List<Card>)

interface CardListener {
    fun onCardFocused(row: Int, card: Card)
    fun onCardClicked(card: Card)
    fun onCardHeld(card: Card): Boolean
}

/** Picks the best picture for a card: TMDB art, then a grabbed frame, then a colour gradient. */
class ImageBinder(private val ctx: Context) {
    fun bind(h: CardAdapter.VH, c: Card) {
        if (c.kind == Kind.APP) {
            h.appIcon?.setImageDrawable(appArt(c.pkg ?: return))
            return
        }
        val img = h.img ?: return
        val art = c.artKey?.let { Art.info(it) }
        val url = if (c.kind == Kind.POSTER) art?.poster else art?.backdrop ?: art?.poster
        val thumb = c.video?.let { Thumbs.ready(ctx, it) }
        val ph = Palette.placeholder(c.artKey ?: c.id)
        // a real poster already carries its title, so drop ours on top of it
        val showCaption = !(c.kind == Kind.POSTER && url != null)
        h.caption?.visibility = if (showCaption) View.VISIBLE else View.GONE
        h.fade?.visibility = if (showCaption) View.VISIBLE else View.GONE
        when {
            url != null -> img.load(url) { placeholder(ph); error(ph); crossfade(220) }
            thumb != null -> img.load(thumb) { placeholder(ph); crossfade(220) }
            else -> {
                img.dispose()   // a poster still loading for the card's previous title must not land here
                img.setImageDrawable(ph)
                c.video?.let { Thumbs.request(ctx, it) }
            }
        }
    }

    private fun appArt(pkg: String): Drawable? = runCatching {
        val pm = ctx.packageManager
        pm.getApplicationBanner(pkg) ?: pm.getApplicationIcon(pkg)
    }.getOrNull()
}

class RowsAdapter(private val listener: CardListener, private val images: ImageBinder) :
    RecyclerView.Adapter<RowsAdapter.VH>() {

    var rows: List<Row> = emptyList()
    var focusedRow = 0
    private val pool = RecyclerView.RecycledViewPool()

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val title: TextView = v.findViewById(R.id.rowTitle)
        val sub: TextView = v.findViewById(R.id.rowSub)
        val list: RecyclerView = v.findViewById(R.id.rowList)
    }

    override fun getItemCount() = rows.size

    override fun onCreateViewHolder(p: ViewGroup, type: Int): VH {
        val h = VH(LayoutInflater.from(p.context).inflate(R.layout.item_row, p, false))
        h.list.layoutManager = LinearLayoutManager(p.context, RecyclerView.HORIZONTAL, false)
        h.list.setRecycledViewPool(pool)
        h.list.itemAnimator = null
        h.list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(rv: RecyclerView, state: Int) { if (state == RecyclerView.SCROLL_STATE_IDLE) Frost.refresh() }
        })
        return h
    }

    override fun onBindViewHolder(h: VH, pos: Int) {
        val r = rows[pos]
        h.title.text = r.title
        h.sub.text = r.sub
        h.itemView.alpha = if (pos < focusedRow) 0f else 1f
        h.list.adapter = CardAdapter(r.cards, pos, listener, images)
    }
}

class CardAdapter(
    private val cards: List<Card>,
    private val row: Int,
    private val l: CardListener,
    private val images: ImageBinder,
) : RecyclerView.Adapter<CardAdapter.VH>() {

    init { setHasStableIds(true) }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        var card: Card? = null
        val img: ImageView? = v.findViewById(R.id.img)
        val appIcon: ImageView? = v.findViewById(R.id.appIcon)
        val title: TextView? = v.findViewById(R.id.title)
        val sub: TextView? = v.findViewById(R.id.sub)
        val corner: TextView? = v.findViewById(R.id.corner)
        val badge: TextView? = v.findViewById(R.id.badge)
        val prog: ProgressBar? = v.findViewById(R.id.prog)
        val fade: View? = v.findViewById(R.id.fade)
        val caption: View? = v.findViewById(R.id.caption)
        val sheen: View? = v.findViewById(R.id.sheen)
    }

    override fun getItemId(p: Int) = cards[p].id.hashCode().toLong()
    override fun getItemViewType(p: Int) = cards[p].kind.ordinal
    override fun getItemCount() = cards.size

    override fun onCreateViewHolder(p: ViewGroup, type: Int): VH {
        val layout = when (Kind.values()[type]) {
            Kind.CONTINUE -> R.layout.card_land
            Kind.POSTER -> R.layout.card_poster
            Kind.APP -> R.layout.card_app
        }
        val v = LayoutInflater.from(p.context).inflate(layout, p, false)
        v.clipToOutline = true
        v.findViewById<View>(R.id.appIcon)?.clipToOutline = true   // rounded app logos
        return VH(v)
    }

    override fun onBindViewHolder(h: VH, p: Int) {
        val c = cards[p]
        val v = h.itemView
        val ctx = v.context
        h.card = c
        h.title?.text = c.title
        h.sub?.text = c.sub
        h.corner?.apply { text = c.corner; visibility = if (c.corner != null) View.VISIBLE else View.GONE }
        h.badge?.apply { text = c.badge; visibility = if (c.badge != null) View.VISIBLE else View.GONE }
        h.prog?.apply { progress = (c.progress * 1000).toInt(); visibility = if (c.progress > 0f) View.VISIBLE else View.GONE }

        if (c.kind == Kind.APP) {
            // coloured glass: the app's colour washed over the glass card
            val tint = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(withAlpha(c.appColor, 0x5C), 0x0DFFFFFF))
            tint.cornerRadius = ctx.dp(15f).toFloat()
            v.background = FrostDrawable(v, ctx.dp(15f).toFloat(), LayerDrawable(arrayOf(tint, ctx.getDrawable(R.drawable.glass_card))))
        }
        images.bind(h, c)

        v.scaleX = if (v.isFocused) 1.09f else 1f
        v.scaleY = v.scaleX
        v.setOnFocusChangeListener { view, has ->
            val s = if (has) 1.09f else 1f
            view.animate().scaleX(s).scaleY(s).setDuration(230).setInterpolator(EASE).start()
            view.elevation = if (has) 1f else 0f   // draw above neighbours, no costly shadow
            if (has) {
                sweep(view, h.sheen)
                l.onCardFocused(row, c)
            }
        }
        v.setOnClickListener { l.onCardClicked(c) }
        v.setOnLongClickListener { l.onCardHeld(c) }
        // keep left/right inside the row: at either end, swallow the key instead of jumping to another row
        v.setOnKeyListener { _, keyCode, event ->
            if (event.action != android.view.KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            val pos = h.bindingAdapterPosition
            (keyCode == android.view.KeyEvent.KEYCODE_DPAD_RIGHT && pos == itemCount - 1) ||
                (keyCode == android.view.KeyEvent.KEYCODE_DPAD_LEFT && pos == 0)
        }
    }

    /** A soft band of light crosses the card once when it gets focus. */
    private fun sweep(card: View, sheen: View?) {
        sheen ?: return
        sheen.animate().cancel()
        sheen.translationX = -sheen.width * 1.6f
        sheen.visibility = View.VISIBLE
        sheen.animate().translationX(card.width + sheen.width.toFloat())
            .setStartDelay(60).setDuration(850).setInterpolator(EASE)
            .withEndAction { sheen.visibility = View.INVISIBLE }.start()
    }
}
