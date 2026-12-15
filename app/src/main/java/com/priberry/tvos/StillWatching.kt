package com.priberry.tvos

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.PathInterpolator
import android.widget.LinearLayout
import android.widget.TextView

/**
 * "Still watching?" When nobody has pressed a button for a while (Customise > Turn off when idle,
 * 3 hours to begin with), a quiet card rises at the bottom of the screen: the TV turns off in a minute.
 * Any button keeps it on; that press only dismisses the card, so it never pauses or changes what's
 * playing. Unanswered, the TV goes to sleep as the Power button would. Like Apple TV's "Sleep After".
 *
 * It lives in the key service because only that sees every press on the remote, in every app. Presses
 * on the phone page's buttons count too (see [poke]).
 */
class StillWatching(private val service: AccessibilityService) {

    private val handler = Handler(Looper.getMainLooper())
    private val wm = service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val power = service.getSystemService(Context.POWER_SERVICE) as PowerManager
    @Volatile private var lastActivity = SystemClock.elapsedRealtime()
    @Volatile private var card: View? = null
    private var count: TextView? = null
    private var endsAt = 0L
    /** The key that dismissed the card: its letting-go is swallowed too. */
    private var swallowUp = -1

    private val screen = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            // A fresh start every time the screen comes on or goes off.
            activity()
            hide()
        }
    }

    private val check = object : Runnable {
        override fun run() {
            val limit = Prefs(service).autoOff * 60_000L
            if (card == null && limit > 0 && power.isInteractive &&
                SystemClock.elapsedRealtime() - lastActivity >= limit
            ) show()
            handler.postDelayed(this, CHECK_MS)
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            val left = ((endsAt - SystemClock.elapsedRealtime() + 999) / 1000).toInt()
            if (left <= 0) {
                hide()
                activity()
                Power.sleepNow(service)
                return
            }
            count?.text = "The TV will turn off in $left second${if (left == 1) "" else "s"}."
            handler.postDelayed(this, 1000)
        }
    }

    fun start() {
        service.registerReceiver(screen, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        })
        handler.postDelayed(check, CHECK_MS)
    }

    fun stop() {
        handler.removeCallbacksAndMessages(null)
        try {
            service.unregisterReceiver(screen)
        } catch (e: IllegalArgumentException) {
        }
        hide()
    }

    /** Someone is here. */
    fun activity() {
        lastActivity = SystemClock.elapsedRealtime()
    }

    /** Every key from the remote passes here first. True: this key only answered the card, swallow it. */
    fun onKey(event: KeyEvent): Boolean {
        activity()
        if (event.action == KeyEvent.ACTION_UP && event.keyCode == swallowUp) {
            swallowUp = -1
            return true
        }
        if (card != null && event.action == KeyEvent.ACTION_DOWN) {
            swallowUp = event.keyCode
            hide()
            return true
        }
        return false
    }

    /** From the phone page: a press there counts, and answers the card. */
    fun poke() = handler.post {
        activity()
        hide()
    }

    private fun dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, service.resources.displayMetrics).toInt()

    private fun show() {
        if (card != null) return
        val medium = service.resources.getFont(R.font.open_runde_medium)
        val regular = service.resources.getFont(R.font.open_runde_regular)
        val box = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(32f), dp(22f), dp(32f), dp(22f))
            background = GradientDrawable().apply {
                cornerRadius = dp(24f).toFloat()
                setColor(0xFA141418.toInt())
                setStroke(dp(1f), 0x1AFFFFFF)
            }
        }
        val head = TextView(service).apply {
            text = "Still watching?"
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 24f)
            setTextColor(Color.WHITE)
            typeface = medium
            includeFontPadding = false
            gravity = Gravity.CENTER
        }
        val line = TextView(service).apply {
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16f)
            setTextColor(0xB3FFFFFF.toInt())
            typeface = regular
            includeFontPadding = false
        }
        val hint = TextView(service).apply {
            text = "Press any button to keep watching."
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16f)
            setTextColor(0xB3FFFFFF.toInt())
            typeface = regular
            includeFontPadding = false
        }
        box.addView(head, LinearLayout.LayoutParams(-1, -2))
        box.addView(line, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10f) })
        box.addView(hint, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4f) })
        // A fixed width, so the countdown changing never reflows the card.
        val lp = WindowManager.LayoutParams(
            dp(420f), WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(40f)
            title = "Still watching"
        }
        try {
            wm.addView(box, lp)
        } catch (e: Exception) {
            return
        }
        card = box
        count = line
        endsAt = SystemClock.elapsedRealtime() + WARN_MS
        // Rises a little and fades in (durations doubled for this TV's 0.5x animation setting).
        box.alpha = 0f
        box.translationY = dp(24f).toFloat()
        box.animate().alpha(1f).translationY(0f).setDuration(900).setInterpolator(EASE).start()
        tick.run()
    }

    private fun hide() {
        handler.removeCallbacks(tick)
        val c = card ?: return
        card = null
        count = null
        c.animate().cancel()
        try {
            wm.removeView(c)
        } catch (e: Exception) {
        }
    }

    companion object {
        private const val CHECK_MS = 30_000L
        private const val WARN_MS = 60_000L
        private val EASE = PathInterpolator(0.2f, 0f, 0f, 1f)

        /** A button on the phone page was pressed. */
        fun poke() {
            KeyService.instance?.still?.poke()
        }

        /** True while the "Still watching?" card is on screen. */
        fun showing() = KeyService.instance?.still?.card != null
    }
}
