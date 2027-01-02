package app.aurora.launcher

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

/** Where you stopped in each file. */
object Progress {
    data class Entry(val path: String, val pos: Long, val dur: Long, val at: Long) {
        val frac get() = if (dur > 0) pos.toFloat() / dur else 0f
    }

    private fun prefs(c: Context) = c.getSharedPreferences("progress", Context.MODE_PRIVATE)

    fun get(c: Context, path: String): Entry? = prefs(c).getString(path, null)?.let { parse(path, it) }

    fun set(c: Context, path: String, pos: Long, dur: Long) {
        if (dur <= 0) return
        prefs(c).edit().putString(path, "$pos|$dur|${System.currentTimeMillis()}").apply()
    }

    /** A file or folder got a new name: its watch progress goes with it. */
    fun moved(c: Context, from: String, to: String) {
        val p = prefs(c)
        val e = p.edit()
        for ((k, v) in p.all) if (v is String && (k == from || k.startsWith("$from/"))) e.remove(k).putString(to + k.removePrefix(from), v)
        e.apply()
    }

    fun all(c: Context): List<Entry> =
        prefs(c).all.mapNotNull { (k, v) -> (v as? String)?.let { parse(k, it) } }.sortedByDescending { it.at }

    private fun parse(path: String, s: String): Entry? {
        val p = s.split('|')
        return if (p.size == 3) Entry(path, p[0].toLong(), p[1].toLong(), p[2].toLong()) else null
    }
}

fun minutesLeft(e: Progress.Entry): String {
    val m = ((e.dur - e.pos) / 60000).coerceAtLeast(1)
    return if (m >= 60) "${m / 60}h ${"%02d".format(m % 60)}m left" else "$m min left"
}

fun fmtBytes(b: Long): String = when {
    b >= 1L shl 40 -> "%.1f TB".format(b / (1L shl 40).toDouble())
    b >= 1L shl 30 -> "%.0f GB".format(b / (1L shl 30).toDouble())
    else -> "%.0f MB".format(b / (1L shl 20).toDouble())
}

/** Frames grabbed from the videos, used until real posters exist. Saved once, reused forever. */
object Thumbs {
    private val failed = ConcurrentHashMap.newKeySet<String>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)   // not a screen's: one that closes would leave the queue stuck
    private val queue = LinkedHashSet<String>()
    private var running = false
    var onReady: (() -> Unit)? = null

    fun file(c: Context, video: File) =
        File(File(c.filesDir, "thumbs").apply { mkdirs() }, "v2_%08x_%x.jpg".format(video.path.hashCode(), video.length()))

    fun ready(c: Context, video: File): File? = file(c, video).takeIf { it.exists() }

    fun request(c: Context, video: File) {
        if (ready(c, video) != null || video.path in failed) return
        synchronized(queue) {
            if (!queue.add(video.path) || running) return
            running = true
        }
        val app = c.applicationContext
        scope.launch {
            while (true) {
                val path = synchronized(queue) {
                    val next = queue.firstOrNull()
                    if (next == null) running = false else queue.remove(next)
                    next
                } ?: break
                val ok = runCatching { grab(app, File(path)) }.getOrDefault(false)
                if (!ok) { if (File(path).exists()) failed.add(path) } else withContext(Dispatchers.Main) { onReady?.invoke() }
            }
        }
    }

    private fun grab(c: Context, v: File): Boolean {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(v.path)
            val dur = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            // try a frame a sixth of the way in, then a third; the TV's software HEVC decoder
            // sometimes returns green garbage for 10-bit files, so check before keeping one
            for (part in intArrayOf(6, 3)) {
                val at = if (dur > 0) dur * 1000 / part else 60_000_000L * (7 - part)
                val bmp = r.getScaledFrameAtTime(at, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 640, 360) ?: continue
                if (looksBroken(bmp)) { bmp.recycle(); continue }
                file(c, v).outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 82, it) }
                bmp.recycle()
                return true
            }
            return false
        } finally {
            r.release()
        }
    }

    /** Broken decodes come out as mostly saturated green stripes. */
    private fun looksBroken(b: Bitmap): Boolean {
        val w = 48; val h = 27
        val s = Bitmap.createScaledBitmap(b, w, h, true)
        val px = IntArray(w * h)
        s.getPixels(px, 0, w, 0, 0, w, h)
        if (s !== b) s.recycle()
        var green = 0
        var rowJumps = 0
        for (y in 0 until h) {
            for (x in 0 until w) {
                val p = px[y * w + x]
                val r = (p shr 16) and 255; val g = (p shr 8) and 255; val bl = p and 255
                if (g > 70 && g > r * 1.5 && g > bl * 1.5) green++
                if (y > 0) {
                    val q = px[(y - 1) * w + x]
                    if (Math.abs(((q shr 8) and 255) - g) > 90) rowJumps++
                }
            }
        }
        return green > px.size / 4 || rowJumps > px.size / 3
    }
}

/**
 * Posters, backdrops and logos from TMDB. Only active once a key is saved in
 * files/tmdb_key.txt (a v3 API key or a v4 read token). Results are cached in files/tmdb.json.
 */
object Art {
    data class Info(
        val poster: String?, val backdrop: String?, val genre: String?,
        val year: Int?, val rating: Double?, val logo: String? = null, val id: Int = 0,
        val lang: String? = null,   // original language, e.g. "de" for Dark
    )

    data class Ep(val number: Int, val name: String?, val still: String?, val runtime: Int)

    private val cache = ConcurrentHashMap<String, Info>()
    private val failed = ConcurrentHashMap.newKeySet<String>()   // TMDB knows nothing under that name
    private var loaded = false

    private fun apiKey(c: Context): String? =
        File(c.filesDir, "tmdb_key.txt").takeIf { it.exists() }?.readText()?.trim()?.ifBlank { null }

    fun enabled(c: Context) = apiKey(c) != null

    /** A file named aurora-tmdb-key.txt at the top of the SSD replaces the saved key. */
    fun importKey(c: Context, volumes: List<File>) {
        for (v in volumes) {
            val f = File(v, "aurora-tmdb-key.txt")
            val k = runCatching { f.readText().trim() }.getOrNull()?.takeIf { it.length >= 20 } ?: continue
            val saved = File(c.filesDir, "tmdb_key.txt")
            if (runCatching { saved.readText().trim() }.getOrNull() != k) {
                saved.writeText(k)
                failed.clear()
            }
            return
        }
    }
    fun info(k: String): Info? = cache[k]

    @Synchronized
    fun load(c: Context) {
        if (loaded) return
        loaded = true
        val f = File(c.filesDir, CACHE)
        if (!f.exists()) return
        runCatching {
            val o = JSONObject(f.readText())
            o.keys().forEach { k ->
                val j = o.getJSONObject(k)
                cache[k] = Info(
                    j.str("poster"), j.str("backdrop"), j.str("genre"),
                    j.optInt("year").takeIf { it > 0 }, j.optDouble("rating").takeIf { !it.isNaN() && it > 0 },
                    j.str("logo"), j.optInt("id"), j.str("lang"),
                )
            }
        }
    }

    private fun save(c: Context) {
        val o = JSONObject()
        cache.forEach { (k, v) ->
            o.put(k, JSONObject().apply {
                put("poster", v.poster); put("backdrop", v.backdrop);
                put("genre", v.genre); put("year", v.year ?: 0); put("rating", v.rating ?: 0.0); put("logo", v.logo); put("id", v.id); put("lang", v.lang)
            })
        }
        File(c.filesDir, CACHE).writeText(o.toString())
    }

    private val fetching = Any()

    /** Looks up anything not cached yet. Returns true if something new arrived. */
    fun fetch(c: Context, lib: Library): Boolean = synchronized(fetching) {   // Home asks each time it opens: one at a time
        val key = apiKey(c) ?: return false
        load(c)
        var changed = false
        var trouble = 0
        val jobs = lib.movies.map { Triple(it.key, it.title, it.year) to false } +
            lib.shows.map { Triple(it.key, it.title, null as Int?) to true }
        for ((t, tv) in jobs) {
            val (k, title, year) = t
            if (cache.containsKey(k) || k in failed) continue
            val info = try { search(key, title, year, tv) } catch (_: IOException) {
                // no network (the TV was just turned on): not the title's fault, so it is asked again next time
                if (++trouble >= 2) break
                continue
            } catch (_: Exception) { null }
            if (info != null) { cache[k] = info; changed = true } else failed.add(k)
        }
        if (changed) runCatching { save(c) }
        return changed
    }

    private const val CACHE = "tmdb_v4.json"   // v2 logos, v3 TMDB id (episode lists), v4 original language

    /** Episode names, stills and runtimes for one season; cached on disk after the first look-up. */
    fun season(c: Context, showKey: String, season: Int): List<Ep>? {
        val id = cache[showKey]?.id?.takeIf { it > 0 } ?: return null
        val f = File(c.filesDir, "season_${id}_$season.json")
        val json = if (f.exists()) runCatching { JSONObject(f.readText()) }.getOrNull() else null
        val o = json ?: run {
            val key = apiKey(c) ?: return null
            runCatching { get(key, "tv/$id/season/$season") }.getOrNull()?.also { f.writeText(it.toString()) } ?: return null
        }
        val eps = o.optJSONArray("episodes") ?: return null
        return (0 until eps.length()).map { i ->
            val e = eps.getJSONObject(i)
            Ep(e.optInt("episode_number"), e.str("name"), e.str("still_path")?.let { "https://image.tmdb.org/t/p/w300$it" }, e.optInt("runtime"))
        }
    }

    /**
     * A poster for each season card, taken from the show's own other posters (not the season posters,
     * which can give away who is still around). `seasons` is in the order the cards are shown; the
     * first card gets the best-voted alternative, the next card the next one, wrapping round if the
     * show has fewer posters than seasons. Holding OK on a card picks another one, which is remembered.
     */
    fun seasonPosters(c: Context, showKey: String, seasons: List<Int>): Map<Int, String>? {
        val alts = otherPosters(c, showKey) ?: return null
        if (alts.isEmpty()) return emptyMap()
        return seasons.withIndex().associate { (i, s) -> s to "https://image.tmdb.org/t/p/w185${alts[picked(c, showKey, s, i) % alts.size]}" }
    }

    /** The next poster for one season's card. */
    fun nextSeasonPoster(c: Context, showKey: String, seasons: List<Int>, season: Int): Map<Int, String>? {
        val n = otherPosters(c, showKey)?.size?.takeIf { it > 1 } ?: return null
        val now = picked(c, showKey, season, seasons.indexOf(season))
        c.getSharedPreferences("posters", Context.MODE_PRIVATE).edit().putInt("$showKey:$season", (now + 1) % n).apply()
        return seasonPosters(c, showKey, seasons)
    }

    private fun picked(c: Context, showKey: String, season: Int, usual: Int) =
        c.getSharedPreferences("posters", Context.MODE_PRIVATE).getInt("$showKey:$season", usual)

    /** The show's posters without its main one. Looked up once and kept on disk; an empty answer is asked again the next day. */
    private fun otherPosters(c: Context, showKey: String): List<String>? {
        val info = cache[showKey] ?: return null
        val id = info.id.takeIf { it > 0 } ?: return null
        val f = File(c.filesDir, "altposters_$id.json")
        var paths = if (f.exists()) runCatching { JSONObject(f.readText()).optJSONArray("p") }.getOrNull()?.let { a ->
            (0 until a.length()).map { a.getString(it) }
        } else null
        if (paths?.isEmpty() == true && System.currentTimeMillis() - f.lastModified() > 24 * 3600_000L) paths = null
        if (paths == null) {
            val key = apiKey(c) ?: return null
            // English or text-free posters only, best-voted first (TMDB already sorts them that way)
            val a = runCatching { get(key, "tv/$id/images?include_image_language=en,null") }.getOrNull()
                ?.optJSONArray("posters") ?: return null
            paths = (0 until a.length()).mapNotNull { a.getJSONObject(it).str("file_path") }.distinct().take(30)
            runCatching { f.writeText(JSONObject().put("p", org.json.JSONArray(paths)).toString()) }
        }
        // leave out the main poster the Home screen already shows, unless it is the only one
        val main = info.poster?.substringAfterLast('/')
        return paths.filter { it.substringAfterLast('/') != main }.ifEmpty { paths }
    }

    private fun get(key: String, path: String): JSONObject? {
        val bearer = key.startsWith("eyJ")
        val url = "https://api.themoviedb.org/3/$path" + (if (bearer) "" else (if ('?' in path) "&" else "?") + "api_key=$key")
        val con = URL(url).openConnection() as HttpURLConnection
        con.connectTimeout = 6000
        con.readTimeout = 8000
        con.setRequestProperty("Accept", "application/json")
        if (bearer) con.setRequestProperty("Authorization", "Bearer $key")
        if (con.responseCode != 200) return null
        return JSONObject(con.inputStream.bufferedReader().readText())
    }

    /** The official title art: English first, then language-free, PNG only (no SVG decoder here). */
    private fun logo(key: String, id: Int, tv: Boolean): String? {
        val logos = runCatching { get(key, "${if (tv) "tv" else "movie"}/$id/images?include_image_language=en,null") }
            .getOrNull()?.optJSONArray("logos") ?: return null
        val all = (0 until logos.length()).map { logos.getJSONObject(it) }.filter { it.optString("file_path").endsWith(".png") }
        val pick = all.firstOrNull { it.optString("iso_639_1") == "en" } ?: all.firstOrNull()
        return pick?.optString("file_path")?.let { "https://image.tmdb.org/t/p/w500$it" }
    }

    /** Screensaver artwork for one title by its TMDB id: name, year, genre, wide backdrop and logo. Cached on disk. */
    data class Slide(val title: String, val year: Int?, val genre: String?, val backdrop: String, val logo: String?)

    private val slides = HashMap<String, Slide?>()

    @Synchronized
    fun slide(c: Context, tv: Boolean, id: Int): Slide? {
        val k = (if (tv) "tv:" else "mv:") + id
        if (slides.isEmpty()) runCatching {
            val o = JSONObject(File(c.filesDir, "slides.json").readText())
            o.keys().forEach { kk -> val j = o.getJSONObject(kk); slides[kk] = j.str("b")?.let { Slide(j.optString("t"), j.optInt("y").takeIf { it > 0 }, j.str("g"), it, j.str("l")) } }
        }
        if (slides.containsKey(k)) return slides[k]
        val key = apiKey(c) ?: return null
        val j = runCatching { get(key, "${if (tv) "tv" else "movie"}/$id?append_to_response=images&include_image_language=en,null") }.getOrNull()
        val s = j?.str("backdrop_path")?.let { b ->
            val logos = j.optJSONObject("images")?.optJSONArray("logos")
            val all = (0 until (logos?.length() ?: 0)).map { logos!!.getJSONObject(it) }.filter { it.optString("file_path").endsWith(".png") }
            val logo = (all.firstOrNull { it.optString("iso_639_1") == "en" } ?: all.firstOrNull())?.optString("file_path")
            val genres = j.optJSONArray("genres")?.let { g -> (0 until g.length()).map { g.getJSONObject(it).optString("name") }.take(2).joinToString(" · ") }
            Slide(j.str(if (tv) "name" else "title") ?: "", j.optString(if (tv) "first_air_date" else "release_date").take(4).toIntOrNull(),
                genres?.ifBlank { null }, "https://image.tmdb.org/t/p/w1280$b", logo?.let { "https://image.tmdb.org/t/p/w500$it" })
        }
        if (j == null) return null   // network trouble: try again next time
        slides[k] = s
        val o = JSONObject()
        slides.forEach { (kk, v) -> o.put(kk, JSONObject().apply { if (v != null) { put("t", v.title); put("y", v.year ?: 0); put("g", v.genre); put("b", v.backdrop); put("l", v.logo) } }) }
        File(c.filesDir, "slides.json").writeText(o.toString())
        return s
    }

    private fun search(key: String, title: String, year: Int?, tv: Boolean): Info? {
        var url = "https://api.themoviedb.org/3/search/${if (tv) "tv" else "movie"}?include_adult=false&query=" +
            URLEncoder.encode(title, "UTF-8")
        if (year != null) url += if (tv) "&first_air_date_year=$year" else "&year=$year"
        val bearer = key.startsWith("eyJ")
        if (!bearer) url += "&api_key=$key"
        val con = URL(url).openConnection() as HttpURLConnection
        con.connectTimeout = 6000
        con.readTimeout = 8000
        con.setRequestProperty("Accept", "application/json")
        if (bearer) con.setRequestProperty("Authorization", "Bearer $key")
        if (con.responseCode != 200) throw IOException("TMDB answered ${con.responseCode}")
        val results = JSONObject(con.inputStream.bufferedReader().readText()).optJSONArray("results") ?: return null
        if (results.length() == 0) return null
        // Many titles share a name ("Dark"): prefer exact title matches, then the most-voted one
        val want = norm(title)
        val j = (0 until minOf(results.length(), 10)).map { results.getJSONObject(it) }.maxByOrNull { r ->
            val names = listOf(r.optString("name"), r.optString("title"), r.optString("original_name"), r.optString("original_title"))
            val exact = names.any { it.isNotBlank() && norm(it) == want }
            (if (exact) 1_000_000 else 0) + r.optInt("vote_count")
        } ?: return null
        val genre = j.optJSONArray("genre_ids")?.let { a ->
            (0 until a.length()).mapNotNull { GENRES[a.getInt(it)] }.distinct().take(2).joinToString(" · ")
        }?.ifBlank { null }
        return Info(
            j.str("poster_path")?.let { "https://image.tmdb.org/t/p/w342$it" },
            j.str("backdrop_path")?.let { "https://image.tmdb.org/t/p/w1280$it" },
            genre,
            j.optString(if (tv) "first_air_date" else "release_date").take(4).toIntOrNull(),
            j.optDouble("vote_average").takeIf { !it.isNaN() && it > 0 },
            j.optInt("id").takeIf { it > 0 }?.let { logo(key, it, tv) },
            j.optInt("id"),
            j.str("original_language"),
        )
    }

    private fun JSONObject.str(n: String): String? = if (isNull(n)) null else optString(n).ifBlank { null }

    private val GENRES = mapOf(
        28 to "Action", 12 to "Adventure", 16 to "Animation", 35 to "Comedy", 80 to "Crime", 99 to "Documentary",
        18 to "Drama", 10751 to "Family", 14 to "Fantasy", 36 to "History", 27 to "Horror", 10402 to "Music",
        9648 to "Mystery", 10749 to "Romance", 878 to "Sci-Fi", 53 to "Thriller", 10752 to "War", 37 to "Western",
        10759 to "Action", 10762 to "Kids", 10765 to "Sci-Fi", 10766 to "Soap", 10768 to "War"
    )
}
