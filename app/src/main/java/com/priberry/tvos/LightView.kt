package com.priberry.tvos

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.View
import java.util.Random

/**
 * Slow light: four soft colours drifting over a near-black base, like light through frosted glass.
 *
 * Each frame is worked out small (112 x 63) on its own thread and the GPU scales it up with
 * filtering, which is what makes it soft; a fine static grain on top hides the banding a dark gradient
 * shows on an 8-bit panel. Motion comes from the clock, not from animators, so it runs at the same speed
 * whatever the TV's animation setting. About 30 frames a second; nothing is allocated per frame.
 *
 * [still] draws one frame and stops: the home's "colour" backdrop.
 */
class LightView(context: Context, palette: Palette, private val still: Boolean = false) : View(context) {

    private val w = 112
    private val h = 63
    private val work = IntArray(w * h)
    private val frame = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val grain = Paint()
    private val dst = Rect()
    private val seed = Random().nextInt(10_000).toDouble()
    private val t0 = SystemClock.uptimeMillis()
    @Volatile private var running = false

    // The colours now and where they're heading (a palette change fades over ~20 s, never jumps).
    private val cur = FloatArray(15)
    private val target = FloatArray(15)
    @Volatile private var level = 1f
    @Volatile private var targetLevel = 1f
    private val cx = DoubleArray(4)
    private val cy = DoubleArray(4)
    private val inv = FloatArray(4)

    private val main = Handler(Looper.getMainLooper())
    private var thread: HandlerThread? = null
    private var worker: Handler? = null

    /** Worked out off the main thread, then handed over; the next frame waits until this one is shown. */
    private val renderFrame = object : Runnable {
        override fun run() {
            val started = SystemClock.uptimeMillis()
            render(seed + (started - t0) / 1000.0)
            main.post {
                frame.setPixels(work, 0, w, 0, 0, w, h)
                invalidate()
                if (running) worker?.postDelayed(this, (FRAME_MS - (SystemClock.uptimeMillis() - started)).coerceAtLeast(4))
            }
        }
    }

    init {
        load(palette, target)
        System.arraycopy(target, 0, cur, 0, cur.size)
        level = palette.level
        targetLevel = palette.level
        val noise = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        val r = Random(7)
        for (y in 0 until 96) for (x in 0 until 96) {
            val v = if (r.nextBoolean()) 255 else 0
            noise.setPixel(x, y, Color.argb(r.nextInt(8), v, v, v))
        }
        grain.shader = BitmapShader(noise, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
        if (still) {
            render(seed)
            frame.setPixels(work, 0, w, 0, 0, w, h)
        }
    }

    private fun load(p: Palette, into: FloatArray) {
        val all = intArrayOf(p.base) + p.lights
        synchronized(into) {
            for (i in 0 until 5) {
                into[i * 3] = Color.red(all[i]) / 255f
                into[i * 3 + 1] = Color.green(all[i]) / 255f
                into[i * 3 + 2] = Color.blue(all[i]) / 255f
            }
        }
    }

    fun setPalette(p: Palette) {
        load(p, target)
        targetLevel = p.level
        if (still) {
            System.arraycopy(target, 0, cur, 0, cur.size)
            level = targetLevel
            render(seed)
            frame.setPixels(work, 0, w, 0, 0, w, h)
            invalidate()
        }
    }

    fun start() {
        if (still || running) return
        running = true
        thread = HandlerThread("light").apply { start() }
        worker = Handler(thread!!.looper).also { it.post(renderFrame) }
    }

    fun stop() {
        running = false
        worker?.removeCallbacksAndMessages(null)
        thread?.quitSafely()
        thread = null
        worker = null
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        stop()
    }

    override fun onDraw(canvas: Canvas) {
        dst.set(0, 0, width, height)
        canvas.drawBitmap(frame, null, dst, paint)
        canvas.drawRect(dst, grain)
    }

    private fun render(t: Double) {
        synchronized(target) {
            for (i in cur.indices) cur[i] += (target[i] - cur[i]) * 0.01f
        }
        level += (targetLevel - level) * 0.01f

        val aspect = w.toDouble() / h
        for (i in 0 until 4) {
            cx[i] = aspect * (0.5 + 0.44 * Math.sin(t * TAU / PX[i] + i * 1.7))
            cy[i] = 0.5 + 0.42 * Math.sin(t * TAU / PY[i] + i * 2.3)
            val r = RAD[i] * (1.0 + 0.16 * Math.sin(t * TAU / (41.0 + 7 * i) + i))
            inv[i] = (1.0 / (r * r)).toFloat()
        }
        val br = cur[0]; val bg = cur[1]; val bb = cur[2]
        val gain = 0.8f * level
        var k = 0
        for (y in 0 until h) {
            val py = (y + 0.5f) / h
            val vy = (py - 0.5f) * (py - 0.5f)
            for (x in 0 until w) {
                val px = (x + 0.5f) / h
                var r = br; var g = bg; var b = bb
                for (i in 0 until 4) {
                    val dx = px - cx[i].toFloat()
                    val dy = py - cy[i].toFloat()
                    val e = falloff((dx * dx + dy * dy) * inv[i]) * gain
                    val o = 3 + i * 3
                    r += cur[o] * e; g += cur[o + 1] * e; b += cur[o + 2] * e
                }
                // Brighten toward a soft ceiling by the brightest channel, so a colour stays its own hue
                // instead of washing out to pastel; then a gentle vignette.
                val vx = (x + 0.5f) / w - 0.5f
                val m = maxOf(r, maxOf(g, b))
                val s = if (m > 0.0001f) (1f - falloff(m * 1.3f)) / m * (1f - 1.1f * (vx * vx + vy)) else 0f
                pixels(k++, r * s, g * s, b * s)
            }
        }
    }

    private fun pixels(k: Int, r: Float, g: Float, b: Float) {
        work[k] = -0x1000000 or
            ((r * 255f).toInt().coerceIn(0, 255) shl 16) or
            ((g * 255f).toInt().coerceIn(0, 255) shl 8) or
            (b * 255f).toInt().coerceIn(0, 255)
    }

    /** e^-x from a table: smooth enough at this size, and far cheaper than Math.exp per pixel. */
    private fun falloff(x: Float): Float {
        if (x >= EXP_MAX) return 0f
        val f = x * EXP_STEP
        val i = f.toInt()
        val a = EXP[i]
        return a + (EXP[i + 1] - a) * (f - i)
    }

    private companion object {
        const val FRAME_MS = 33L
        const val TAU = Math.PI * 2
        const val EXP_MAX = 8f
        const val EXP_STEP = 128f
        val EXP = FloatArray((EXP_MAX * EXP_STEP).toInt() + 2) { Math.exp(-it / EXP_STEP.toDouble()).toFloat() }
        // Periods in seconds: long and unrelated, so the pattern never visibly repeats.
        val PX = doubleArrayOf(97.0, 131.0, 113.0, 157.0)
        val PY = doubleArrayOf(83.0, 149.0, 121.0, 103.0)
        val RAD = doubleArrayOf(0.40, 0.33, 0.46, 0.28)
    }
}
