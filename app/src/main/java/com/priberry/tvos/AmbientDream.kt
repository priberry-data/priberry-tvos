package com.priberry.tvos

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.service.dreams.DreamService
import android.text.format.DateFormat
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.priberry.tvos.weather.Http
import com.priberry.tvos.weather.Weather
import com.priberry.tvos.weather.WeatherSource
import java.util.Date
import java.util.Random

/**
 * "Home clock", the screensaver, in three styles (chosen in Customise or on the phone):
 *  - Light: slow colour drifting over black ([LightView]), with the time in a corner that changes
 *    every few minutes.
 *  - Photos: the photos you sent from your phone ([PhotoStage]), the time low on the left.
 *  - Clock: just the time, the date and the weather on black, somewhere new each minute.
 * The weather comes from the home's saved forecast: the screensaver makes no network calls of its own.
 */
class AmbientDream : DreamService() {

    private lateinit var prefs: Prefs
    private lateinit var root: FrameLayout
    private var light: LightView? = null
    private var photos: PhotoStage? = null
    private var block: LinearLayout? = null
    private lateinit var clock: TextView
    private lateinit var date: TextView
    private lateinit var glyph: ImageView
    private lateinit var temp: TextView
    private var style = "light"
    private var corner = 0
    private var minutes = 0
    private val random = Random()

    private val tick = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = minute()
    }

    private fun dp(v: Float): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics).toInt()

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isInteractive = false
        isFullscreen = true
        isScreenBright = false
        prefs = Prefs(this)
        style = prefs.saver
        val pics = if (style == "photos") Photos.list(this) else emptyList()
        if (style == "photos" && pics.isEmpty()) style = "light" // nothing sent yet: the light instead

        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        when (style) {
            "light" -> light = LightView(this, Palette.forNow(prefs.palette)).also {
                root.addView(it, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            }
            "photos" -> {
                photos = PhotoStage(this, pics).also { root.addView(it, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)) }
                // A soft shade along the bottom, so the time reads over a bright photo.
                root.addView(View(this).apply {
                    background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0x8C000000.toInt(), 0x00000000))
                }, FrameLayout.LayoutParams(MATCH_PARENT, dp(220f), Gravity.BOTTOM))
            }
        }
        if (style == "clock" || prefs.saverClock) buildBlock()
        setContentView(root)
    }

    private fun buildBlock() {
        val regular = resources.getFont(R.font.open_runde_regular)
        val medium = resources.getFont(R.font.open_runde_medium)
        val big = style == "clock"
        val soft = if (big) 0x8CFFFFFF.toInt() else 0xC7FFFFFF.toInt()
        clock = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, if (big) 110f else 96f)
            setTextColor(if (big) 0xD9FFFFFF.toInt() else 0xF2FFFFFF.toInt())
            typeface = regular
            letterSpacing = -0.04f
            includeFontPadding = false
            if (!big) setShadowLayer(dp(18f).toFloat(), 0f, dp(2f).toFloat(), 0x59000000)
        }
        fun small() = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 21f)
            setTextColor(soft)
            typeface = medium
            includeFontPadding = false
            if (!big) setShadowLayer(dp(10f).toFloat(), 0f, dp(1f).toFloat(), 0x66000000)
        }
        date = small()
        temp = small()
        glyph = ImageView(this).apply { setColorFilter(soft) }
        val line = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(date)
            addView(glyph, LinearLayout.LayoutParams(dp(22f), dp(22f)).apply { leftMargin = dp(18f) })
            addView(temp, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { leftMargin = dp(7f) })
        }
        block = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(clock, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            addView(line, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(12f) })
        }
        root.addView(block, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
    }

    override fun onDreamingStarted() {
        super.onDreamingStarted()
        Screensaver.running = this
        corner = if (style == "photos") 0 else random.nextInt(CORNERS)
        update()
        block?.let { b ->
            b.alpha = 0f
            b.post {
                place()
                b.animate().alpha(1f).setStartDelay(600).setDuration(1400).setInterpolator(EASE).start()
            }
        }
        light?.start()
        photos?.start()
        registerReceiver(tick, IntentFilter(Intent.ACTION_TIME_TICK))
    }

    override fun onDreamingStopped() {
        super.onDreamingStopped()
        if (Screensaver.running === this) Screensaver.running = null
        try { unregisterReceiver(tick) } catch (e: IllegalArgumentException) { }
        light?.stop()
        photos?.stop()
    }

    private fun minute() {
        minutes++
        light?.setPalette(Palette.forNow(prefs.palette))
        val b = block ?: return
        when {
            style == "clock" -> relocate(b) // somewhere new every minute
            style == "light" && minutes % 4 == 0 -> { corner = (corner + 1) % CORNERS; relocate(b) }
            else -> update()
        }
    }

    private fun relocate(b: View) {
        b.animate().alpha(0f).setStartDelay(0).setDuration(1200).setInterpolator(EASE).withEndAction {
            update()
            b.post {
                place()
                b.animate().alpha(1f).setDuration(1600).setInterpolator(EASE).start()
            }
        }.start()
    }

    private fun update() {
        if (block == null) return
        val now = Date()
        val h24 = when (prefs.clock) { "24" -> true; "12" -> false; else -> DateFormat.is24HourFormat(this) }
        clock.text = DateFormat.format(if (h24) "HH:mm" else "h:mm", now)
        date.text = DateFormat.format("EEEE, d MMMM", now)
        val reading = if (!prefs.showWeather) null else WeatherSource(cacheDir, Http()).cached(prefs.lat, prefs.lon)
            ?.readingAt(Weather.hourKey(System.currentTimeMillis()))
        if (reading == null) {
            glyph.visibility = View.GONE
            temp.visibility = View.GONE
        } else {
            glyph.setImageResource(Weather.glyph(reading.icon))
            glyph.visibility = View.VISIBLE
            temp.visibility = View.VISIBLE
            temp.text = "${prefs.temp(reading.temp)}°"
        }
    }

    /** Light: one of four corners. Photos: low on the left. Clock: anywhere inside a safe margin. */
    private fun place() {
        val b = block ?: return
        val pw = root.width
        val ph = root.height
        val mx = dp(64f)
        val my = dp(52f)
        if (style == "clock") {
            val maxX = (pw - b.width - 2 * mx).coerceAtLeast(0)
            val maxY = (ph - b.height - 2 * my).coerceAtLeast(0)
            b.translationX = (mx + random.nextInt(maxX + 1)).toFloat()
            b.translationY = (my + random.nextInt(maxY + 1)).toFloat()
            return
        }
        // Corners in turn: 0 bottom left, 1 bottom right, 2 top right, 3 top left.
        val right = style == "light" && (corner == 1 || corner == 2)
        val bottom = style == "photos" || corner == 0 || corner == 1
        b.gravity = if (right) Gravity.END else Gravity.START
        b.translationX = if (right) (pw - b.width - mx).toFloat() else mx.toFloat()
        b.translationY = if (bottom) (ph - b.height - my).toFloat() else my.toFloat()
    }

    private companion object {
        const val CORNERS = 4
        val EASE = PathInterpolator(0.4f, 0f, 0.2f, 1f)
    }
}
