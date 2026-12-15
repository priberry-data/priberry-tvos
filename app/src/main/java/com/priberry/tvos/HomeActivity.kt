package com.priberry.tvos

import android.animation.LayoutTransition
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.SpannableString
import android.text.Spanned
import android.text.format.DateFormat
import android.text.style.RelativeSizeSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.ViewOutlineProvider
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.priberry.tvos.weather.Forecast
import com.priberry.tvos.weather.Http
import com.priberry.tvos.weather.Weather
import com.priberry.tvos.weather.WeatherSource
import java.io.IOException
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * The home screen: a greeting, a big clock and the date on the left, the weather on the right, the
 * TV's controls top right, and the chosen apps along the bottom. Everything a person can change lives
 * in [Prefs] (set here on the TV in Customise, or from a phone), and the screen redraws when it changes.
 * Laid out for 960 x 540 dp, which is what this TV's 1280 x 720 at 213 dpi gives.
 */
class HomeActivity : Activity() {

    /** An app on the row: our own cover art for the few we know, otherwise the app's banner or icon. */
    private class Tile(val packageName: String, val label: String, val coverRes: Int, val art: Drawable?, val isBanner: Boolean, val tint: Int)

    private class Known(val label: String, val tint: Int)

    private val handler = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val weatherSource by lazy { WeatherSource(cacheDir, Http()) }
    private lateinit var prefs: Prefs

    private lateinit var greeting: TextView
    private lateinit var clock: TextView
    private lateinit var date: TextView
    private lateinit var weatherIcon: ImageView
    private lateinit var weatherTemp: TextView
    private lateinit var weatherText: TextView
    private lateinit var weatherRange: TextView
    private lateinit var placeText: TextView
    private lateinit var row: LinearLayout
    private lateinit var emptyHint: TextView
    private lateinit var room: RoomLight
    private lateinit var welcome: FrameLayout
    private lateinit var welcomeBloom: View
    private lateinit var welcomeHello: TextView
    private lateinit var welcomeMark: View
    private lateinit var greetingRule: View
    private lateinit var welcomeLine: TextView
    private lateinit var sky: View
    private lateinit var skyHolder: FrameLayout
    private var light: LightView? = null
    private var wall: ImageView? = null
    private var wallAt = 0L
    private lateinit var weatherBox: View
    private lateinit var content: View
    private val tileViews = ArrayList<View>()
    private val pillViews = ArrayList<View>()
    private val tileCenters = ArrayList<FloatArray>()
    private val tileTints = ArrayList<Int>()
    private var lastDir = 0
    private var welcoming = false
    /** The screen went off: the next time the home is seen, it opens with the welcome. */
    private var asleep = false
    private var shownOnce = false

    private var screenW = 960f
    private var screenH = 540f
    private var skyTop = 0
    private var forecast: Forecast? = null
    private var weatherFor = ""
    private var rowFor = ""
    private var lookFor = ""
    private var resumed = false

    private lateinit var regular: Typeface
    private lateinit var medium: Typeface

    private val onPrefs: () -> Unit = { applyPrefs() }

    /** Every window session resets the animation speed; set ours again once the window is up. */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) Motion.fix()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        regular = resources.getFont(R.font.open_runde_regular)
        medium = resources.getFont(R.font.open_runde_medium)
        setContentView(build())
        Prefs.listen(onPrefs)
        ServerService.start(applicationContext)
        (tileViews.firstOrNull() ?: pillViews.lastOrNull())?.requestFocus()
        registerReceiver(screenReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        })
        if (prefs.welcome) {
            asleep = true // a cold start is a switch-on: greet
        } else {
            // Arrive, don't appear: the content rises a few points into place once, on a cold start.
            content.alpha = 0f
            content.translationY = dp(10f).toFloat()
            content.animate().alpha(1f).translationY(0f).setStartDelay(80).setDuration(700).setInterpolator(EASE).start()
        }
    }

    // ---- Layout --------------------------------------------------------------------------------

    private fun dp(v: Float): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics).toInt()

    private fun text(size: Float, color: Int, face: Typeface): TextView = TextView(this).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, size)
        setTextColor(color)
        typeface = face
        includeFontPadding = false
        maxLines = 1
    }

    private fun build(): View {
        val metrics = resources.displayMetrics
        screenW = metrics.widthPixels / metrics.density
        screenH = metrics.heightPixels / metrics.density

        val root = FrameLayout(this).apply { clipChildren = false; setBackgroundColor(Color.BLACK) }

        // The sky: a dark gradient whose top takes a hint of the time of day (see setSky).
        skyHolder = FrameLayout(this)
        root.addView(skyHolder, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        sky = View(this)
        skyHolder.addView(sky, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        // The room's light: the selected app's colour behind its tile, along the edges and in the corners.
        room = RoomLight(this)
        root.addView(room, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        val layer = FrameLayout(this).apply { clipChildren = false }
        content = layer
        root.addView(layer, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        // Left: greeting, clock, date. The clock is the one big thing on the screen.
        val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        greeting = text(22f, SECONDARY, medium).apply { isSingleLine = true }
        clock = text(140f, Color.WHITE, regular).apply { letterSpacing = -0.04f }
        date = text(24f, SECONDARY, medium)
        // Top line: the Priberry wordmark, a hairline, then the greeting.
        val topLine = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        topLine.addView(ImageView(this).apply {
            setImageResource(R.drawable.priberry_wordmark)
            contentDescription = getString(R.string.app_name)
            alpha = 0.92f
        }, LinearLayout.LayoutParams(dp(88f), dp(22f)))
        greetingRule = View(this).apply { setBackgroundColor(0x38FFFFFF) }
        topLine.addView(greetingRule, LinearLayout.LayoutParams(dp(1.5f), dp(20f)).apply { leftMargin = dp(16f); rightMargin = dp(16f) })
        topLine.addView(greeting)
        // Its own width: the column is as wide as the clock, and a narrow time (1:01) cut the name off.
        left.addView(topLine, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        left.addView(clock, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(14f) })
        left.addView(date, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(10f) })
        layer.addView(left, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.START).apply {
            leftMargin = dp(SIDE); topMargin = dp(46f)
        })

        // Right: the weather, level with the clock.
        val right = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.END }
        val nowRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        weatherIcon = ImageView(this).apply { setColorFilter(Color.WHITE); visibility = View.GONE }
        weatherTemp = text(76f, Color.WHITE, regular).apply { letterSpacing = -0.03f }
        nowRow.addView(weatherIcon, LinearLayout.LayoutParams(dp(54f), dp(54f)).apply { rightMargin = dp(14f) })
        nowRow.addView(weatherTemp)
        weatherText = text(22f, SECONDARY, medium)
        weatherRange = text(18f, TERTIARY, medium)
        placeText = text(18f, TERTIARY, medium)
        // Its own width: a vertical LinearLayout's default is MATCH_PARENT, which cut the temperature.
        right.addView(nowRow, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        right.addView(weatherText, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(8f) })
        right.addView(weatherRange, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(8f) })
        right.addView(placeText, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(4f) })
        weatherBox = right
        layer.addView(right, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
            rightMargin = dp(SIDE); topMargin = dp(112f)
        })

        // Top right: the TV's controls as quiet round buttons; the selected one opens to show its name.
        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            layoutTransition = LayoutTransition().apply {
                enableTransitionType(LayoutTransition.CHANGING)
                setDuration(MOTION)
                setInterpolator(LayoutTransition.CHANGING, EASE)
            }
        }
        listOf(
            Triple("Control", R.drawable.ph_toggle) { openPanel() },
            Triple("Inputs", R.drawable.ph_arrow_square_in) { openInputs() },
            Triple("Wi-Fi", R.drawable.ph_wifi_high) { openSettings(Settings.ACTION_WIFI_SETTINGS) },
            Triple("Settings", R.drawable.ph_gear_six) { openSettings(Settings.ACTION_SETTINGS) },
            Triple("All apps", R.drawable.ph_squares_four) { startActivity(Intent(this, AppsActivity::class.java)) },
            Triple("Customise", R.drawable.ph_sliders) { startActivity(Intent(this, CustomizeActivity::class.java)) },
        ).filter { (label, _, _) -> label != "Inputs" || packageManager.resolveActivity(Intent(INPUTS_ACTION), 0) != null }
            .forEachIndexed { i, (label, icon, action) ->
            val p = pill(label, icon, action)
            pillViews += p
            controls.addView(p, LinearLayout.LayoutParams(WRAP_CONTENT, dp(PILL_H)).apply {
                if (i > 0) leftMargin = dp(8f)
            })
        }
        layer.addView(controls, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
            rightMargin = dp(SIDE); topMargin = dp(36f)
        })

        // Bottom: the chosen apps.
        row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; clipChildren = false; clipToPadding = false }
        layer.addView(row, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = dp(BOTTOM)
        })
        emptyHint = text(18f, TERTIARY, medium).apply {
            this.text = "No apps here yet. Choose some in Customise, top right."
            visibility = View.GONE
        }
        layer.addView(emptyHint, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = dp(BOTTOM + 60f)
        })

        // The welcome, over everything: black, a bloom of light, and a hello.
        welcome = FrameLayout(this).apply { setBackgroundColor(Color.BLACK); visibility = View.GONE; isClickable = false }
        welcomeBloom = View(this)
        val bloom = dp(BLOOM)
        welcome.addView(welcomeBloom, FrameLayout.LayoutParams(bloom, bloom, Gravity.CENTER))
        val hello = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        welcomeHello = text(46f, Color.WHITE, medium).apply { letterSpacing = -0.02f; gravity = Gravity.CENTER }
        welcomeLine = text(20f, SECONDARY, medium).apply { gravity = Gravity.CENTER }
        // Full width, one line: set later, a wrapped-width hello was cut to its first word.
        welcomeHello.isSingleLine = true
        welcomeLine.isSingleLine = true
        welcomeMark = ImageView(this).apply { setImageResource(R.drawable.priberry_mark); contentDescription = getString(R.string.app_name) }
        hello.addView(welcomeMark, LinearLayout.LayoutParams(dp(66f), dp(60f)).apply { bottomMargin = dp(26f) })
        hello.addView(welcomeHello, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        hello.addView(welcomeLine, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(14f) })
        welcome.addView(hello, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER))
        root.addView(welcome, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        applyPrefs()
        return root
    }

    /** Draws everything that comes from the settings: name, clock style, place, and the row. */
    private fun applyPrefs() {
        val look = "${prefs.backdrop}|${prefs.palette}"
        if (look != lookFor) {
            lookFor = look
            skyTop = 0
            setBackdrop()
        }
        weatherBox.visibility = if (prefs.showWeather && prefs.place.isNotBlank()) View.VISIBLE else View.GONE
        greeting.visibility = if (prefs.showGreeting) View.VISIBLE else View.INVISIBLE
        greetingRule.visibility = greeting.visibility
        updateClock()
        showWeather(forecast)
        placeText.text = prefs.place
        val at = String.format(Locale.US, "%.4f,%.4f", prefs.lat, prefs.lon)
        if (at != weatherFor) {
            val first = weatherFor.isEmpty()
            weatherFor = at
            showWeather(null)
            if (!first) loadWeather()
        }
        applyEvening()
        val apps = prefs.apps.joinToString(",")
        if (apps != rowFor) {
            rowFor = apps
            buildRow()
        }
    }

    private fun loadTiles(): List<Tile> = prefs.apps.mapNotNull { pkg ->
        val info = try {
            packageManager.getApplicationInfo(pkg, 0)
        } catch (e: PackageManager.NameNotFoundException) {
            return@mapNotNull null
        }
        val known = KNOWN[pkg]
        val cover = Covers.of(pkg)
        if (known != null && cover != 0) return@mapNotNull Tile(pkg, known.label, cover, null, true, known.tint)
        val label = packageManager.getApplicationLabel(info).toString()
        val ri = launchIntent(pkg)?.let { packageManager.resolveActivity(it, 0) }
        val banner = (ri?.activityInfo?.loadBanner(packageManager) ?: info.loadBanner(packageManager))?.takeIf { Art.isWide(it) }
        val art = banner ?: info.loadIcon(packageManager)
        Tile(pkg, label, 0, art, banner != null, Art.vivid(Art.averageColor(art)))
    }

    /** Rebuilds the row and its glows. Tiles shrink to fit when there are more than four. */
    private fun buildRow() {
        val hadRowFocus = currentFocus == null || tileViews.contains(currentFocus)
        row.removeAllViews()
        tileViews.clear()
        tileCenters.clear()
        tileTints.clear()
        val tiles = loadTiles()
        emptyHint.visibility = if (tiles.isEmpty()) View.VISIBLE else View.GONE
        val n = tiles.size.coerceAtLeast(1)
        val tileW = minOf(TILE_W, (ROW_MAX - (n - 1) * GAP) / n)
        val tileH = tileW * 9f / 16f
        val rowW = tiles.size * tileW + (tiles.size - 1) * GAP
        val tileCenterY = screenH - BOTTOM - LABEL_SPACE - tileH / 2
        tiles.forEachIndexed { i, t ->
            val cx = (screenW - rowW) / 2 + tileW / 2 + i * (tileW + GAP)
            tileCenters += floatArrayOf(dp(cx).toFloat(), dp(tileCenterY).toFloat())
            tileTints += t.tint
            val v = tileView(t, i, tileW, tileH)
            tileViews += v
            row.addView(v, LinearLayout.LayoutParams(dp(tileW), WRAP_CONTENT).apply {
                if (i > 0) leftMargin = dp(GAP)
            })
        }
        if (hadRowFocus) (tileViews.firstOrNull() ?: pillViews.lastOrNull())?.requestFocus()
    }

    /**
     * One app: its artwork under a dark veil at rest. Selected, it lifts toward you at full brightness,
     * its name fades in beneath it, and its colour lights the room behind it.
     */
    private fun tileView(tile: Tile, index: Int, w: Float, h: Float): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            isFocusable = true
            isClickable = true
            clipChildren = false
        }
        // The veil (not the artwork's own transparency) does the dimming, so the light behind never
        // shows through a tile.
        val art = FrameLayout(this).apply {
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, dp(RADIUS).toFloat())
                }
            }
            clipToOutline = true
            // A hairline edge, so a black logo (Netflix) still has a shape on a black screen.
            foreground = GradientDrawable().apply {
                cornerRadius = dp(RADIUS).toFloat()
                setStroke(dp(1f), 0x24FFFFFF)
            }
            cameraDistance = 9000 * resources.displayMetrics.density
        }
        // Selected, the tile's rim catches the light: a fine line of its own colour, brighter.
        val rim = GradientDrawable().apply {
            cornerRadius = dp(RADIUS).toFloat()
            setStroke(dp(1.5f), Art.withAlpha(blendWhite(tile.tint, 0.45f), 0xE6))
        }
        val rest = art.foreground
        when {
            tile.coverRes != 0 -> art.addView(ImageView(this).apply {
                setImageResource(tile.coverRes)
                scaleType = ImageView.ScaleType.CENTER_CROP
            }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            tile.isBanner -> art.addView(ImageView(this).apply {
                setImageDrawable(tile.art)
                scaleType = ImageView.ScaleType.CENTER_CROP
            }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            else -> {
                // An app with only a phone-style icon: the icon on a deep wash of its own colour.
                art.background = GradientDrawable(
                    GradientDrawable.Orientation.TL_BR,
                    intArrayOf(Art.darken(tile.tint, 0.42f), Art.darken(tile.tint, 0.22f)),
                )
                val s = dp(h * 0.5f)
                art.addView(ImageView(this).apply { setImageDrawable(tile.art) }, FrameLayout.LayoutParams(s, s, Gravity.CENTER))
            }
        }
        val veil = View(this).apply { setBackgroundColor(Color.BLACK); alpha = VEIL }
        art.addView(veil, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        // A band of light that passes once across the tile as it's selected, like light catching glass.
        val band = dp(w * 0.55f)
        val sheen = View(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(0x00FFFFFF, 0x1FFFFFFF, 0x38FFFFFF, 0x1FFFFFFF, 0x00FFFFFF),
            )
            rotation = 18f
            translationX = -band * 1.4f
            visibility = View.INVISIBLE
        }
        art.addView(sheen, FrameLayout.LayoutParams(band, dp(h) * 2, Gravity.CENTER_VERTICAL))
        val label = text(17f, Color.WHITE, medium).apply {
            this.text = tile.label
            gravity = Gravity.CENTER
            alpha = 0f
            translationY = -dp(4f).toFloat()
        }
        box.addView(art, LinearLayout.LayoutParams(dp(w), dp(h)))
        box.addView(label, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(LABEL_GAP) })

        box.setOnFocusChangeListener { _, focused ->
            val s = if (focused) LIFT else 1f
            art.foreground = if (focused) rim else rest
            // Arriving, it leans a touch the way you moved, then settles flat: weight, not a jump.
            if (focused && lastDir != 0) art.rotationY = -TILT * lastDir
            // Apple's trail: the new tile comes up quicker than the old one goes down.
            art.animate().scaleX(s).scaleY(s).rotationY(0f).setDuration(if (focused) FOCUS_IN else FOCUS_OUT).setInterpolator(EASE).start()
            sheen.animate().cancel()
            if (focused) {
                sheen.translationX = -band * 1.4f
                sheen.visibility = View.VISIBLE
                sheen.animate().translationX(dp(w) + band * 0.4f).setStartDelay(MOTION / 3).setDuration(SHEEN_MS)
                    .setInterpolator(EASE).withEndAction { sheen.visibility = View.INVISIBLE }.start()
            } else sheen.visibility = View.INVISIBLE
            veil.animate().alpha(if (focused) 0f else VEIL).setDuration(MOTION).setInterpolator(EASE).start()
            label.animate().alpha(if (focused) 1f else 0f).translationY(if (focused) 0f else -dp(4f).toFloat())
                .setDuration(MOTION).setInterpolator(EASE).start()
            if (focused) tileCenters.getOrNull(index)?.let { room.focus(tileTints[index], it[0], it[1]) }
        }
        // Pressed, it gives a little under your thumb, then opens.
        box.setOnKeyListener { _, code, event ->
            if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                val s = when {
                    event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 -> PRESS
                    event.action == KeyEvent.ACTION_UP -> LIFT
                    else -> null
                }
                if (s != null) art.animate().scaleX(s).scaleY(s).setDuration(PRESS_MS).setInterpolator(EASE).start()
            }
            false
        }
        box.setOnClickListener { open(tile, art) }
        return box
    }

    /** A control: a glyph in a soft circle; selected, a white capsule that opens to show its name. */
    private fun pill(label: String, icon: Int, action: () -> Unit): View {
        val r = dp(PILL_H / 2).toFloat()
        val off = GradientDrawable().apply { cornerRadius = r; setColor(0x17FFFFFF) }
        val on = GradientDrawable().apply { cornerRadius = r; setColor(Color.WHITE) }
        val glyph = ImageView(this).apply { setImageResource(icon); setColorFilter(SECONDARY) }
        val word = text(15f, Color.BLACK, medium).apply { this.text = label; visibility = View.GONE }
        val pad = dp((PILL_H - 20f) / 2)
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(pad, 0, pad, 0)
            background = off
            isFocusable = true
            isClickable = true
            contentDescription = label
            addView(glyph, LinearLayout.LayoutParams(dp(20f), dp(20f)))
            addView(word, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { leftMargin = dp(8f) })
            setOnFocusChangeListener { _, focused ->
                if (focused) room.focus(ROOM_NEUTRAL, -1f, 0f)
                background = if (focused) on else off
                glyph.setColorFilter(if (focused) Color.BLACK else SECONDARY)
                word.visibility = if (focused) View.VISIBLE else View.GONE
                setPadding(pad, 0, if (focused) dp(16f) else pad, 0)
            }
            setOnKeyListener { v, code, event ->
                if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                    val s = when {
                        event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 -> 0.92f
                        event.action == KeyEvent.ACTION_UP -> 1f
                        else -> null
                    }
                    if (s != null) v.animate().scaleX(s).scaleY(s).setDuration(PRESS_MS).setInterpolator(EASE).start()
                }
                false
            }
            setOnClickListener { action() }
        }
    }

    /** The top of the sky follows the day: warm at dawn, cool by day, violet at dusk, near-black at night. */
    private fun setSky(hour: Int) {
        if (prefs.backdrop == "colour") {
            light?.setPalette(homePalette())
            return
        }
        if (photoBackdrop()) return
        val top = if (prefs.backdrop == "black") Color.BLACK else when (hour) {
            in 5..8 -> 0xFF1A1410.toInt()
            in 9..15 -> 0xFF0F141D.toInt()
            in 16..19 -> 0xFF181020.toInt()
            else -> 0xFF0A0B11.toInt()
        }
        if (top == skyTop) return
        skyTop = top
        sky.background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(top, 0xFF060608.toInt(), Color.BLACK))
    }

    /** The screensaver's colours, held still and turned well down so the clock and tiles stay clear. */
    private fun homePalette(): Palette {
        val p = Palette.forNow(prefs.palette)
        return Palette(p.key, p.label, p.base, p.lights, p.level * 0.62f)
    }

    /** "Your photos" with at least one photo; with none, the home falls back to the sky. */
    private fun photoBackdrop() = prefs.backdrop == "photo" && Photos.count(this) > 0

    private fun setBackdrop() {
        if (!photoBackdrop()) {
            wall?.let { skyHolder.removeView(it) }
            wall = null
        }
        if (photoBackdrop()) {
            light?.let { skyHolder.removeView(it) }
            light = null
            skyTop = 0
            sky.background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0x8C000000.toInt(), 0x40000000, 0xD9000000.toInt()))
            showWall()
            return
        }
        if (prefs.backdrop == "colour") {
            if (light == null) {
                light = LightView(this, homePalette(), still = true).also {
                    skyHolder.addView(it, 0, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
                }
            } else light?.setPalette(homePalette())
            sky.background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0x00000000, 0x33000000, 0xB3000000.toInt()))
        } else {
            light?.let { skyHolder.removeView(it) }
            light = null
        }
        setSky(Calendar.getInstance().get(Calendar.HOUR_OF_DAY))
    }

    /** One of your photos, still and darkened, behind the home. One bitmap, screen-sized at most. */
    private fun showWall() {
        val files = Photos.list(this)
        if (files.isEmpty()) return
        wallAt = System.currentTimeMillis()
        val file = files.random()
        val w = resources.displayMetrics.widthPixels
        val h = resources.displayMetrics.heightPixels
        Thread({
            val b = try {
                val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeFile(file.path, o)
                var s = 1
                while (o.outWidth / (s * 2) >= w && o.outHeight / (s * 2) >= h) s *= 2
                android.graphics.BitmapFactory.decodeFile(file.path, android.graphics.BitmapFactory.Options().apply {
                    inSampleSize = s
                    inPreferredConfig = android.graphics.Bitmap.Config.RGB_565
                })
            } catch (e: Throwable) { null } ?: return@Thread
            handler.post {
                if (isDestroyed || !photoBackdrop()) return@post
                val v = wall ?: ImageView(this).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    colorFilter = android.graphics.ColorMatrixColorFilter(android.graphics.ColorMatrix().apply { setScale(0.7f, 0.7f, 0.7f, 1f) })
                }.also {
                    wall = it
                    skyHolder.addView(it, 0, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
                }
                v.alpha = 0f
                v.setImageBitmap(b)
                v.animate().alpha(1f).setDuration(2 * 700).setInterpolator(EASE).start()
            }
        }, "wall").start()
    }

    // ---- TV controls ---------------------------------------------------------------------------

    private fun openSettings(action: String) {
        try {
            startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, "Settings isn't available", Toast.LENGTH_SHORT).show()
        }
    }

    /** The HDMI / AV picker lives in PatchWall (com.mitv.tvhome.atv), which stays installed for it. */
    private fun openInputs() {
        try {
            startActivity(Intent(INPUTS_ACTION).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, "The input picker isn't available", Toast.LENGTH_SHORT).show()
        } catch (e: SecurityException) {
            Toast.makeText(this, "The input picker isn't available", Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * The TV's screen-mirroring receiver (Miracast), for Windows laptops and Android phones. Xiaomi's
     * receiver takes the TV off the home Wi-Fi while it's open (it receives over Wi-Fi Direct), so say
     * so first: apps and the phone page go offline until Home is pressed.
     */
    private fun openMirror() {
        if (!Mirror.available(this)) {
            Toast.makeText(this, "This TV has no screen-mirroring receiver", Toast.LENGTH_SHORT).show()
            return
        }
        android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Mirror a laptop or phone")
            .setMessage(
                "While the TV waits for a screen, it leaves your Wi-Fi: apps and the phone page go offline. " +
                    "Press Home on the remote to stop and reconnect.\n\n" +
                    "Casting from YouTube, Netflix or an Android phone's Cast button doesn't need this.",
            )
            .setPositiveButton("Start mirroring") { _, _ -> Mirror.open(this) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ---- Apps ----------------------------------------------------------------------------------

    private fun launchIntent(pkg: String): Intent? =
        packageManager.getLeanbackLaunchIntentForPackage(pkg) ?: packageManager.getLaunchIntentForPackage(pkg)

    private fun open(tile: Tile, from: View? = null) {
        val intent = launchIntent(tile.packageName)
        if (intent == null) {
            Toast.makeText(this, "${tile.label} isn't installed", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            // The app grows out of its tile to fill the screen.
            val zoom = from?.let { android.app.ActivityOptions.makeScaleUpAnimation(it, 0, 0, it.width, it.height).toBundle() }
            startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), zoom)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, "Couldn't open ${tile.label}", Toast.LENGTH_SHORT).show()
        } catch (e: SecurityException) {
            Toast.makeText(this, "Couldn't open ${tile.label}", Toast.LENGTH_SHORT).show()
        }
    }

    // ---- Clock ---------------------------------------------------------------------------------

    private val timeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            updateClock()
            showWeather(forecast)
        }
    }

    private fun use24h(): Boolean = when (prefs.clock) {
        "24" -> true
        "12" -> false
        else -> DateFormat.is24HourFormat(this)
    }

    private fun updateClock() {
        val now = Date()
        val cal = Calendar.getInstance().apply { time = now }
        val hour = cal.get(Calendar.HOUR_OF_DAY)
        val part = when (hour) {
            in 5..11 -> "morning"
            in 12..16 -> "afternoon"
            else -> "evening"
        }
        val name = prefs.name
        greeting.text = if (name.isBlank()) "Good $part" else "Good $part, $name"
        setSky(hour)
        applyEvening()
        if (use24h()) {
            clock.text = DateFormat.format("HH:mm", now)
        } else {
            val t = DateFormat.format("h:mm", now).toString()
            val ampm = if (hour < 12) " am" else " pm"
            clock.text = SpannableString(t + ampm).apply {
                setSpan(RelativeSizeSpan(0.26f), t.length, t.length + ampm.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        date.text = DateFormat.format("EEEE, d MMMM", now)
    }

    // ---- Weather -------------------------------------------------------------------------------

    private fun showWeather(f: Forecast?) {
        forecast = f
        val reading = f?.readingAt(Weather.hourKey(System.currentTimeMillis()))
        if (reading == null) {
            weatherIcon.visibility = View.GONE
            weatherTemp.text = "--°"
            weatherText.text = if (f == null) "Weather loading" else "Weather unavailable"
            weatherRange.text = ""
            return
        }
        weatherIcon.setImageResource(Weather.glyph(reading.icon))
        weatherIcon.visibility = View.VISIBLE
        weatherTemp.text = "${prefs.temp(reading.temp)}°"
        weatherText.text = reading.text
        weatherRange.text = String.format(Locale.US, "H %d°   L %d°", prefs.temp(reading.high), prefs.temp(reading.low))
    }

    private val refreshWeather = Runnable { loadWeather() }

    private fun loadWeather() {
        handler.removeCallbacks(refreshWeather)
        if (prefs.place.isBlank()) return
        val lat = prefs.lat
        val lon = prefs.lon
        val at = weatherFor
        io.execute {
            val cached = weatherSource.cached(lat, lon)
            if (cached != null) handler.post { if (forecast == null && at == weatherFor) showWeather(cached) }
            val fresh = if (weatherSource.age(lat, lon, System.currentTimeMillis()) < Weather.EVERY_MS && cached != null) {
                cached
            } else try {
                weatherSource.fetch(lat, lon)
            } catch (e: IOException) {
                null
            }
            handler.post {
                if (at != weatherFor) return@post // the place changed while this one was loading
                if (fresh != null) showWeather(fresh) else if (forecast == null) showWeather(cached)
                // Next look: on time when it worked, sooner when it didn't.
                if (resumed) handler.postDelayed(refreshWeather, if (fresh != null) Weather.EVERY_MS else RETRY_MS)
            }
        }
    }

    // ---- Lifecycle -----------------------------------------------------------------------------

    override fun onResume() {
        super.onResume()
        resumed = true
        applyPrefs()
        // A new TV (public edition): open Customise once, for a name, a town and the apps.
        if (BuildConfig.PUBLIC && !prefs.firstRunDone) {
            prefs.firstRunDone = true
            startActivity(Intent(this, CustomizeActivity::class.java))
        }
        // Photo wallpaper: a different photo after half an hour away.
        if (photoBackdrop() && System.currentTimeMillis() - wallAt > 30 * 60_000L) showWall()
        registerReceiver(timeReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        })
        loadWeather()
        if (currentFocus == null) (tileViews.firstOrNull() ?: pillViews.lastOrNull())?.requestFocus()
        val awake = (getSystemService(Context.POWER_SERVICE) as android.os.PowerManager).isInteractive
        when {
            asleep && prefs.welcome && awake -> playWelcome()
            asleep && prefs.welcome -> Unit // screen still dark: the screen-on broadcast starts it
            shownOnce && !welcoming -> comeBack()
            else -> room.breathe(true)
        }
        shownOnce = true
    }

    override fun onPause() {
        super.onPause()
        resumed = false
        handler.removeCallbacks(refreshWeather)
        room.breathe(false)
        if (welcoming) finishWelcome()
        try {
            unregisterReceiver(timeReceiver)
        } catch (e: IllegalArgumentException) {
            // Not registered.
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        Prefs.unlisten(onPrefs)
        try {
            unregisterReceiver(screenReceiver)
        } catch (e: IllegalArgumentException) {
        }
        io.shutdownNow()
    }

    /** Home pressed while the home is up: focus back to the first tile. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        (tileViews.firstOrNull() ?: pillViews.lastOrNull())?.requestFocus()
    }

    private fun centerX(v: View): Int {
        val loc = IntArray(2)
        v.getLocationOnScreen(loc)
        return loc[0] + v.width / 2
    }

    private fun nearest(from: View, to: List<View>): View? {
        val x = centerX(from)
        return to.minByOrNull { Math.abs(centerX(it) - x) }
    }

    /**
     * The remote's arrows, moved by hand over two rows (buttons on top, apps below) instead of by
     * Android's nearest-view search: Left and Right stay in a row, Up and Down go to the nearest item in
     * the other row, and a press with nothing selected selects the first app.
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        // Any key ends the welcome at once, and still does what it does: nobody waits for an animation.
        if (welcoming && event.action == KeyEvent.ACTION_DOWN) finishWelcome()
        if (event.action == KeyEvent.ACTION_DOWN) lastDir = when (code) {
            KeyEvent.KEYCODE_DPAD_RIGHT -> 1
            KeyEvent.KEYCODE_DPAD_LEFT -> -1
            else -> 0
        }
        val arrow = code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT ||
            code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN
        if (!arrow) return super.dispatchKeyEvent(event)
        if (event.action != KeyEvent.ACTION_DOWN) return true
        val focused = currentFocus
        val inTiles = tileViews.indexOf(focused)
        val inPills = pillViews.indexOf(focused)
        val target: View? = when {
            focused == null || (inTiles < 0 && inPills < 0) -> tileViews.firstOrNull() ?: pillViews.lastOrNull()
            inTiles >= 0 -> when (code) {
                KeyEvent.KEYCODE_DPAD_LEFT -> tileViews.getOrNull(inTiles - 1)
                KeyEvent.KEYCODE_DPAD_RIGHT -> tileViews.getOrNull(inTiles + 1)
                KeyEvent.KEYCODE_DPAD_UP -> nearest(focused, pillViews)
                else -> null
            }
            else -> when (code) {
                KeyEvent.KEYCODE_DPAD_LEFT -> pillViews.getOrNull(inPills - 1)
                KeyEvent.KEYCODE_DPAD_RIGHT -> pillViews.getOrNull(inPills + 1)
                KeyEvent.KEYCODE_DPAD_DOWN -> if (tileViews.isEmpty()) null else nearest(focused, tileViews)
                else -> null
            }
        }
        target?.requestFocus()
        return true
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK) return true
        if (keyCode == KeyEvent.KEYCODE_SETTINGS) {
            openSettings(Settings.ACTION_SETTINGS)
            return true
        }
        // The remote's menu (three lines) key opens the control panel, on letting go (see onKeyUp).
        if (keyCode == KeyEvent.KEYCODE_MENU) return true
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            openPanel()
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    // ---- Evening -------------------------------------------------------------------------------

    private var eveningShown: Boolean? = null

    /**
     * Evening mode: from 10 pm to 6 am the room light drops to 60% and leans amber, and the clock and
     * weather soften from white to a warm off-white, so the screen sits quietly in a dark room.
     */
    private fun applyEvening() {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val night = prefs.evening && (hour >= 22 || hour < 6)
        val base = when (prefs.lighting) {
            "off" -> 0f
            "soft" -> 0.5f
            else -> 1f
        }
        room.level = if (night) base * 0.8f else base
        room.warmth = if (night) 1f else 0f
        if (eveningShown == night) return
        eveningShown = night
        val main = if (night) NIGHT_WHITE else Color.WHITE
        clock.setTextColor(main)
        weatherTemp.setTextColor(main)
        weatherIcon.setColorFilter(main)
    }

    // ---- Welcome -------------------------------------------------------------------------------

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    if (!prefs.welcome) return
                    // Dark now, so waking shows black and then the welcome, never a flash of the old screen.
                    asleep = true
                    if (welcoming) finishWelcome()
                    welcome.animate().cancel()
                    welcome.alpha = 1f
                    welcome.visibility = View.VISIBLE
                    welcomeHello.alpha = 0f
                    welcomeLine.alpha = 0f
                    welcomeBloom.alpha = 0f
                    content.alpha = 0f
                    room.alpha = 0f
                }
                Intent.ACTION_SCREEN_ON -> if (resumed && asleep && prefs.welcome) playWelcome()
            }
        }
    }

    /**
     * Switched on or woken: the screen is black, a soft light blooms in the middle, a hello rises into
     * it, then it parts like a curtain: the hello fades, the clock and weather settle into place, the
     * apps come up one after another, and last the room's lights come on. About three seconds; any key
     * skips to the end. Times are real milliseconds (holds use postDelayed; animator durations doubled).
     */
    private fun playWelcome() {
        asleep = false
        welcoming = true
        handler.removeCallbacks(welcomeSteps)
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val part = when (hour) {
            in 5..11 -> "morning"
            in 12..16 -> "afternoon"
            else -> "evening"
        }
        val name = prefs.name
        welcomeHello.text = if (name.isBlank()) "Good $part" else "Good $part, $name"
        val reading = forecast?.readingAt(Weather.hourKey(System.currentTimeMillis()))
        val day = DateFormat.format("EEEE, d MMMM", Date()).toString()
        welcomeLine.text = if (reading != null && prefs.showWeather) "$day  ·  ${prefs.temp(reading.temp)}°  ${reading.text}" else day
        val tint = tileTints.getOrNull(tileViews.indexOf(currentFocus)) ?: tileTints.firstOrNull() ?: ROOM_NEUTRAL
        welcomeBloom.background = GradientDrawable().apply {
            gradientType = GradientDrawable.RADIAL_GRADIENT
            colors = intArrayOf(Art.withAlpha(blendWhite(tint, 0.2f), 0x66), Art.withAlpha(tint, 0x22), Art.withAlpha(tint, 0))
            gradientRadius = dp(BLOOM / 2).toFloat()
        }

        welcome.animate().cancel()
        welcome.visibility = View.VISIBLE
        welcome.alpha = 1f
        welcomeBloom.alpha = 0f
        welcomeBloom.scaleX = 0.45f; welcomeBloom.scaleY = 0.45f
        welcomeMark.alpha = 0f; welcomeMark.scaleX = 0.86f; welcomeMark.scaleY = 0.86f
        welcomeHello.alpha = 0f; welcomeHello.translationY = dp(14f).toFloat(); welcomeHello.scaleX = 1f; welcomeHello.scaleY = 1f
        welcomeLine.alpha = 0f; welcomeLine.translationY = dp(10f).toFloat()
        content.animate().cancel()
        content.alpha = 0f
        content.scaleX = 1.04f; content.scaleY = 1.04f; content.translationY = 0f
        room.breathe(false)
        room.animate().cancel()
        room.alpha = 0f
        tileViews.forEach { it.alpha = 0f; it.translationY = dp(26f).toFloat() }

        welcomeBloom.animate().alpha(1f).scaleX(1f).scaleY(1f).setStartDelay(0).setDuration(2 * 1500).setInterpolator(EASE).start()
        welcomeMark.animate().alpha(1f).scaleX(1f).scaleY(1f).setStartDelay(2 * 100).setDuration(2 * 1000).setInterpolator(EASE).start()
        welcomeHello.animate().alpha(1f).translationY(0f).setStartDelay(2 * 550).setDuration(2 * 900).setInterpolator(EASE).start()
        welcomeLine.animate().alpha(1f).translationY(0f).setStartDelay(2 * 850).setDuration(2 * 900).setInterpolator(EASE).start()
        handler.postDelayed(welcomeSteps, HELLO_HOLD)
    }

    /** The curtain: hello out, home in, apps up one by one, lights on. */
    private val welcomeSteps = Runnable {
        if (!welcoming) return@Runnable
        welcomeMark.animate().alpha(0f).scaleX(0.94f).scaleY(0.94f).setStartDelay(0).setDuration(2 * 500).setInterpolator(EASE).start()
        welcomeHello.animate().alpha(0f).scaleX(0.97f).scaleY(0.97f).setStartDelay(0).setDuration(2 * 500).setInterpolator(EASE).start()
        welcomeLine.animate().alpha(0f).setStartDelay(0).setDuration(2 * 400).setInterpolator(EASE).start()
        welcome.animate().alpha(0f).setStartDelay(2 * 250).setDuration(2 * 900).setInterpolator(EASE)
            .withEndAction { welcome.visibility = View.GONE }.start()
        content.animate().alpha(1f).scaleX(1f).scaleY(1f).setStartDelay(2 * 250).setDuration(2 * 1100).setInterpolator(EASE).start()
        tileViews.forEachIndexed { i, v ->
            v.animate().alpha(1f).translationY(0f).setStartDelay(2 * (550L + i * 90L)).setDuration(2 * 800).setInterpolator(EASE).start()
        }
        room.rise(2 * (700L + tileViews.size * 90L), 2 * 1400)
        handler.postDelayed({ if (welcoming) welcoming = false }, 2600)
    }

    /** Ends the welcome now, everything where it belongs. */
    private fun finishWelcome() {
        handler.removeCallbacks(welcomeSteps)
        welcoming = false
        asleep = false
        listOf(welcome, welcomeBloom, welcomeMark, welcomeHello, welcomeLine, content, room).forEach { it.animate().cancel() }
        tileViews.forEach { it.animate().cancel(); it.alpha = 1f; it.translationY = 0f }
        welcome.visibility = View.GONE
        content.alpha = 1f; content.scaleX = 1f; content.scaleY = 1f
        room.alpha = 1f
        if (resumed) room.breathe(true)
    }

    /** Back from an app: the home eases forward instead of snapping in. */
    private fun comeBack() {
        content.animate().cancel()
        content.alpha = 0.35f
        content.scaleX = 0.97f; content.scaleY = 0.97f
        content.animate().alpha(1f).scaleX(1f).scaleY(1f).setStartDelay(0).setDuration(2 * 450).setInterpolator(EASE).start()
        room.alpha = 0.4f
        room.animate().alpha(1f).setDuration(2 * 700).setInterpolator(EASE).withEndAction { room.breathe(true) }.start()
    }

    private fun blendWhite(c: Int, f: Float): Int = Color.rgb(
        (Color.red(c) + (255 - Color.red(c)) * f).toInt(),
        (Color.green(c) + (255 - Color.green(c)) * f).toInt(),
        (Color.blue(c) + (255 - Color.blue(c)) * f).toInt(),
    )

    /**
     * The control panel (brightness, volume, sleep timer, settings). It draws over every app through the
     * key service; if that has been turned off, the Accessibility page says where to turn it back on.
     */
    private fun openPanel() {
        val k = KeyService.instance
        if (k != null) {
            k.togglePanel()
            return
        }
        Toast.makeText(this, "Turn on \"Home control panel\" in Accessibility to use the control panel", Toast.LENGTH_LONG).show()
        openSettings(Settings.ACTION_ACCESSIBILITY_SETTINGS)
    }

    @Deprecated("Back on the home screen goes nowhere.")
    override fun onBackPressed() {
        // Stay.
    }

    private companion object {
        const val SIDE = 56f
        const val TILE_W = 194f
        const val ROW_MAX = 848f
        const val GAP = 24f
        const val RADIUS = 14f
        const val BOTTOM = 34f
        const val LABEL_GAP = 16f
        const val LABEL_SPACE = 36f
        const val PILL_H = 40f
        const val LIFT = 1.13f
        const val PRESS = 1.045f
        const val PRESS_MS = 160L
        const val SHEEN_MS = 1300L
        const val VEIL = 0.24f
        const val TILT = 3f
        const val BLOOM = 620f
        const val HELLO_HOLD = 2000L
        const val FOCUS_IN = 300L
        const val FOCUS_OUT = 520L
        val ROOM_NEUTRAL = 0xFF7088C0.toInt()
        val NIGHT_WHITE = 0xFFE8DED2.toInt()
        // Durations are doubled for this TV's 0.5x animation setting: 360 ms plays as 180 ms.
        const val MOTION = 360L
        const val RETRY_MS = 5 * 60 * 1000L
        const val INPUTS_ACTION = "com.mitv.tvhome.atv.app.tv.INPUTSOURCE_POPUP"
        val EASE = PathInterpolator(0.2f, 0f, 0f, 1f)
        val SECONDARY = 0xB3FFFFFF.toInt()
        val TERTIARY = 0x80FFFFFF.toInt()

        val KNOWN = mapOf(
            "com.google.android.youtube.tv" to Known("YouTube", 0xFFFF1E1E.toInt()),
            "com.netflix.ninja" to Known("Netflix", 0xFFC8101A.toInt()),
            "com.amazon.amazonvideo.livingroom" to Known("Prime Video", 0xFF1A98FF.toInt()),
            "in.startv.hotstar" to Known("JioHotstar", 0xFF7B3FF2.toInt()),
        )
    }
}
