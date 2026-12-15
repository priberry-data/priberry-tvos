package com.priberry.tvos

import android.accessibilityservice.AccessibilityService
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.format.DateFormat
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.Calendar

/**
 * The control panel: a sheet that slides in from the right over whatever is playing, so the picture
 * keeps going behind it. Time and connection at the top, then brightness and volume (Left and Right
 * to change), a sleep timer, and shortcuts to Wi-Fi, Bluetooth, Picture, Sound, Inputs and Settings.
 * Back, Menu or Home closes it; so does half a minute without a key press.
 */
class ControlPanel(private val service: AccessibilityService) {

    private val ctx: Context = service
    private val wm = ctx.getSystemService(WindowManager::class.java)
    private val audio = ctx.getSystemService(AudioManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val medium: Typeface = ctx.resources.getFont(R.font.open_runde_medium)
    private val regular: Typeface = ctx.resources.getFont(R.font.open_runde_regular)

    private var root: FrameLayout? = null
    private var sheet: View? = null
    private var refreshers = ArrayList<() -> Unit>()

    val isOpen: Boolean get() = root != null

    private fun dp(v: Float): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, ctx.resources.displayMetrics).toInt()

    // ---- Opening and closing --------------------------------------------------------------------

    fun open() {
        if (root != null) return
        refreshers = ArrayList()
        val r = object : FrameLayout(ctx) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                poke()
                when (event.keyCode) {
                    KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> {
                        if (event.action == KeyEvent.ACTION_UP) close()
                        return true
                    }
                    KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE -> {
                        // The remote's own volume keys still work, and the slider follows them.
                        if (event.action == KeyEvent.ACTION_DOWN) {
                            val dir = when (event.keyCode) {
                                KeyEvent.KEYCODE_VOLUME_UP -> AudioManager.ADJUST_RAISE
                                KeyEvent.KEYCODE_VOLUME_DOWN -> AudioManager.ADJUST_LOWER
                                else -> AudioManager.ADJUST_TOGGLE_MUTE
                            }
                            audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, 0)
                            refresh()
                        }
                        return true
                    }
                }
                return super.dispatchKeyEvent(event)
            }
        }
        // A soft shade from the right, so the sheet reads clearly over a bright picture.
        val shade = View(ctx).apply {
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(0x00000000, 0x59000000, 0xA6000000.toInt()))
            alpha = 0f
        }
        r.addView(shade, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        val s = buildSheet()
        r.addView(s, FrameLayout.LayoutParams(dp(372f), MATCH_PARENT, Gravity.END).apply {
            setMargins(0, dp(18f), dp(18f), dp(18f))
        })

        val lp = WindowManager.LayoutParams(
            MATCH_PARENT, MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply { title = "Control panel" }
        try {
            wm.addView(r, lp)
        } catch (e: Exception) {
            return
        }
        root = r
        sheet = s

        // In: the sheet glides from the edge and settles; the shade comes up under it.
        s.translationX = dp(56f).toFloat()
        s.alpha = 0f
        s.animate().translationX(0f).alpha(1f).setDuration(720).setInterpolator(EASE).start()
        shade.animate().alpha(1f).setDuration(720).setInterpolator(EASE).start()
        s.post { firstFocus?.requestFocus() }
        Brightness.refresh(ctx)
        handler.postDelayed({ refresh() }, 250)
        handler.post(tick)
        poke()
    }

    fun close(now: Boolean = false) {
        val r = root ?: return
        root = null
        handler.removeCallbacks(tick)
        handler.removeCallbacks(idle)
        val s = sheet
        sheet = null
        val remove = { try { wm.removeView(r) } catch (e: Exception) {} }
        if (now || s == null) {
            remove()
            return
        }
        s.animate().translationX(dp(40f).toFloat()).alpha(0f).setDuration(440).setInterpolator(EASE).withEndAction { remove() }.start()
        r.getChildAt(0).animate().alpha(0f).setDuration(440).start()
    }

    /** Half a minute without a key press closes the panel, so it never sits over a film forgotten. */
    private val idle = Runnable { close() }

    private fun poke() {
        handler.removeCallbacks(idle)
        if (root != null) handler.postDelayed(idle, IDLE_MS)
    }

    /** Keeps the clock and the sleep timer's countdown current while the panel is open. */
    private val tick = object : Runnable {
        override fun run() {
            refresh()
            if (root != null) handler.postDelayed(this, 1000)
        }
    }

    private fun refresh() = refreshers.forEach { it() }

    // ---- The sheet -----------------------------------------------------------------------------

    private var firstFocus: View? = null

    private fun buildSheet(): View {
        val sheet = FrameLayout(ctx).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(28f).toFloat()
                setColor(0xFA141418.toInt())
                setStroke(dp(1f), 0x1AFFFFFF)
            }
            elevation = dp(24f).toFloat()
            clipToOutline = true
        }
        val scroll = ScrollView(ctx).apply {
            isVerticalScrollBarEnabled = false
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength(dp(24f))
            clipToPadding = false
        }
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22f), dp(16f), dp(22f), dp(16f))
            clipChildren = false
            clipToPadding = false
        }
        scroll.addView(col, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        sheet.addView(scroll, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        // Time, date and connection.
        val time = text(34f, Color.WHITE, medium)
        val date = text(14f, 0x99FFFFFF.toInt(), regular)
        col.addView(time)
        col.addView(date, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(2f) })
        refreshers += {
            val cal = Calendar.getInstance()
            val h24 = when (Prefs(ctx).clock) { "24" -> true; "12" -> false; else -> DateFormat.is24HourFormat(ctx) }
            time.text = DateFormat.format(if (h24) "HH:mm" else "h:mm", cal)
            date.text = "${DateFormat.format("EEEE, d MMMM", cal)}  ·  ${connection()}"
        }

        col.addView(gap(12f))
        col.addView(slider(R.drawable.ph_sun, "Brightness", ::brightness, ::setBrightness, floor = Brightness.FLOOR).also { firstFocus = it })
        col.addView(gap(8f))
        col.addView(slider(R.drawable.ph_speaker_high, "Volume", ::volume, ::setVolume))
        col.addView(gap(8f))
        col.addView(sleepRow())
        col.addView(gap(12f))

        // Ambience, straight from the remote: room light (stays open, cycles Full, Soft, Off),
        // the screensaver now, and Customise for everything else.
        val ambience = LinearLayout(ctx).apply { clipChildren = false }
        // Mood: background, colours, room light and screensaver in one press (cycles through them).
        ambience.addView(stateTile(R.drawable.ph_sun, { Moods.label(Moods.current(Prefs(ctx))) }) {
            Moods.next(ctx)
        }, LinearLayout.LayoutParams(0, dp(66f), 1f))
        ambience.addView(tile(R.drawable.ph_cloud_moon, "Screensaver") { Screensaver.start(ctx) },
            LinearLayout.LayoutParams(0, dp(66f), 1f).apply { leftMargin = dp(8f) })
        ambience.addView(tile(R.drawable.ph_sliders, "Customise") {
            launch(Intent(ctx, CustomizeActivity::class.java))
        }, LinearLayout.LayoutParams(0, dp(66f), 1f).apply { leftMargin = dp(8f) })
        col.addView(ambience, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        col.addView(gap(8f))

        val shortcuts = listOf(
            Triple(R.drawable.ph_wifi_high, "Wi-Fi") { settings(Settings.ACTION_WIFI_SETTINGS) },
            Triple(R.drawable.ph_bluetooth, "Bluetooth") { settings(Settings.ACTION_BLUETOOTH_SETTINGS) },
            Triple(R.drawable.ph_monitor, "Picture") {
                // Xiaomi's own Picture screen (mode, backlight, colour); Android's Display page is empty here.
                launch(Intent().setClassName("com.android.tv.settings", "com.xiaomi.mitv.settings.picture.PictureActivity"))
            },
            Triple(R.drawable.ph_speaker_high, "Sound") { settings(Settings.ACTION_SOUND_SETTINGS) },
            Triple(R.drawable.ph_arrow_square_in, "Inputs") { launch(Intent(INPUTS_ACTION)) },
            Triple(R.drawable.ph_gear_six, "Settings") { settings(Settings.ACTION_SETTINGS) },
        )
        for (rowStart in shortcuts.indices step 3) {
            val row = LinearLayout(ctx).apply { clipChildren = false }
            for (i in rowStart until minOf(rowStart + 3, shortcuts.size)) {
                val (icon, label, action) = shortcuts[i]
                row.addView(tile(icon, label, action), LinearLayout.LayoutParams(0, dp(66f), 1f).apply {
                    if (i % 3 != 0) leftMargin = dp(8f)
                })
            }
            if (rowStart > 0) col.addView(gap(8f))
            col.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        col.addView(gap(8f))
        col.addView(powerRow(), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        refresh()
        return sheet
    }

    private fun gap(h: Float) = View(ctx).apply { layoutParams = LinearLayout.LayoutParams(1, dp(h)) }

    private fun text(size: Float, color: Int, face: Typeface) = TextView(ctx).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, size)
        setTextColor(color)
        typeface = face
        maxLines = 1
        includeFontPadding = false
    }

    /** A rounded control: a quiet glass fill at rest; white, lifted, with dark text when selected. */
    private fun card(v: View, onFocus: (Boolean) -> Unit) {
        val bg = GradientDrawable().apply { cornerRadius = dp(18f).toFloat(); setColor(REST_FILL) }
        v.background = bg
        v.isFocusable = true
        v.setOnFocusChangeListener { _, has ->
            bg.setColor(if (has) Color.WHITE else REST_FILL)
            val sc = if (has) 1.03f else 1f
            v.animate().scaleX(sc).scaleY(sc).setDuration(360).setInterpolator(EASE).start()
            onFocus(has)
        }
    }

    private fun slider(icon: Int, label: String, get: () -> Int, set: (Int) -> Unit, floor: Int = 0): View {
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16f), dp(10f), dp(16f), dp(12f))
        }
        val top = LinearLayout(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
        val img = ImageView(ctx).apply { setImageResource(icon) }
        val name = text(15f, Color.WHITE, medium).apply { text = label }
        val value = text(14f, 0x99FFFFFF.toInt(), medium).apply { gravity = Gravity.END }
        top.addView(img, LinearLayout.LayoutParams(dp(18f), dp(18f)))
        top.addView(name, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { leftMargin = dp(10f) })
        top.addView(value, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        val track = Track()
        box.addView(top)
        box.addView(track, LinearLayout.LayoutParams(MATCH_PARENT, dp(6f)).apply { topMargin = dp(10f) })
        var on = false
        fun paint() {
            val p = get()
            value.text = "$p%"
            track.set(p / 100f, on)
            val c = if (on) 0xFF111114.toInt() else Color.WHITE
            name.setTextColor(c)
            value.setTextColor(if (on) 0x99111114.toInt() else 0x99FFFFFF.toInt())
            img.setColorFilter(c)
        }
        card(box) { on = it; paint() }
        box.setOnKeyListener { _, code, e ->
            if (e.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            when (code) {
                KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_LEFT -> {
                    // Snap to whole steps (5, 10 ... 100), so a value like 33 moves to 35 or 30.
                    val now = get()
                    val next = (if (code == KeyEvent.KEYCODE_DPAD_RIGHT) (now / STEP + 1) * STEP
                        else ((now + STEP - 1) / STEP - 1) * STEP).coerceIn(floor, 100)
                    if (next != now) set(next)
                    paint()
                    true
                }
                else -> false
            }
        }
        refreshers += { paint() }
        return box
    }

    private fun sleepRow(): View {
        val box = LinearLayout(ctx).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16f), dp(11f), dp(16f), dp(11f))
        }
        val img = ImageView(ctx).apply { setImageResource(R.drawable.ph_timer) }
        val name = text(15f, Color.WHITE, medium).apply { text = "Sleep timer" }
        val value = text(14f, 0x99FFFFFF.toInt(), medium)
        box.addView(img, LinearLayout.LayoutParams(dp(18f), dp(18f)))
        box.addView(name, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { leftMargin = dp(10f) })
        box.addView(value)
        var on = false
        fun paint() {
            val left = SleepTimer.minutesLeft()
            value.text = if (left == null) "Off" else if (left <= 1) "Under a minute" else "$left min left"
            val c = if (on) 0xFF111114.toInt() else Color.WHITE
            name.setTextColor(c)
            value.setTextColor(if (on) 0x99111114.toInt() else 0x99FFFFFF.toInt())
            img.setColorFilter(c)
        }
        card(box) { on = it; paint() }
        fun step(dir: Int) {
            SleepTimer.step(service, dir)
            paint()
            value.alpha = 0f
            value.animate().alpha(1f).setDuration(360).start()
        }
        box.setOnClickListener { step(1) }
        box.setOnKeyListener { _, code, e ->
            if (e.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            when (code) {
                KeyEvent.KEYCODE_DPAD_RIGHT -> { step(1); true }
                KeyEvent.KEYCODE_DPAD_LEFT -> { step(-1); true }
                else -> false
            }
        }
        refreshers += { paint() }
        return box
    }

    /** Turn off: the panel slides away first, then the screen goes to sleep, as the remote's Power does. */
    private fun powerRow(): View {
        val box = LinearLayout(ctx).apply {
            gravity = Gravity.CENTER
            setPadding(dp(16f), dp(11f), dp(16f), dp(11f))
        }
        val img = ImageView(ctx).apply { setImageResource(R.drawable.ph_power) }
        val name = text(15f, Color.WHITE, medium).apply { text = "Turn off" }
        box.addView(img, LinearLayout.LayoutParams(dp(18f), dp(18f)))
        box.addView(name, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { leftMargin = dp(10f) })
        card(box) { on ->
            val c = if (on) 0xFF111114.toInt() else Color.WHITE
            img.setColorFilter(c)
            name.setTextColor(c)
        }
        box.setOnClickListener {
            close(now = true)
            handler.postDelayed({ Power.sleepNow(service) }, 300)
        }
        return box
    }

    /** A tile that changes something in place: the panel stays open and the label shows the new state. */
    private fun stateTile(icon: Int, label: () -> String, action: () -> Unit): View {
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        val img = ImageView(ctx).apply { setImageResource(icon) }
        val name = text(13f, 0xD9FFFFFF.toInt(), medium).apply { text = label(); gravity = Gravity.CENTER }
        box.addView(img, LinearLayout.LayoutParams(dp(24f), dp(24f)))
        box.addView(name, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(6f) })
        var focused = false
        card(box) { on ->
            focused = on
            val c = if (on) 0xFF111114.toInt() else Color.WHITE
            img.setColorFilter(c)
            name.setTextColor(if (on) c else 0xD9FFFFFF.toInt())
        }
        box.setOnClickListener {
            action()
            name.text = label()
            name.setTextColor(if (focused) 0xFF111114.toInt() else 0xD9FFFFFF.toInt())
        }
        return box
    }

    private fun tile(icon: Int, label: String, action: () -> Unit): View {
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        val img = ImageView(ctx).apply { setImageResource(icon) }
        val name = text(13f, 0xD9FFFFFF.toInt(), medium).apply { text = label; gravity = Gravity.CENTER }
        box.addView(img, LinearLayout.LayoutParams(dp(24f), dp(24f)))
        box.addView(name, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(6f) })
        card(box) { on ->
            val c = if (on) 0xFF111114.toInt() else Color.WHITE
            img.setColorFilter(c)
            name.setTextColor(if (on) c else 0xD9FFFFFF.toInt())
        }
        box.setOnClickListener {
            close(now = true)
            action()
        }
        return box
    }

    /** The slider's bar: a quiet groove and a fill that eases to each new value. */
    private inner class Track : View(ctx) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rect = RectF()
        private var shown = -1f
        private var target = 0f
        private var dark = false

        fun set(fraction: Float, onWhite: Boolean) {
            target = fraction.coerceIn(0f, 1f)
            dark = onWhite
            if (shown < 0f) shown = target
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val r = height / 2f
            rect.set(0f, 0f, width.toFloat(), height.toFloat())
            paint.color = if (dark) 0x1F000000 else 0x2EFFFFFF
            canvas.drawRoundRect(rect, r, r, paint)
            shown += (target - shown) * 0.35f
            if (Math.abs(target - shown) < 0.002f) shown = target
            if (shown > 0f) {
                rect.set(0f, 0f, maxOf(height.toFloat(), width * shown), height.toFloat())
                paint.color = if (dark) 0xFF111114.toInt() else Color.WHITE
                canvas.drawRoundRect(rect, r, r, paint)
            }
            if (shown != target) postInvalidateOnAnimation()
        }
    }

    // ---- What the controls change ------------------------------------------------------------

    private fun brightness(): Int = Brightness.get(ctx)

    private fun setBrightness(percent: Int) {
        Brightness.set(ctx, percent)
    }

    private fun volume(): Int {
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        if (audio.isStreamMute(AudioManager.STREAM_MUSIC)) return 0
        return Math.round(audio.getStreamVolume(AudioManager.STREAM_MUSIC) * 100f / max)
    }

    private fun setVolume(percent: Int) {
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val now = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        // One remote step is at least one real step, so the bar never sits still under a press.
        var target = Math.round(percent * max / 100f)
        if (target == now && percent != volume()) target += if (percent > volume()) 1 else -1
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, target.coerceIn(0, max), 0)
    }

    private fun connection(): String {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return "Offline"
        return when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            else -> "Online"
        }
    }

    private fun settings(action: String) = launch(Intent(action))

    private fun launch(intent: Intent) {
        try {
            ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: ActivityNotFoundException) {
            try {
                ctx.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (e2: Exception) {}
        } catch (e: SecurityException) {}
    }

    companion object {
        // Durations are doubled for this TV's 0.5x animation setting, like the home's.
        /** The HDMI / AV picker, which lives in PatchWall (same action the home uses). */
        private const val INPUTS_ACTION = "com.mitv.tvhome.atv.app.tv.INPUTSOURCE_POPUP"
        private const val IDLE_MS = 30_000L
        private const val STEP = 5
        private const val REST_FILL = 0x14FFFFFF
        private val EASE = PathInterpolator(0.2f, 0f, 0f, 1f)
    }
}

/**
 * The TV's backlight (Settings > Picture > Backlight, 0..100). This panel ignores Android's own
 * brightness setting, and its backlight driver is closed to ordinary apps; Xiaomi's TV service
 * (mitv.service/.TvSettingService, open to any app) changes it for us. Its two calls, as Xiaomi's own
 * Settings app uses them (checked 14 Dec 2026 by watching that screen's slider):
 *  - 43 reads the level, 0..100;
 *  - 42 MOVES it by the number given (+1 one brighter, -1 one dimmer). It is not "set to": sending 15
 *    adds 15 and wraps past the top, which made the level cycle low, medium, high.
 * So a change reads the level, then sends the difference. Every call runs on a worker thread, so a
 * slow or missing service can never freeze the screen. Without the service, Android's setting is used.
 */
object Brightness {
    private const val DESCRIPTOR = "mitv.impl.tv.ITvSettingManager"
    private const val MOVE_BACKLIGHT = 42
    private const val GET_BACKLIGHT = 43
    const val FLOOR = 5

    private val worker = java.util.concurrent.Executors.newSingleThreadExecutor()
    @Volatile private var binder: android.os.IBinder? = null
    @Volatile private var bound = false
    @Volatile private var known = -1
    /** The level asked for most recently and not yet applied, or -1. */
    private val pending = java.util.concurrent.atomic.AtomicInteger(-1)

    private val connection = object : android.content.ServiceConnection {
        override fun onServiceConnected(name: android.content.ComponentName?, service: android.os.IBinder?) {
            binder = service
            worker.execute { read()?.let { if (pending.get() < 0) known = it } }
        }
        override fun onServiceDisconnected(name: android.content.ComponentName?) {
            binder = null
        }
    }

    /** Connects to Xiaomi's TV service once; cheap to call again. */
    fun bind(ctx: Context) {
        if (bound) return
        bound = try {
            ctx.applicationContext.bindService(
                Intent("mitv.service.TvSettingService").setPackage("mitv.service"),
                connection, Context.BIND_AUTO_CREATE,
            )
        } catch (e: Exception) {
            false
        }
    }

    /** True when the real backlight is reachable (not just Android's setting). */
    fun isBacklight(): Boolean = binder != null

    private fun call(code: Int, arg: Int?): Int? {
        val b = binder ?: return null
        val data = android.os.Parcel.obtain()
        val reply = android.os.Parcel.obtain()
        return try {
            data.writeInterfaceToken(DESCRIPTOR)
            if (arg != null) data.writeInt(arg)
            if (!b.transact(code, data, reply, 0)) return null
            reply.readException()
            if (arg == null) reply.readInt() else 0
        } catch (e: Exception) {
            null
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    /** The TV's level now (worker thread only). */
    private fun read(): Int? = call(GET_BACKLIGHT, null)?.coerceIn(0, 100)

    /** Reads the level again in the background, for when the panel opens (Xiaomi's own screen may have moved it). */
    fun refresh(ctx: Context) {
        bind(ctx)
        if (binder != null) worker.execute { read()?.let { if (pending.get() < 0) known = it } }
    }

    /** The backlight as last known, 0..100. Never waits on the TV; see [refresh]. */
    fun get(ctx: Context): Int {
        bind(ctx)
        if (binder != null && known >= 0) return known
        return Math.round(Settings.System.getInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128) * 100f / 255f)
    }

    fun set(ctx: Context, percent: Int): Boolean {
        bind(ctx)
        // Never fully off: the floor keeps the picture visible, so nobody is left with a black screen.
        val p = percent.coerceIn(FLOOR, 100)
        if (binder != null) {
            known = p
            // Quick presses collapse into one move to the latest level.
            if (pending.getAndSet(p) < 0) worker.execute {
                while (true) {
                    val target = pending.get()
                    if (target < 0) break
                    val now = read()
                    if (now == null) {
                        pending.compareAndSet(target, -1)
                        break
                    }
                    if (target != now) call(MOVE_BACKLIGHT, target - now)
                    // Another press may have come in meanwhile: go round again for it.
                    if (pending.compareAndSet(target, -1)) break
                }
            }
            return true
        }
        if (!Settings.System.canWrite(ctx)) return false
        val cr = ctx.contentResolver
        Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
        return Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS, Math.round(p * 255f / 100f))
    }
}

/** Off, 15, 30, 60 or 90 minutes; at the end the TV goes to sleep as if Power were pressed. */
object SleepTimer {
    private val CHOICES = listOf(0, 15, 30, 60, 90)
    private val handler = Handler(Looper.getMainLooper())
    private var endsAt = 0L
    private var choice = 0
    private var owner: AccessibilityService? = null

    private val fire = Runnable {
        endsAt = 0L
        choice = 0
        owner?.let { Power.sleepNow(it) }
    }

    fun minutesLeft(): Int? {
        if (endsAt == 0L) return null
        val ms = endsAt - SystemClock.elapsedRealtime()
        return if (ms <= 0) null else ((ms + 59_999) / 60_000).toInt()
    }

    fun step(service: AccessibilityService, dir: Int) {
        owner = service
        choice = (choice + dir + CHOICES.size) % CHOICES.size
        handler.removeCallbacks(fire)
        val min = CHOICES[choice]
        if (min == 0) {
            endsAt = 0L
            return
        }
        endsAt = SystemClock.elapsedRealtime() + min * 60_000L
        handler.postDelayed(fire, min * 60_000L)
    }

}

/**
 * Puts the TV to sleep, as the Power button does, through Xiaomi's TV service ("TvService", call 72,
 * postSystemSleepDelayed with a delay of 0 ms; the same call Xiaomi's own screensaver uses). Blocking:
 * call it off the main thread. False when the service is missing or refuses.
 */
object Power {
    /**
     * Puts the TV to sleep now, as the Power button does: Android's own lock action, which on this TV
     * sleeps the screen ("Going to sleep by an accessibility service request"; tested 14 Dec 2026).
     * Xiaomi's call ([sleep]) was accepted but did nothing here, so it is no longer used. Any thread.
     */
    fun sleepNow(service: AccessibilityService) {
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN)
        }
    }

    fun sleep(): Boolean {
        val binder = try {
            Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java)
                .invoke(null, "TvService") as android.os.IBinder?
        } catch (e: Throwable) {
            null
        } ?: return false
        val data = android.os.Parcel.obtain()
        val reply = android.os.Parcel.obtain()
        return try {
            data.writeInterfaceToken("mitv.internal.ITvService")
            data.writeLong(0L)
            binder.transact(72, data, reply, 0) && run { reply.readException(); true }
        } catch (e: Exception) {
            false
        } finally {
            reply.recycle()
            data.recycle()
        }
    }
}
