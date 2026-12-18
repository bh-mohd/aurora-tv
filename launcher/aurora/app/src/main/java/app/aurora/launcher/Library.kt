package app.aurora.launcher

import android.content.Context
import android.os.Environment
import android.os.StatFs
import android.os.storage.StorageManager
import java.io.File

/** One film on the drive. */
class Movie(val title: String, val year: Int?, val file: File, val added: Long, val uhd: Boolean) {
    val key get() = "mv:" + norm(title) + (year?.let { ":$it" } ?: "")
}

/** One episode file. [show] is set when the show is built. */
class Episode(val season: Int, val number: Int, val title: String?, val file: File, val added: Long) {
    lateinit var show: Show
    val label get() = "S$season · E$number"
}

class Show(val title: String, val episodes: List<Episode>) {
    val added = episodes.maxOf { it.added }
    val seasons = episodes.map { it.season }.distinct().size
    val uhd = episodes.any { Names.isUhd(it.file.path) }
    val key get() = "tv:" + norm(title)

    init { episodes.forEach { it.show = this } }

    fun next(e: Episode): Episode? = episodes.getOrNull(episodes.indexOf(e) + 1)
    fun after(e: Episode): List<Episode> = episodes.drop(episodes.indexOf(e) + 1)
}

class Library(val movies: List<Movie>, val shows: List<Show>, val volume: File?, val freeBytes: Long) {
    /** file path -> Movie or Episode */
    val byPath: Map<String, Any> = HashMap<String, Any>().apply {
        movies.forEach { put(it.file.path, it) }
        shows.forEach { s -> s.episodes.forEach { put(it.file.path, it) } }
    }
    val count get() = movies.size + shows.size
}

private val NON_ALNUM = Regex("[^a-z0-9]+")
/** The last scanned library, shared with the episode screen. */
object Current { @Volatile var library: Library? = null }

fun norm(s: String) = s.lowercase().replace(NON_ALNUM, "")

/** Turns release-style file names into titles, years and episode numbers. */
object Names {
    private val SE = Regex("""(?i)(?:^|[ ._\-\[(])S(\d{1,2})[ ._-]*E(\d{1,3})""")
    private val XE = Regex("""(?i)(?:^|[ ._\-])(\d{1,2})x(\d{2,3})(?=[ ._\-]|$)""")
    private val SEASON_DIR = Regex("""(?i)^(.*?)[ ._-]*(?:S|Season[ ._-]*)(\d{1,2})$""")
    private val NUM_EP = Regex("""^(\d{1,2})(\d{2})(?=[ ._\-]|$)""")
    private val YEAR = Regex("""(?<!\d)(19[2-9]\d|20[0-4]\d)(?!\d)""")
    private val JUNK = Regex(
        """(?i)(?:^|[ ._\-\[(])(2160p|1080p|720p|480p|4k|uhd|hdr10\+?|hdr|dolby[ ._]?vision|bluray|blu-ray|brrip|bdrip|""" +
            """web-?dl|webrip|web|hdtv|x26[45]|h[ .]?26[45]|hevc|avc|10bit|8bit|aac|ac3|eac3|ddp?[0-9]|atmos|dts|truehd|""" +
            """remux|proper|repack|extended|unrated|yts|yify|rarbg|amzn|atvp|dsnp|hmax)(?=[ ._\-\])]|$).*"""
    )
    private val UHD = Regex("""(?i)2160p|(?<![a-z0-9])4k(?![a-z0-9])|uhd""")
    private val BRACKETS = Regex("""\[[^\]]*\]|\([^)]*\)|\{[^}]*\}""")   // Android's ICU regex needs ] and } escaped
    private val SPACES = Regex("""\s+""")

    fun isUhd(n: String) = UHD.containsMatchIn(n)

    fun clean(raw: String): String {
        var s = raw.replace(BRACKETS, " ")
        s = s.replace('.', ' ').replace('_', ' ')
        s = JUNK.replace(s, "")
        return s.replace(SPACES, " ").trim(' ', '-', '–', ':', '(', '[', ',')
    }

    data class Parsed(val show: String?, val season: Int, val episode: Int, val epTitle: String?, val movieTitle: String?, val year: Int?)

    fun parse(file: File): Parsed {
        val base = file.nameWithoutExtension
        val parent = file.parentFile
        SE.find(base)?.let { m ->
            return episode(base, m.range.first, m.range.last + 1, m.groupValues[1].toInt(), m.groupValues[2].toInt(), parent)
        }
        XE.find(base)?.let { m ->
            return episode(base, m.range.first, m.range.last + 1, m.groupValues[1].toInt(), m.groupValues[2].toInt(), parent)
        }
        // "Everybody Loves Raymond S01/101 - Pilot.mkv"
        val sd = parent?.name?.let { SEASON_DIR.find(it) }
        if (sd != null) {
            NUM_EP.find(base)?.let { m ->
                val title = clean(base.substring(m.range.last + 1))
                return Parsed(showFromDir(parent), sd.groupValues[2].toInt(), m.groupValues[2].toInt(), title.ifBlank { null }, null, null)
            }
        }
        // otherwise a film: title and year from the file name, then from its folder
        var (title, year) = titleYear(base)
        if (title.isBlank() || year == null) {
            val (pt, py) = titleYear(parent?.name ?: "")
            if (title.isBlank()) title = pt
            if (year == null) year = py
        }
        return Parsed(null, 0, 0, null, title.ifBlank { base }, year)
    }

    private fun episode(base: String, start: Int, end: Int, s: Int, e: Int, parent: File?): Parsed {
        var show = clean(base.substring(0, start))
        if (show.isBlank()) show = showFromDir(parent) ?: ""
        val rest = clean(base.substring(end))
        return Parsed(show.ifBlank { null }, s, e, rest.ifBlank { null }, null, null)
    }

    private fun showFromDir(dir: File?): String? {
        if (dir == null) return null
        val m = SEASON_DIR.find(dir.name)
        val name = if (m != null) clean(m.groupValues[1]) else clean(dir.name)
        return if (name.isBlank()) dir.parentFile?.let { clean(it.name) } else name
    }

    fun titleYear(raw: String): Pair<String, Int?> {
        val y = YEAR.findAll(raw).lastOrNull { it.range.first > 0 }
        val title = if (y != null) raw.substring(0, y.range.first) else raw
        return clean(title) to y?.value?.toInt()
    }
}

/** Finds every video on the plugged-in drives. */
object Scanner {
    private val VIDEO = setOf("mkv", "mp4", "avi", "m4v", "mov", "ts", "m2ts", "webm", "mpg", "mpeg", "wmv", "flv")
    private val SKIP = setOf("\$recycle.bin", "system volume information", "android", "lost.dir", "found.000", "recycler", ".trashes")

    fun volumes(ctx: Context): List<File> {
        val sm = ctx.getSystemService(StorageManager::class.java)
        val out = sm.storageVolumes
            .filter { it.isRemovable && it.state == Environment.MEDIA_MOUNTED }
            .mapNotNull { v -> if (android.os.Build.VERSION.SDK_INT >= 30) v.directory else null }
        if (out.isNotEmpty()) return out
        return File("/storage").listFiles()
            ?.filter { it.isDirectory && it.name != "emulated" && it.name != "self" && it.canRead() }
            ?: emptyList()
    }

    fun scan(ctx: Context): Library {
        val vols = volumes(ctx)
        val files = ArrayList<File>()
        vols.forEach { walk(it, 0, files) }
        val vol = vols.firstOrNull()
        val free = vol?.let { runCatching { StatFs(it.path).availableBytes }.getOrDefault(0L) } ?: 0L
        val withTimes = files.map { it to it.lastModified() }
        runCatching { saveCache(ctx, vol, free, withTimes) }
        return build(withTimes, vol, free)
    }

    /** The library as it was last time, read from a small file: shows instantly, before the SSD is walked. */
    fun cached(ctx: Context): Library? = runCatching {
        val o = org.json.JSONObject(File(ctx.filesDir, "library.json").readText())
        val arr = o.getJSONArray("files")
        val files = (0 until arr.length()).map { val f = arr.getJSONObject(it); File(f.getString("p")) to f.getLong("t") }
        val vol = o.optString("vol").takeIf { it.isNotBlank() }?.let { File(it) }
        if (vol == null || !vol.exists()) return null
        build(files, vol, o.optLong("free"))
    }.getOrNull()

    private fun saveCache(ctx: Context, vol: File?, free: Long, files: List<Pair<File, Long>>) {
        val arr = org.json.JSONArray()
        files.forEach { (f, t) -> arr.put(org.json.JSONObject().put("p", f.path).put("t", t)) }
        File(ctx.filesDir, "library.json").writeText(org.json.JSONObject().put("vol", vol?.path ?: "").put("free", free).put("files", arr).toString())
    }

    private fun build(files: List<Pair<File, Long>>, vol: File?, free: Long): Library {
        val movies = ArrayList<Movie>()
        val eps = LinkedHashMap<String, MutableList<Pair<String, Episode>>>()
        for ((f, t) in files) {
            val p = Names.parse(f)
            if (p.show != null) {
                eps.getOrPut(norm(p.show)) { mutableListOf() }.add(p.show to Episode(p.season, p.episode, p.epTitle, f, t))
            } else {
                movies.add(Movie(p.movieTitle ?: f.nameWithoutExtension, p.year, f, t, Names.isUhd(f.path)))
            }
        }
        val shows = eps.values.map { list ->
            val name = list.groupingBy { it.first }.eachCount().maxByOrNull { it.value }!!.key
            Show(name, list.map { it.second }.sortedWith(compareBy({ it.season }, { it.number })))
        }
        return Library(movies.sortedBy { it.title.lowercase() }, shows.sortedBy { it.title.lowercase() }, vol, free)
    }

    private fun walk(dir: File, depth: Int, out: MutableList<File>) {
        if (depth > 6) return
        val list = dir.listFiles() ?: return
        for (f in list) {
            val n = f.name
            if (n.startsWith(".")) continue
            if (f.isDirectory) {
                if (n.lowercase() !in SKIP) walk(f, depth + 1, out)
            } else if (f.extension.lowercase() in VIDEO && !n.contains("sample", true) && f.length() > 20_000_000) {
                out.add(f)
            }
        }
    }
}
