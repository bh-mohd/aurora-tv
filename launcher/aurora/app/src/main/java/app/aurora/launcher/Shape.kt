package app.aurora.launcher

import android.content.Context
import android.media.MediaMetadataRetriever
import java.io.File
import java.io.RandomAccessFile
import java.util.Locale
import kotlin.math.abs

/**
 * The picture's aspect ratio, read from the video file itself ("2.40:1", "16:9", "4:3") and remembered.
 * MKV files say it near their start, so reading it takes one small read; other types are asked through Android.
 */
object Shape {
    private fun prefs(c: Context) = c.getSharedPreferences("shape", Context.MODE_PRIVATE)
    private fun key(f: File) = f.path + "|" + f.length()   // a replaced file is read again

    /** What is already known, without touching the file; "" means it could not be read. */
    fun known(c: Context, f: File): String? = prefs(c).getString(key(f), null)

    /** Reads it when needed. Not for the screen's thread. */
    fun read(c: Context, f: File): String {
        known(c, f)?.let { return it }
        val r = runCatching { if (f.extension.equals("mkv", true) || f.extension.equals("webm", true)) mkv(f) else null }.getOrNull()
            ?: runCatching { android(f) }.getOrNull()
        val label = r?.let { label(it) } ?: ""
        if (f.exists()) prefs(c).edit().putString(key(f), label).apply()
        return label
    }

    fun label(r: Float): String = when {
        abs(r - 16 / 9f) < 0.025f -> "16:9"
        abs(r - 4 / 3f) < 0.025f -> "4:3"
        abs(r - 9 / 16f) < 0.02f -> "9:16"
        else -> String.format(Locale.US, "%.2f:1", r)
    }

    private fun android(f: File): Float? {
        val m = MediaMetadataRetriever()
        try {
            m.setDataSource(f.path)
            val w = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toFloatOrNull() ?: return null
            val h = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toFloatOrNull() ?: return null
            val turned = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) in setOf("90", "270")
            return if (w <= 0 || h <= 0) null else if (turned) h / w else w / h
        } finally { m.release() }
    }

    // ---------- MKV: a tree of (id, size, content) ----------

    private class Reader(val b: ByteArray, var p: Int, val end: Int) {
        /** A number whose first byte tells its length; ids keep that marker, sizes drop it. -1: size unknown. */
        fun number(id: Boolean): Long {
            val x = b[p].toInt() and 0xFF
            val len = Integer.numberOfLeadingZeros(x) - 23
            require(len in 1..8)
            var v = if (id) x.toLong() else (x and ((1 shl (8 - len)) - 1)).toLong()
            var ones = !id && (x or (0xFF shl (8 - len)) and 0xFF) == 0xFF
            for (i in 1 until len) { val n = b[p + i].toInt() and 0xFF; v = (v shl 8) or n.toLong(); if (n != 0xFF) ones = false }
            p += len
            return if (ones) -1 else v
        }
    }

    /** Calls [each] for every element in b[from, to) that is there in full (or starts there, for the big outer ones). */
    private inline fun elements(b: ByteArray, from: Int, to: Int, each: (id: Long, start: Int, end: Int) -> Unit) {
        val r = Reader(b, from, to)
        while (r.p + 2 < to) {
            val id = r.number(true)
            val size = r.number(false)
            val start = r.p
            val end = if (size < 0 || start + size > to) to else (start + size).toInt()
            each(id, start, end)
            r.p = end
        }
    }

    private fun value(b: ByteArray, from: Int, to: Int): Long { var v = 0L; for (i in from until to) v = (v shl 8) or (b[i].toLong() and 0xFF); return v }

    private fun mkv(f: File): Float? {
        val b = RandomAccessFile(f, "r").use { r -> ByteArray(minOf(r.length(), 1L shl 20).toInt()).also { r.readFully(it) } }
        var ratio: Float? = null
        elements(b, 0, b.size) { id, s, e ->
            if (id == 0x18538067L) elements(b, s, e) segment@{ id1, s1, e1 ->
                if (id1 == 0x1F43B675L) return ratio            // the pictures begin: nothing more to learn
                if (id1 != 0x1654AE6BL) return@segment
                elements(b, s1, e1) { id2, s2, e2 ->            // tracks
                    if (id2 == 0xAEL && ratio == null) {
                        var video = false
                        val n = HashMap<Long, Long>()
                        elements(b, s2, e2) { id3, s3, e3 ->
                            if (id3 == 0x83L) video = value(b, s3, e3) == 1L
                            if (id3 == 0xE0L) elements(b, s3, e3) { id4, s4, e4 -> if (e4 - s4 in 1..8) n[id4] = value(b, s4, e4) }
                        }
                        // the size it should be shown at, when given; else the pixels, less any cropping
                        val w = n[0x54B0L] ?: ((n[0xB0L] ?: 0) - (n[0x54CCL] ?: 0) - (n[0x54DDL] ?: 0))
                        val h = n[0x54BAL] ?: ((n[0xBAL] ?: 0) - (n[0x54AAL] ?: 0) - (n[0x54BBL] ?: 0))
                        if (video && w > 0 && h > 0) ratio = w.toFloat() / h
                    }
                }
            }
        }
        return ratio
    }
}
