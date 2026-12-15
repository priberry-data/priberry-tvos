package com.priberry.tvos

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.drawable.GradientDrawable
import android.media.ExifInterface
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import android.widget.VideoView
import java.io.File

/**
 * Shows a photo or plays a video sent from the phone page, full screen. Photos are decoded near
 * screen size (a phone photo at full size is ~48 MB in memory, more than this TV can spare). For video: OK
 * pauses and plays, Left and Right jump 10 seconds, Back closes.
 */
class ViewerActivity : Activity() {

    private lateinit var root: FrameLayout
    private lateinit var caption: TextView
    private var video: VideoView? = null

    private fun dp(v: Float): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        caption = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 17f)
            setTextColor(Color.WHITE)
            typeface = resources.getFont(R.font.open_runde_medium)
            setPadding(dp(18f), dp(10f), dp(18f), dp(10f))
            background = GradientDrawable().apply { cornerRadius = dp(22f).toFloat(); setColor(0x99000000.toInt()) }
            maxLines = 1
        }
        setContentView(root)
        show(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        show(intent)
    }

    private fun show(intent: Intent) {
        val path = intent.getStringExtra(EXTRA_PATH) ?: return finish()
        val type = intent.getStringExtra(EXTRA_TYPE) ?: ""
        val name = title(intent.getStringExtra(EXTRA_NAME))
        video?.stopPlayback()
        video = null
        root.removeAllViews()
        if (type.startsWith("video/")) {
            val v = VideoView(this)
            video = v
            root.addView(v, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.CENTER))
            v.setOnPreparedListener { it.start() }
            v.setOnErrorListener { _, _, _ ->
                say("This video's format can't play on this TV. Try casting it from the phone instead.", 0)
                true
            }
            v.setVideoPath(path)
        } else {
            val bmp = decode(path)
            if (bmp == null) {
                say("That photo couldn't be opened.", 0)
                return
            }
            root.addView(ImageView(this).apply {
                setImageBitmap(bmp)
                scaleType = ImageView.ScaleType.FIT_CENTER
                // Arrives softly: a slow fade and a slight settle, not a hard cut.
                alpha = 0f
                scaleX = 1.02f
                scaleY = 1.02f
                animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(700).setInterpolator(EASE).start()
            }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        say(name, 4000)
    }

    /** "Holiday.jpg" reads as "Holiday"; a camera's own name (IMG_20261214_…) as "From your phone". */
    private fun title(name: String?): String {
        val base = name?.substringBeforeLast('.')?.trim().orEmpty()
        if (base.isEmpty() || CAMERA_NAME.containsMatchIn(base)) return "From your phone"
        return base
    }

    /** A caption at the bottom; it fades after [ms] (0 = stays). */
    private fun say(text: String, ms: Long) {
        (caption.parent as? FrameLayout)?.removeView(caption)
        caption.text = text
        caption.alpha = 1f
        root.addView(caption, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = dp(32f)
        })
        caption.animate().cancel()
        caption.removeCallbacks(fadeCaption)
        // The hold is timed by the clock, not the animator: this TV runs animations at half length,
        // which would cut a four-second caption to two.
        if (ms > 0) caption.postDelayed(fadeCaption, ms)
    }

    private val fadeCaption = Runnable { caption.animate().alpha(0f).setDuration(1200).setInterpolator(EASE).start() }

    /** Decodes at no more than twice the screen in each direction, turned the way the camera held it. */
    private fun decode(path: String): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0) return null
        // Halve while decoding for as long as the result still covers the screen: a 4000 px photo
        // decodes at 2000 px (~9 MB) rather than in full (~36 MB), then is cut to size below.
        val minW = resources.displayMetrics.widthPixels
        val minH = resources.displayMetrics.heightPixels
        var sample = 1
        // Judged on the long edge, so a very tall or wide picture can't decode at full size.
        val screenLong = maxOf(minW, minH)
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= screenLong) sample *= 2
        // Full colour (the 16-bit format bands skies and gradients), then cut down to the screen so the
        // full-colour copy costs no more than ~4 MB.
        val raw = BitmapFactory.decodeFile(path, BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }) ?: return null
        val screenW = resources.displayMetrics.widthPixels
        val screenH = resources.displayMetrics.heightPixels
        val fit = minOf(1f, maxOf(screenW, screenH).toFloat() / maxOf(raw.width, raw.height))
        val bmp = if (fit < 1f) {
            Bitmap.createScaledBitmap(raw, (raw.width * fit).toInt().coerceAtLeast(1), (raw.height * fit).toInt().coerceAtLeast(1), true)
                .also { if (it != raw) raw.recycle() }
        } else raw
        val degrees = try {
            when (ExifInterface(path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
        } catch (e: Exception) {
            0f
        }
        if (degrees == 0f) return bmp
        val turned = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(degrees) }, true)
        if (turned != bmp) bmp.recycle()
        return turned
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val v = video ?: return super.onKeyDown(keyCode, event)
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                if (v.isPlaying) { v.pause(); say("Paused", 0) } else { v.start(); say("Playing", 1500) }
                return true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { skip(v, 10_000); return true }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> { skip(v, -10_000); return true }
        }
        return super.onKeyDown(keyCode, event)
    }

    /** Jumps and says where it landed, as "1:20 / 4:05". */
    private fun skip(v: VideoView, ms: Int) {
        val end = v.duration
        val to = (v.currentPosition + ms).coerceIn(0, if (end > 0) maxOf(0, end - 500) else Int.MAX_VALUE)
        v.seekTo(to)
        say(if (end > 0) "${clock(to)} / ${clock(end)}" else clock(to), 1500)
    }

    private fun clock(ms: Int): String {
        val t = ms / 1000
        return if (t >= 3600) "%d:%02d:%02d".format(t / 3600, t / 60 % 60, t % 60) else "%d:%02d".format(t / 60, t % 60)
    }

    override fun onPause() {
        super.onPause()
        video?.pause()
    }

    override fun onDestroy() {
        super.onDestroy()
        video?.stopPlayback()
        // Leave nothing behind once it's been watched.
        intent.getStringExtra(EXTRA_PATH)?.let { if (isFinishing) File(it).delete() }
    }

    companion object {
        const val EXTRA_PATH = "path"
        const val EXTRA_TYPE = "type"
        const val EXTRA_NAME = "name"
        private val EASE = PathInterpolator(0.2f, 0f, 0f, 1f)
        private val CAMERA_NAME = Regex("^(IMG|VID|PXL|DSC|DCIM|MVIMG|Screenshot|WhatsApp|image|video|photo)[ _-]?[0-9-]|^[0-9a-f-]{16,}$|^[0-9_ -]{6,}$", RegexOption.IGNORE_CASE)
    }
}
