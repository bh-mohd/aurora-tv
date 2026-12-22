package app.aurora.launcher

import android.content.Context
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/**
 * Many subtitle files are not UTF-8: Arabic ones are often Windows-1256, Western ones Windows-1252.
 * The player reads them as UTF-8, so lines get garbled or dropped. This makes a UTF-8 copy when needed.
 */
object Subs {
    /** "Show 1.en.srt" goes with "Show 1", but "Show 10.srt" does not. */
    fun belongs(sub: String, video: String) =
        sub.startsWith(video, ignoreCase = true) && (sub.length == video.length || !sub[video.length].isLetterOrDigit())

    /** The file the player should read: the original, or a UTF-8 and tidied copy of it. */
    fun readable(c: Context, f: File): File {
        val ass = isAss(f)
        val out = File(File(c.cacheDir, "subs").apply { mkdirs() }, "%08x_%x_%x.v3.%s".format(f.path.hashCode(), f.length(), f.lastModified(), f.extension))
        if (out.exists()) return out
        val bytes = runCatching { f.readBytes() }.getOrNull() ?: return f
        val utf16 = isUtf16(bytes)
        val fine = utf16 || isUtf8(bytes)
        if (fine && !ass) return f
        val text = decode(bytes, f.name)
        val tidy = if (ass) tidyAss(text) else null
        if (fine && tidy == null) return f
        val tmp = File(out.path + ".tmp")
        return runCatching { tmp.writeText(tidy ?: text, Charsets.UTF_8); if (tmp.renameTo(out)) out else f }.getOrDefault(f)
    }

    private fun decode(b: ByteArray, name: String) = when {
        isUtf16(b) -> String(b, Charsets.UTF_16)
        isUtf8(b) -> String(b, Charsets.UTF_8)
        else -> String(b, Charset.forName(if (looksArabic(b, name)) "windows-1256" else "windows-1252"))
    }

    /** The whole file as text, whatever its encoding (for styled subtitles, which want it untouched). */
    fun text(f: File): String? = runCatching { decode(f.readBytes(), f.name).removePrefix("\uFEFF") }.getOrNull()

    fun isAss(f: File) = f.extension.lowercase() in setOf("ass", "ssa")
    private fun isUtf16(b: ByteArray) = b.size >= 2 && ((b[0] == 0xFF.toByte() && b[1] == 0xFE.toByte()) || (b[0] == 0xFE.toByte() && b[1] == 0xFF.toByte()))

    /** The ten parts of a "Dialogue:" line: layer, start, end, style, name, left, right, vertical, effect, text. */
    private fun parts(line: String): List<String>? = if (line.startsWith("Dialogue:")) line.split(",", limit = 10).takeIf { it.size == 10 } else null

    /**
     * Fan-made .ass files can hold thousands of lines that are not for reading: drawings, songs animated letter by
     * letter, signs repeated for every frame. We show plain text, where those are only clutter (and slow to read).
     * Keeps the readable lines, joins repeats into one, and gives null when there was nothing to remove.
     */
    private fun tidyAss(text: String): String? {
        val lines = text.removePrefix("\uFEFF").lines()
        val order = lines.lastOrNull { it.startsWith("Format:") }?.lowercase()?.replace(" ", "") ?: return null
        if (!order.endsWith("marginl,marginr,marginv,effect,text") || !Regex("^format:(layer|marked),start,end,").containsMatchIn(order)) return null
        class Line(val p: List<String>, val words: String, val from: Double, var to: Double, var end: String)
        var total = 0
        val readable = ArrayList<Line>()
        for (l in lines) {
            val p = parts(l) ?: continue
            total++
            if (p[8].trim().equals("fx", true) || isDrawing(p[9])) continue
            val words = spoken(p[9])
            if (words.isNotEmpty()) readable.add(Line(p, words, seconds(p[1]), seconds(p[2]), p[2]))
        }
        readable.sortBy { it.from }
        val kept = ArrayList<Line>()
        val latest = HashMap<String, Line>()
        for (l in readable) {
            val same = latest[l.words]
            if (same != null && l.from <= same.to + 0.05) {   // the same words carry on
                if (l.to > same.to) { same.to = l.to; same.end = l.end }
                continue
            }
            kept.add(l)
            latest[l.words] = l
        }
        if (kept.isEmpty() || kept.size == total) return null
        return lines.filter { !it.startsWith("Dialogue:") && !it.startsWith("Comment:") }.joinToString("\n").trimEnd() + "\n" +
            kept.joinToString("\n") { l -> l.p.mapIndexed { i, v -> if (i == 2) l.end else v }.joinToString(",") } + "\n"
    }

    private fun isDrawing(t: String): Boolean {
        var i = t.indexOf("\\p")
        while (i >= 0) { if (i + 2 < t.length && t[i + 2] in '1'..'9') return true; i = t.indexOf("\\p", i + 2) }
        return false
    }

    /** The words without {styling}, on one line. */
    private fun spoken(t: String): String {
        val b = StringBuilder(t.length)
        var code = false
        var i = 0
        while (i < t.length) {
            val c = t[i]
            when {
                c == '{' -> code = true
                c == '}' -> code = false
                code -> {}
                c == '\\' && i + 1 < t.length && t[i + 1] in "Nnh" -> { b.append(' '); i++ }
                else -> b.append(c)
            }
            i++
        }
        return b.toString().trim()
    }

    private fun seconds(t: String): Double = t.trim().split(':').fold(0.0) { a, b -> a * 60 + (b.toDoubleOrNull() ?: 0.0) }

    /**
     * Arabic script in the spoken lines means an Arabic subtitle; otherwise leave the language unknown.
     * Only the spoken lines count: .ass files carry far more styling codes (in Latin letters) than text.
     */
    fun language(f: File): String? {
        val bytes = runCatching { f.readBytes() }.getOrNull() ?: return null
        val utf16 = isUtf16(bytes)
        val ass = isAss(f)
        var arabic = 0
        var latin = 0
        for (line in String(bytes, if (utf16) Charsets.UTF_16 else Charsets.UTF_8).lineSequence()) {
            var from = 0
            if (ass) {
                // Dialogue: layer,start,end,style,name,left,right,vertical,effect,TEXT
                if (!line.startsWith("Dialogue:") || isDrawing(line)) continue
                repeat(9) { if (from >= 0) from = line.indexOf(',', from).let { if (it < 0) -1 else it + 1 } }
                if (from < 0) continue
            }
            var code = 0   // inside {styling} or <tags>
            for (k in from until line.length) when (val c = line[k]) {
                '{', '<' -> code++
                '}', '>' -> if (code > 0) code--
                else -> if (code == 0) { if (c in '\u0600'..'\u06FF') arabic++ else if (c in 'a'..'z' || c in 'A'..'Z') latin++ }
            }
            if (arabic > 4000) break   // clear enough
        }
        return if (arabic > 50 && arabic > latin) "ar" else null
    }

    private fun isUtf8(b: ByteArray): Boolean = try {
        Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(b))
        true
    } catch (e: CharacterCodingException) {
        false
    }

    /** Windows-1256 Arabic letters live in 0xC1-0xFE; Western text uses that range far less. */
    private fun looksArabic(b: ByteArray, name: String): Boolean {
        val n = name.lowercase()
        if (Regex("""(^|[._ \-\[(])(ar|ara|arabic)([._ \-\])]|$)""").containsMatchIn(n)) return true
        var high = 0
        var arabicRange = 0
        for (x in b) {
            val v = x.toInt() and 0xFF
            if (v >= 0x80) high++
            if (v in 0xC1..0xFE) arabicRange++
        }
        return high > 0 && arabicRange > high * 0.6 && high > b.size / 20
    }
}
