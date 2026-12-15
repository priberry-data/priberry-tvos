package com.priberry.tvos

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import java.io.File
import java.util.concurrent.Executors

/**
 * Your photos, one at a time: each drifts slowly closer for about ten seconds, then the next fades
 * in over it. A photo that isn't wide (a portrait, a square) sits whole in the middle over a soft,
 * darkened wash of itself, so nothing gets cropped away. Motion comes from the clock, not animators.
 *
 * At most three photos are in memory at once (the one leaving, the one showing, the next one).
 */
class PhotoStage(context: Context, files: List<File>) : View(context) {

    private class Slide(val photo: Bitmap, val wash: Bitmap?, val zoomIn: Boolean, val dir: Float) {
        var start = 0L
        fun recycle() { photo.recycle(); wash?.recycle() }
    }

    private val order = files.shuffled()
    private var index = 0
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val washPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setScale(0.42f, 0.42f, 0.42f, 1f) })
    }
    private val m = Matrix()
    private var leaving: Slide? = null
    private var showing: Slide? = null
    private var waiting: Slide? = null
    private var loading = false
    private var running = false
    private val next = Runnable { invalidate() }

    fun start() {
        running = true
        if (order.isNotEmpty()) load()
        invalidate()
    }

    fun stop() {
        running = false
        removeCallbacks(next)
        io.shutdownNow()
        leaving?.recycle(); showing?.recycle(); waiting?.recycle()
        leaving = null; showing = null; waiting = null
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        stop()
    }

    private fun load() {
        if (loading || order.isEmpty() || io.isShutdown) return
        loading = true
        val file = order[index % order.size]
        val n = index++
        val vw = width.coerceAtLeast(1280)
        val vh = height.coerceAtLeast(720)
        io.execute {
            val slide = try { decode(file, vw, vh, n) } catch (e: OutOfMemoryError) { null }
            main.post {
                loading = false
                if (!running) { slide?.recycle(); return@post }
                if (slide == null) {
                    if (order.size > 1) load()
                    return@post
                }
                if (showing == null) {
                    slide.start = SystemClock.uptimeMillis()
                    showing = slide
                    load()
                } else waiting = slide
                invalidate()
            }
        }
    }

    private fun decode(file: File, vw: Int, vh: Int, n: Int): Slide? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= vw && bounds.outHeight / (sample * 2) >= vh) sample *= 2
        val photo = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val wide = photo.width.toFloat() / photo.height >= 1.3f
        val wash = if (wide) null else {
            // Scaled right down, then drawn big with filtering: a soft wash for almost nothing.
            val mid = Bitmap.createScaledBitmap(photo, 96, (96f * photo.height / photo.width).toInt().coerceAtLeast(1), true)
            val tiny = Bitmap.createScaledBitmap(mid, 24, (24f * photo.height / photo.width).toInt().coerceAtLeast(1), true)
            mid.recycle()
            tiny
        }
        // Hand it to the graphics chip now, off the main thread, so the crossfade doesn't stall on it.
        photo.prepareToDraw()
        wash?.prepareToDraw()
        return Slide(photo, wash, n % 2 == 0, if (n % 4 < 2) 1f else -1f)
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Color.BLACK)
        val now = SystemClock.uptimeMillis()
        val cur = showing
        if (cur != null && now - cur.start >= SHOW_MS && waiting != null) {
            leaving?.recycle()
            leaving = cur
            showing = waiting!!.also { it.start = now }
            waiting = null
            load()
        }
        val s = showing
        if (s != null) {
            val fade = ((now - s.start).toFloat() / FADE_MS).coerceIn(0f, 1f)
            leaving?.let { if (fade < 1f) draw(canvas, it, now, 255) }
            if (fade >= 1f) { leaving?.recycle(); leaving = null }
            draw(canvas, s, now, (smooth(fade) * 255).toInt())
        }
        if (running) postDelayed(next, FRAME_MS)
    }

    private fun smooth(x: Float) = x * x * (3 - 2 * x)

    private fun draw(canvas: Canvas, s: Slide, now: Long, alpha: Int) {
        val p = ((now - s.start).toFloat() / (SHOW_MS + FADE_MS)).coerceIn(0f, 1f)
        val vw = width.toFloat()
        val vh = height.toFloat()
        s.wash?.let { wash ->
            val cover = maxOf(vw / wash.width, vh / wash.height) * 1.1f
            m.reset()
            m.postScale(cover, cover)
            m.postTranslate((vw - wash.width * cover) / 2, (vh - wash.height * cover) / 2)
            washPaint.alpha = alpha
            canvas.drawBitmap(wash, m, washPaint)
        }
        val bw = s.photo.width.toFloat()
        val bh = s.photo.height.toFloat()
        val zoom = if (s.zoomIn) 1f + 0.07f * p else 1.07f - 0.07f * p
        val base = if (s.wash == null) maxOf(vw / bw, vh / bh) else minOf(vw / bw, vh / bh) * 0.94f
        val scale = base * zoom
        val drift = if (s.wash == null) s.dir * vw * 0.025f * (p - 0.5f) else 0f
        m.reset()
        m.postScale(scale, scale)
        m.postTranslate((vw - bw * scale) / 2 + drift, (vh - bh * scale) / 2)
        paint.alpha = alpha
        canvas.drawBitmap(s.photo, m, paint)
    }

    private companion object {
        const val SHOW_MS = 10_000L
        const val FADE_MS = 1_800L
        const val FRAME_MS = 33L
    }
}
