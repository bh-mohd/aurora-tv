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
class Episode(
    val season: Int, val number: Int, val title: String?, val file: File, val added: Long,
    val last: Int = number,        // the second number when one file holds two episodes
    val counted: Boolean = true,   // false: a special without a number of its own ("OAD"), so online names can't be matched to it
) {
    lateinit var show: Show
    val label get() = if (season == 0) "Special $number" else "S$season · E$number" + (if (last > number) "–$last" else "")
}

class Show(val title: String, val episodes: List<Episode>) {
    val added = episodes.maxOf { it.added }
    val seasons = episodes.map { it.season }.distinct().count { it > 0 }.coerceAtLeast(1)   // specials are not a season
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

private val NON_ALNUM = Regex("""[^\p{L}\p{N}]+""")   // any alphabet, so Arabic titles keep their letters
/** The last scanned library, shared with the episode screen. */
object Current { @Volatile var library: Library? = null }

fun norm(s: String) = s.lowercase().replace(NON_ALNUM, "")

/**
 * Turns release-style file names into titles, years and episode numbers. To TV (ToTV.ps1) has the same rules:
 * change both together, or a show is sent as one thing and shown as another.
 *
 *   Dark S01E05 · S01EP05 · 1x05 · Season 1 Episode 5   said outright (S01E05E06, S01E05-06: two in one file)
 *   [Group] Haikyuu!! 2nd Season [19][1080p]         anime: the number in brackets
 *   [Group] Show S2 - 05 (1080p) · Show Ep 05        anime: after a dash, or a word for episode
 *   Show S01/105 - Title · Show S01/05 · Show/05     only a number: the folder says the rest
 *   [Group] Haikyuu!! [OAD]                          a special (season 0)
 * Without a season in the file name or its folder it is season 1. A year after the number means a film
 * ("Star Wars - 04 - A New Hope (1977)"), and so does a name that is only "10x10".
 */
object Names {
    private val SE = Regex("""(?i)(?:^|[ ._\-\[(])S([0-9]{1,2})[ ._-]*E(?:P[ ._-]*)?([0-9]{1,4})""")
    private val SECOND = Regex("""(?i)^(?:[ ._-]*E(?:P[ ._-]*)?|-)([0-9]{1,4})(?![0-9A-Za-z])""")
    private val XE = Regex("""(?i)(?:^|[ ._\-])([0-9]{1,2})x([0-9]{2,3})(?=[ ._\-]|$)""")
    private val WORDS = Regex("""(?i)(?:^|[ ._\-\[(])(?:Season|الموسم)[ ._-]*([0-9]{1,2})[ ._,\-]*(?:Episode|Ep|الحلقة)[ ._-]*([0-9]{1,4})(?![0-9])""")
    private val SPECIAL = Regex("""(?i)(?:[\[(]|[ ._]-[ ._]*)(OAD|OVA|OAV|SP|Specials?|NCOP|NCED|PV|CM|Menu)[ ._-]*([0-9]{0,2})(?:v[0-9])?(?=[\])]|[ ._]*[\[(]|$)[\])]?""")
    private val IN_BRACKETS = Regex("""(?i)[\[【]([0-9]{2,4})(?:-[0-9]{2,4})?(?:v[0-9])?(?:[ ._-]?(?:END|FIN))?[\]】]""")
    private val EP_WORD = Regex("""(?i)(?:^|[ ._\-\[(])(?:(?:Episode|Ep|الحلقة|حلقة)[ ._-]*([0-9]{1,4})|E([0-9]{2,4}))(?:v[0-9])?(?![0-9A-Za-z])""")
    private val AFTER_DASH = Regex("""(?i)[ ._][\-–][ ._]*([0-9]{2,4})(?:v[0-9])?(?:[ ._-]?(?:END|FIN))?(?=[ ._\-\[(【]|$)""")
    private val NUM_EP = Regex("""^([0-9]{1,2})([0-9]{2})(?=[ ._\-]|$)""")
    private val STARTS = Regex("""^([0-9]{1,4})(?:v[0-9])?(?=[ ._\-\[(]|$)""")
    private val ENDS = Regex("""^(.*[^0-9 ]) +([0-9]{2,3})$""")
    private val NOT_EPISODES = setOf(264, 265, 480, 576, 720, 1080, 1440, 2160)
    private val SEASON = Regex("""(?i)^(?:(.*?)[ \-]+)?(?:S|Season[ \-]*|الموسم[ \-]*)([0-9]{1,2})(?=[ \-]|$)""")
    private val NTH_SEASON = Regex("""(?i)^(?:(.*?)[ \-]+)?([0-9]{1,2})(?:st|nd|rd|th)[ \-]+Season(?=[ \-]|$)""")
    private val BOXED_SEASON = Regex("""(?i)[\[(]((?:S|Season[ ._-]*)[0-9]{1,2})[\])]""")
    private val SPECIAL_SHOW = Regex("""(?i)^(.*?)[ \-]+(OVA|OAD|OAV|Specials?)$""")
    private val BOX = Regex("""\[([^\]]*)\]""")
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

    data class Parsed(val show: String?, val season: Int, val episode: Int, val epTitle: String?, val movieTitle: String?, val year: Int?, val last: Int? = null)

    /** "Haikyuu!! 2nd Season" or "Show.S02.1080p" -> the show's name and the season; null when no season is named. */
    fun season(raw: String): Pair<String, Int>? {
        val s = clean(raw.replace(BOXED_SEASON, " $1 "))
        val m = SEASON.find(s) ?: NTH_SEASON.find(s) ?: return null
        return clean(m.groupValues[1]) to m.groupValues[2].toInt()
    }

    /** [folder]: names (without extension) of all videos in the same folder, to tell numbered episodes from films. */
    fun parse(file: File, folder: List<String> = emptyList()): Parsed {
        val base = file.nameWithoutExtension
        val parent = file.parentFile
        (SE.find(base) ?: XE.find(base)?.takeUnless { isFilm(base, it, parent) } ?: WORDS.find(base))?.let { m ->
            return episode(base, m.range.first, m.range.last + 1, m.groupValues[1].toInt(), m.groupValues[2].toInt(), parent)
        }
        val dirSeason = parent?.name?.let { season(it) }
        SPECIAL.find(base)?.let { m ->
            val (show, s) = showAndSeason(base, m.range.first, parent)
            val kind = m.groupValues[1].let { if (it.startsWith("special", true) || it.equals("sp", true)) "Special" else it }
            val title = if (s != null && s > 0) "$kind (season $s)" else kind
            return Parsed(show.ifBlank { null }, 0, m.groupValues[2].toIntOrNull() ?: 0, title, null, null)
        }
        // the number alone, written the way anime is: in brackets, after "Ep" or after a dash
        val found = IN_BRACKETS.findAll(base).firstOrNull { number(it) !in NOT_EPISODES && !isYear(it) }
            ?: EP_WORD.find(base) ?: AFTER_DASH.findAll(base).firstOrNull { !isYear(it) }
        if (found != null && (dirSeason != null || !YEAR.containsMatchIn(base.substring(found.range.last + 1)))) {
            val (show, s) = showAndSeason(base, found.range.first, parent)
            val title = clean(base.substring(found.range.last + 1)).ifBlank { null }
            SPECIAL_SHOW.find(show)?.let { return Parsed(it.groupValues[1], 0, number(found), title, null, null) }
            if (show.isNotBlank()) return Parsed(show, s ?: 1, number(found), title, null, null)
        }
        // only a number, in a folder that names the season: "Everybody Loves Raymond S01/101 - Pilot"
        val show = showFromDir(parent) ?: ""
        if (dirSeason != null) {
            NUM_EP.find(base)?.takeIf { it.groupValues[1].toInt() == dirSeason.second }?.let { m ->
                return Parsed(show, dirSeason.second, m.groupValues[2].toInt(), clean(base.substring(m.range.last + 1)).ifBlank { null }, null, null)
            }
            STARTS.find(base)?.let { m ->
                return Parsed(show, dirSeason.second, number(m), clean(base.substring(m.range.last + 1)).ifBlank { null }, null, null)
            }
            ENDS.find(clean(base))?.let { m -> return Parsed(show, dirSeason.second, m.groupValues[2].toInt(), null, null, null) }
        } else if (folder.size > 1 && YEAR.find(base) == null) {
            // only a number, and most files beside it are numbered too, from 1 (or 101) up
            STARTS.find(base)?.let { m ->
                val all = folder.mapNotNull { n -> STARTS.find(n)?.let { number(it) } }
                if (all.size > 1 && all.size * 2 >= folder.size && show.isNotBlank()) {
                    val title = clean(base.substring(m.range.last + 1)).ifBlank { null }
                    if (1 in all) return Parsed(show, 1, number(m), title, null, null)
                    if (101 in all && number(m) > 100) return Parsed(show, number(m) / 100, number(m) % 100, title, null, null)
                }
            }
            ENDS.find(clean(base))?.let { m ->
                val name = norm(m.groupValues[1])
                val all = folder.mapNotNull { n -> ENDS.find(clean(n))?.takeIf { norm(it.groupValues[1]) == name }?.groupValues?.get(2)?.toInt() }
                if (all.size > 1 && 1 in all) return Parsed(m.groupValues[1].trim(' ', '-'), 1, m.groupValues[2].toInt(), null, null, null)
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

    private fun number(m: MatchResult) = m.groupValues.drop(1).first { it.isNotEmpty() }.toInt()
    private fun isYear(m: MatchResult) = number(m) in 1920..2049

    private fun episode(base: String, start: Int, end: Int, s: Int, e: Int, parent: File?): Parsed {
        var show = clean(base.substring(0, start))
        if (show.isBlank()) show = showFromDir(parent) ?: ""
        val second = SECOND.find(base.substring(end))?.takeIf { it.groupValues[1].toInt() in e + 1..e + 5 }
        val rest = clean(base.substring(end + (second?.value?.length ?: 0)))
        return Parsed(show.ifBlank { null }, s, e, rest.ifBlank { null }, null, null, second?.groupValues?.get(1)?.toInt())
    }

    /** A film called "10x10": nothing before it, and a year after it or a folder with the same name. */
    private fun isFilm(base: String, m: MatchResult, parent: File?): Boolean =
        m.range.first == 0 && parent?.name?.let { season(it) } == null &&
            (YEAR.containsMatchIn(base.substring(m.range.last + 1)) || norm(titleYear(parent?.name ?: "").first) == norm(clean(base)))

    /** What stands before the episode number: the show, and its season when the name or the folder gives one. */
    private fun showAndSeason(base: String, end: Int, parent: File?): Pair<String, Int?> {
        val before = base.substring(0, end)
        var name = clean(before)
        if (name.isBlank()) name = BOX.findAll(before).toList().takeIf { it.size > 1 }?.let { clean(it.last().groupValues[1]) } ?: ""   // [Group][Show][01]
        val own = season(before) ?: season(name)
        val show = own?.first ?: name
        return show.ifBlank { showFromDir(parent) ?: "" } to (own?.second ?: parent?.name?.let { season(it) }?.second)
    }

    private fun showFromDir(dir: File?): String? {
        if (dir == null) return null
        val m = season(dir.name)
        val name = if (m != null) m.first else clean(dir.name)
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
    val VIDEO = setOf("mkv", "mp4", "avi", "m4v", "mov", "ts", "m2ts", "webm", "mpg", "mpeg", "wmv", "flv")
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
        if (vol != null) runCatching { saveCache(ctx, vol, free, withTimes) }   // SSD not there yet: keep what is known of it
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
        val folders = files.groupBy({ it.first.parent }, { it.first.nameWithoutExtension })
        for ((f, t) in files) {
            val p = Names.parse(f, folders[f.parent].orEmpty())
            if (p.show != null) {
                eps.getOrPut(norm(p.show)) { mutableListOf() }.add(p.show to Episode(p.season, p.episode, p.epTitle, f, t, last = p.last ?: p.episode, counted = p.season > 0 || p.episode > 0))
            } else {
                movies.add(Movie(p.movieTitle ?: f.nameWithoutExtension, p.year, f, t, Names.isUhd(f.path)))
            }
        }
        val shows = joinSame(eps) { Art.info(it)?.id }.map { list ->
            val name = list.groupingBy { it.first }.eachCount().maxByOrNull { it.value }!!.key
            // specials without a number get the next free one, and all specials come after the last season
            var n = list.filter { it.second.season == 0 }.maxOfOrNull { it.second.number } ?: 0
            val all = list.map { it.second }.sortedBy { it.title ?: "" }.map { e ->
                if (e.counted) e else Episode(0, ++n, e.title, e.file, e.added, counted = false)
            }
            Show(name, all.sortedWith(compareBy({ if (it.season == 0) Int.MAX_VALUE else it.season }, { it.number }, { it.file.name })))
        }
        return Library(movies.sortedBy { it.title.lowercase() }, shows.sortedBy { it.title.lowercase() }, vol, free)
    }

    /**
     * "Haikyu" and "Haikyuu!!" are one show when TMDB gives both the same number. Kept apart when both have the same
     * episode: then one of them was probably looked up wrongly.
     */
    fun joinSame(shows: Map<String, List<Pair<String, Episode>>>, id: (String) -> Int?): List<List<Pair<String, Episode>>> {
        val out = ArrayList<MutableList<Pair<String, Episode>>>()
        val byId = HashMap<Int, MutableList<Pair<String, Episode>>>()
        for ((key, list) in shows) {
            val n = id("tv:$key")?.takeIf { it > 0 }
            val known = n?.let { byId[it] }
            if (known != null && list.none { (_, e) -> e.season > 0 && known.any { it.second.season == e.season && it.second.number == e.number } }) {
                known += list
                continue
            }
            val mine = list.toMutableList()
            out += mine
            if (n != null && known == null) byId[n] = mine
        }
        return out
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
