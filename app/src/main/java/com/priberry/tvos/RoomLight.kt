package com.priberry.tvos

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RadialGradient
import android.graphics.Shader
import android.view.View
import android.view.animation.PathInterpolator

/**
 * The room's light, drawn on the screen itself in one layer: the selected app's colour glowing behind
 * its tile (the glow glides from tile to tile), washing up from the bottom, running along the screen's
 * edges and gathering in its corners, as if the TV were lighting the wall around it.
 *
 * Light this soft has no detail, so it is drawn into a small picture (160 x 90) and the GPU stretches
 * it over the screen with filtering: one textured rectangle per frame instead of ten full-screen
 * gradients, which on this TV took 85% of frames past their deadline while focus moved. Every gradient is
 * built once, white, and tinted by a colour filter, so moving the light allocates nothing. It redraws only
 * while the light is moving; at rest it costs nothing.
 *
 * [level]: 1 full, 0.55 soft, 0 off.
 */
class RoomLight(context: Context) : View(context) {

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    private var color = NEUTRAL
    private var glowX = -1f
    private var glowY = 0f
    private var glowOn = 0f
    /** 0 day, 1 night: the light leans toward a low amber, like lamps in the evening. */
    var warmth = 0f
        set(v) {
            field = v
            invalidate()
        }
    var level = 1f
        set(v) {
            field = v
            visibility = if (v <= 0f) GONE else VISIBLE
            invalidate()
        }

    private val tint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    private var glow: RadialGradient? = null
    private var wash: LinearGradient? = null
    private var edgeL: LinearGradient? = null
    private var edgeR: LinearGradient? = null
    private var edgeT: LinearGradient? = null
    private var edgeB: LinearGradient? = null
    private var corner: RadialGradient? = null
    private val m = Matrix()

    private var colorAnim: ValueAnimator? = null
    private var moveAnim: ValueAnimator? = null
    private val small = android.graphics.Bitmap.createBitmap(SW, SH, android.graphics.Bitmap.Config.ARGB_8888)
    private val smallCanvas = Canvas(small)
    private val blit = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val dst = android.graphics.Rect()

    /** One bitmap, nothing overlapping: fading it needs no offscreen layer. */
    override fun hasOverlappingRendering() = false

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val e = dp(EDGE)
        val side = dp(SIDE)
        val r = dp(CORNER)
        glow = RadialGradient(0f, 0f, dp(GLOW), intArrayOf(white(0.20f), white(0.07f), white(0f)), floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
        wash = LinearGradient(0f, h.toFloat(), 0f, h * 0.45f, white(0.04f), white(0f), Shader.TileMode.CLAMP)
        edgeL = LinearGradient(0f, 0f, side, 0f, intArrayOf(white(0.30f), white(0.11f), white(0f)), floatArrayOf(0f, 0.35f, 1f), Shader.TileMode.CLAMP)
        edgeR = LinearGradient(w.toFloat(), 0f, w - side, 0f, intArrayOf(white(0.30f), white(0.11f), white(0f)), floatArrayOf(0f, 0.35f, 1f), Shader.TileMode.CLAMP)
        edgeT = LinearGradient(0f, 0f, 0f, e, intArrayOf(white(0.03f), white(0.01f), white(0f)), floatArrayOf(0f, 0.35f, 1f), Shader.TileMode.CLAMP)
        edgeB = LinearGradient(0f, h.toFloat(), 0f, h - e, intArrayOf(white(0.08f), white(0.025f), white(0f)), floatArrayOf(0f, 0.35f, 1f), Shader.TileMode.CLAMP)
        corner = RadialGradient(0f, 0f, r, intArrayOf(white(0.08f), white(0.025f), white(0f)), floatArrayOf(0f, 0.4f, 1f), Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        if (level <= 0f || width == 0) return
        small.eraseColor(0)
        smallCanvas.save()
        smallCanvas.scale(SW / width.toFloat(), SH / height.toFloat())
        paint(smallCanvas)
        smallCanvas.restore()
        dst.set(0, 0, width, height)
        canvas.drawBitmap(small, null, dst, blit)
    }

    private fun paint(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        tint.colorFilter = PorterDuffColorFilter(if (warmth > 0f) blend(color, AMBER, 0.4f * warmth) else color, PorterDuff.Mode.SRC_IN)
        tint.alpha = (255 * level).toInt().coerceIn(0, 255)

        // Behind the selected tile.
        val g = glow
        if (g != null && glowOn > 0f && glowX >= 0f) {
            m.setTranslate(glowX, glowY)
            g.setLocalMatrix(m)
            tint.shader = g
            tint.alpha = (255 * level * glowOn).toInt().coerceIn(0, 255)
            canvas.drawRect(0f, 0f, w, h, tint)
            tint.alpha = (255 * level).toInt().coerceIn(0, 255)
        }
        // Up from the floor.
        tint.shader = wash
        canvas.drawRect(0f, h * 0.45f, w, h, tint)
        // Along the edges.
        val e = dp(EDGE)
        val side = dp(SIDE)
        tint.shader = edgeL; canvas.drawRect(0f, 0f, side, h, tint)
        tint.shader = edgeR; canvas.drawRect(w - side, 0f, w, h, tint)
        tint.shader = edgeT; canvas.drawRect(0f, 0f, w, e, tint)
        tint.shader = edgeB; canvas.drawRect(0f, h - e, w, h, tint)
        // Gathered in the corners: brighter at the bottom, where light pools.
        val c = corner ?: return
        val r = dp(CORNER)
        for ((x, y, k) in CORNERS) {
            m.setTranslate(x * w, y * h)
            c.setLocalMatrix(m)
            tint.shader = c
            tint.alpha = (255 * level * k).toInt().coerceIn(0, 255)
            canvas.drawRect(x * w - r, y * h - r, x * w + r, y * h + r, tint)
        }
        tint.shader = null
    }

    /** Light the room in [to], centred behind a tile at screen ([x], [y]) in pixels; x < 0 for no tile. */
    fun focus(to: Int, x: Float, y: Float) {
        val from = color
        colorAnim?.cancel()
        colorAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = COLOR_MS
            interpolator = EASE
            addUpdateListener {
                color = blend(from, to, it.animatedFraction)
                invalidate()
            }
            start()
        }
        val wantOn = if (x >= 0f) 1f else 0f
        val fromX = if (glowX < 0f) x else glowX
        val fromOn = glowOn
        glowY = y
        moveAnim?.cancel()
        moveAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = MOVE_MS
            interpolator = EASE
            addUpdateListener {
                val f = it.animatedFraction
                if (x >= 0f) glowX = fromX + (x - fromX) * f
                glowOn = fromOn + (wantOn - fromOn) * f
                invalidate()
            }
            start()
        }
    }

    /** The lights come up from dark, for the welcome. */
    fun rise(delay: Long, ms: Long) {
        alpha = 0f
        animate().alpha(1f).setStartDelay(delay).setDuration(ms).setInterpolator(EASE).start()
    }

    /** Was a slow, endless rise and fall; it kept the screen redrawing 60 times a second, so the light now rests. */
    fun breathe(on: Boolean) {
        if (on) alpha = 1f
    }

    private fun white(a: Float) = Color.argb((a * 255).toInt(), 255, 255, 255)

    private companion object {
        const val EDGE = 46f
        /** The left and right walls: wider and stronger than top and bottom (founder, 15 Dec: sides felt weak). */
        const val SIDE = 110f
        const val CORNER = 210f
        const val GLOW = 360f
        // Durations doubled for this TV's 0.5x animation setting.
        const val COLOR_MS = 1100L
        const val MOVE_MS = 900L
        const val SW = 160
        const val SH = 90
        val NEUTRAL = 0xFF6E86B8.toInt()
        val AMBER = 0xFFFF9A3C.toInt()
        val EASE = PathInterpolator(0.2f, 0f, 0f, 1f)
        val CORNERS = listOf(Triple(0f, 0f, 0.55f), Triple(1f, 0f, 0.55f), Triple(0f, 1f, 1f), Triple(1f, 1f, 1f))

        fun blend(a: Int, b: Int, f: Float): Int = Color.argb(
            255,
            (Color.red(a) + (Color.red(b) - Color.red(a)) * f).toInt(),
            (Color.green(a) + (Color.green(b) - Color.green(a)) * f).toInt(),
            (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * f).toInt(),
        )
    }
}
