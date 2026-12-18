package app.aurora.launcher

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.Executors

/**
 * Receives files from the "To TV" app on your PC, so USB debugging can stay off.
 *  - Answers only devices on the home network.
 *  - A PC must pair once: the TV shows a 6-digit code, the PC sends it back and gets a long random key.
 *    Only a hash of each key is stored. Five wrong codes end the pairing attempt.
 *  - Files can be written only inside the SSD's Movies folder. An unfinished copy is kept as <name>.part
 *    so it can continue after a pause or a dropped connection; the PC can remove it, never finished files.
 *  - "AURORA?" on UDP port 8091 is answered so the PC can find the TV even if its address changes.
 */
class ReceiverService : Service() {

    companion object {
        const val PORT = 8090
        const val DISCOVERY_PORT = 8091
        @Volatile var pairCode: String? = null
        @Volatile var pairUntil = 0L
        @Volatile var pairDevice = ""
        @Volatile var pairAttempts = 0
        /** Set by the Home screen: called after new files arrive. */
        @Volatile var onNewFiles: (() -> Unit)? = null

        fun start(c: Context) {
            runCatching { c.startForegroundService(Intent(c, ReceiverService::class.java)) }
        }
    }

    private var server: ServerSocket? = null
    private var udp: DatagramSocket? = null
    private val pool = Executors.newCachedThreadPool()
    private val main = Handler(Looper.getMainLooper())
    private val random = SecureRandom()
    private val active = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val prefs by lazy { getSharedPreferences("receiver", MODE_PRIVATE) }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("receiver", "To TV receiver", NotificationManager.IMPORTANCE_MIN))
        startForeground(1, Notification.Builder(this, "receiver")
            .setSmallIcon(R.drawable.ic_launcher).setContentTitle("Ready for files from To TV").build())
        Thread({ serve() }, "aurora-receiver").start()
        Thread({ discovery() }, "aurora-discovery").start()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_STICKY

    override fun onDestroy() {
        runCatching { server?.close() }
        runCatching { udp?.close() }
        pool.shutdownNow()
        super.onDestroy()
    }

    // ---------- network ----------

    private fun serve() {
        try {
            val ss = ServerSocket(PORT)
            server = ss
            while (!ss.isClosed) {
                val s = ss.accept()
                pool.execute { runCatching { handle(s) }; runCatching { s.close() } }
            }
        } catch (_: Exception) { }
    }

    private fun discovery() {
        try {
            val sock = DatagramSocket(DISCOVERY_PORT)
            udp = sock
            val buf = ByteArray(64)
            while (!sock.isClosed) {
                val p = DatagramPacket(buf, buf.size)
                sock.receive(p)
                if (String(p.data, 0, p.length, Charsets.US_ASCII) == "AURORA?" && local(p.address)) {
                    val reply = "AURORA $PORT".toByteArray()
                    sock.send(DatagramPacket(reply, reply.size, p.address, p.port))
                }
            }
        } catch (_: Exception) { }
    }

    private fun local(a: java.net.InetAddress) = a.isSiteLocalAddress || a.isLoopbackAddress || a.isLinkLocalAddress

    private fun handle(s: Socket) {
        s.soTimeout = 120_000
        val input = BufferedInputStream(s.getInputStream(), 1 shl 16)
        val out = s.getOutputStream()
        if (!local(s.inetAddress)) return reply(out, 403, JSONObject().put("error", "home network only"))
        val first = readLine(input) ?: return
        val parts = first.split(' ')
        if (parts.size < 2) return reply(out, 400, JSONObject().put("error", "bad request"))
        val method = parts[0]
        val target = parts[1]
        val headers = HashMap<String, String>()
        while (true) {
            val l = readLine(input) ?: break
            if (l.isEmpty()) break
            val i = l.indexOf(':')
            if (i > 0) headers[l.substring(0, i).trim().lowercase()] = l.substring(i + 1).trim()
        }
        val path = target.substringBefore('?')
        val query = target.substringAfter('?', "").split('&').filter { it.contains('=') }
            .associate { URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
        val length = headers["content-length"]?.toLongOrNull() ?: 0L

        when {
            method == "GET" && path == "/hello" ->
                return reply(out, 200, JSONObject().put("app", "Aurora").put("version", 1).put("ssd", Scanner.volumes(this).isNotEmpty()))
            method == "POST" && path == "/pair/start" -> {
                val body = readBody(input, length)
                pairDevice = runCatching { JSONObject(body).optString("device") }.getOrDefault("").take(40).ifBlank { "your PC" }
                pairCode = "%06d".format(random.nextInt(1_000_000))
                pairUntil = System.currentTimeMillis() + 120_000
                pairAttempts = 0
                main.post { showCode() }
                return reply(out, 200, JSONObject().put("ok", true))
            }
            method == "POST" && path == "/pair/confirm" -> {
                val code = runCatching { JSONObject(readBody(input, length)).optString("code") }.getOrDefault("").filter { it.isDigit() }
                val want = pairCode
                if (want != null && System.currentTimeMillis() < pairUntil && code == want) {
                    val bytes = ByteArray(32).also { random.nextBytes(it) }
                    val token = bytes.joinToString("") { "%02x".format(it) }
                    val set = (prefs.getStringSet("tokens", emptySet()) ?: emptySet()).toMutableSet()
                    set += sha256(token)
                    prefs.edit().putStringSet("tokens", set).apply()
                    pairCode = null
                    main.post { hideCode() }
                    return reply(out, 200, JSONObject().put("token", token))
                }
                if (++pairAttempts >= 5) pairCode = null
                return reply(out, 403, JSONObject().put("error", "wrong or expired code"))
            }
        }

        // everything else needs a paired PC
        val token = headers["x-aurora-token"] ?: ""
        val known = prefs.getStringSet("tokens", emptySet()) ?: emptySet()
        if (token.isEmpty() || sha256(token) !in known) return reply(out, 401, JSONObject().put("error", "not paired"))

        when {
            method == "GET" && path == "/list" -> {
                val dir = resolve(query["dir"] ?: "Movies") ?: return reply(out, 400, JSONObject().put("error", "outside Movies"))
                val names = dir.listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") }?.map { it.name }?.sorted() ?: emptyList()
                return reply(out, 200, JSONObject().put("dirs", JSONArray(names)))
            }
            method == "GET" && path == "/stat" -> {
                val f = resolve(query["path"] ?: "") ?: return reply(out, 400, JSONObject().put("error", "outside Movies"))
                val part = File(f.parentFile, f.name + ".part")
                return reply(out, 200, JSONObject().put("size", if (f.isFile) f.length() else -1)
                    .put("part", if (part.isFile) part.length() else -1)
                    .put("free", Scanner.volumes(this).firstOrNull()?.usableSpace ?: -1))
            }
            method == "PUT" && path == "/file" -> {
                val f = resolve(query["path"] ?: "") ?: return reply(out, 400, JSONObject().put("error", "outside Movies"))
                if (f.name.isBlank()) return reply(out, 400, JSONObject().put("error", "no file name"))
                // offset > 0 continues a copy that was paused or cut off
                val offset = query["offset"]?.toLongOrNull() ?: 0L
                if (!active.add(f.path)) return reply(out, 409, JSONObject().put("error", "busy"))
                try {
                    f.parentFile?.mkdirs()
                    val part = File(f.parentFile, f.name + ".part")
                    if (offset > 0) {
                        if (!part.isFile || part.length() < offset) return reply(out, 409, JSONObject().put("error", "nothing to continue"))
                        RandomAccessFile(part, "rw").use { it.setLength(offset) }
                    } else part.delete()
                    if (length > (f.parentFile?.usableSpace ?: 0L) - (64L shl 20)) return reply(out, 507, JSONObject().put("error", "not enough space on the SSD"))
                    var got = 0L
                    try {
                        BufferedOutputStream(FileOutputStream(part, offset > 0), 1 shl 20).use { w ->
                            val buf = ByteArray(1 shl 18)
                            while (got < length) {
                                val n = input.read(buf, 0, minOf(buf.size.toLong(), length - got).toInt())
                                if (n < 0) break
                                w.write(buf, 0, n)
                                got += n
                            }
                        }
                    } catch (_: Exception) { }
                    // an unfinished copy stays as .part, so the PC can continue it later
                    if (got != length) return reply(out, 400, JSONObject().put("error", "upload incomplete"))
                    if (f.exists()) f.delete()
                    if (!part.renameTo(f)) return reply(out, 500, JSONObject().put("error", "could not save"))
                    return reply(out, 200, JSONObject().put("ok", true).put("size", f.length()))
                } finally { active.remove(f.path) }
            }
            method == "DELETE" && path == "/file" -> {
                // removes only an unfinished copy (.part), then any folders that left empty; finished files are never deleted
                val f = resolve(query["path"] ?: "") ?: return reply(out, 400, JSONObject().put("error", "outside Movies"))
                if (f.path in active) return reply(out, 409, JSONObject().put("error", "busy"))
                File(f.parentFile, f.name + ".part").delete()
                val base = resolve("Movies")
                var d = f.parentFile
                while (d != null && base != null && d.path.startsWith(base.path + "/") && d.list()?.isEmpty() == true) { d.delete(); d = d.parentFile }
                return reply(out, 200, JSONObject().put("ok", true))
            }
            method == "POST" && path == "/rescan" -> {
                main.post { onNewFiles?.invoke() }
                return reply(out, 200, JSONObject().put("ok", true))
            }
        }
        reply(out, 404, JSONObject().put("error", "unknown"))
    }

    // ---------- the pairing code, floating over whatever is on screen ----------

    private var overlay: android.view.View? = null
    private val codeTick = object : Runnable {
        override fun run() {
            val v = overlay ?: return
            val ms = pairUntil - System.currentTimeMillis()
            if (pairCode == null || ms <= 0) { hideCode(); return }
            v.findViewById<android.widget.TextView>(R.id.left).text =
                "Type this code in To TV on $pairDevice   ·   %d:%02d left".format(ms / 60000, ms / 1000 % 60)
            main.postDelayed(this, 500)
        }
    }

    private fun showCode() {
        hideCode()
        val code = pairCode ?: return
        runCatching {
            val wm = getSystemService(android.view.WindowManager::class.java)
            val v = android.view.LayoutInflater.from(android.view.ContextThemeWrapper(this, R.style.Theme_Aurora)).inflate(R.layout.activity_pair, null)
            v.findViewById<android.widget.TextView>(R.id.code).text = code.substring(0, 3) + " " + code.substring(3)
            val lp = android.view.WindowManager.LayoutParams(
                android.view.WindowManager.LayoutParams.MATCH_PARENT, android.view.WindowManager.LayoutParams.MATCH_PARENT,
                android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                android.graphics.PixelFormat.TRANSLUCENT,
            )
            wm.addView(v, lp)
            overlay = v
            main.post(codeTick)
        }
    }

    private fun hideCode() {
        val v = overlay ?: return
        overlay = null
        runCatching { getSystemService(android.view.WindowManager::class.java).removeView(v) }
    }

    /** A path relative to the SSD, allowed only inside its Movies folder. */
    private fun resolve(rel: String): File? {
        val vol = Scanner.volumes(this).firstOrNull() ?: return null
        val base = File(vol, "Movies").canonicalFile
        val f = File(vol, rel).canonicalFile
        return if (f.path == base.path || f.path.startsWith(base.path + "/")) f else null
    }

    private fun sha256(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun readLine(i: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val c = i.read()
            if (c < 0) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(c.toChar())
            if (sb.length > 8192) return null
        }
    }

    private fun readBody(i: InputStream, len: Long): String {
        if (len <= 0 || len > 4096) return ""
        val b = ByteArray(len.toInt())
        var off = 0
        while (off < b.size) { val n = i.read(b, off, b.size - off); if (n < 0) break; off += n }
        return String(b, 0, off, Charsets.UTF_8)
    }

    private fun reply(o: OutputStream, code: Int, body: JSONObject) {
        val bytes = body.toString().toByteArray(Charsets.UTF_8)
        val head = "HTTP/1.1 $code ${if (code == 200) "OK" else "Error"}\r\nContent-Type: application/json; charset=utf-8\r\n" +
            "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
        o.write(head.toByteArray(Charsets.US_ASCII))
        o.write(bytes)
        o.flush()
    }
}
