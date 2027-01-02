package app.aurora.launcher

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.text.style.ForegroundColorSpan
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.text.format.DateUtils
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : ComponentActivity(), CardListener {

    private lateinit var rowsRv: RecyclerView
    private lateinit var rowsAdapter: RowsAdapter
    private lateinit var images: ImageBinder
    private lateinit var bgA: ImageView
    private lateinit var bgB: ImageView
    private lateinit var hero: View
    private lateinit var tags: LinearLayout
    private lateinit var titleV: TextView
    private lateinit var logoV: ImageView
    private lateinit var metaV: TextView
    private lateinit var buttons: View
    private lateinit var primaryText: TextView
    private lateinit var primaryProg: ProgressBar
    private lateinit var primaryLeft: TextView
    private lateinit var secondary: TextView
    private lateinit var ssdText: TextView
    private lateinit var credit: View

    private var library: Library? = null
    private var signature = ""
    private var focusedRow = 0
    private var compact = false
    private var bgFront = true
    private var bgKey: String? = null
    private var lastHeroCard: Card? = null
    private var lastBackdrop: android.graphics.Bitmap? = null
    private var scanJob: Job? = null
    private val handler = Handler(Looper.getMainLooper())
    private var pendingHero: Runnable? = null

    private val apps = listOf(
        Triple(Apps.YOUTUBE, "YouTube", 0xFFFF2A2A.toInt()),
        Triple(Apps.PRIME, "Prime Video", 0xFF1A98FF.toInt()),
    )

    private val thumbReady: () -> Unit = { refreshImages() }

    private val mountReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = rescan()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Android opens Home while an Aurora update is still going in, cannot read its theme yet, and takes this
        // window for a see-through one: the last app then stays drawn on top of Home. Say that it is solid.
        if (Build.VERSION.SDK_INT >= 30) setTranslucent(false)
        setContentView(R.layout.activity_main)
        rowsRv = findViewById(R.id.rows)
        bgA = findViewById(R.id.bgA); bgB = findViewById(R.id.bgB)
        hero = findViewById(R.id.hero); tags = findViewById(R.id.tags)
        titleV = findViewById(R.id.title); logoV = findViewById(R.id.logo); metaV = findViewById(R.id.meta)
        buttons = findViewById(R.id.buttons)
        primaryText = findViewById(R.id.primaryText); primaryProg = findViewById(R.id.primaryProg)
        primaryLeft = findViewById(R.id.primaryLeft); secondary = findViewById(R.id.secondary)
        ssdText = findViewById(R.id.ssdText); credit = findViewById(R.id.credit)
        // frosted glass: the blurred backdrop shows through these
        findViewById<View>(R.id.ssdChip).frost(getDrawable(R.drawable.glass_pill)!!)
        findViewById<View>(R.id.clockChip).frost(getDrawable(R.drawable.glass_pill)!!)
        secondary.frost(getDrawable(R.drawable.glass_pill)!!)
        rowsRv.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(rv: RecyclerView, state: Int) { if (state == RecyclerView.SCROLL_STATE_IDLE) Frost.refresh() }
        })

        images = ImageBinder(this)
        rowsAdapter = RowsAdapter(this, images)
        rowsRv.layoutManager = object : LinearLayoutManager(this) {
            // we scroll rows ourselves so the focused row always lands in the same place
            override fun requestChildRectangleOnScreen(
                parent: RecyclerView, child: View, rect: Rect, immediate: Boolean, focusedChildVisible: Boolean,
            ) = false
        }
        rowsRv.adapter = rowsAdapter
        rowsRv.itemAnimator = null

        Thumbs.onReady = thumbReady
        // files from To TV on the PC: keep the receiver running, refresh the library when they arrive
        ReceiverService.onNewFiles = { rescan() }
        ReceiverService.start(this)
        registerReceiver(mountReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_MEDIA_MOUNTED)
            addAction(Intent.ACTION_MEDIA_UNMOUNTED)
            addAction(Intent.ACTION_MEDIA_REMOVED)
            addAction(Intent.ACTION_MEDIA_BAD_REMOVAL)
            addDataScheme("file")
        })
        onBackPressedDispatcher.addCallback(this) { if (focusedRow != 0) focusFirst() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        focusFirst()   // Home pressed while we're already in front
    }

    override fun onResume() {
        super.onResume()
        lastBackdrop?.let { b -> lifecycleScope.launch(Dispatchers.Default) { Frost.set(b) } }   // after the episode screen
        rescan()
    }

    override fun onDestroy() {
        unregisterReceiver(mountReceiver)
        if (Thumbs.onReady === thumbReady) Thumbs.onReady = null   // a newer Home may already be there
        super.onDestroy()
    }

    // ---------- data ----------

    private fun hasStorage(): Boolean =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    private fun rescan() {
        scanJob?.cancel()
        scanJob = lifecycleScope.launch {
            val ok = hasStorage()
            if (library == null && ok) {
                val cached = withContext(Dispatchers.IO) { Art.load(this@MainActivity); Scanner.cached(this@MainActivity) }
                if (cached != null) {
                    library = cached
                    Current.library = cached
                    ssdText.text = "${cached.count} titles · ${fmtBytes(cached.freeBytes)} free"
                    show(cached)
                }
            }
            suspend fun scan() = withContext(Dispatchers.IO) {
                Art.load(this@MainActivity)
                if (ok) Art.importKey(this@MainActivity, Scanner.volumes(this@MainActivity))
                if (ok) Scanner.scan(this@MainActivity) else null
            }
            var lib = scan()
            if (lib != null && lib.volume == null && library?.volume != null) {
                // the SSD goes away when the TV is turned off and is back some 3 seconds after it is turned on:
                // keep the titles on the screen meanwhile (its return starts a new scan)
                delay(8000)
                lib = scan()
            }
            library = lib
            Current.library = lib
            ssdText.text = when {
                !ok -> "no access yet"
                lib?.volume == null -> "not connected"
                else -> "${lib.count} titles · ${fmtBytes(lib.freeBytes)} free"
            }
            show(lib)
            // aspect ratios are read ahead, so the tag is there as soon as you reach a title
            if (lib != null) launch(Dispatchers.IO) {
                for (f in lib.movies.map { it.file } + lib.shows.map { nextUp(this@MainActivity, it).file }) { if (!isActive) break; Shape.read(this@MainActivity, f) }
            }
            if (lib != null && Art.enabled(this@MainActivity)) {
                credit.visibility = View.VISIBLE
                val changed = withContext(Dispatchers.IO) { Art.fetch(this@MainActivity, lib) }
                if (changed) {
                    // now that TMDB has answered, two spellings of one show can be joined
                    withContext(Dispatchers.IO) { Scanner.cached(this@MainActivity) }?.let { library = it; Current.library = it; show(it) }
                    refreshImages()
                    lastHeroCard?.let { hero(it) }
                }
            }
        }
    }

    private fun show(lib: Library?) {
        val rows = buildRows(lib)
        val sig = rows.joinToString("|") { r -> r.title + ":" + r.cards.joinToString(",") { it.id + "@" + (it.progress * 100).toInt() } }
        if (sig == signature) { refreshImages(); return }
        signature = sig
        rowsAdapter.rows = rows
        rowsAdapter.focusedRow = 0
        rowsAdapter.notifyDataSetChanged()
        focusFirst()
    }

    private fun buildRows(lib: Library?): List<Row> {
        val rows = ArrayList<Row>()
        val now = System.currentTimeMillis()
        if (lib != null) {
            val cw = continueCards(lib)
            if (cw.isNotEmpty()) rows += Row("Continue watching", "on your SSD", cw)
            val added = (lib.movies.map { it.added to movieCard(it, "ja:", now) } + lib.shows.map { it.added to showCard(it, "ja:", now) })
                .sortedByDescending { it.first }.take(12).map { it.second }
            if (added.isNotEmpty()) rows += Row("Just added", "", added)
        }
        val appCards = apps.filter { runCatching { packageManager.getPackageInfo(it.first, 0) }.isSuccess }
            .map { (p, n, c) -> Card(Kind.APP, "app:$p", n, "Open app", pkg = p, appColor = c) }
        if (appCards.isNotEmpty()) rows += Row("Your apps", "", appCards)
        if (lib != null) {
            if (lib.movies.isNotEmpty()) rows += Row("Movies", "on your SSD", lib.movies.map { movieCard(it, "mv:", 0) })
            if (lib.shows.isNotEmpty()) rows += Row("Shows", "on your SSD", lib.shows.map { showCard(it, "tv:", 0) })
        }
        return rows
    }

    private fun continueCards(lib: Library): List<Card> {
        val out = ArrayList<Card>()
        val seen = HashSet<Show>()
        for (e in Progress.all(this)) {
            if (e.frac < Watch.STARTED) continue   // only opened: what you watched before it still counts
            when (val item = lib.byPath[e.path]) {
                is Movie -> if (e.frac <= Watch.DONE) out += Card(
                    Kind.CONTINUE, "cw:${e.path}", item.title, listOfNotNull(item.year?.toString(), "Film").joinToString(" · "),
                    movie = item, progress = e.frac, corner = minutesLeft(e),
                )
                is Episode -> {
                    val show = item.show
                    if (!seen.add(show)) continue
                    if (e.frac <= Watch.DONE) out += Card(
                        Kind.CONTINUE, "cw:${e.path}", show.title, item.label + (item.title?.let { " · $it" } ?: ""),
                        episode = item, progress = e.frac, corner = minutesLeft(e),
                    ) else show.next(item)?.let { n ->
                        out += Card(
                            Kind.CONTINUE, "cw:${n.file.path}", show.title, n.label + (n.title?.let { " · $it" } ?: ""),
                            episode = n, progress = 0f, corner = "Up next",
                        )
                    }
                }
            }
            if (out.size >= 12) break
        }
        return out
    }

    private fun badge(t: Long, now: Long): String? = when {
        now == 0L -> null
        DateUtils.isToday(t) -> "TODAY"
        now - t < 7 * DateUtils.DAY_IN_MILLIS -> "NEW"
        else -> null
    }

    private fun movieCard(m: Movie, prefix: String, now: Long) = Card(
        Kind.POSTER, prefix + m.key, m.title, listOfNotNull(m.year?.toString(), if (m.uhd) "4K" else null, "Film").joinToString(" · "),
        movie = m, badge = badge(m.added, now),
    )

    private fun showCard(s: Show, prefix: String, now: Long) = Card(
        Kind.POSTER, prefix + s.key, s.title, "${s.seasons} season${if (s.seasons > 1) "s" else ""} · ${s.episodes.size} episodes",
        show = s, badge = badge(s.added, now),
    )

    // ---------- focus, scrolling, hero ----------

    private fun focusFirst() {
        focusedRow = 0
        rowsAdapter.focusedRow = 0
        setCompact(false)
        rowsRv.scrollToPosition(0)
        rowsRv.post {
            for (i in 0 until rowsRv.childCount) rowsRv.getChildAt(i).alpha = 1f
            val vh = rowsRv.findViewHolderForAdapterPosition(0) as? RowsAdapter.VH ?: return@post
            vh.list.scrollToPosition(0)
            vh.list.post { vh.list.getChildAt(0)?.requestFocus() }
        }
    }

    override fun onCardFocused(row: Int, card: Card) {
        if (row != focusedRow) scrollToRow(row)
        pendingHero?.let { handler.removeCallbacks(it) }
        val changed = card.id != lastHeroCard?.id
        pendingHero = Runnable { hero(card, animate = changed) }.also { handler.postDelayed(it, 80) }
    }

    private fun scrollToRow(row: Int) {
        focusedRow = row
        rowsAdapter.focusedRow = row
        val v = (rowsRv.layoutManager as LinearLayoutManager).findViewByPosition(row)
        if (v != null) {
            val target = if (row == 0) rowsRv.paddingTop else 0
            rowsRv.smoothScrollBy(0, v.top - target, EASE, 450)
        }
        for (i in 0 until rowsRv.childCount) {
            val c = rowsRv.getChildAt(i)
            c.animate().alpha(if (rowsRv.getChildAdapterPosition(c) < row) 0f else 1f).setDuration(250).start()
        }
        setCompact(row > 0)
    }

    private fun setCompact(c: Boolean) {
        if (c == compact) return
        compact = c
        hero.pivotX = 0f
        hero.pivotY = 0f
        hero.animate().scaleX(if (c) 0.64f else 1f).scaleY(if (c) 0.64f else 1f)
            .translationY(if (c) -dp(6f).toFloat() else 0f).setDuration(450).setInterpolator(EASE)
            .withEndAction { Frost.refresh() }.start()
        buttons.animate().alpha(if (c) 0f else 1f).setDuration(220).start()
    }

    private fun hero(card: Card, animate: Boolean = false) {
        lastHeroCard = card
        if (animate) heroIn()
        tags.removeAllViews()
        if (card.kind == Kind.APP) {
            addTag("App")
            setTitle(card.title, null, card.id)
            metaV.text = "Opens the app   ·   Stuck? Hold OK, then choose Force stop"
            primaryText.text = "▶  Open"
            primaryProg.visibility = View.GONE; primaryLeft.visibility = View.GONE; secondary.visibility = View.GONE
            return
        }
        val art = card.artKey?.let { Art.info(it) }
        val show = card.show ?: card.episode?.show
        val movie = card.movie
        addTag("On your SSD", led = true)
        addTag(if (show != null) "TV series" else "Film")
        if (movie?.uhd == true || show?.uhd == true) addTag("4K")
        // the picture's shape, from the file itself (for a show: the episode that is next)
        (card.episode ?: show?.let { nextUp(this, it) })?.file.let { it ?: movie?.file }?.let { f ->
            val shape = Shape.known(this, f)
            if (shape == null) lifecycleScope.launch {
                withContext(Dispatchers.IO) { Shape.read(this@MainActivity, f) }
                if (lastHeroCard === card) hero(card)
            } else if (shape.isNotEmpty()) addTag(shape)
        }
        card.badge?.let { addTag(if (it == "TODAY") "Added today" else "New") }

        setTitle(show?.title ?: movie?.title ?: card.title, art?.logo, card.id)
        val meta = ArrayList<CharSequence>()
        (art?.year ?: movie?.year)?.let { meta += it.toString() }
        if (show != null) meta += "${show.seasons} season${if (show.seasons > 1) "s" else ""}"
        art?.genre?.let { meta += it }
        art?.rating?.let {
            meta += SpannableString("★ %.1f".format(it)).apply { setSpan(ForegroundColorSpan(0xFFFFC94D.toInt()), 0, 1, 0) }
        }
        card.episode?.let { meta += it.label }
        metaV.text = SpannableStringBuilder().apply { meta.forEachIndexed { i, p -> if (i > 0) append("   ·   "); append(p) } }

        secondary.visibility = View.VISIBLE
        if (card.kind == Kind.CONTINUE && card.progress > 0f) {
            primaryText.text = "▶  Play"
            primaryProg.visibility = View.VISIBLE
            primaryProg.progress = (card.progress * 1000).toInt()
            primaryLeft.visibility = View.VISIBLE
            primaryLeft.text = card.corner
            secondary.visibility = View.GONE   // the player offers "press OK to continue" instead
        } else {
            primaryProg.visibility = View.GONE
            primaryLeft.visibility = View.GONE
            when {
                card.episode != null -> { primaryText.text = "▶  Play ${card.episode.label}"; secondary.visibility = View.GONE }
                show != null -> { primaryText.text = "☰  Episodes"; secondary.text = "Next: ${nextUp(this, show).label}" }
                else -> { primaryText.text = "▶  Play"; secondary.visibility = View.GONE }
            }
        }
        setBackdrop(card, art)
    }

    /** Official logo art when TMDB has a readable PNG; the text title otherwise (and while it loads). */
    private fun setTitle(text: String, logoUrl: String?, id: String) {
        titleV.text = text
        if (logoUrl == null) {
            logoV.visibility = View.GONE
            titleV.visibility = View.VISIBLE
            return
        }
        logoV.load(logoUrl) {
            size(1000, 200)
            allowHardware(false)   // we read the pixels to check the logo shows up on a dark backdrop
            listener(
                onSuccess = { _, r ->
                    if (lastHeroCard?.id == id) {
                        val bmp = (r.drawable as? BitmapDrawable)?.bitmap
                        val ok = bmp != null && Backdrop.readableLogo(bmp)
                        logoV.visibility = if (ok) View.VISIBLE else View.GONE
                        titleV.visibility = if (ok) View.INVISIBLE else View.VISIBLE
                    }
                },
                onError = { _, _ ->
                    if (lastHeroCard?.id == id) { logoV.visibility = View.GONE; titleV.visibility = View.VISIBLE }
                },
            )
        }
    }

    /** Hero text fades and slides in, one line after another. */
    private fun heroIn() {
        val views = mutableListOf(tags, titleV.parent as View, metaV)
        if (!compact) views += buttons
        views.forEachIndexed { i, v ->
            v.animate().cancel()
            v.alpha = 0f
            v.translationX = dp(14f).toFloat()
            v.animate().alpha(1f).translationX(0f).setStartDelay(i * 35L).setDuration(300).setInterpolator(EASE).start()
        }
    }

    private fun addTag(t: String, led: Boolean = false) {
        val tv = TextView(this).apply {
            text = t
            textSize = 8.5f
            setTextColor(Color.WHITE)
            fontVariationSettings = "'wght' 700"
            frost(getDrawable(R.drawable.glass_pill)!!)
            setPadding(dp(8f), dp(4f), dp(8f), dp(4f))
            if (led) {
                setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.led, 0, 0, 0)
                compoundDrawablePadding = dp(4f)
            }
        }
        tags.addView(tv, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { marginEnd = dp(5f) })
    }

    private fun setBackdrop(card: Card, art: Art.Info?) {
        val key = card.artKey ?: card.id
        val accent = Palette.accent(key)
        val thumb = card.video?.let { Thumbs.ready(this, it) }
        val src: Any? = art?.backdrop ?: thumb
        val k = key + "|" + src
        if (k == bgKey) return
        bgKey = k
        val front = if (bgFront) bgA else bgB
        val back = if (bgFront) bgB else bgA
        if (src == null) {
            card.video?.let { Thumbs.request(this, it) }
            lifecycleScope.launch {
                val bmp = withContext(Dispatchers.Default) { Backdrop.compose(null, accent).also { Frost.set(it) } }
                if (bgKey == k) { lastBackdrop = bmp; back.setImageBitmap(bmp); crossfade(front, back) }
            }
            return
        }
        // picture + gradients + tint baked into one bitmap in the background
        back.load(src) {
            size(Backdrop.W, Backdrop.H)
            transformations(Backdrop.Shade(accent))
            allowHardware(false)   // the frosted glass reads its pixels
            listener(onSuccess = { _, r ->
                if (bgKey == k) {
                    crossfade(front, back)
                    (r.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap?.let { b ->
                        lastBackdrop = b
                        lifecycleScope.launch(Dispatchers.Default) { Frost.set(b) }
                    }
                }
            })
        }
    }

    private fun crossfade(front: ImageView, back: ImageView) {
        back.animate().alpha(1f).setDuration(600).start()
        front.animate().alpha(0f).setDuration(600).start()
        bgFront = !bgFront
    }

    private fun refreshImages() {
        for (i in 0 until rowsRv.childCount) {
            val vh = rowsRv.getChildViewHolder(rowsRv.getChildAt(i)) as? RowsAdapter.VH ?: continue
            for (j in 0 until vh.list.childCount) {
                val ch = vh.list.getChildViewHolder(vh.list.getChildAt(j)) as? CardAdapter.VH ?: continue
                ch.card?.let { images.bind(ch, it) }
            }
        }
        lastHeroCard?.let { if (it.kind != Kind.APP) setBackdrop(it, it.artKey?.let { k -> Art.info(k) }) }
    }

    // ---------- actions ----------

    override fun onCardClicked(card: Card) {
        when {
            card.pkg != null -> Apps.open(this, card.pkg)
            card.episode != null -> PlayerActivity.playEpisode(this, card.episode)
            card.movie != null -> PlayerActivity.play(this, card.movie.file, emptyList())
            card.show != null -> startActivity(Intent(this, EpisodesActivity::class.java).putExtra("show", card.show.key))
        }
    }

    override fun onCardHeld(card: Card): Boolean {
        Apps.page(this, card.pkg ?: return false)
        return true
    }

    // backup for the remote's gear/YouTube/Netflix buttons while Aurora is on screen
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        val action = RemoteKeys.action(this, event) ?: return super.dispatchKeyEvent(event)
        if (event.action == android.view.KeyEvent.ACTION_UP) action()
        return true
    }
}
