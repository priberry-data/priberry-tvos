package com.priberry.tvos

import android.content.Context

/**
 * Moods: one choice that sets the whole room at once: the home's background, its colours, the room
 * light around the screen and the screensaver. A mood only writes settings that already exist, so
 * the Customise screen and the phone page show what it chose, and any of them can still be changed.
 *
 * The first time a mood replaces a look the owner made by hand, that look is kept as "Mine".
 */
object Moods {
    class Mood(
        val key: String, val label: String, val line: String,
        val backdrop: String, val palette: String, val lighting: String, val saver: String,
    )

    val ALL = listOf(
        Mood("daylight", "Daylight", "The sky follows the time of day", "sky", "auto", "full", "light"),
        Mood("cinema", "Cinema", "Black, no light, nothing to distract", "black", "graphite", "off", "clock"),
        Mood("cosy", "Cosy", "Warm sunset light, turned down", "colour", "sunset", "soft", "light"),
        Mood("aurora", "Aurora", "Slow northern colours", "colour", "aurora", "full", "light"),
        Mood("berry", "Berry", "Priberry's own rose light", "colour", "rose", "full", "light"),
        Mood("photos", "Photo frame", "Your photos as the wallpaper", "photo", "rose", "soft", "photos"),
    )

    private fun look(p: Prefs) = listOf(p.backdrop, p.palette, p.lighting, p.saver)
    private fun look(m: Mood) = listOf(m.backdrop, m.palette, m.lighting, m.saver)

    /** The mood the settings match now, "mine" for the owner's own saved look, or null. */
    fun current(p: Prefs): String? {
        val now = look(p)
        ALL.firstOrNull { look(it) == now }?.let { return it.key }
        return if (p.mine == now) "mine" else null
    }

    /** The moods this TV can show now: Photo frame only once there are photos, Mine once one is kept. */
    fun available(ctx: Context): List<Pair<String, String>> {
        val p = Prefs(ctx)
        val list = ALL.filter { it.key != "photos" || Photos.count(ctx) > 0 }.map { it.key to it.label }.toMutableList()
        if (p.mine != null) list += "mine" to "Mine"
        return list
    }

    fun label(key: String?): String = when (key) {
        null -> "Your own"
        "mine" -> "Mine"
        else -> ALL.firstOrNull { it.key == key }?.label ?: "Your own"
    }

    fun line(key: String): String =
        if (key == "mine") "Your own look, as you left it" else ALL.firstOrNull { it.key == key }?.line ?: ""

    /** Three colours for the mood's card on the phone page. */
    fun colors(ctx: Context, key: String): List<Int> = when (key) {
        "cinema" -> listOf(0xFF000000.toInt(), 0xFF15161A.toInt(), 0xFF2A2C33.toInt())
        "daylight" -> listOf(0xFF1A2F55.toInt(), 0xFF0F141D.toInt(), 0xFF3A2A4A.toInt())
        "mine" -> Palette.forNow(Prefs(ctx).mine?.get(1) ?: "auto").lights.take(3)
        else -> Palette.forNow(ALL.firstOrNull { it.key == key }?.palette ?: "auto").lights.take(3)
    }

    /** Sets a mood. False for an unknown key, or Photo frame with no photos. */
    fun apply(ctx: Context, key: String): Boolean {
        val p = Prefs(ctx)
        val target = if (key == "mine") p.mine ?: return false
        else look(ALL.firstOrNull { it.key == key } ?: return false)
        if (target[0] == "photo" && Photos.count(ctx) == 0) return false
        // A look made by hand is kept before a mood replaces it.
        if (current(p) == null) p.mine = look(p)
        p.backdrop = target[0]; p.palette = target[1]; p.lighting = target[2]; p.saver = target[3]
        Prefs.changed()
        return true
    }

    /** The next mood after the current one, for the control panel's Mood tile. */
    fun next(ctx: Context) {
        val keys = available(ctx).map { it.first }
        val i = keys.indexOf(current(Prefs(ctx)))
        apply(ctx, keys[(i + 1) % keys.size])
    }
}
