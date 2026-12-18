package app.aurora.launcher

import android.content.Context
import android.os.Environment
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipFile

/**
 * Reads a Refract backup (refract-backup-*.zip) copied to the SSD or the TV's Download folder:
 * your favorite titles plus every title you have rated. Only those two files are read.
 */
object Refract {
    data class Pick(val tv: Boolean, val tmdbId: Int, val title: String, val reason: String)

    fun backup(c: Context): File? {
        val places = Scanner.volumes(c).flatMap { listOf(it, File(it, "Refract")) } +
            listOf(File(Environment.getExternalStorageDirectory(), "Download"), File(Environment.getExternalStorageDirectory(), "Aurora"))
        return places.flatMap { d -> d.listFiles { f -> f.name.startsWith("refract-backup", true) && f.name.endsWith(".zip", true) }?.toList() ?: emptyList() }
            .maxByOrNull { it.lastModified() }
    }

    fun picks(c: Context): List<Pick> {
        val zip = backup(c) ?: return emptyList()
        // parsed once per backup file, then kept
        val cache = File(c.filesDir, "refract_picks_all.json")
        val stamp = "${zip.path}|${zip.length()}|${zip.lastModified()}"
        runCatching {
            val o = JSONObject(cache.readText())
            if (o.optString("stamp") == stamp) {
                val a = o.getJSONArray("picks")
                return (0 until a.length()).map { val p = a.getJSONObject(it); Pick(p.getBoolean("tv"), p.getInt("id"), p.getString("t"), p.getString("r")) }
            }
        }
        val out = LinkedHashMap<String, Pick>()
        runCatching {
            ZipFile(zip).use { z ->
                fun lines(name: String): List<JSONObject> {
                    val e = z.getEntry(name) ?: return emptyList()
                    return z.getInputStream(e).bufferedReader().readLines().filter { it.isNotBlank() }.mapNotNull { runCatching { JSONObject(it) }.getOrNull() }
                }
                fun add(item: JSONObject?, reason: String) {
                    val it = item ?: return
                    val type = it.optString("mediaType")
                    val id = it.optInt("tmdbId")
                    if (id <= 0 || (type != "tv" && type != "movie")) return
                    val key = "$type:$id"
                    if (key !in out) out[key] = Pick(type == "tv", id, it.optString("displayTitle").ifBlank { it.optString("title") }, reason)
                }
                lines("data/favorites.jsonl").forEach { add(it.optJSONObject("item"), "Favorite") }
                lines("data/ratings.jsonl")
                    .filter { it.isNull("seasonNumber") && it.isNull("episodeNumber") && it.optInt("value") > 0 }
                    .sortedByDescending { it.optInt("value") }
                    .forEach { add(it.optJSONObject("item"), "You rated it ${it.optInt("value")}") }
            }
        }
        val list = out.values.toList()
        runCatching {
            val a = org.json.JSONArray()
            list.forEach { a.put(JSONObject().put("tv", it.tv).put("id", it.tmdbId).put("t", it.title).put("r", it.reason)) }
            cache.writeText(JSONObject().put("stamp", stamp).put("picks", a).toString())
        }
        return list
    }
}
