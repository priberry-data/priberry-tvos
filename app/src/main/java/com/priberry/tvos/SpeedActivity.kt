package com.priberry.tvos

import android.app.Activity
import android.app.ActivityManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.InputMethodManager
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.Executors

/**
 * Which apps may ever be switched off, decided here and checked again by [Injector] before it acts.
 *
 * Offered: a short list of known clutter (telemetry, ads, auto-installers, dead Google apps), and apps
 * that show up in the app list. Never offered, whatever happens: this home, anything that can be the
 * home screen, the keyboard, TV inputs and sources, the Play Store and Play services, Settings, the
 * setup wizard, System UI and the shell (switching that off ends the debug link). Switching off is
 * `pm disable-user`: nothing is deleted, and every app can be switched back on from the same screen.
 */
object Speed {
    /** Known clutter, with plain names (some of these apps call themselves by a class name). */
    private val KNOWN = mapOf(
        "com.miui.tv.analytics" to "Xiaomi analytics",
        "com.xiaomi.statistic" to "Xiaomi statistics",
        "com.xm.webcontent" to "Xiaomi promoted content",
        "com.mitv.tvhome.mitvplus" to "Mi TV+ ad channels",
        "co.sensara.tv.mitv" to "Sensy TV guide",
        "com.google.android.tvrecommendations" to "Google recommendation rows",
        "com.google.android.music" to "Google Play Music (shut down)",
        "com.google.android.videos" to "Google Play Movies",
        "com.google.android.play.games" to "Google Play Games",
    )
    private const val AUTOINSTALL = "android.autoinstalls.config."

    private val NEVER = setOf(
        "android", "com.android.shell", "com.android.systemui", "com.android.settings", "com.android.tv.settings",
        "com.android.vending", "com.google.android.gms", "com.google.android.gsf", "com.android.tv",
        "com.google.android.tvlauncher", "com.android.packageinstaller", "com.google.android.packageinstaller",
        "com.priberry.tvos", BuildConfig.APPLICATION_ID,
    )
    private val NEVER_WORDS = listOf(
        "setupwizard", "provision", "settings", "launcher", "inputmethod", "keyboard", "tv.input", "tvinput",
        "tvservice", "hdmi", "source", "bluetooth", "wifi", "network", "webview", "permission", "installer",
        "provider", "update", "ota", "factory", "remote", "systemui", "shell", "gms", "gsf", "vending",
        // A TV maker's own home app often hosts the HDMI input picker (Xiaomi's PatchWall does).
        "tvhome", "patchwall", "livetv",
    )
    private val NAME = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")

    fun known(pkg: String) = pkg in KNOWN || pkg.startsWith(AUTOINSTALL)

    /** The name-only check: shared with [Injector], which has no Context to ask the TV with. */
    fun safeName(pkg: String): Boolean {
        if (!NAME.matches(pkg) || pkg in NEVER) return false
        if (known(pkg)) return true
        val p = pkg.lowercase()
        return NEVER_WORDS.none { p.contains(it) }
    }

    /** Packages this TV needs by what they do: every home screen, every keyboard, every TV input. */
    fun needed(ctx: Context): Set<String> {
        val pm = ctx.packageManager
        val out = HashSet<String>()
        pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DISABLED_COMPONENTS)
            .forEach { out += it.activityInfo.packageName }
        (ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).inputMethodList.forEach { out += it.packageName }
        pm.queryIntentServices(Intent("android.media.tv.TvInputService"), PackageManager.MATCH_DISABLED_COMPONENTS)
            .forEach { out += it.serviceInfo.packageName }
        // Whatever opens the input picker the home's Inputs button uses.
        pm.queryIntentActivities(Intent("com.mitv.tvhome.atv.app.tv.INPUTSOURCE_POPUP"), PackageManager.MATCH_DISABLED_COMPONENTS)
            .forEach { out += it.activityInfo.packageName }
        return out
    }

    class App(val pkg: String, val label: String, val icon: Drawable?, val suggested: Boolean)

    /** What the Speed up screen offers: known clutter first, then the apps in the app list. */
    fun offer(ctx: Context): List<App> {
        val pm = ctx.packageManager
        val needed = needed(ctx)
        val listed = HashSet<String>()
        for (cat in listOf(Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER)) {
            pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(cat), PackageManager.MATCH_DISABLED_COMPONENTS)
                .forEach { listed += it.activityInfo.packageName }
        }
        val off = Prefs(ctx).speedOff
        return pm.getInstalledApplications(PackageManager.MATCH_DISABLED_COMPONENTS)
            .filter { a ->
                val p = a.packageName
                // Public edition: only apps the owner installed, plus known clutter. A stranger's
                // TV has system apps nobody here has seen; none of those are offered.
                val mayList = if (BuildConfig.PUBLIC) (a.flags and ApplicationInfo.FLAG_SYSTEM) == 0 else p in listed
                p != ctx.packageName && p !in needed && safeName(p) && (known(p) || mayList || p in off)
            }
            .map { a -> App(a.packageName, label(pm, a), try { a.loadIcon(pm) } catch (e: Exception) { null }, known(a.packageName)) }
            .sortedWith(compareBy<App>({ !it.suggested }, { it.label.lowercase() }))
    }

    private fun label(pm: PackageManager, a: ApplicationInfo): String {
        KNOWN[a.packageName]?.let { return it }
        if (a.packageName.startsWith(AUTOINSTALL)) return "Partner app auto-installer"
        val l = a.loadLabel(pm).toString()
        return if (l == a.packageName || l.isBlank()) a.packageName.substringAfterLast('.').replaceFirstChar { it.uppercase() } else l
    }

    /** Still on the TV at all (an update can remove an app that was switched off). */
    fun installed(ctx: Context, pkg: String): Boolean = try {
        ctx.packageManager.getApplicationInfo(pkg, PackageManager.MATCH_DISABLED_COMPONENTS); true
    } catch (e: PackageManager.NameNotFoundException) { false }

    fun isOn(ctx: Context, pkg: String): Boolean = try {
        ctx.packageManager.getApplicationInfo(pkg, PackageManager.MATCH_DISABLED_COMPONENTS).enabled
    } catch (e: PackageManager.NameNotFoundException) { false }

    /** Free memory now, in MB, and the total. */
    fun memory(ctx: Context): Pair<Long, Long> {
        val mi = ActivityManager.MemoryInfo()
        (ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(mi)
        return mi.availMem / 1048576 to mi.totalMem / 1048576
    }
}

/**
 * Speed up: switch off the apps you never use, from the sofa. They stop starting by themselves and
 * stop taking memory; nothing is deleted, and the same row switches each one back on. Uses the debug
 * link the phone touchpad uses; the first time, the TV asks once to allow it. TV-only: never on the
 * phone page.
 */
class SpeedActivity : Activity() {

    private lateinit var medium: Typeface
    private lateinit var list: LinearLayout
    private lateinit var about: TextView
    private lateinit var memory: TextView
    private lateinit var memoryNote: TextView
    private lateinit var allow: TextView
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    /** True while "Turn everything back on" works; a second press waits for the first. Main thread only. */
    private var restoring = false
    private var firstRow: View? = null
    private var waiting = false
    /**
     * Android 11 and later keep the debug link on a port that changes, so Priberry can't use it by itself.
     * There, a row opens the app's own page in the TV's Settings, which has Disable on it.
     */
    private var byHand = false
    /** The app whose Settings page is open, and its row's state: read again on return. */
    private var opened: Pair<String, TextView>? = null

    private fun dp(v: Float): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics).toInt()

    private fun text(size: Float, color: Int) = TextView(this).apply {
        textSize = size
        setTextColor(color)
        typeface = medium
        includeFontPadding = false
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        medium = resources.getFont(R.font.open_runde_medium)
        val prefs = Prefs(this)

        val stage = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val p = Palette.forNow(prefs.palette)
        stage.addView(LightView(this, Palette(p.key, p.label, p.base, p.lights, p.level * 0.8f), still = true),
            FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        stage.addView(View(this).apply { setBackgroundColor(0x99000000.toInt()) }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(56f), 0, dp(40f), 0)
        }
        stage.addView(root, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        val left = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(40f), dp(24f), 0)
        }
        left.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(ImageView(this@SpeedActivity).apply { setImageResource(R.drawable.priberry_mark) }, LinearLayout.LayoutParams(dp(22f), dp(20f)))
            addView(text(15f, SECONDARY).apply { text = getString(R.string.app_name) },
                LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { leftMargin = dp(10f) })
        }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { bottomMargin = dp(14f) })
        left.addView(text(30f, Color.WHITE).apply { text = "Speed up" })
        about = text(17f, SECONDARY)
        left.addView(about.apply {
            text = "Switch off the apps you never use. They stop starting by themselves and stop taking memory. Nothing is deleted: switch any app back on here."
            setLineSpacing(dp(4f).toFloat(), 1f)
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12f) })
        memory = text(44f, Color.WHITE).apply { letterSpacing = -0.02f }
        left.addView(memory, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(30f) })
        memoryNote = text(15f, TERTIARY)
        left.addView(memoryNote, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(8f) })
        root.addView(left, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))

        list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f), dp(36f), dp(20f), dp(40f))
            // The selected row grows a little: let it draw past its own edges instead of being trimmed.
            clipChildren = false
            clipToPadding = false
        }
        // Shown until the TV allows the debug link once.
        allow = text(15f, SECONDARY).apply {
            text = "To switch apps off, Priberry needs the TV's permission once."
            setLineSpacing(dp(3f).toFloat(), 1f)
            setPadding(dp(18f), 0, dp(18f), dp(10f))
        }
        val scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            clipToPadding = false
            clipChildren = false
            addView(list)
        }
        root.addView(scroll, LinearLayout.LayoutParams(0, MATCH_PARENT, 1.25f))
        setContentView(stage)
        showMemory()
        load()
    }

    override fun onResume() {
        super.onResume()
        opened?.let { (pkg, value) ->
            value.text = state(Speed.isOn(this, pkg))
            showMemory()
        }
        opened = null
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        io.shutdownNow()
        super.onDestroy()
    }

    private fun showMemory() {
        val (free, total) = Speed.memory(this)
        memory.text = "$free MB free"
        memoryNote.text = "of ${String.format("%.1f", total / 1024f)} GB memory, now"
    }

    private fun load() {
        io.execute {
            val apps = Speed.offer(this)
            val states = apps.associate { it.pkg to Speed.isOn(this, it.pkg) }
            val port = AdbLink.linked(this) || AdbLink.reachable()
            main.post { build(apps, states, port) }
        }
    }

    private fun build(apps: List<Speed.App>, states: Map<String, Boolean>, port: Boolean) {
        list.removeAllViews()
        firstRow = null
        byHand = !port && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
        if (byHand) {
            // Settings offers Disable only for apps that came with the TV; for the rest it offers Uninstall.
            about.text = "Stop the apps you never use from starting by themselves and taking memory. This TV makes the change on its own Settings page."
            allow.text = "Choose an app to open its page. Apps that came with the TV can be disabled, and enabled again. Apps you added can only be uninstalled, which deletes them."
            list.addView(allow)
        } else if (!port) {
            allow.text = "To switch apps off, turn on Developer options (Settings > Device Preferences > About: press Build 7 times), then USB debugging or Network debugging, and try again."
            list.addView(allow)
        } else if (!AdbLink.linked(this)) {
            allow.text = "To switch apps off, Priberry needs the TV's permission once."
            list.addView(allow)
            list.addView(row(null, "Allow switching apps off", if (waiting) "On the TV: tick Always allow, then OK" else "") { askAllow() })
        }
        val suggested = apps.filter { it.suggested }
        val rest = apps.filter { !it.suggested }
        if (suggested.isNotEmpty()) {
            list.addView(section("Suggested: nobody needs these"))
            suggested.forEach { a -> list.addView(appRow(a, states[a.pkg] == true)) }
        }
        if (rest.isNotEmpty()) {
            list.addView(section("Apps on this TV"))
            rest.forEach { a -> list.addView(appRow(a, states[a.pkg] == true)) }
        }
        // One press puts back everything Priberry switched off, and nothing else.
        // Forget apps that are gone from the TV, so the count never includes one that can't come back.
        val prefs = Prefs(this)
        val gone = prefs.speedOff.filterNot { Speed.installed(this, it) }
        if (gone.isNotEmpty()) prefs.speedOff = prefs.speedOff - gone.toSet()
        val switchedOff = prefs.speedOff.filter { !Speed.isOn(this, it) }
        if (port && AdbLink.linked(this) && switchedOff.isNotEmpty()) {
            list.addView(section("Undo"))
            lateinit var value: TextView
            val r = row(null, "Turn everything back on", count(switchedOff.size)) {
                if (restoring) return@row
                restoring = true
                value.text = "Turning on…"
                restoreAll(switchedOff)
            }
            value = r.getChildAt(r.childCount - 1) as TextView
            list.addView(r)
        }
        firstRow?.requestFocus()
    }

    private fun askAllow() {
        if (waiting) return
        waiting = true
        load()
        Thread({ AdbLink.setup(applicationContext) }, "speed-setup").start()
        fun check() {
            if (isDestroyed) return
            if (AdbLink.linked(this)) { waiting = false; load() } else main.postDelayed({ check() }, 1000)
        }
        main.postDelayed({ check() }, 1000)
    }

    private fun section(title: String) = text(13f, TERTIARY).apply {
        text = title.uppercase()
        letterSpacing = 0.08f
        setPadding(dp(18f), dp(18f), 0, dp(10f))
    }

    private fun appRow(a: Speed.App, on: Boolean): View {
        lateinit var value: TextView
        val r = row(a.icon, a.label, state(on)) {
            if (byHand) {
                opened = a.pkg to value
                openPage(a.pkg)
                return@row
            }
            if (!AdbLink.linked(this)) {
                Toast.makeText(this, "Allow switching apps off first", Toast.LENGTH_SHORT).show()
                return@row
            }
            val turnOn = !Speed.isOn(this, a.pkg)
            value.text = if (turnOn) "Turning on…" else "Switching off…"
            io.execute {
                val sent = AdbLink.setApp(applicationContext, a.pkg, turnOn)
                var now = !turnOn
                for (i in 0 until 10) {
                    Thread.sleep(300)
                    now = Speed.isOn(this, a.pkg)
                    if (now == turnOn) break
                }
                val prefs = Prefs(this)
                if (now == turnOn) prefs.speedOff = if (turnOn) prefs.speedOff - a.pkg else prefs.speedOff + a.pkg
                main.post {
                    if (isDestroyed) return@post
                    value.text = state(now)
                    if (!sent || now != turnOn) Toast.makeText(this, "The TV didn't allow that", Toast.LENGTH_SHORT).show()
                    showMemory()
                }
            }
        }
        value = r.getChildAt(r.childCount - 1) as TextView
        return r
    }

    private fun openPage(pkg: String) {
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", pkg, null)))
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, "This TV has no page for that app", Toast.LENGTH_SHORT).show()
        }
    }

    private fun count(n: Int) = if (n == 1) "1 app" else "$n apps"

    /** Turns each app back on, checks it really came back, and forgets only the ones that did. */
    private fun restoreAll(pkgs: List<String>) {
        io.execute {
            val prefs = Prefs(this)
            var failed = 0
            for (pkg in pkgs) {
                if (!Speed.installed(this, pkg)) { prefs.speedOff = prefs.speedOff - pkg; continue }
                // The TV's link is down: say so now rather than wait on every app.
                if (!AdbLink.setApp(applicationContext, pkg, true)) { failed++; continue }
                var on = false
                for (i in 0 until 10) {
                    Thread.sleep(300)
                    on = Speed.isOn(this, pkg)
                    if (on) break
                }
                if (on) prefs.speedOff = prefs.speedOff - pkg else failed++
            }
            main.post {
                restoring = false
                if (isDestroyed) return@post
                val msg = if (failed == 0) "Everything is back on" else "${count(failed)} didn't come back on. Try again."
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                load()
                showMemory()
            }
        }
    }

    private fun state(on: Boolean) = if (on) "On" else "Switched off"

    /** One row: icon, name, and its state on the right; white and a touch larger when selected. */
    private fun row(icon: Any?, label: String, valueText: String, action: () -> Unit): LinearLayout {
        val off = GradientDrawable().apply { cornerRadius = dp(14f).toFloat(); setColor(0x14FFFFFF) }
        val on = GradientDrawable().apply { cornerRadius = dp(14f).toFloat(); setColor(Color.WHITE) }
        val name = text(17f, Color.WHITE).apply { text = label; maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        val value = text(15f, TERTIARY).apply { text = valueText; maxLines = 1; gravity = Gravity.END }
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14f), 0, dp(18f), 0)
            background = off
            isFocusable = true
            isClickable = true
            if (icon is Drawable) addView(ImageView(this@SpeedActivity).apply { setImageDrawable(icon) },
                LinearLayout.LayoutParams(dp(28f), dp(28f)).apply { rightMargin = dp(12f) })
            addView(name, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(value, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { leftMargin = dp(16f) })
            setOnFocusChangeListener { v, focused ->
                background = if (focused) on else off
                name.setTextColor(if (focused) Color.BLACK else Color.WHITE)
                value.setTextColor(if (focused) 0x99000000.toInt() else TERTIARY)
                val s = if (focused) 1.025f else 1f
                // Lifted above its neighbours, so the row below never draws over its grown edge.
                v.animate().scaleX(s).scaleY(s).translationZ(if (focused) dp(2f).toFloat() else 0f)
                    .setDuration(MOTION).setInterpolator(EASE).start()
                if (focused) (v.parent?.parent as? ScrollView)?.let { sv ->
                    sv.post { sv.smoothScrollTo(0, (v.top + v.height / 2 - sv.height / 2).coerceAtLeast(0)) }
                }
            }
            setOnClickListener { action() }
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(52f)).apply { bottomMargin = dp(6f) }
            if (firstRow == null) firstRow = this
        }
    }

    private companion object {
        val SECONDARY = 0xB3FFFFFF.toInt()
        val TERTIARY = 0x80FFFFFF.toInt()
        const val MOTION = 360L
        val EASE = PathInterpolator(0.2f, 0f, 0f, 1f)
    }
}
