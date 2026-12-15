package com.priberry.tvos

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.Drawable

/** Colour helpers shared by the home and All apps: an app's own colour, from its artwork. */
object Art {
    val NEUTRAL = 0xFFB4BED2.toInt()

    /** A real TV banner is wide; some apps register a square picture as theirs, which crops badly. */
    fun isWide(d: Drawable?): Boolean =
        d != null && (d.intrinsicWidth <= 0 || d.intrinsicHeight <= 0 || d.intrinsicWidth >= d.intrinsicHeight * 1.5f)

    fun withAlpha(color: Int, alpha: Int): Int = (color and 0x00FFFFFF) or (alpha shl 24)

    /** The same hue at a given brightness (0..1). */
    fun darken(color: Int, v: Float): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        hsv[2] = v
        return Color.HSVToColor(hsv)
    }

    /** The average of a drawable's opaque pixels, read from an 8 x 8 copy. */
    fun averageColor(d: Drawable?): Int {
        if (d == null) return NEUTRAL
        val bmp = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, 8, 8)
        d.draw(Canvas(bmp))
        var r = 0L; var g = 0L; var b = 0L; var n = 0L
        for (y in 0 until 8) for (x in 0 until 8) {
            val p = bmp.getPixel(x, y)
            if (Color.alpha(p) < 128) continue
            r += Color.red(p); g += Color.green(p); b += Color.blue(p); n++
        }
        bmp.recycle()
        return if (n == 0L) NEUTRAL else Color.rgb((r / n).toInt(), (g / n).toInt(), (b / n).toInt())
    }

    /** A glow colour from an average: grey stays a soft neutral, anything else becomes its vivid self. */
    fun vivid(color: Int): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        if (hsv[1] < 0.18f) return NEUTRAL
        hsv[1] = maxOf(hsv[1], 0.65f)
        hsv[2] = 1f
        return Color.HSVToColor(hsv)
    }
}
