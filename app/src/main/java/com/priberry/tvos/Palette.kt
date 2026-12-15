package com.priberry.tvos

import java.util.Calendar

/**
 * A set of colours for the screensaver's light (and the home's "colour" backdrop): a near-black base
 * and four lights that drift across it. Kept deep and low so a dark room isn't lit up.
 */
class Palette(val key: String, val label: String, val base: Int, val lights: IntArray, val level: Float = 1f) {

    companion object {
        val ALL = listOf(
            Palette("ocean", "Ocean", 0xFF03060C.toInt(), intArrayOf(0xFF0B57C9.toInt(), 0xFF0A9E9A.toInt(), 0xFF3B2BB0.toInt(), 0xFF1186E0.toInt())),
            Palette("sunset", "Sunset", 0xFF0A0406.toInt(), intArrayOf(0xFFE0582C.toInt(), 0xFFC0286A.toInt(), 0xFF5A2A9E.toInt(), 0xFFEFA23E.toInt())),
            Palette("aurora", "Aurora", 0xFF02060A.toInt(), intArrayOf(0xFF14A889.toInt(), 0xFF2B5CD6.toInt(), 0xFF7A3CC8.toInt(), 0xFF0C708E.toInt())),
            Palette("forest", "Forest", 0xFF020805.toInt(), intArrayOf(0xFF1E8C5A.toInt(), 0xFF0F5E6E.toInt(), 0xFF7FB23A.toInt(), 0xFF0E4A34.toInt())),
            Palette("rose", "Rose", 0xFF0A0408.toInt(), intArrayOf(0xFFD9467A.toInt(), 0xFF8A3FC4.toInt(), 0xFFF08A6A.toInt(), 0xFF5B2A7E.toInt())),
            Palette("graphite", "Graphite", 0xFF050506.toInt(), intArrayOf(0xFF6A7180.toInt(), 0xFF333948.toInt(), 0xFF9AA0AC.toInt(), 0xFF22262F.toInt())),
        )

        fun byKey(key: String): Palette? = ALL.firstOrNull { it.key == key }

        /** "auto": warm at dawn and dusk, blue by day, aurora (dimmer) at night. */
        fun forNow(key: String, cal: Calendar = Calendar.getInstance()): Palette {
            byKey(key)?.let { return it }
            val p = when (cal.get(Calendar.HOUR_OF_DAY)) {
                in 5..8 -> byKey("sunset")
                in 9..15 -> byKey("ocean")
                in 16..19 -> byKey("sunset")
                else -> byKey("aurora")
            }!!
            val night = cal.get(Calendar.HOUR_OF_DAY) !in 6..20
            return if (night) Palette(p.key, p.label, p.base, p.lights, 0.72f) else p
        }

        fun label(key: String): String = if (key == "auto") "Time of day" else byKey(key)?.label ?: "Time of day"
    }
}
