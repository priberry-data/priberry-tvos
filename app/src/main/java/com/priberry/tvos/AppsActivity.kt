package com.priberry.tvos

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.ResolveInfo
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.ViewOutlineProvider
import android.view.animation.PathInterpolator
import android.widget.AdapterView
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/**
 * Every app on the TV as a grid, so apps other than the home's own stay reachable now that the stock
 * launcher is off. Apps with a TV banner show it; apps with only a phone-style icon show that icon on
 * a deep wash of its own colour, so the grid reads as one set. The selected app lifts, a band of
 * light passes over it, and it gives a little when pressed. Back returns home.
 */
class AppsActivity : Activity() {

    private class App(val label: String, val packageName: String, val info: ResolveInfo)
    private class Look(val art: Drawable?, val banner: Boolean, val tint: Int)

    private lateinit var apps: List<App>
    private lateinit var medium: Typeface
    private var selected: View? = null
    private var selectedPos = 0

    private fun dp(v: Float): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        medium = resources.getFont(R.font.open_runde_medium)
        apps = load()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xFF0F141D.toInt(), 0xFF060608.toInt(), Color.BLACK))
            // The grid stays inside its own box (so scrolled apps never slide over the title); its
            // padding leaves room for the selected app to lift.
            clipChildren = true
            setPadding(dp(46f), dp(36f), dp(46f), 0)
        }
        root.addView(TextView(this).apply {
            text = "All apps"
            setPadding(dp(10f), 0, 0, 0)
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 28f)
            setTextColor(Color.WHITE)
            typeface = medium
        })
        val grid = GridView(this).apply {
            numColumns = COLUMNS
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            verticalSpacing = dp(8f)
            horizontalSpacing = dp(8f)
            clipToPadding = false
            clipChildren = false
            isVerticalScrollBarEnabled = false
            isVerticalFadingEdgeEnabled = true
            // Long enough to fade a whole name row, so no orphan names sit under the title.
            setFadingEdgeLength(dp(72f))
            setPadding(dp(16f), dp(12f), dp(16f), dp(40f))
            // No frame: the selected app lifts and brightens instead (see lift()).
            selector = ColorDrawable(Color.TRANSPARENT)
            adapter = Adapter()
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>, view: View?, position: Int, id: Long) {
                    selectedPos = position
                    lift(selected, false)
                    selected = view
                    lift(view, true)
                }
                override fun onNothingSelected(parent: AdapterView<*>) {
                    lift(selected, false)
                    selected = null
                }
            }
            setOnItemClickListener { _, _, position, _ -> open(apps[position]) }
            // Pressed, the selected app gives a little under your thumb.
            setOnKeyListener { _, code, event ->
                if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) {
                    val s = when {
                        event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 -> PRESS
                        event.action == KeyEvent.ACTION_UP -> LIFT
                        else -> null
                    }
                    if (s != null) selected?.animate()?.scaleX(s)?.scaleY(s)?.setDuration(160)?.setInterpolator(EASE)?.start()
                }
                false
            }
        }
        root.addView(grid, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply { topMargin = dp(16f) })
        setContentView(root)
        grid.requestFocus()
        root.alpha = 0f
        root.animate().alpha(1f).setDuration(420).setInterpolator(EASE).start()
    }

    private fun lift(card: View?, on: Boolean) {
        if (card == null) return
        val s = if (on) LIFT else 1f
        card.animate().scaleX(s).scaleY(s).alpha(if (on) 1f else REST).setDuration(360).setInterpolator(EASE).start()
        val c = card as LinearLayout
        (c.getChildAt(1) as TextView).setTextColor(if (on) Color.WHITE else 0x99FFFFFF.toInt())
        val sheen = (c.getChildAt(0) as FrameLayout).getChildAt(1)
        sheen.animate().cancel()
        if (on) {
            val w = c.getChildAt(0).width.toFloat()
            sheen.translationX = -sheen.layoutParams.width * 1.4f
            sheen.visibility = View.VISIBLE
            sheen.animate().translationX(w + sheen.layoutParams.width * 0.4f).setStartDelay(120).setDuration(1300)
                .setInterpolator(EASE).withEndAction { sheen.visibility = View.INVISIBLE }.start()
        } else sheen.visibility = View.INVISIBLE
    }

    private fun load(): List<App> {
        val pm = packageManager
        val seen = HashSet<String>()
        val out = ArrayList<App>()
        for (category in listOf(Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER)) {
            val query = Intent(Intent.ACTION_MAIN).addCategory(category)
            for (ri in pm.queryIntentActivities(query, 0)) {
                val pkg = ri.activityInfo.packageName
                if (pkg == packageName || pkg in HIDDEN || !seen.add(pkg)) continue
                out += App(NAMES[pkg] ?: ri.loadLabel(pm).toString(), pkg, ri)
            }
        }
        return out.sortedBy { it.label.lowercase() }
    }

    private fun open(app: App) {
        val pm = packageManager
        val intent = pm.getLeanbackLaunchIntentForPackage(app.packageName) ?: pm.getLaunchIntentForPackage(app.packageName)
        if (intent == null) {
            Toast.makeText(this, "Couldn't open ${app.label}", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, "Couldn't open ${app.label}", Toast.LENGTH_SHORT).show()
        } catch (e: SecurityException) {
            Toast.makeText(this, "Couldn't open ${app.label}", Toast.LENGTH_SHORT).show()
        }
    }

    private inner class Adapter : BaseAdapter() {
        private val looks = HashMap<String, Look>()

        override fun getCount() = apps.size
        override fun getItem(position: Int) = apps[position]
        override fun getItemId(position: Int) = position.toLong()

        private fun look(app: App): Look = looks.getOrPut(app.packageName) {
            val pm = packageManager
            val banner = (app.info.activityInfo.loadBanner(pm) ?: app.info.activityInfo.applicationInfo.loadBanner(pm))
                ?.takeIf { Art.isWide(it) }
            if (banner != null) Look(banner, true, 0)
            else app.info.loadIcon(pm).let { Look(it, false, Art.vivid(Art.averageColor(it))) }
        }

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val app = apps[position]
            val card = (convertView as? LinearLayout) ?: LinearLayout(this@AppsActivity).apply {
                clipChildren = false
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(6f), dp(6f), dp(6f), dp(6f))
                val frame = FrameLayout(context).apply {
                    outlineProvider = object : ViewOutlineProvider() {
                        override fun getOutline(view: View, outline: Outline) {
                            outline.setRoundRect(0, 0, view.width, view.height, dp(12f).toFloat())
                        }
                    }
                    clipToOutline = true
                    foreground = GradientDrawable().apply { cornerRadius = dp(12f).toFloat(); setStroke(dp(1f), 0x1FFFFFFF) }
                }
                frame.addView(ImageView(context), FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.CENTER))
                frame.addView(View(context).apply {
                    background = GradientDrawable(
                        GradientDrawable.Orientation.LEFT_RIGHT,
                        intArrayOf(0x00FFFFFF, 0x1FFFFFFF, 0x38FFFFFF, 0x1FFFFFFF, 0x00FFFFFF),
                    )
                    rotation = 18f
                    visibility = View.INVISIBLE
                }, FrameLayout.LayoutParams(dp(110f), dp(84f) * 2, Gravity.CENTER_VERTICAL))
                addView(frame, LinearLayout.LayoutParams(MATCH_PARENT, dp(84f)))
                addView(TextView(context).apply {
                    setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f)
                    setTextColor(0xB3FFFFFF.toInt())
                    typeface = medium
                    maxLines = 1
                    gravity = Gravity.CENTER
                }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6f) })
            }
            val frame = card.getChildAt(0) as FrameLayout
            val image = frame.getChildAt(0) as ImageView
            val label = card.getChildAt(1) as TextView
            val look = look(app)
            image.setImageDrawable(look.art)
            if (look.banner) {
                frame.background = ColorDrawable(0xFF171A21.toInt())
                image.scaleType = ImageView.ScaleType.CENTER_CROP
                image.layoutParams = FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.CENTER)
            } else {
                // A phone-style icon: centred, on a deep wash of its own colour.
                frame.background = GradientDrawable(
                    GradientDrawable.Orientation.TL_BR,
                    intArrayOf(Art.darken(look.tint, 0.42f), Art.darken(look.tint, 0.2f)),
                )
                image.scaleType = ImageView.ScaleType.FIT_CENTER
                image.layoutParams = FrameLayout.LayoutParams(dp(48f), dp(48f), Gravity.CENTER)
            }
            label.text = app.label
            // Cards are recycled while scrolling: reset each one to the state its position calls for.
            val on = position == selectedPos
            card.animate().cancel()
            card.scaleX = if (on) LIFT else 1f
            card.scaleY = card.scaleX
            card.alpha = if (on) 1f else REST
            label.setTextColor(if (on) Color.WHITE else 0x99FFFFFF.toInt())
            frame.getChildAt(1).visibility = View.INVISIBLE
            if (on) selected = card
            return card
        }
    }

    private companion object {
        const val COLUMNS = 5
        /** Clearer names where TV makers ship two apps called the same thing, or shout. */
        val NAMES = mapOf(
            "com.android.gallery3d" to "Android Gallery",
            "com.mitv.gallery" to "Mi Gallery",
            "com.xiaomi.mitv.handbook" to "Help",
        )
        /** Test tools a TV maker left visible; nobody watching TV wants them. Still installed, just not listed. */
        val HIDDEN = setOf("org.chromium.webview_shell")
        const val REST = 0.7f
        const val LIFT = 1.08f
        const val PRESS = 1.03f
        val EASE = PathInterpolator(0.2f, 0f, 0f, 1f)
    }
}
