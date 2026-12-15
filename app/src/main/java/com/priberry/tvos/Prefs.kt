package com.priberry.tvos

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.security.SecureRandom
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Everything a person can change about the home: their name, the weather's place, which apps sit on
 * the row and in what order, and the clock. Kept on the TV only. The first values come from the build
 * (local.properties), so this TV starts exactly as it was set up.
 *
 * The phone page and the Customise screen both write here; [changed] tells an open home to redraw.
 */
class Prefs(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("home", Context.MODE_PRIVATE)

    var name: String
        get() = sp.getString("name", BuildConfig.HOME_NAME) ?: ""
        set(v) = sp.edit().putString("name", v.trim().take(24)).apply()

    var place: String
        get() = sp.getString("place", BuildConfig.WEATHER_PLACE) ?: ""
        set(v) = sp.edit().putString("place", v.trim().take(40)).apply()

    var lat: Double
        get() = sp.getString("lat", null)?.toDoubleOrNull() ?: BuildConfig.WEATHER_LAT
        set(v) = sp.edit().putString("lat", v.toString()).apply()

    var lon: Double
        get() = sp.getString("lon", null)?.toDoubleOrNull() ?: BuildConfig.WEATHER_LON
        set(v) = sp.edit().putString("lon", v.toString()).apply()

    /** Package names on the home row, in order. */
    var apps: List<String>
        get() = sp.getString("apps", null)?.split(',')?.filter { it.isNotBlank() } ?: DEFAULT_APPS
        set(v) = sp.edit().putString("apps", v.distinct().take(MAX_APPS).joinToString(",")).apply()

    /** "auto" follows the TV's own setting; "12" or "24" force one. */
    var clock: String
        get() = sp.getString("clock", "auto") ?: "auto"
        set(v) = sp.edit().putString("clock", if (v == "12" || v == "24") v else "auto").apply()

    /** What the phone page and screensaver call this TV. */
    var tvName: String
        get() = sp.getString("tvName", null)?.takeIf { it.isNotBlank() } ?: "Living Room"
        set(v) = sp.edit().putString("tvName", v.trim().take(28)).apply()

    /** "c" or "f". */
    var units: String
        get() = sp.getString("units", "c") ?: "c"
        set(v) = sp.edit().putString("units", if (v == "f") "f" else "c").apply()

    var showWeather: Boolean
        get() = sp.getBoolean("showWeather", true)
        set(v) = sp.edit().putBoolean("showWeather", v).apply()

    var showGreeting: Boolean
        get() = sp.getBoolean("showGreeting", true)
        set(v) = sp.edit().putBoolean("showGreeting", v).apply()

    /** The home's backdrop: "sky" (follows the time of day), "colour" (the screensaver's colours, still) or "black". */
    var backdrop: String
        get() = sp.getString("backdrop", "sky") ?: "sky"
        set(v) = sp.edit().putString("backdrop", if (v in BACKDROPS) v else "sky").apply()

    /** The screensaver: "light" (slow-moving colour), "photos" (your own) or "clock" (just the time on black). */
    var saver: String
        get() = sp.getString("saver", "light") ?: "light"
        set(v) = sp.edit().putString("saver", if (v in SAVERS) v else "light").apply()

    /** The screensaver's colours: "auto" follows the time of day, or one fixed set from [Palette]. */
    var palette: String
        get() = sp.getString("palette", "auto") ?: "auto"
        set(v) = sp.edit().putString("palette", if (v == "auto" || Palette.byKey(v) != null) v else "auto").apply()

    /** The light around the screen that follows the selected app: "full", "soft" or "off". */
    var lighting: String
        get() = sp.getString("lighting", "full") ?: "full"
        set(v) = sp.edit().putString("lighting", if (v in LIGHTINGS) v else "full").apply()

    /** The greeting that opens the home when the TV is switched on or woken. */
    var welcome: Boolean
        get() = sp.getBoolean("welcome", true)
        set(v) = sp.edit().putBoolean("welcome", v).apply()

    /** Turn the TV off after this many minutes without a button press ("Still watching?"); 0 never. */
    var autoOff: Int
        get() = sp.getInt("autoOff", 180)
        set(v) = sp.edit().putInt("autoOff", v.coerceIn(0, 720)).apply()

    /** After 10 pm the home dims and warms; it brightens again at 6 am. */
    var evening: Boolean
        get() = sp.getBoolean("evening", true)
        set(v) = sp.edit().putBoolean("evening", v).apply()

    var saverClock: Boolean
        get() = sp.getBoolean("saverClock", true)
        set(v) = sp.edit().putBoolean("saverClock", v).apply()

    /** The owner's own look (backdrop, palette, lighting, saver), kept when a mood first replaces it. */
    var mine: List<String>?
        get() = sp.getString("mine", null)?.split("|")?.takeIf { it.size == 4 }
        set(v) = sp.edit().putString("mine", v?.joinToString("|")).apply()

    /** Apps switched off from the Speed up screen, so they can always be found and switched back on. */
    var speedOff: Set<String>
        get() = sp.getStringSet("speedOff", emptySet())?.toSet() ?: emptySet()
        set(v) = sp.edit().putStringSet("speedOff", v).apply()

    /** False until a new TV has been shown Customise once (public edition). */
    var firstRunDone: Boolean
        get() = sp.getBoolean("firstRunDone", false)
        set(v) = sp.edit().putBoolean("firstRunDone", v).apply()

    /** Converts a Celsius reading to the chosen unit. */
    fun temp(c: Int): Int = if (units == "f") Math.round(c * 9f / 5f + 32f) else c

    /** The code a phone must carry to use the phone page. Shown only on the TV's own screen. */
    val token: String
        get() = sp.getString("token", null) ?: newToken()

    fun newToken(): String {
        val alphabet = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"
        val rnd = SecureRandom()
        val t = (1..6).map { alphabet[rnd.nextInt(alphabet.length)] }.joinToString("")
        sp.edit().putString("token", t).apply()
        return t
    }

    companion object {
        const val MAX_APPS = 6
        val BACKDROPS = listOf("sky", "colour", "black", "photo")
        val SAVERS = listOf("light", "photos", "clock")
        val LIGHTINGS = listOf("full", "soft", "off")
        val DEFAULT_APPS = listOf(
            "com.google.android.youtube.tv",
            "com.netflix.ninja",
            "com.amazon.amazonvideo.livingroom",
            "in.startv.hotstar",
        )

        private val main = Handler(Looper.getMainLooper())
        private val listeners = CopyOnWriteArrayList<() -> Unit>()

        fun listen(l: () -> Unit) { listeners += l }
        fun unlisten(l: () -> Unit) { listeners -= l }

        /** Settings changed (from any thread): every open screen that listens redraws on the main thread. */
        fun changed() = main.post { listeners.forEach { it() } }
    }
}
