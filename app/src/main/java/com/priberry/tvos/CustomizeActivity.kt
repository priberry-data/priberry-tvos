package com.priberry.tvos

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.animation.PathInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.priberry.tvos.weather.Http
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.Executors

/**
 * Customise: change everything from the sofa. On the left, a QR code that opens the phone page (the
 * easy way: typing, reordering and photos are nicer on a phone). On the right, every setting with the
 * remote, in three groups: Home, Screensaver and Phone. A setting with a few choices changes with OK
 * or Right (Left goes back one). Behind it all, the screensaver's colours, so a change shows at once.
 */
class CustomizeActivity : Activity() {

    private class Choice(val key: String, val label: String)

    private lateinit var prefs: Prefs
    private lateinit var medium: Typeface
    private lateinit var regular: Typeface
    private lateinit var qr: ImageView
    private lateinit var address: TextView
    private lateinit var light: LightView
    private val values = HashMap<String, TextView>()
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val onPrefs: () -> Unit = { refresh() }
    private var firstRow: View? = null

    private fun dp(v: Float): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics).toInt()

    private fun text(size: Float, color: Int, face: Typeface) = TextView(this).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, size)
        setTextColor(color)
        typeface = face
        includeFontPadding = false
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        medium = resources.getFont(R.font.open_runde_medium)
        regular = resources.getFont(R.font.open_runde_regular)
        PhoneServer.start(applicationContext)

        val stage = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        light = LightView(this, backdropPalette(), still = true)
        stage.addView(light, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        stage.addView(View(this).apply { setBackgroundColor(0x80000000.toInt()) }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(56f), 0, dp(40f), 0)
        }
        stage.addView(root, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        // Left: the phone.
        val left = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(40f), 0, 0)
        }
        // Who made this: the Priberry mark and name, quietly above the title.
        left.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            addView(android.widget.ImageView(this@CustomizeActivity).apply { setImageResource(R.drawable.priberry_mark) },
                LinearLayout.LayoutParams(dp(22f), dp(20f)))
            addView(text(15f, SECONDARY, medium).apply { text = getString(R.string.app_name) },
                LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { leftMargin = dp(10f) })
        }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { bottomMargin = dp(14f) })
        left.addView(text(30f, Color.WHITE, medium).apply { text = "Customise" })
        left.addView(text(17f, SECONDARY, medium).apply {
            text = "Scan with your phone's camera to change\nthe home, add screensaver photos, and send\nphotos, videos and links to the TV."
            setLineSpacing(dp(4f).toFloat(), 1f)
            maxLines = 3
        }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(12f) })
        val card = FrameLayout(this).apply {
            background = GradientDrawable().apply { cornerRadius = dp(18f).toFloat(); setColor(Color.WHITE) }
            setPadding(dp(8f), dp(8f), dp(8f), dp(8f))
            elevation = dp(8f).toFloat()
        }
        qr = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        card.addView(qr, FrameLayout.LayoutParams(dp(188f), dp(188f)))
        left.addView(card, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(22f) })
        address = text(15f, TERTIARY, medium).apply { maxLines = 2; setLineSpacing(dp(3f).toFloat(), 1f) }
        left.addView(address, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(14f) })
        root.addView(left, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))

        // Right: every setting, with the remote.
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f), dp(36f), dp(20f), dp(40f))
            // The selected row grows a little: let it draw past its own edges instead of being trimmed.
            clipChildren = false
            clipToPadding = false
        }
        list.addView(section("This TV"))
        list.addView(row("speed", "Speed up this TV") { startActivity(Intent(this, SpeedActivity::class.java)) })
        list.addView(section("Home"))
        list.addView(row("apps", "Apps on the home") { pickApps() })
        list.addView(cycle("clock", "Clock", listOf(Choice("auto", "Automatic"), Choice("12", "12-hour"), Choice("24", "24-hour")),
            { prefs.clock }, { prefs.clock = it }))
        list.addView(row("name", "Your name") { editName() })
        list.addView(cycle("greeting", "Greeting", ON_OFF, { if (prefs.showGreeting) "on" else "off" }, { prefs.showGreeting = it == "on" }))
        list.addView(cycle("weather", "Weather", ON_OFF, { if (prefs.showWeather) "on" else "off" }, { prefs.showWeather = it == "on" }))
        list.addView(row("place", "Weather place") { editPlace() })
        list.addView(cycle("units", "Temperature", listOf(Choice("c", "Celsius"), Choice("f", "Fahrenheit")), { prefs.units }, { prefs.units = it }))
        list.addView(cycle("backdrop", "Background", listOf(Choice("sky", "Time of day"), Choice("colour", "Screensaver colours"), Choice("black", "Black"), Choice("photo", "Your photos")),
            { prefs.backdrop }, { prefs.backdrop = it }))
        list.addView(cycle("lighting", "Room lighting", listOf(Choice("full", "Full"), Choice("soft", "Soft"), Choice("off", "Off")),
            { prefs.lighting }, { prefs.lighting = it }))
        list.addView(cycle("evening", "Evening mode (10 pm to 6 am)", ON_OFF, { if (prefs.evening) "on" else "off" }, { prefs.evening = it == "on" }))
        list.addView(cycle("autoOff", "Turn off when idle",
            listOf(Choice("120", "After 2 hours"), Choice("180", "After 3 hours"), Choice("240", "After 4 hours"), Choice("0", "Never")),
            { prefs.autoOff.toString() }, { prefs.autoOff = it.toInt() }))
        list.addView(cycle("welcome", "Welcome when switched on", ON_OFF, { if (prefs.welcome) "on" else "off" }, { prefs.welcome = it == "on" }))

        list.addView(section("Screensaver"))
        list.addView(cycle("saver", "Style", listOf(Choice("light", "Light"), Choice("photos", "Your photos"), Choice("clock", "Clock only")),
            { prefs.saver }, { prefs.saver = it }))
        list.addView(cycle("palette", "Colours", listOf(Choice("auto", "Time of day")) + Palette.ALL.map { Choice(it.key, it.label) },
            { prefs.palette }, { prefs.palette = it }))
        list.addView(cycle("saverClock", "Time on screensaver", ON_OFF, { if (prefs.saverClock) "on" else "off" }, { prefs.saverClock = it == "on" }))
        list.addView(row("photos", "Photos") { explainPhotos() })
        list.addView(row("dream", "Use as screensaver") { openScreensaver() })
        list.addView(row("preview", "Preview now") { preview() })

        list.addView(section("Phone"))
        list.addView(row("tvName", "TV name") { editTvName() })
        list.addView(row("code", "New phone code") { newCode() })

        val scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength(dp(36f))
            clipToPadding = false
            clipChildren = false
            addView(list)
        }
        root.addView(scroll, LinearLayout.LayoutParams(dp(432f), MATCH_PARENT))

        setContentView(stage)
        refresh()
        firstRow?.requestFocus()
        Prefs.listen(onPrefs)
        // Arrive, don't appear.
        root.alpha = 0f
        root.translationY = dp(8f).toFloat()
        root.animate().alpha(1f).translationY(0f).setDuration(600).setInterpolator(EASE).start()
    }

    override fun onDestroy() {
        super.onDestroy()
        Prefs.unlisten(onPrefs)
        io.shutdownNow()
    }

    override fun onResume() {
        super.onResume()
        refresh() // the Wi-Fi address, the screensaver or the photos may have changed while away
    }

    private fun backdropPalette(): Palette {
        val p = Palette.forNow(prefs.palette)
        return Palette(p.key, p.label, p.base, p.lights, p.level * 0.8f)
    }

    private fun section(title: String) = text(13f, TERTIARY, medium).apply {
        text = title.uppercase()
        letterSpacing = 0.08f
        setPadding(dp(18f), dp(18f), 0, dp(10f))
    }

    /** One setting: its name on the left, its value on the right; white and a touch larger when selected. */
    private fun row(key: String, label: String, action: () -> Unit): LinearLayout {
        val off = GradientDrawable().apply { cornerRadius = dp(14f).toFloat(); setColor(0x14FFFFFF) }
        val on = GradientDrawable().apply { cornerRadius = dp(14f).toFloat(); setColor(Color.WHITE) }
        val name = text(17f, Color.WHITE, medium).apply { text = label }
        val value = text(15f, TERTIARY, medium).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.END
        }
        values[key] = value
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18f), 0, dp(18f), 0)
            background = off
            isFocusable = true
            isClickable = true
            addView(name)
            addView(value, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { leftMargin = dp(16f) })
            setOnFocusChangeListener { v, focused ->
                background = if (focused) on else off
                name.setTextColor(if (focused) Color.BLACK else Color.WHITE)
                value.setTextColor(if (focused) 0x99000000.toInt() else TERTIARY)
                val s = if (focused) 1.025f else 1f
                // Lifted above its neighbours, so the row below never draws over its grown edge.
                v.animate().scaleX(s).scaleY(s).translationZ(if (focused) dp(2f).toFloat() else 0f)
                    .setDuration(MOTION).setInterpolator(EASE).start()
                // Keep the selected row near the middle, not pinned to an edge.
                if (focused) (v.parent?.parent as? ScrollView)?.let { sv ->
                    sv.post { sv.smoothScrollTo(0, (v.top + v.height / 2 - sv.height / 2).coerceAtLeast(0)) }
                }
            }
            setOnClickListener { action() }
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(48f)).apply { bottomMargin = dp(6f) }
            if (firstRow == null) firstRow = this
        }
    }

    /** A setting with a few choices: OK or Right for the next, Left for the one before. */
    private fun cycle(key: String, label: String, choices: List<Choice>, get: () -> String, set: (String) -> Unit): View {
        labels[key] = { choices.firstOrNull { it.key == get() }?.label ?: choices[0].label }
        fun step(by: Int) {
            val i = choices.indexOfFirst { it.key == get() }.coerceAtLeast(0)
            set(choices[(i + by + choices.size) % choices.size].key)
            Prefs.changed()
            values[key]?.let { v ->
                v.alpha = 0.3f
                v.animate().alpha(1f).setDuration(MOTION).setInterpolator(EASE).start()
            }
        }
        return row(key, label) { step(1) }.apply {
            setOnKeyListener { _, code, event ->
                if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT
                when (code) {
                    KeyEvent.KEYCODE_DPAD_RIGHT -> { step(1); true }
                    KeyEvent.KEYCODE_DPAD_LEFT -> { step(-1); true }
                    else -> false
                }
            }
        }
    }

    private val labels = HashMap<String, () -> String>()

    private fun refresh() {
        val pm = packageManager
        values["apps"]?.text = prefs.apps.mapNotNull { pkg ->
            try { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() } catch (e: Exception) { null }
        }.joinToString(", ").ifEmpty { "None" }
        for ((k, f) in labels) values[k]?.text = f()
        values["name"]?.text = prefs.name.ifBlank { "Not set" }
        values["place"]?.text = prefs.place.ifBlank { "Not set" }
        val n = Photos.count(this)
        values["photos"]?.text = if (n == 0) "Send from your phone" else if (n == 1) "1 photo" else "$n photos"
        values["dream"]?.text = if (isOurScreensaver()) "On" else "Choose “Home clock”"
        values["preview"]?.text = ""
        values["tvName"]?.text = prefs.tvName
        values["code"]?.text = prefs.token
        light.setPalette(backdropPalette())
        val url = PhoneServer.url(prefs.token)
        if (url == null) {
            qr.setImageBitmap(null)
            address.text = "The TV isn't on Wi-Fi. Connect it, then come back."
        } else {
            qr.setImageBitmap(Qr.bitmap(url, 6))
            address.text = "Phone on the same Wi-Fi as the TV.\n$url"
        }
    }

    private fun isOurScreensaver(): Boolean = try {
        Settings.Secure.getString(contentResolver, "screensaver_components")
            ?.split(',')?.firstOrNull()?.let { ComponentName.unflattenFromString(it) }
            ?.let { it.packageName == packageName } == true
    } catch (e: SecurityException) {
        false
    }

    // ---- Settings with the remote -----------------------------------------------------------------

    private fun dialog() = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)

    /** Tick the apps for the home; ticked ones keep their order, new ones go on the end. */
    private fun pickApps() {
        val pm = packageManager
        val seen = HashSet<String>()
        val apps = ArrayList<Pair<String, String>>()
        for (category in listOf(Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER)) {
            for (ri in pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(category), 0)) {
                val pkg = ri.activityInfo.packageName
                if (pkg == packageName || !seen.add(pkg)) continue
                apps += pkg to ri.loadLabel(pm).toString()
            }
        }
        apps.sortBy { it.second.lowercase() }
        val chosen = prefs.apps.toMutableList()
        val checked = BooleanArray(apps.size) { apps[it].first in chosen }
        dialog()
            .setTitle("Apps on the home (up to ${Prefs.MAX_APPS})")
            .setMultiChoiceItems(apps.map { it.second }.toTypedArray(), checked) { d, which, isChecked ->
                val pkg = apps[which].first
                if (isChecked) {
                    if (chosen.size >= Prefs.MAX_APPS) {
                        (d as AlertDialog).listView.setItemChecked(which, false)
                        checked[which] = false
                        Toast.makeText(this, "Up to ${Prefs.MAX_APPS} apps. Untick one first.", Toast.LENGTH_SHORT).show()
                    } else if (pkg !in chosen) chosen += pkg
                } else chosen -= pkg
            }
            .setPositiveButton("Done") { _, _ ->
                prefs.apps = chosen
                Prefs.changed()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun input(hint: String, value: String, done: (String) -> Unit) {
        val field = EditText(this).apply {
            setText(value)
            this.hint = hint
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            setSingleLine()
            selectAll()
        }
        val box = FrameLayout(this).apply {
            setPadding(dp(24f), dp(8f), dp(24f), 0)
            addView(field)
        }
        dialog().setTitle(hint).setView(box)
            .setPositiveButton("Done") { _, _ -> done(field.text.toString()) }
            .setNegativeButton("Cancel", null)
            .show()
        field.requestFocus()
    }

    private fun editName() = input("Your name", prefs.name) {
        prefs.name = it
        Prefs.changed()
    }

    private fun editTvName() = input("TV name", prefs.tvName) {
        prefs.tvName = it
        Prefs.changed()
    }

    /**
     * Find a place by name with Open-Meteo's free geocoding search (only the typed name is sent), then
     * pick from what it finds.
     */
    private fun editPlace() = input("Town or city", prefs.place) { q ->
        if (q.isBlank()) return@input
        Toast.makeText(this, "Looking for $q…", Toast.LENGTH_SHORT).show()
        io.execute {
            val found = try {
                val json = Http().getString(
                    "https://geocoding-api.open-meteo.com/v1/search?count=8&language=en&format=json&name=" +
                        URLEncoder.encode(q.trim(), "UTF-8"),
                )
                val arr = JSONObject(json).optJSONArray("results")
                (0 until (arr?.length() ?: 0)).map { arr!!.getJSONObject(it) }
            } catch (e: IOException) {
                null
            } catch (e: org.json.JSONException) {
                null
            }
            main.post {
                if (isFinishing) return@post
                when {
                    found == null -> Toast.makeText(this, "Couldn't search. Is the TV online?", Toast.LENGTH_LONG).show()
                    found.isEmpty() -> Toast.makeText(this, "No place called $q", Toast.LENGTH_LONG).show()
                    else -> {
                        val labels = found.map { r ->
                            listOf(r.optString("name"), r.optString("admin1"), r.optString("country"))
                                .filter { it.isNotBlank() }.joinToString(", ")
                        }
                        dialog().setTitle("Which one?").setItems(labels.toTypedArray()) { _, which ->
                            val r = found[which]
                            prefs.lat = r.optDouble("latitude")
                            prefs.lon = r.optDouble("longitude")
                            prefs.place = r.optString("name")
                            Prefs.changed()
                        }.setNegativeButton("Cancel", null).show()
                    }
                }
            }
        }
    }

    private fun explainPhotos() {
        val n = Photos.count(this)
        dialog().setTitle("Screensaver photos")
            .setMessage(
                (if (n == 0) "No photos yet. " else "$n of ${Photos.MAX} photos. ") +
                    "Scan the QR code with your phone and use “Screensaver photos” to add or remove them. " +
                    "They stay on this TV only. Then set Style to “Your photos”.",
            )
            .setPositiveButton("OK", null)
            .show()
    }

    private fun openScreensaver() {
        try {
            startActivity(Intent(Settings.ACTION_DREAM_SETTINGS))
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, "This TV has no setting for choosing a screensaver", Toast.LENGTH_SHORT).show()
        }
    }

    private fun preview() {
        // The system starts whichever screensaver is chosen, so without this it would preview someone else's.
        if (!isOurScreensaver()) {
            Toast.makeText(this, "Choose “Home clock” as the TV's screensaver first", Toast.LENGTH_SHORT).show()
            return
        }
        if (!Screensaver.start(this)) Toast.makeText(this, "Couldn't start the screensaver", Toast.LENGTH_SHORT).show()
    }

    private fun newCode() {
        dialog().setTitle("New phone code?")
            .setMessage("Phones using the old code stop working until they scan the new QR code.")
            .setPositiveButton("New code") { _, _ ->
                prefs.newToken()
                refresh()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private companion object {
        val SECONDARY = 0xB3FFFFFF.toInt()
        val TERTIARY = 0x80FFFFFF.toInt()
        const val MOTION = 360L
        val EASE = PathInterpolator(0.2f, 0f, 0f, 1f)
        val ON_OFF = listOf(Choice("on", "On"), Choice("off", "Off"))
    }
}
