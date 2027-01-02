package app.aurora.launcher

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/**
 * Aurora's player: the picture goes straight to the TV's video plane at the file's own resolution,
 * with glass controls, audio and subtitle pickers, picture and speed options, resume and "up next".
 */
@OptIn(UnstableApi::class)
class PlayerActivity : ComponentActivity() {

    companion object {
        /** The file on screen now, so the PC can't rename or delete it meanwhile. */
        @Volatile var nowPlaying: String? = null

        fun play(c: Context, f: File, next: List<String>) {
            c.startActivity(
                Intent(c, PlayerActivity::class.java)
                    .putExtra("path", f.path).putExtra("start", resumeAt(c, f.path))
                    .putStringArrayListExtra("next", ArrayList(next))
            )
        }

        fun playEpisode(c: Context, e: Episode) = play(c, e.file, e.show.after(e).take(30).map { it.file.path })

        private fun resumeAt(c: Context, path: String): Long {
            val p = Progress.get(c, path)
            return if (p != null && p.frac in Watch.STARTED..Watch.DONE) p.pos else 0L
        }

        // Small, Medium, Large: text height as a share of the screen's, about 32, 38 and 46 of its 1080 lines
        private val SUB_SIZES = floatArrayOf(0.030f, 0.035f, 0.043f)
        // the same for speech in styled files, whose fonts are measured with the space around the letters
        private val STYLED_SIZES = floatArrayOf(0.050f, 0.058f, 0.071f)
    }

    private lateinit var video: PlayerView
    private lateinit var controls: View
    private lateinit var osd: TextView
    private lateinit var seek: SeekBarView
    private lateinit var timeCur: TextView
    private lateinit var timeTotal: TextView
    private lateinit var endsAt: TextView
    private lateinit var pTitle: TextView
    private lateinit var pSub: TextView
    private lateinit var buttons: LinearLayout
    private lateinit var panel: View
    private lateinit var panelTitle: TextView
    private lateinit var panelHint: TextView
    private lateinit var panelList: LinearLayout
    private lateinit var info: TextView
    private lateinit var subs: SubtitleView
    private lateinit var styled: StyledSubs
    /** .ass files next to the film, by the name their track gets in the player */
    private val assFiles = java.util.concurrent.ConcurrentHashMap<String, File>()
    private var styledFile: File? = null
    private var even = false
    private val eachFrame = object : android.view.Choreographer.FrameCallback {
        override fun doFrame(t: Long) {
            if (!styled.active) return
            even = !even
            if (even) player?.let { styled.show(it.currentPosition) }   // 30 times a second is plenty for a film
            android.view.Choreographer.getInstance().postFrameCallback(this)
        }
    }
    private lateinit var pauseBar: View
    private lateinit var pauseTime: TextView
    private lateinit var pauseTotal: TextView
    private lateinit var pauseProg: android.widget.ProgressBar
    private lateinit var playBtn: TextView
    private lateinit var nextBtn: TextView
    private var returnFocus: View? = null

    private var player: ExoPlayer? = null
    private var path = ""
    private var titleKey = ""
    private val queue = ArrayList<String>()
    private var textChosen = false
    private var audioChosen = false
    private var cuesLogged = 0
    private var recoveries = 0
    private var resumeOffer = 0L   // where you stopped last time; OK jumps there while the note shows
    private var before: Progress.Entry? = null   // what was remembered before this viewing
    private var played = 0L                      // how long it has really played this time
    private var continued = false                // you went on from the old place
    private var upNext = false
    private var swallowUp = false
    private var videoDecoder = ""
    private var audioDecoder = ""
    private val handler = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("player", MODE_PRIVATE) }

    private val saver = object : Runnable { override fun run() { save(); handler.postDelayed(this, 5000) } }
    private val ticker = object : Runnable { override fun run() { tick(); handler.postDelayed(this, 500) } }
    /** Paused for a while: the TV may start its screensaver again. */
    private val letSleep = Runnable { window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    private val hideControls = Runnable { setControls(false) }
    private val hideOsd = Runnable { osd.visibility = View.GONE; osd.tag = null; upNext = false; resumeOffer = 0L; showPausedPill() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val first = intent.getStringExtra("path") ?: return finish()
        intent.getStringArrayListExtra("next")?.let { queue.addAll(it) }
        setContentView(R.layout.activity_player)
        video = findViewById(R.id.video)
        controls = findViewById(R.id.controls); osd = findViewById(R.id.osd); seek = findViewById(R.id.seek)
        timeCur = findViewById(R.id.timeCur); timeTotal = findViewById(R.id.timeTotal); endsAt = findViewById(R.id.endsAt)
        pTitle = findViewById(R.id.pTitle); pSub = findViewById(R.id.pSub); buttons = findViewById(R.id.buttons)
        panel = findViewById(R.id.panel); panelTitle = findViewById(R.id.panelTitle); panelHint = findViewById(R.id.panelHint)
        panelList = findViewById(R.id.panelList); info = findViewById(R.id.info)
        subs = findViewById(R.id.subs); pauseBar = findViewById(R.id.pauseBar)
        pauseTime = findViewById(R.id.pauseTime); pauseTotal = findViewById(R.id.pauseTotal); pauseProg = findViewById(R.id.pauseProg)
        video.subtitleView?.visibility = View.GONE   // we draw subtitles in our own layer
        // styled subtitles lie exactly over the picture, black bars left out
        styled = StyledSubs(this)
        (video.videoSurfaceView?.parent as? android.view.ViewGroup)?.addView(styled, android.view.ViewGroup.LayoutParams(-1, -1))

        styleSubtitles()
        buildButtons()
        seek.onSeek = { seekBy(it); bumpHide() }
        seek.onCenter = { togglePlay() }

        // the TV decodes AC3/EAC3/AAC/FLAC/Opus itself; FFmpeg covers DTS, DTS-HD and TrueHD
        val rf = DefaultRenderersFactory(this)
            .setEnableDecoderFallback(true)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
        // files are read in big blocks (see FastFileSource): long 4K MKVs used to take ~12 s to open
        val p = ExoPlayer.Builder(this, rf)
            .setMediaSourceFactory(androidx.media3.exoplayer.source.DefaultMediaSourceFactory(androidx.media3.datasource.DataSource.Factory { FastFileSource() }))
            .build()
        player = p
        video.player = p
        p.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                diag("state ${when (state) { Player.STATE_BUFFERING -> "loading"; Player.STATE_READY -> "ready"; Player.STATE_ENDED -> "ended"; else -> "idle" }} after ${System.currentTimeMillis() - loadedAt} ms")
                if (state == Player.STATE_READY) { ready = true; if (osd.tag == "opening") { handler.removeCallbacks(hideOsd); hideOsd.run() } }
                if (state == Player.STATE_ENDED) onEnded()
            }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) { diag("play=$playWhenReady reason=$reason after ${System.currentTimeMillis() - loadedAt} ms") }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                updatePlayButton(); bumpHide(); showPausedPill()
                handler.removeCallbacks(letSleep)
                if (isPlaying) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else handler.postDelayed(letSleep, 5 * 60_000)
            }
            override fun onTracksChanged(tracks: Tracks) = pickSubtitles(tracks)
            override fun onCues(cueGroup: CueGroup) {
                subs.setCues(cueGroup.cues.map { tidy(it) })
                if (cuesLogged < 3 && cueGroup.cues.isNotEmpty()) {
                    cuesLogged++
                    diag("subtitle shown: " + cueGroup.cues.joinToString(" / ") { (it.text ?: "[picture]").toString().take(60) })
                }
            }
            override fun onPlayerError(error: PlaybackException) {
                diag("error: ${error.errorCodeName} ${error.message}")
                // a damaged spot in the file or a decoder hiccup: restart the decoder just past it (up to 3 times)
                val pl = player
                if (pl != null && recoveries < 3 && error.errorCode in setOf(
                        PlaybackException.ERROR_CODE_DECODING_FAILED, PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                        PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED, PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED)) {
                    recoveries++
                    val at = pl.currentPosition + 1500L * recoveries
                    pl.prepare()
                    pl.seekTo(at)
                    pl.playWhenReady = true
                    osd("Skipped a damaged moment in the file", 2500)
                    diag("recovered at ${fmt(at)} (attempt $recoveries)")
                    return
                }
                // a fault inside the player, not the file: carry on from the same spot
                if (pl != null && recoveries < 3 && error.errorCode == PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK) {
                    recoveries++
                    val at = pl.currentPosition
                    pl.prepare()
                    pl.seekTo(at)
                    diag("carried on at ${fmt(at)} (attempt $recoveries)")
                    return
                }
                // the SSD dropped out (it does each time the TV is turned off): wait for it and carry on from the same spot
                if (pl != null && recoveries < 3 && error.errorCode in 2000..2999) {
                    recoveries++
                    diag("file lost at ${fmt(pl.currentPosition)} (attempt $recoveries)")
                    handler.postDelayed({ reopen() }, 1000)
                    return
                }
                Toast.makeText(this@PlayerActivity, "Can't play this file (${error.errorCodeName})", Toast.LENGTH_LONG).show()
            }
        })
        p.addAnalyticsListener(object : AnalyticsListener {
            override fun onDroppedVideoFrames(t: AnalyticsListener.EventTime, droppedFrames: Int, elapsedMs: Long) {
                droppedTotal += droppedFrames
                diag("dropped $droppedFrames video frames in ${elapsedMs / 1000} s (total $droppedTotal)")
            }
            override fun onVideoDecoderInitialized(t: AnalyticsListener.EventTime, name: String, initializedMs: Long, durationMs: Long) { videoDecoder = name }
            override fun onAudioDecoderInitialized(t: AnalyticsListener.EventTime, name: String, initializedMs: Long, durationMs: Long) { audioDecoder = name }
        })
        load(first, intent.getLongExtra("start", 0L))
        handler.post(ticker)
    }

    // ---------- loading ----------

    private fun load(p: String, start: Long) {
        path = p
        nowPlaying = p
        loadedAt = System.currentTimeMillis()
        ready = false
        droppedTotal = 0
        handler.removeCallbacks(showOpening)
        handler.postDelayed(showOpening, 10_000)   // only if it still has not started after 10 s
        textChosen = false
        audioChosen = false
        assFiles.clear()
        dropStyled()
        cuesLogged = 0
        recoveries = 0
        upNext = false
        before = Progress.get(this, p)
        played = 0L
        continued = false
        val f = File(p)
        when (val item = Current.library?.byPath?.get(p)) {
            is Episode -> { pTitle.text = item.show.title; pSub.text = item.label + (item.title?.let { "  ·  $it" } ?: "") }
            is Movie -> { pTitle.text = item.title; pSub.text = listOfNotNull(item.year?.toString(), if (item.uhd) "4K" else null).joinToString("  ·  ") }
            else -> { pTitle.text = f.nameWithoutExtension; pSub.text = "" }
        }
        nextBtn.visibility = if (queue.isNotEmpty()) View.VISIBLE else View.GONE
        titleKey = when (val it = Current.library?.byPath?.get(p)) { is Episode -> it.show.key; is Movie -> it.key; else -> "file:$p" }
        keepChoices(f)
        // only these two modes exist; a title once set to the old "Stretch" goes back to Original
        video.resizeMode = if (prefs.getInt("resize:$titleKey", 0) == AspectRatioFrameLayout.RESIZE_MODE_ZOOM)
            AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT

        resumeOffer = start
        startAt = 0L
        // whatever played before stops here; the subtitle files are read off the screen's thread (some are huge)
        player?.run { stop(); clearMediaItems() }
        Thread {
            val item = runCatching { prepareItem(f) }.getOrElse { MediaItem.fromUri(Uri.fromFile(f)) }
            handler.post { if (path == p && player?.mediaItemCount == 0) open(item) }
        }.start()
        if (start > 0) { osd("Press OK to continue from ${fmt(start)}", 8000); osd.tag = "resume" }
    }

    /** A show joined from two spellings: the choices made under the file's own spelling still count. */
    private fun keepChoices(f: File) {
        val own = "tv:" + norm(Names.parse(f).show ?: return)
        if (own == titleKey || !titleKey.startsWith("tv:")) return
        val e = prefs.edit()
        for ((has, value) in listOf("ownSub" to "sub", "ownAudio" to "audio")) if (!prefs.contains("$has:$titleKey") && prefs.getBoolean("$has:$own", false))
            e.putBoolean("$has:$titleKey", true).putString("$value:$titleKey", prefs.getString("$value:$own", null))
        e.apply()
    }

    /** The film with the subtitle files next to it. */
    private fun prepareItem(f: File): MediaItem {
        val subFiles = subtitlesFor(f)
        val subs = subFiles.map { s ->
            val src = Subs.readable(this, s)   // old Arabic/Western encodings and cluttered .ass files get a clean copy
            MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(src))
                .setMimeType(when (s.extension.lowercase()) { "vtt" -> MimeTypes.TEXT_VTT; "ass", "ssa" -> MimeTypes.TEXT_SSA; else -> MimeTypes.APPLICATION_SUBRIP })
                .setLanguage(guessLanguage(s.name) ?: Subs.language(src))
                .setLabel(("from file " + s.nameWithoutExtension.removePrefix(f.nameWithoutExtension).trim(' ', '.', '-', '_')).trim()
                    .also { if (Subs.isAss(s)) assFiles[it] = s })
                .build()
        }
        diag("load ${f.name}: subtitle files = " + subFiles.joinToString { it.name }.ifBlank { "none" })
        return MediaItem.Builder().setUri(Uri.fromFile(f)).setSubtitleConfigurations(subs).build()
    }

    private fun open(item: MediaItem) {
        player?.apply {
            // audio: Japanese whenever the file has it (unless you picked another for this title), else what you chose
            // for this show/film, else its original language (from TMDB), else the file's default
            val mine = prefs.getString("audio:$titleKey", null)
            val audio = (if (prefs.getBoolean("ownAudio:$titleKey", false)) listOf(mine, "ja") else listOf("ja", mine)) + Art.info(titleKey)?.lang
            trackSelectionParameters = trackSelectionParameters.buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_TEXT).clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                // the subtitles we'll want are on from the first frame: switching to a file that is still being read can
                // trip the player (pickSubtitles below makes the final choice, once the tracks are known)
                .setPreferredTextLanguages(*listOfNotNull(prefs.getString("sub:$titleKey", null)?.takeIf { prefs.getBoolean("ownSub:$titleKey", false) && it != "off" && it != "file" && !it.startsWith("n:") },
                    "ar", Locale.getDefault().language, "en").distinct().toTypedArray())
                .setPreferredAudioLanguages(*audio.filterNotNull().distinct().toTypedArray())
                .build()
            setMediaItem(item, startAt)   // always from the beginning; see the "press OK to continue" note
            if (away) return   // the TV was turned off meanwhile: opened when you are back
            prepare()
            playWhenReady = true
        }
    }

    /**
     * Closes the file and keeps the place. Turning the TV off takes the SSD away, and Android then ends every app that
     * still has a file on it open; if Aurora survived that, its player was left with a dead file.
     */
    private fun letGo() {
        away = true
        handler.removeCallbacks(waitForFile)
        val p = player ?: return
        p.pause()
        save()
        if (p.playbackState != Player.STATE_IDLE) { p.stop(); diag("file closed at ${fmt(p.currentPosition)}") }
    }

    /** Opens the file again where it was, as soon as the SSD is there. It goes on playing only if it was playing. */
    private fun reopen() {
        waits = 0
        handler.removeCallbacks(waitForFile)
        handler.post(waitForFile)
    }

    private val waitForFile: Runnable = Runnable {
        val p = path
        if (!closed()) return@Runnable
        Thread {   // asking a drive that is just waking up can take a moment
            val there = File(p).canRead()
            handler.post { if (path == p && !away && closed()) fileIs(there) }
        }.start()
    }

    private fun fileIs(there: Boolean) {
        if (there) { diag("file opened again after $waits waits"); player?.prepare(); return }
        waits++
        if (waits > 60) { osd("The SSD is not connected. Press OK to try again", 10_000); return }
        if (waits == 6) { osd("Waiting for the SSD…", 30_000); osd.tag = "opening" }
        handler.postDelayed(waitForFile, 500)
    }

    /** A film is chosen but its file is not open: after an error, or after the TV was off. */
    private fun closed() = player?.let { it.playbackState == Player.STATE_IDLE && it.mediaItemCount > 0 } == true

    /** "Show S01E05 Title.en.srt" next to "Show S01E05 Title.mkv"; in a folder with one video, every subtitle file. */
    private fun subtitlesFor(f: File): List<File> {
        val all = f.parentFile?.listFiles() ?: return emptyList()
        val subs = all.filter { it.extension.lowercase() in setOf("srt", "vtt", "ass", "ssa") }
        val base = f.nameWithoutExtension
        val exact = subs.filter { Subs.belongs(it.nameWithoutExtension, base) }
        val chosen = if (exact.isNotEmpty()) exact else if (all.count { it.extension.lowercase() in Scanner.VIDEO } == 1) subs else emptyList()
        return chosen.sortedBy { it.name.length }
    }

    private fun guessLanguage(name: String): String? {
        val n = name.lowercase()
        return when {
            Regex("""[._ \-\[(](en|eng|english)([._ \-\])]|$)""").containsMatchIn(n) -> "en"
            Regex("""[._ \-\[(](ar|ara|arabic)([._ \-\])]|$)""").containsMatchIn(n) -> "ar"
            else -> null
        }
    }

    // ---------- automatic subtitle choice ----------

    private fun isJapanese(f: Format) = f.language?.startsWith("ja") == true ||
        ((f.language == null || f.language == C.LANGUAGE_UNDETERMINED) && Regex("""(^|[^a-z])(jap|jpn|japanese)([^a-z]|$)|日本""", RegexOption.IGNORE_CASE).containsMatchIn(f.label ?: ""))

    /** A Japanese track that is only named so, without a language mark, is missed by the player's own choice. */
    private fun pickJapanese(tracks: Tracks) {
        if (prefs.getBoolean("ownAudio:$titleKey", false)) return
        val audio = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO && it.isSupported }
        if (audio.any { it.isSelected && isJapanese(it.getTrackFormat(0)) }) return
        val g = audio.firstOrNull { isJapanese(it.getTrackFormat(0)) } ?: return
        player?.let { it.trackSelectionParameters = it.trackSelectionParameters.buildUpon().setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, 0)).build() }
        diag("chose audio: ${g.getTrackFormat(0).label}")
    }

    /**
     * Your own choice for this title first (or Off), then Arabic, the TV's language, English; full tracks beat "forced" ones.
     * A file that has only other languages plays without subtitles.
     * With Japanese audio it is Arabic, unless you picked something else for this title since that rule exists.
     */
    private fun pickSubtitles(tracks: Tracks) {
        diag("tracks: " + tracks.groups.joinToString { g ->
            val f = g.getTrackFormat(0)
            "type${g.type} ${f.sampleMimeType} ${f.language ?: "-"} '${f.label ?: ""}' ok=${g.isSupported} on=${g.isSelected}"
        })
        if (info.visibility == View.VISIBLE) info.text = infoText()
        syncStyled(tracks)
        if (!audioChosen && tracks.groups.any { it.type == C.TRACK_TYPE_AUDIO }) { audioChosen = true; pickJapanese(tracks) }
        if (textChosen) return
        val groups = tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT && it.isSupported }
        if (groups.isEmpty()) return
        textChosen = true
        val p = player ?: return
        val japanese = tracks.groups.any { it.type == C.TRACK_TYPE_AUDIO && isJapanese(it.getTrackFormat(0)) }
        val choice = prefs.getString("sub:$titleKey", null).takeIf { !japanese || prefs.getBoolean("ownSub:$titleKey", false) }
        if (choice == "off") {
            p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
            return
        }
        fun plain(l: String?) = l?.lowercase()?.substringBefore('-')   // "pt-br" -> "pt"
        val wanted = listOfNotNull(choice, "ar", Locale.getDefault().language, "en").map { plain(it) }.distinct()
        fun place(f: Format) = wanted.indexOf(plain(f.language)).let { if (it >= 0) it else wanted.size }
        fun rank(g: Tracks.Group): Int {
            val f = g.getTrackFormat(0)
            val label = f.label ?: ""
            val file = label.startsWith("from file")
            if (choice == "file" && file) return -1
            // a subtitle without a language is remembered by its number
            if (choice?.startsWith("n:") == true && noLanguage(f) && "n:${subNumber(tracks.groups, g)}" == choice) return -1
            val forced = (f.selectionFlags and C.SELECTION_FLAG_FORCED) != 0 || label.contains("forced", true) || label.contains("signs", true)
            // a file you put next to the video beats a track inside it that is in none of the wanted languages
            val region = place(f) == 0 && choice != null && !choice.equals(f.language, true)   // you picked "pt-br", this is "pt"
            return place(f) * 10 + (if (region) 2 else 0) + (if (forced) 5 else 0) - (if (file) 1 else 0)
        }
        val best = groups.minByOrNull { rank(it) } ?: return
        val track = (0 until best.length).firstOrNull { best.isTrackSupported(it) } ?: return
        val f = best.getTrackFormat(0)
        if (rank(best) >= 0 && !noLanguage(f) && place(f) == wanted.size && f.label?.startsWith("from file") != true) {
            p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
            diag("no subtitle in a language you use: off")
            return
        }
        if (!best.isTrackSelected(track)) selectText(best, track)
        diag("chose subtitle: ${best.getTrackFormat(0).language ?: "-"} '${best.getTrackFormat(0).label ?: ""}'")
    }

    /** Styled subtitles for the .ass file that is on, unless switched off; the plain text shows until they are ready. */
    private fun syncStyled(tracks: Tracks) {
        val on = tracks.groups.firstOrNull { it.type == C.TRACK_TYPE_TEXT && it.isSelected }?.getTrackFormat(0)?.label
        val file = on?.let { assFiles[it] }?.takeIf { prefs.getBoolean("styledSubs", true) }
        if (file == styledFile) return
        dropStyled()
        if (file == null) return
        styledFile = file
        val v = tracks.groups.firstOrNull { it.type == C.TRACK_TYPE_VIDEO }?.getTrackFormat(0)
        styled.open(file, v?.width ?: 0, v?.height ?: 0, STYLED_SIZES[prefs.getInt("subSize", 1).coerceIn(0, 2)]) { ok, note ->
            diag("styled subtitles: $note")
            if (ok) {
                subs.alpha = 0f
                android.view.Choreographer.getInstance().run { removeFrameCallback(eachFrame); postFrameCallback(eachFrame) }
            }
        }
    }

    private fun dropStyled() {
        styledFile = null
        styled.close()
        subs.alpha = 1f
        android.view.Choreographer.getInstance().removeFrameCallback(eachFrame)
    }

    private fun noLanguage(f: Format) = f.language.isNullOrBlank() || f.language == C.LANGUAGE_UNDETERMINED

    /** 1 for the first subtitle inside the film, 2 for the second...; 0 for a file next to it. */
    private fun subNumber(groups: List<Tracks.Group>, g: Tracks.Group): Int =
        groups.filter { it.type == C.TRACK_TYPE_TEXT && it.getTrackFormat(0).label?.startsWith("from file") != true }.indexOf(g) + 1

    private fun selectText(g: Tracks.Group, track: Int) {
        val p = player ?: return
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, track))
            .build()
    }

    // ---------- controls ----------

    private fun buildButtons() {
        playBtn = button(R.drawable.ic_pause, "Pause") { togglePlay() }
        button(R.drawable.ic_back10, "10s") { seekBy(-10_000) }
        button(R.drawable.ic_fwd10, "10s") { seekBy(10_000) }
        nextBtn = button(R.drawable.ic_next, "Next episode") { playNext() }
        button(R.drawable.ic_audio, "Audio") { openAudio(it) }
        button(R.drawable.ic_subs, "Subtitles") { openSubtitles(it) }
        button(R.drawable.ic_picture, "Picture") { openPicture(it) }
        button(R.drawable.ic_speed, "Speed") { openSpeed(it) }
        button(R.drawable.ic_info, "Info") { toggleInfo() }
    }

    private fun button(icon: Int, label: String, action: (View) -> Unit): TextView {
        val t = TextView(this).apply {
            text = label
            textSize = 10.5f
            fontVariationSettings = "'wght' 700"
            setTextColor(getColorStateList(R.color.pill_text))
            background = getDrawable(R.drawable.pill_focus_dark)
            setPadding(dp(12f), dp(8f), dp(14f), dp(8f))
            gravity = Gravity.CENTER_VERTICAL
            isFocusable = true
            isClickable = true
            val d = getDrawable(icon)!!.mutate()
            d.setBounds(0, 0, dp(16f), dp(16f))
            setCompoundDrawablesRelative(d, null, null, null)
            compoundDrawablePadding = dp(6f)
            compoundDrawableTintList = getColorStateList(R.color.pill_text)
            setOnClickListener { action(it); bumpHide() }
        }
        buttons.addView(t, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(8f) })
        return t
    }

    private fun updatePlayButton() {
        val playing = player?.playWhenReady == true
        val d = getDrawable(if (playing) R.drawable.ic_pause else R.drawable.ic_play)!!.mutate()
        d.setBounds(0, 0, dp(16f), dp(16f))
        playBtn.setCompoundDrawablesRelative(d, null, null, null)
        playBtn.text = if (playing) "Pause" else "Play"
    }

    private fun setControls(show: Boolean) {
        handler.removeCallbacks(hideControls)
        if (show) {
            if (controls.visibility != View.VISIBLE) {
                controls.animate().cancel()
                controls.alpha = 0f
                controls.visibility = View.VISIBLE
                controls.animate().alpha(1f).setDuration(180).start()
            }
            if (osd.tag == "paused") { osd.visibility = View.GONE; osd.tag = null }
            pauseBar.visibility = View.GONE   // one timeline: the control bar's own takes over
            if (!controls.hasFocus()) (returnFocus?.takeIf { it.visibility == View.VISIBLE } ?: playBtn).requestFocus()
            subs.setBottomPaddingFraction(0.30f)   // keep subtitles above the control bar
            tick()
            diag("controls: ${pTitle.text} | ${pSub.text} | ${timeCur.text} / ${timeTotal.text} | ${endsAt.text} | buttons: " +
                (0 until buttons.childCount).map { buttons.getChildAt(it) as TextView }.filter { it.visibility == View.VISIBLE }.joinToString { it.text })
            bumpHide()
        } else {
            controls.animate().cancel()
            controls.animate().alpha(0f).setDuration(180).withEndAction { controls.visibility = View.GONE }.start()
            subs.setBottomPaddingFraction(0.08f)
            info.visibility = View.GONE
            handler.postDelayed({ showPausedPill() }, 200)
        }
    }

    private fun bumpHide() {
        handler.removeCallbacks(hideControls)
        if (controls.visibility == View.VISIBLE && panel.visibility != View.VISIBLE) {
            handler.postDelayed(hideControls, 5000)
        }
    }

    private fun togglePlay() {
        val p = player ?: return
        if (closed()) {   // OK on a film that stopped with an error did nothing before
            recoveries = 0
            p.playWhenReady = true
            reopen()
            updatePlayButton()
            showPausedPill()
            return
        }
        if (!ready) return   // still opening: OK must not pause it before it starts
        if (p.playbackState == Player.STATE_ENDED) p.seekTo(0)
        p.playWhenReady = !p.playWhenReady
        updatePlayButton()
        showPausedPill()
    }

    /** While paused with the controls hidden, a small timeline stays on screen. */
    private fun showPausedPill() {
        val paused = player?.playWhenReady == false
        val show = paused && controls.visibility != View.VISIBLE && panel.visibility != View.VISIBLE
        pauseBar.visibility = if (show) View.VISIBLE else View.GONE
        if (show) {
            if (osd.tag != "resume") osd.visibility = View.GONE
            updatePauseBar()
        }
    }

    private fun updatePauseBar() {
        val p = player ?: return
        val dur = p.duration.takeIf { it > 0 } ?: 0L
        pauseTime.text = fmt(p.currentPosition)
        pauseTotal.text = if (dur > 0) fmt(dur) else ""
        pauseProg.progress = if (dur > 0) (p.currentPosition * 1000 / dur).toInt() else 0
    }

    private fun seekBy(delta: Long) {
        val p = player ?: return
        val dur = p.duration.takeIf { it > 0 } ?: return
        val to = (p.currentPosition + delta).coerceIn(0, dur - 1000)
        p.seekTo(to)
        if (pauseBar.visibility == View.VISIBLE) { updatePauseBar(); tick(); return }   // paused: the timeline shows it
        if (controls.visibility != View.VISIBLE) {
            osd("${if (delta > 0) "+" else "−"}${abs(delta) / 1000}s   ·   ${fmt(to)} / ${fmt(dur)}", 1500)
        }
        tick()
    }

    private fun osd(text: String, ms: Long) {
        osd.tag = null
        osd.text = text
        osd.visibility = View.VISIBLE
        handler.removeCallbacks(hideOsd)
        handler.postDelayed(hideOsd, ms)
    }

    private fun tick() {
        val p = player ?: return
        if (p.isPlaying) played += 500
        val dur = p.duration.takeIf { it > 0 } ?: 0L
        val pos = p.currentPosition
        if (controls.visibility == View.VISIBLE) {
            seek.duration = dur
            seek.position = pos
            seek.buffered = p.bufferedPosition
            seek.invalidate()
            timeCur.text = fmt(pos)
            timeTotal.text = if (dur > 0) fmt(dur) else ""
            if (dur > 0) {
                val left = ((dur - pos) / p.playbackParameters.speed).toLong()
                endsAt.text = "Ends at " + SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(System.currentTimeMillis() + left))
            }
        }
        if (info.visibility == View.VISIBLE) info.text = infoText()
        if (styled.active && ++ticks % 20 == 0) styled.stats()?.let { diag(it) }
        // offer the next episode during the credits
        if (!upNext && queue.isNotEmpty() && dur > 60_000 && dur - pos in 1..25_000 && p.isPlaying) {
            upNext = true
            val label = (Current.library?.byPath?.get(queue[0]) as? Episode)?.label ?: "next episode"
            osd.text = "Up next: $label   ·   press OK to play now"
            osd.visibility = View.VISIBLE
            handler.removeCallbacks(hideOsd)
            handler.postDelayed(hideOsd, 25_000)
        }
    }

    // ---------- panels ----------

    private class Item(val label: String, val detail: String?, val selected: Boolean, val action: () -> Unit)

    private fun openPanel(from: View, title: String, hint: String, items: List<Item>) {
        returnFocus = from
        handler.removeCallbacks(hideControls)
        controls.visibility = View.GONE
        panelTitle.text = title
        panelHint.text = hint
        panelList.removeAllViews()
        var focusMe: View? = null
        val colors = getColorStateList(R.color.pill_text)
        for (it in items) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = getDrawable(R.drawable.item_focus)
                setPadding(dp(14f), dp(9f), dp(14f), dp(9f))
                isFocusable = true
                isClickable = true
                isSelected = it.selected
                setOnClickListener { _ -> it.action(); closePanel() }
            }
            row.addView(TextView(this).apply {
                text = (if (it.selected) "✓  " else "") + it.label
                textSize = 12f; fontVariationSettings = "'wght' 700"; setTextColor(colors); isDuplicateParentStateEnabled = true
            })
            if (!it.detail.isNullOrBlank()) row.addView(TextView(this).apply {
                text = it.detail
                textSize = 8.5f; fontVariationSettings = "'wght' 600"; setTextColor(colors); alpha = 0.75f; isDuplicateParentStateEnabled = true
            })
            panelList.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(4f) })
            if (it.selected && focusMe == null) focusMe = row
        }
        panel.visibility = View.VISIBLE
        (focusMe ?: panelList.getChildAt(0))?.requestFocus()
        diag("panel $title: " + items.joinToString(" | ") { (if (it.selected) "*" else "") + it.label + (it.detail?.let { d -> " ($d)" } ?: "") })
    }

    private fun closePanel() {
        panel.visibility = View.GONE
        setControls(true)
        returnFocus?.requestFocus()   // back to the button the panel was opened from
    }

    private fun openAudio(from: View) {
        val p = player ?: return
        val items = ArrayList<Item>()
        for (g in p.currentTracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }) {
            for (i in 0 until g.length) {
                val f = g.getTrackFormat(i)
                val ok = g.isTrackSupported(i)
                val detail = listOfNotNull(codecName(f), channels(f.channelCount), f.label?.takeIf { it.isNotBlank() },
                    if (!ok) "can't play on this TV" else null).joinToString("  ·  ")
                items += Item(langName(f.language), detail, g.isTrackSelected(i)) {
                    if (ok) {
                        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                            .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i)).build()
                        f.language?.let { prefs.edit().putString("audio:$titleKey", it).putBoolean("ownAudio:$titleKey", true).apply() }
                    }
                }
            }
        }
        if (items.isEmpty()) items += Item("No audio tracks found", null, false) {}
        openPanel(from, "Audio", "${items.size} track${if (items.size != 1) "s" else ""} in this file", items)
    }

    private fun openSubtitles(from: View) {
        val p = player ?: return
        val groups = p.currentTracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }
        val count = groups.sumOf { it.length }
        val items = ArrayList<Item>()
        items += Item("Off", null, groups.none { it.isSelected }) {
            p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
            prefs.edit().putString("sub:$titleKey", "off").putBoolean("ownSub:$titleKey", true).apply()
        }
        for (g in groups) {
            for (i in 0 until g.length) {
                val f = g.getTrackFormat(i)
                val ok = g.isTrackSupported(i)
                val forced = (f.selectionFlags and C.SELECTION_FLAG_FORCED) != 0
                val detail = listOfNotNull(codecName(f), f.label?.takeIf { it.isNotBlank() }, if (forced) "forced (signs only)" else null,
                    if (!ok) "can't show on this TV" else null).joinToString("  ·  ")
                val number = subNumber(groups, g)
                val name = if (noLanguage(f) && number > 0) "Subtitle $number" else langName(f.language)
                items += Item(name, if (noLanguage(f) && number > 0) "the file doesn't say the language  ·  $detail" else detail, g.isTrackSelected(i)) {
                    if (ok) {
                        selectText(g, i)
                        val e = prefs.edit().putBoolean("ownSub:$titleKey", true)
                        // without a language: remembered as "the file", or by its number inside the film
                        e.putString("sub:$titleKey", if (!noLanguage(f)) f.language else if (number == 0) "file" else "n:$number")
                        e.apply()
                    }
                }
            }
        }
        if (assFiles.isNotEmpty()) {
            val on = prefs.getBoolean("styledSubs", true)
            items += Item("Original style: " + if (on) "On" else "Off",
                if (on) "Signs and songs look and move as they were made. Press to show plain text" else "Plain text in Aurora's style. Press to show signs and songs as they were made", on) {
                prefs.edit().putBoolean("styledSubs", !on).apply()
                syncStyled(p.currentTracks)
            }
        }
        val size = prefs.getInt("subSize", 1)
        listOf("Small", "Medium", "Large").forEachIndexed { i, n ->
            items += Item("Text size: $n", null, size == i) {
                prefs.edit().putInt("subSize", i).apply()
                styleSubtitles()
                dropStyled()   // loaded again with speech in the new size
                syncStyled(p.currentTracks)
            }
        }
        val look = prefs.getInt("subLook", 0)
        listOf("Soft shadow" to "Clean, like streaming apps (recommended)", "Outline" to "Thin black edge", "Dark box" to "Easiest to read on bright scenes")
            .forEachIndexed { i, (n, d) -> items += Item("Style: $n", d, look == i) { prefs.edit().putInt("subLook", i).apply(); styleSubtitles() } }
        openPanel(from, "Subtitles", "$count track${if (count != 1) "s" else ""}, in the file and next to it", items)
    }

    private fun openPicture(from: View) {
        val v = player?.videoFormat
        val cut = v?.let { cutByFilling(it) }
        // most shows are the TV's own shape: both modes would look the same, so there is nothing to choose
        if (cut == "") return openPanel(from, "Picture", "Nothing to change for this one",
            listOf(Item("Original", "Already fills the screen, nothing is cut off", true) {}))
        val cur = video.resizeMode
        fun mode(m: Int, label: String, detail: String) = Item(label, detail, cur == m) {
            if (video.resizeMode != m) { video.resizeMode = m; redrawPaused() }
            prefs.edit().putInt("resize:$titleKey", m).apply()
            if (info.visibility == View.VISIBLE) info.text = infoText()
        }
        openPanel(from, "Picture", "For this title. Only Original shows the film as it was made", listOf(
            mode(AspectRatioFrameLayout.RESIZE_MODE_FIT, "Original", "Whole film, with black bars (recommended)"),
            mode(AspectRatioFrameLayout.RESIZE_MODE_ZOOM, "Fill screen", "No black bars; " + (cut?.let { "cuts off $it" } ?: "cuts the edges")),
        ))
    }

    /**
     * The TV's video layer takes a new picture size only together with a new frame, so while paused the old mode
     * stayed on the screen. Showing the frame again brings the new one. The player ignores a jump to exactly where
     * it already is, hence the 1 ms.
     */
    private fun redrawPaused() {
        handler.removeCallbacks(redraw)
        handler.postDelayed(redraw, 150)   // once the new size has reached the video layer
    }
    private val redraw = Runnable {
        val p = player ?: return@Runnable
        if (p.isPlaying || p.playbackState != Player.STATE_READY) return@Runnable
        val at = p.currentPosition
        p.seekTo(if (at > 0) at - 1 else 1)
        diag("picture mode changed while paused: frame shown again")
    }

    private fun openSpeed(from: View) {
        val p = player ?: return
        val cur = p.playbackParameters.speed
        openPanel(from, "Speed", "For this video", listOf(0.75f, 1f, 1.25f, 1.5f).map { s ->
            Item(if (s == 1f) "Normal" else "${s}×", null, abs(cur - s) < 0.01f) { p.setPlaybackSpeed(s) }
        })
    }

    private fun toggleInfo() {
        info.visibility = if (info.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        info.text = infoText()
    }

    private fun infoText(): String {
        val p = player ?: return ""
        val v = p.videoFormat
        val a = p.audioFormat
        val sb = StringBuilder("VIDEO\n")
        if (v != null) {
            val depth = v.colorInfo?.lumaBitdepth?.takeIf { it > 0 }
            val hdr = when {
                v.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION -> "Dolby Vision"
                v.colorInfo?.colorTransfer == C.COLOR_TRANSFER_ST2084 -> "HDR10"
                v.colorInfo?.colorTransfer == C.COLOR_TRANSFER_HLG -> "HLG"
                else -> "SDR"
            }
            sb.append("${v.width} × ${v.height}  ·  ${Shape.label(v.width * v.pixelWidthHeightRatio / v.height.coerceAtLeast(1))}  ·  ${codecName(v)}${depth?.let { " $it-bit" } ?: ""}")
            if (v.frameRate > 0) sb.append("  ·  " + "%.3f".format(Locale.US, v.frameRate).trimEnd('0').trimEnd('.') + " fps")
            sb.append("  ·  $hdr\n")
            sb.append("Decoder: ${videoDecoder.ifBlank { "…" }}${if (hardware(videoDecoder)) " (hardware)" else ""}\n")
            sb.append("Picture: ${shownAs(v)}\n")
        } else sb.append("…\n")
        sb.append("\nAUDIO\n")
        if (a != null) {
            sb.append(listOfNotNull(langName(a.language), codecName(a), channels(a.channelCount),
                a.sampleRate.takeIf { it > 0 }?.let { "${it / 1000} kHz" }).joinToString("  ·  ") + "\n")
            sb.append("Decoder: ${audioDecoder.ifBlank { "…" }}\n")
        } else sb.append("…\n")
        val f = File(path)
        sb.append("\nFILE\n${f.name}\n${fmtBytes(f.length())}  ·  speed ${p.playbackParameters.speed}×")
        return sb.toString()
    }

    /** What Fill screen cuts off this film ("26% of the width"); "" when it has the screen's shape, null when not known yet. */
    private fun cutByFilling(v: Format): String? {
        if (v.width <= 0 || v.height <= 0 || video.width == 0 || video.height == 0) return null
        val film = v.width * v.pixelWidthHeightRatio / v.height
        val screen = video.width.toFloat() / video.height
        val off = maxOf(film / screen, screen / film)   // 1 = same shape as the screen
        if (off < 1.01f) return ""
        return "${Math.round((1 - 1 / off) * 100)}% of the ${if (film > screen) "width" else "height"}"
    }

    private fun shownAs(v: Format): String {
        val cut = cutByFilling(v) ?: return "…"
        return when {
            cut == "" -> "the whole film, fills the screen"
            video.resizeMode == AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> "Fill screen, $cut is cut off"
            else -> "Original, the whole film"
        }
    }

    private fun hardware(name: String) =
        name.isNotBlank() && !name.startsWith("c2.android") && !name.startsWith("OMX.google") && !name.contains("ffmpeg", true)

    private fun langName(code: String?): String {
        if (code.isNullOrBlank() || code == "und") return "Unknown language"
        return Locale.forLanguageTag(code).getDisplayLanguage(Locale.ENGLISH).ifBlank { code }
    }

    private fun channels(n: Int): String? = when (n) {
        Format.NO_VALUE, 0 -> null
        1 -> "Mono"
        2 -> "Stereo"
        6 -> "5.1"
        8 -> "7.1"
        else -> "$n ch"
    }

    private fun codecName(f: Format): String? {
        val m = f.sampleMimeType ?: return null
        val real = if (m == MimeTypes.APPLICATION_MEDIA3_CUES) (f.codecs ?: m) else m
        return when (real) {
            MimeTypes.AUDIO_AC3 -> "Dolby Digital"
            MimeTypes.AUDIO_E_AC3 -> "Dolby Digital Plus"
            MimeTypes.AUDIO_E_AC3_JOC -> "Dolby Atmos"
            MimeTypes.AUDIO_TRUEHD -> "Dolby TrueHD"
            MimeTypes.AUDIO_DTS -> "DTS"
            MimeTypes.AUDIO_DTS_HD -> "DTS-HD"
            MimeTypes.AUDIO_DTS_EXPRESS -> "DTS Express"
            MimeTypes.AUDIO_AAC -> "AAC"
            MimeTypes.AUDIO_OPUS -> "Opus"
            MimeTypes.AUDIO_FLAC -> "FLAC"
            MimeTypes.AUDIO_MPEG -> "MP3"
            MimeTypes.AUDIO_VORBIS -> "Vorbis"
            MimeTypes.AUDIO_RAW -> "PCM"
            MimeTypes.VIDEO_H265 -> "HEVC"
            MimeTypes.VIDEO_H264 -> "H.264"
            MimeTypes.VIDEO_AV1 -> "AV1"
            MimeTypes.VIDEO_VP9 -> "VP9"
            MimeTypes.VIDEO_DOLBY_VISION -> "Dolby Vision"
            MimeTypes.VIDEO_MPEG2 -> "MPEG-2"
            MimeTypes.APPLICATION_SUBRIP -> "SRT"
            MimeTypes.TEXT_SSA -> "ASS"
            MimeTypes.TEXT_VTT -> "WebVTT"
            MimeTypes.APPLICATION_PGS -> "PGS (picture)"
            MimeTypes.APPLICATION_VOBSUB -> "VobSub (picture)"
            MimeTypes.APPLICATION_TX3G -> "MP4 text"
            else -> real.substringAfter('/').uppercase()
        }
    }

    private fun styleSubtitles() {
        val size = SUB_SIZES[prefs.getInt("subSize", 1).coerceIn(0, 2)]
        val (edge, box) = when (prefs.getInt("subLook", 0)) {
            1 -> CaptionStyleCompat.EDGE_TYPE_OUTLINE to Color.TRANSPARENT
            2 -> CaptionStyleCompat.EDGE_TYPE_NONE to 0xB3000000.toInt()
            else -> CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW to Color.TRANSPARENT
        }
        subs.apply {
            setApplyEmbeddedStyles(false)
            setApplyEmbeddedFontSizes(false)
            setStyle(CaptionStyleCompat(0xFFF8F8F2.toInt(), box, Color.TRANSPARENT, edge, 0xE6000000.toInt(), subtitleFont()))
            setFractionalTextSize(size)
            setBottomPaddingFraction(if (controls.visibility == View.VISIBLE) 0.30f else 0.08f)
        }
    }

    /** Aurora's Manrope at semi-bold; Arabic falls back to the system Arabic font. */
    private var subFont: Typeface? = null
    private fun subtitleFont(): Typeface = subFont ?: runCatching {
        val f = File(cacheDir, "manrope.ttf")
        if (!f.exists()) resources.openRawResource(R.font.manrope).use { input -> f.outputStream().use { input.copyTo(it) } }
        Typeface.Builder(f).setFontVariationSettings("'wght' 760").setFallback("sans-serif").build()
    }.getOrDefault(Typeface.create("sans-serif-medium", Typeface.NORMAL)).also { subFont = it }

    /** Subtitles written in ALL CAPS (common in English SDH files) become normal sentence case. */
    private fun tidy(c: androidx.media3.common.text.Cue): androidx.media3.common.text.Cue {
        val t = c.text?.toString() ?: return c
        val letters = t.filter { it.isLetter() }
        if (letters.length < 4 || letters.any { it.isLowerCase() } || letters.none { it in 'A'..'Z' }) return c
        val sb = StringBuilder(t.lowercase())
        var start = true
        for (i in sb.indices) {
            val ch = sb[i]
            if (ch.isLetter()) {
                if (start) { sb.setCharAt(i, ch.uppercaseChar()); start = false }
            } else if (ch == '.' || ch == '!' || ch == '?' || ch == '\n' || ch == '-' || ch == '♪') start = true
        }
        // "i", "i'm", "i'll"... stay capital
        val fixed = Regex("""(?<![\p{L}'])i(?=$|[\s,.!?'’])""").replace(sb.toString(), "I")
        return c.buildUpon().setText(fixed).build()
    }

    // ---------- keys ----------

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        val code = e.keyCode
        val down = e.action == KeyEvent.ACTION_DOWN
        // media keys work in every state
        when (code) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> { if (down) togglePlay(); return true }
            KeyEvent.KEYCODE_MEDIA_PLAY -> { if (down) { if (closed()) togglePlay() else { player?.play(); updatePlayButton() } }; return true }
            KeyEvent.KEYCODE_MEDIA_PAUSE -> { if (down) { player?.pause(); updatePlayButton() }; return true }
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { if (down) seekBy(30_000); return true }
            KeyEvent.KEYCODE_MEDIA_REWIND -> { if (down) seekBy(-30_000); return true }
            KeyEvent.KEYCODE_MEDIA_NEXT -> { if (down) playNext(); return true }
            KeyEvent.KEYCODE_INFO -> { if (down) { setControls(true); toggleInfo() }; return true }
        }
        if (swallowUp && !down) { swallowUp = false; return true }
        if (panel.visibility == View.VISIBLE) {
            if (code == KeyEvent.KEYCODE_BACK) { if (down) closePanel(); return true }
            return super.dispatchKeyEvent(e)
        }
        if (controls.visibility == View.VISIBLE) {
            if (code == KeyEvent.KEYCODE_BACK) { if (down) setControls(false); return true }
            bumpHide()
            return super.dispatchKeyEvent(e)
        }
        // controls hidden: the remote drives playback directly
        if (!down) return super.dispatchKeyEvent(e)
        val step = when { e.repeatCount < 4 -> 10_000L; e.repeatCount < 12 -> 30_000L; else -> 60_000L }
        return when (code) {
            KeyEvent.KEYCODE_DPAD_LEFT -> { seekBy(-step); true }
            KeyEvent.KEYCODE_DPAD_RIGHT -> { seekBy(step); true }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                swallowUp = true
                when {
                    resumeOffer > 0 && osd.tag == "resume" && osd.visibility == View.VISIBLE -> {
                        continued = true
                        if (player?.mediaItemCount == 0) startAt = resumeOffer else player?.seekTo(resumeOffer)
                        osd("Continuing from ${fmt(resumeOffer)}", 1500)
                        // some files lose their sound after this jump on this TV; a quick pause and play restarts it
                        handler.postDelayed({ player?.let { if (it.playWhenReady) { it.pause(); it.play() } } }, 700)
                        resumeOffer = 0L
                    }
                    upNext && osd.visibility == View.VISIBLE -> playNext()
                    else -> togglePlay()
                }
                true
            }
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> { swallowUp = true; setControls(true); true }
            KeyEvent.KEYCODE_BACK -> { swallowUp = true; finish(); true }
            else -> super.dispatchKeyEvent(e)
        }
    }

    // ---------- episodes, progress ----------

    private fun playNext() {
        val n = queue.firstOrNull() ?: return
        val p = player
        val nearEnd = p != null && p.duration > 0 && p.currentPosition > p.duration * 0.9
        save(finished = nearEnd)
        queue.removeAt(0)
        load(n, resumeAt(this, n))
        setControls(false)
    }

    private fun onEnded() {
        save(finished = true)
        val next = queue.removeFirstOrNull()
        if (next != null) load(next, resumeAt(this, next)) else finish()
    }

    private fun save(finished: Boolean = false) {
        val p = player ?: return
        val dur = p.duration
        if (dur <= 0 || dur == C.TIME_UNSET) return
        val pos = p.currentPosition
        val keep = Watch.toSave(before?.pos ?: 0L, before?.dur ?: 0L, pos, dur, played, continued, finished) ?: return
        Progress.set(this, path, keep, dur)
    }

    private fun fmt(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    }

    /** A small rolling log at /sdcard/Aurora/player.log, readable over adb. */
    private fun diag(line: String) {
        runCatching {
            val f = File(File(Environment.getExternalStorageDirectory(), "Aurora").apply { mkdirs() }, "player.log")
            if (f.length() > 64_000) f.delete()
            f.appendText(SimpleDateFormat("HH:mm:ss", Locale.US).format(Date()) + " " + line + "\n")
        }
    }

    private var loadedAt = 0L
    private var ready = false
    private var ticks = 0
    private var startAt = 0L
    private var away = false   // another app is in front, or the TV is off
    private var waits = 0
    private var droppedTotal = 0
    /** a slow file: say so, rather than a black screen that looks stuck */
    private val showOpening = Runnable { if (!ready && osd.tag != "resume") { osd("Opening…", 30_000); osd.tag = "opening" } }

    override fun onStart() {
        super.onStart()
        if (path.isNotEmpty()) nowPlaying = path
        handler.postDelayed(saver, 5000)
    }

    override fun onResume() {
        super.onResume()
        if (!away) return
        away = false
        recoveries = 0
        if (closed()) reopen()
    }

    override fun onPause() {
        // the TV is being turned off: the SSD goes about a second later, and onStop can come too late
        if (!getSystemService(android.os.PowerManager::class.java).isInteractive) letGo()
        super.onPause()
    }

    override fun onStop() {
        nowPlaying = null
        letGo()
        handler.removeCallbacks(saver)
        super.onStop()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        dropStyled()
        player?.release()
        player = null
        super.onDestroy()
    }
}
