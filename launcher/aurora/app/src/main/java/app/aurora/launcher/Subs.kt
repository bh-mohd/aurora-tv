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
    fun utf8(c: Context, f: File): File {
        val bytes = runCatching { f.readBytes() }.getOrNull() ?: return f
        if (bytes.size >= 2 && ((bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) || (bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()))) return f  // UTF-16 with BOM: fine
        if (isUtf8(bytes)) return f
        val charset = if (looksArabic(bytes, f.name)) "windows-1256" else "windows-1252"
        val out = File(File(c.cacheDir, "subs").apply { mkdirs() }, "%08x_%x.%s".format(f.path.hashCode(), f.length(), f.extension))
        if (!out.exists()) runCatching { out.writeText(String(bytes, Charset.forName(charset)), Charsets.UTF_8) }.onFailure { return f }
        return out
    }

    /** Arabic script in the text means an Arabic subtitle; otherwise leave the language unknown. */
    fun language(f: File): String? {
        val t = runCatching { f.readText(Charsets.UTF_8).take(30_000) }.getOrNull() ?: return null
        val arabic = t.count { it in '\u0600'..'\u06FF' }
        val latin = t.count { it in 'a'..'z' || it in 'A'..'Z' }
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
