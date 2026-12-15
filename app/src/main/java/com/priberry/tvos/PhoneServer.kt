package com.priberry.tvos

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.media.AudioManager
import android.os.PowerManager
import android.os.SystemClock
import android.view.KeyEvent
import android.net.Uri
import android.os.StatFs
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * The phone page: a tiny web server inside the home app, on the house Wi-Fi only, that a phone opens
 * by scanning the QR code in Customise. Nothing goes through the internet: the phone talks to the TV
 * directly. Every /api call must carry the code shown on the TV's screen (?k=...), so a stranger on the
 * same Wi-Fi can't use it. From it a phone can:
 *  - change the home (name, weather place, apps and their order, clock),
 *  - open any app, go Home, or open the screen-mirroring receiver,
 *  - send a link (YouTube, Netflix and JioHotstar links open in their apps), and
 *  - send a photo or video, which the TV shows full screen,
 *  - keep photos for the screensaver, and start it,
 *  - turn the volume up or down, mute, and play or pause what's playing.
 *
 * Hand-written on a ServerSocket to avoid a library; one request per connection, no keep-alive.
 */
object PhoneServer {
    private val ENDS_SAVER = setOf("/api/home", "/api/press", "/api/open", "/api/link", "/api/media", "/api/panel", "/api/type")

    const val PORT = 8899
    private const val MAX_MEDIA = 1L shl 30 // 1 GB
    private const val KEEP_FREE = 300L shl 20 // leave 300 MB for the TV itself
    private const val MAX_PHOTO = 40L shl 20

    @Volatile private var started = false
    private lateinit var app: Context
    private val pool = Executors.newFixedThreadPool(3)
    private val uploading = Any()

    fun start(context: Context) {
        synchronized(this) {
            if (started) return
            started = true
            app = context.applicationContext
        }
        Thread({ serve() }, "phone-server").apply { isDaemon = true }.start()
    }

    /** The TV's address on the house network, e.g. 192.168.1.20, or null when it isn't on one. */
    fun address(): String? = try {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .sortedBy { if (it.name.startsWith("wlan") || it.name.startsWith("eth")) 0 else 1 }
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }
            ?.hostAddress
    } catch (e: Exception) {
        null
    }

    fun url(token: String): String? = address()?.let { "http://$it:$PORT/?k=$token" }

    private fun serve() {
        while (true) {
            try {
                ServerSocket().use { server ->
                    server.reuseAddress = true
                    server.bind(InetSocketAddress(PORT))
                    while (true) {
                        val s = server.accept()
                        pool.execute { handle(s) }
                    }
                }
            } catch (e: IOException) {
                // The network went away or the port was busy: try again shortly.
                try { Thread.sleep(5000) } catch (i: InterruptedException) { return }
            }
        }
    }

    // ---- HTTP --------------------------------------------------------------------------------

    private class Request(val method: String, val path: String, val query: Map<String, String>, val headers: Map<String, String>, val body: InputStream) {
        val length: Long get() = headers["content-length"]?.toLongOrNull() ?: -1
    }

    private fun readLine(input: InputStream): String? {
        val buf = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b == -1) return if (buf.size() == 0) null else buf.toString("UTF-8")
            if (b == '\n'.code) break
            if (b != '\r'.code) buf.write(b)
            if (buf.size() > 8192) throw IOException("Line too long")
        }
        return buf.toString("UTF-8")
    }

    private fun parseQuery(q: String): Map<String, String> = q.split('&').filter { it.isNotEmpty() }.associate {
        val i = it.indexOf('=')
        val k = if (i < 0) it else it.substring(0, i)
        val v = if (i < 0) "" else it.substring(i + 1)
        URLDecoder.decode(k, "UTF-8") to URLDecoder.decode(v, "UTF-8")
    }

    private fun handle(socket: Socket) {
        socket.use { s ->
            try {
                s.soTimeout = 30_000
                val input = BufferedInputStream(s.getInputStream())
                val out = BufferedOutputStream(s.getOutputStream())
                val line = readLine(input) ?: return
                val parts = line.split(' ')
                if (parts.size < 2) return send(out, 400, "text/plain", "Bad request".toByteArray())
                val headers = HashMap<String, String>()
                while (true) {
                    val h = readLine(input) ?: break
                    if (h.isEmpty()) break
                    val c = h.indexOf(':')
                    if (c > 0) headers[h.substring(0, c).trim().lowercase()] = h.substring(c + 1).trim()
                    if (headers.size > 64) return send(out, 400, "text/plain", "Too many headers".toByteArray())
                }
                val target = parts[1]
                val q = target.indexOf('?')
                val path = if (q < 0) target else target.substring(0, q)
                val query = if (q < 0) emptyMap() else parseQuery(target.substring(q + 1))
                route(Request(parts[0], path, query, headers, input), out)
            } catch (e: IOException) {
                // The phone went away mid-request.
            } catch (e: IllegalArgumentException) {
                // A malformed request.
            }
        }
    }

    private fun send(out: OutputStream, code: Int, type: String, body: ByteArray, cache: Boolean = false) {
        val status = when (code) {
            200 -> "OK"; 400 -> "Bad Request"; 403 -> "Forbidden"; 404 -> "Not Found"
            405 -> "Method Not Allowed"; 413 -> "Payload Too Large"; 507 -> "Insufficient Storage"
            else -> "Error"
        }
        val head = "HTTP/1.1 $code $status\r\n" +
            "Content-Type: $type\r\n" +
            "Content-Length: ${body.size}\r\n" +
            "Cache-Control: ${if (cache) "max-age=86400" else "no-store"}\r\n" +
            "X-Content-Type-Options: nosniff\r\n" +
            "Referrer-Policy: no-referrer\r\n" +
            "Connection: close\r\n\r\n"
        out.write(head.toByteArray(Charsets.UTF_8))
        out.write(body)
        out.flush()
    }

    private fun json(out: OutputStream, code: Int, obj: Any) =
        send(out, code, "application/json; charset=utf-8", obj.toString().toByteArray(Charsets.UTF_8))

    private fun error(out: OutputStream, code: Int, message: String) = json(out, code, JSONObject().put("error", message))

    private fun readBody(r: Request, max: Int): String {
        val n = r.length
        if (n < 0 || n > max) throw IOException("Body too large")
        val bytes = ByteArray(n.toInt())
        var read = 0
        while (read < n) {
            val k = r.body.read(bytes, read, n.toInt() - read)
            if (k < 0) throw IOException("Body cut short")
            read += k
        }
        return String(bytes, Charsets.UTF_8)
    }

    /** Constant-time comparison, so the code can't be guessed a letter at a time from response times. */
    private fun tokenOk(given: String?): Boolean {
        val want = Prefs(app).token
        return given != null && MessageDigest.isEqual(given.toByteArray(), want.toByteArray())
    }

    private fun route(r: Request, out: OutputStream) {
        if (r.path == "/" || r.path == "/index.html") {
            if (r.method != "GET") return error(out, 405, "GET only")
            val page = app.resources.openRawResource(R.raw.phone).use { it.readBytes() }
            return send(out, 200, "text/html; charset=utf-8", page)
        }
        if (!r.path.startsWith("/api/")) return error(out, 404, "Not found")
        if (!tokenOk(r.query["k"])) {
            Thread.sleep(400) // slows anyone guessing the code; the right phone never waits
            return error(out, 403, "This phone needs the code shown on the TV. Open Customise on the TV and scan the QR code again.")
        }
        val get = r.method == "GET"
        // A phone press while "Still watching?" is up only answers the card, like the remote does.
        val stillCard = !get && StillWatching.showing()
        // Pressing something on the phone page counts as someone being here (not the page's own polling).
        if (!get) StillWatching.poke()
        // Like a remote's keys, a press that changes the screen first ends the screensaver (15 Dec:
        // phone Home said "done" while the screensaver stayed up). A touchpad press only wakes it.
        if (!get && r.path in ENDS_SAVER && Screensaver.end() && r.path == "/api/press")
            return json(out, 200, JSONObject().put("ok", true))
        when (r.path) {
            "/api/state" -> if (get) json(out, 200, state()) else error(out, 405, "GET only")
            "/api/icon" -> if (get) icon(r.query["pkg"] ?: "", out) else error(out, 405, "GET only")
            "/api/settings" -> if (!get) settings(r, out) else error(out, 405, "POST only")
            "/api/open" -> if (!get) openApp(r.query["pkg"] ?: "", out) else error(out, 405, "POST only")
            "/api/home" -> if (!get) {
                // A real Home press (through the touchpad link) also ends anyone else's screensaver.
                if (!(AdbLink.linked(app) && AdbLink.key(app, android.view.KeyEvent.KEYCODE_HOME)))
                    start(Intent(app, HomeActivity::class.java))
                json(out, 200, JSONObject().put("ok", true))
            } else error(out, 405, "POST only")
            "/api/link" -> if (!get) link(r, out) else error(out, 405, "POST only")
            "/api/media" -> if (!get) media(r, out) else error(out, 405, "POST only")
            "/api/photos" -> if (get) json(out, 200, photos()) else error(out, 405, "GET only")
            "/api/thumb" -> if (get) thumb(r.query["id"] ?: "", out) else error(out, 405, "GET only")
            "/api/photo" -> if (!get) addPhoto(r, out) else error(out, 405, "POST only")
            "/api/photo-delete" -> if (!get) {
                json(out, if (Photos.delete(app, r.query["id"] ?: "")) 200 else 404, photos())
            } else error(out, 405, "POST only")
            "/api/saver" -> if (!get) json(out, 200, JSONObject().put("ok", Screensaver.start(app))) else error(out, 405, "POST only")
            "/api/key" -> if (!get) key(r.query["key"] ?: "", out) else error(out, 405, "POST only")
            "/api/press" -> if (!get) press(r.query["key"] ?: "", r.query["dir"], stillCard, out) else error(out, 405, "POST only")
            "/api/type" -> if (!get) type(r, stillCard, out) else error(out, 405, "POST only")
            "/api/keys-setup" -> if (!get) {
                // The TV shows "Allow USB debugging?" now; the page watches state.keys until it's on.
                if (!AdbLink.linked(app) && !AdbLink.reachable()) {
                    error(out, 409, "On the TV, turn on Developer options (Settings > Device Preferences > About: press Build 7 times), then USB debugging or Network debugging, and try again.")
                } else {
                    if (!AdbLink.linked(app)) Thread({ AdbLink.setup(app) }, "keys-setup").start()
                    json(out, 200, JSONObject().put("ok", true))
                }
            } else error(out, 405, "POST only")
            "/api/power" -> if (get) {
                // Light check for the phone page's power button (the full state is much bigger).
                json(out, 200, JSONObject().put("awake", (app.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive))
            } else error(out, 405, "GET only")
            "/api/wake" -> if (!get) json(out, 200, JSONObject().put("ok", wake())) else error(out, 405, "POST only")
            "/api/brightness" -> if (!get) brightness(r.query["value"], out) else error(out, 405, "POST only")
            "/api/sleep" -> if (!get) {
                val k = KeyService.instance
                if (k != null) Power.sleepNow(k)
                json(out, 200, JSONObject().put("ok", k != null))
            } else error(out, 405, "POST only")
            "/api/mood" -> if (!get) {
                if (Moods.apply(app, r.query["key"] ?: "")) json(out, 200, JSONObject().put("ok", true))
                else error(out, 400, "That mood isn't available")
            } else error(out, 405, "POST only")
            "/api/panel" -> if (!get) {
                val k = KeyService.instance
                k?.togglePanel()
                json(out, 200, JSONObject().put("ok", k != null))
            } else error(out, 405, "POST only")
            else -> error(out, 404, "Not found")
        }
    }

    // ---- What the page can do --------------------------------------------------------------------

    private fun launchable(): List<Pair<String, String>> {
        val pm = app.packageManager
        val seen = HashSet<String>()
        val out = ArrayList<Pair<String, String>>()
        for (category in listOf(Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER)) {
            for (ri in pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(category), 0)) {
                val pkg = ri.activityInfo.packageName
                if (pkg == app.packageName || !seen.add(pkg)) continue
                out += pkg to ri.loadLabel(pm).toString()
            }
        }
        return out.sortedBy { it.second.lowercase() }
    }

    private fun state(): JSONObject {
        val p = Prefs(app)
        return JSONObject()
            .put("awake", (app.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive)
            .put("keys", if (AdbLink.linked(app)) "on" else if (AdbLink.status == "waiting") "waiting" else "off")
            .put("tv", p.tvName)
            .put("name", p.name)
            .put("place", p.place)
            .put("lat", p.lat)
            .put("lon", p.lon)
            .put("clock", p.clock)
            .put("units", p.units)
            .put("showWeather", p.showWeather)
            .put("showGreeting", p.showGreeting)
            .put("backdrop", p.backdrop)
            .put("lighting", p.lighting)
            .put("welcome", p.welcome)
            .put("evening", p.evening)
            .put("autoOff", p.autoOff)
            .put("saver", p.saver)
            .put("palette", p.palette)
            .put("mood", Moods.current(p) ?: "")
            .put("moods", JSONArray().apply {
                Moods.available(app).forEach { (key, label) ->
                    put(JSONObject().put("key", key).put("label", label).put("line", Moods.line(key))
                        .put("colors", JSONArray(Moods.colors(app, key).map { c -> String.format("#%06X", c and 0xFFFFFF) })))
                }
            })
            .put("saverClock", p.saverClock)
            .put("palettes", JSONArray().apply {
                put(JSONObject().put("key", "auto").put("label", "Time of day"))
                Palette.ALL.forEach { put(JSONObject().put("key", it.key).put("label", it.label).put("colors", JSONArray(it.lights.map { c -> String.format("#%06X", c and 0xFFFFFF) }))) }
            })
            .put("sound", sound())
            .put("brightness", bright())
            .put("panel", KeyService.instance != null)
            .put("photoCount", Photos.count(app))
            .put("photoMax", Photos.MAX)
            .put("apps", JSONArray(p.apps))
            .put("maxApps", Prefs.MAX_APPS)
            .put("mirror", Mirror.available(app))
            .put("installed", JSONArray().apply {
                launchable().forEach { (pkg, label) -> put(JSONObject().put("pkg", pkg).put("label", label)) }
            })
    }

    private fun icon(pkg: String, out: OutputStream) {
        val pm = app.packageManager
        val d = try {
            val launch = pm.getLeanbackLaunchIntentForPackage(pkg) ?: pm.getLaunchIntentForPackage(pkg)
            val ri = launch?.let { pm.resolveActivity(it, 0) }
            ri?.activityInfo?.loadBanner(pm) ?: pm.getApplicationBanner(pkg) ?: pm.getApplicationIcon(pkg)
        } catch (e: Exception) {
            null
        } ?: return error(out, 404, "No such app")
        val w = 240
        val h = if (d.intrinsicWidth > d.intrinsicHeight * 1.3) 135 else 240
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, w, h)
        d.draw(Canvas(bmp))
        val png = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, png)
        bmp.recycle()
        send(out, 200, "image/png", png.toByteArray(), cache = true)
    }

    private fun settings(r: Request, out: OutputStream) {
        val body = try {
            JSONObject(readBody(r, 16 * 1024))
        } catch (e: JSONException) {
            return error(out, 400, "That wasn't valid settings")
        }
        val p = Prefs(app)
        if (body.has("name")) p.name = body.optString("name")
        if (body.has("clock")) p.clock = body.optString("clock")
        if (body.has("tvName")) p.tvName = body.optString("tvName")
        if (body.has("units")) p.units = body.optString("units")
        if (body.has("showWeather")) p.showWeather = body.optBoolean("showWeather", true)
        if (body.has("showGreeting")) p.showGreeting = body.optBoolean("showGreeting", true)
        if (body.has("backdrop")) p.backdrop = body.optString("backdrop")
        if (body.has("lighting")) p.lighting = body.optString("lighting")
        if (body.has("welcome")) p.welcome = body.optBoolean("welcome", true)
        if (body.has("evening")) p.evening = body.optBoolean("evening", true)
        if (body.has("autoOff")) p.autoOff = body.optString("autoOff").toIntOrNull() ?: p.autoOff
        if (body.has("saver")) p.saver = body.optString("saver")
        if (body.has("palette")) p.palette = body.optString("palette")
        if (body.has("saverClock")) p.saverClock = body.optBoolean("saverClock", true)
        if (body.has("lat") && body.has("lon") && body.has("place")) {
            val lat = body.optDouble("lat"); val lon = body.optDouble("lon")
            if (lat in -90.0..90.0 && lon in -180.0..180.0) {
                p.lat = lat; p.lon = lon; p.place = body.optString("place")
            }
        }
        if (body.has("apps")) {
            val arr = body.optJSONArray("apps") ?: JSONArray()
            val installed = launchable().map { it.first }.toSet()
            p.apps = (0 until arr.length()).map { arr.optString(it) }.filter { it in installed }
        }
        Prefs.changed()
        json(out, 200, state())
    }

    private fun openApp(pkg: String, out: OutputStream) {
        val pm = app.packageManager
        val intent = pm.getLeanbackLaunchIntentForPackage(pkg) ?: pm.getLaunchIntentForPackage(pkg)
            ?: return error(out, 404, "That app isn't on the TV")
        json(out, 200, JSONObject().put("ok", start(intent)))
    }

    private fun link(r: Request, out: OutputStream) {
        val url = try { readBody(r, 4096).trim() } catch (e: IOException) { return error(out, 413, "That link is too long") }
        val uri = Uri.parse(url)
        if (uri.scheme != "http" && uri.scheme != "https" || uri.host.isNullOrEmpty()) {
            return error(out, 400, "Send a web link that starts with http:// or https://")
        }
        val intent = Intent(Intent.ACTION_VIEW, uri)
        val handler = app.packageManager.resolveActivity(intent, 0)
        val label = handler?.loadLabel(app.packageManager)?.toString() ?: "the TV"
        json(out, 200, JSONObject().put("ok", start(intent)).put("openedIn", label))
    }

    private fun media(r: Request, out: OutputStream) {
        val type = r.query["type"] ?: ""
        val name = (r.query["name"] ?: "From your phone").take(120)
        if (!type.startsWith("image/") && !type.startsWith("video/")) return error(out, 400, "Send a photo or a video")
        val n = r.length
        if (n <= 0) return error(out, 400, "Nothing was sent")
        if (n > MAX_MEDIA) return error(out, 413, "That's over 1 GB. For long videos, cast from the phone instead.")
        synchronized(uploading) {
            val dir = File(app.cacheDir, "media").apply { mkdirs() }
            dir.listFiles()?.forEach { it.delete() } // only the latest is kept
            val free = StatFs(dir.path).availableBytes
            if (free - n < KEEP_FREE) return error(out, 507, "The TV doesn't have room for that")
            val ext = when {
                type == "image/png" -> "png"; type == "image/gif" -> "gif"; type == "image/webp" -> "webp"
                type.startsWith("image/") -> "jpg"; type == "video/webm" -> "webm"; type == "video/quicktime" -> "mov"
                else -> "mp4"
            }
            val file = File(dir, "shared.$ext")
            try {
                file.outputStream().buffered(64 * 1024).use { dst ->
                    val buf = ByteArray(64 * 1024)
                    var left = n
                    while (left > 0) {
                        val k = r.body.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                        if (k < 0) throw IOException("Upload cut short")
                        dst.write(buf, 0, k)
                        left -= k
                    }
                }
            } catch (e: IOException) {
                file.delete()
                throw e
            }
            start(Intent(app, ViewerActivity::class.java)
                .putExtra(ViewerActivity.EXTRA_PATH, file.path)
                .putExtra(ViewerActivity.EXTRA_TYPE, type)
                .putExtra(ViewerActivity.EXTRA_NAME, name))
        }
        json(out, 200, JSONObject().put("ok", true))
    }

    // ---- Screensaver photos ----------------------------------------------------------------------

    private fun photos(): JSONObject = JSONObject()
        .put("photos", JSONArray(Photos.list(app).map { it.name }))
        .put("max", Photos.MAX)

    private fun thumb(id: String, out: OutputStream) {
        val f = Photos.thumb(app, id) ?: return error(out, 404, "No such photo")
        send(out, 200, "image/jpeg", f.readBytes(), cache = true)
    }

    /** A photo for the screensaver: up to 40 MB as sent; kept resized (see [Photos]). */
    private fun addPhoto(r: Request, out: OutputStream) {
        val n = r.length
        if (n <= 0) return error(out, 400, "Nothing was sent")
        if (n > MAX_PHOTO) return error(out, 413, "That photo is over 40 MB")
        val tmp = File(app.cacheDir, "photo-in-${SystemClock.uptimeMillis()}")
        try {
            tmp.outputStream().buffered(64 * 1024).use { dst ->
                val buf = ByteArray(64 * 1024)
                var left = n
                while (left > 0) {
                    val k = r.body.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                    if (k < 0) throw IOException("Upload cut short")
                    dst.write(buf, 0, k)
                    left -= k
                }
            }
            val id = try {
                Photos.add(app, tmp)
            } catch (e: IOException) {
                return error(out, 400, e.message ?: "The TV couldn't keep that photo")
            } catch (e: OutOfMemoryError) {
                return error(out, 413, "That photo is too big for the TV to read")
            }
            Prefs.changed()
            json(out, 200, photos().put("added", id))
        } finally {
            tmp.delete()
        }
    }

    // ---- Remote -----------------------------------------------------------------------------------

    /** What an app may do for any app: volume and media keys (not arrows, which only the system can send). */
    private fun key(which: String, out: OutputStream) {
        val audio = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val media = { code: Int ->
            val t = SystemClock.uptimeMillis()
            audio.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0))
            audio.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP, code, 0))
        }
        when (which) {
            "up" -> audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
            "down" -> audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
            "mute" -> audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, AudioManager.FLAG_SHOW_UI)
            "play" -> media(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            "next" -> media(KeyEvent.KEYCODE_MEDIA_NEXT)
            "prev" -> media(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            "rew" -> media(KeyEvent.KEYCODE_MEDIA_REWIND)
            "ff" -> media(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
            else -> return error(out, 400, "Unknown button")
        }
        json(out, 200, sound().put("ok", true))
    }

    // ---- The full remote ---------------------------------------------------------------------------
    // OK, arrows and typing in any app go through the TV's debug connection (AdbLink, set up once with
    // an Allow on the TV). Back and Home also work without it, through the home's own service.

    /** The only buttons the phone may press: names map to fixed key codes, nothing else gets through. */
    private val pressable = mapOf(
        "up" to KeyEvent.KEYCODE_DPAD_UP, "down" to KeyEvent.KEYCODE_DPAD_DOWN,
        "left" to KeyEvent.KEYCODE_DPAD_LEFT, "right" to KeyEvent.KEYCODE_DPAD_RIGHT,
        "ok" to KeyEvent.KEYCODE_DPAD_CENTER, "back" to KeyEvent.KEYCODE_BACK,
        "home" to KeyEvent.KEYCODE_HOME, "menu" to KeyEvent.KEYCODE_MENU,
        "delete" to KeyEvent.KEYCODE_DEL, "enter" to KeyEvent.KEYCODE_ENTER,
    )

    private fun press(which: String, dir: String?, stillCard: Boolean, out: OutputStream) {
        val code = pressable[which] ?: return error(out, 400, "Unknown button")
        if (stillCard) return json(out, 200, JSONObject().put("ok", true))
        val sent = when (dir) {
            "start" -> AdbLink.down(app, code)
            "end" -> AdbLink.up(app, code)
            else -> AdbLink.key(app, code)
        }
        if (sent) return json(out, 200, JSONObject().put("ok", true))
        val done = when (which) {
            "home" -> start(Intent(app, HomeActivity::class.java))
            "back" -> KeyService.instance?.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK) == true
            else -> return error(out, 409, if (AdbLink.linked(app)) "The TV didn't take the press. Try again." else "Set up the touchpad first")
        }
        json(out, if (done) 200 else 503, JSONObject().put("ok", done))
    }

    /** Typing from the phone: the letters are pressed one by one on the TV. Never logged. */
    private fun type(r: Request, stillCard: Boolean, out: OutputStream) {
        val text = try {
            JSONObject(readBody(r, 4 * 1024)).optString("text")
        } catch (e: JSONException) {
            return error(out, 400, "That wasn't valid text")
        }
        if (stillCard) return json(out, 200, JSONObject().put("ok", true))
        if (text.isEmpty()) return json(out, 200, JSONObject().put("ok", true))
        if (AdbLink.type(app, text.take(500))) json(out, 200, JSONObject().put("ok", true))
        else error(out, 409, if (AdbLink.linked(app)) "The TV didn't take the typing. Try again." else "Set up the touchpad first")
    }

    /** Switches the screen on: the home keeps running while the TV sleeps, so it can wake it. */
    @Suppress("DEPRECATION")
    private fun wake(): Boolean {
        val pm = app.getSystemService(Context.POWER_SERVICE) as PowerManager
        if (pm.isInteractive) return true
        pm.newWakeLock(PowerManager.FULL_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.ON_AFTER_RELEASE, "priberry:wake")
            .acquire(3000)
        for (i in 0 until 20) {
            if (pm.isInteractive) return true
            Thread.sleep(100)
        }
        // Still dark: press the TV's own Wake key through the debug connection, if it's set up.
        if (AdbLink.key(app, KeyEvent.KEYCODE_WAKEUP)) Thread.sleep(800)
        return pm.isInteractive
    }

    private fun bright(): JSONObject = JSONObject().also { Brightness.refresh(app) }
        .put("value", Brightness.get(app))
        .put("allowed", Brightness.isBacklight() || android.provider.Settings.System.canWrite(app))

    /** The TV's backlight, 5..100 %. */
    private fun brightness(value: String?, out: OutputStream) {
        val v = value?.toIntOrNull() ?: return error(out, 400, "Give a brightness from 5 to 100")
        if (!Brightness.set(app, v)) return error(out, 403, "Brightness isn't allowed for the home app yet")
        json(out, 200, bright())
    }

    private fun sound(): JSONObject {
        val audio = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        return JSONObject()
            .put("volume", audio.getStreamVolume(AudioManager.STREAM_MUSIC))
            .put("max", audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC))
            .put("muted", audio.isStreamMute(AudioManager.STREAM_MUSIC))
    }

    private fun start(intent: Intent): Boolean = try {
        app.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (e: ActivityNotFoundException) {
        false
    } catch (e: SecurityException) {
        false
    }
}
