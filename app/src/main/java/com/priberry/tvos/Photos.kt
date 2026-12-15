package com.priberry.tvos

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import java.io.File
import java.io.IOException
import java.security.SecureRandom

/**
 * Photos for the screensaver, sent from a phone. Kept on the TV only (in the home app's own storage),
 * each resized to 1600 px on its long side plus a small thumbnail for the phone page. At most [MAX].
 */
object Photos {
    const val MAX = 80
    private const val LONG = 1600
    private const val THUMB = 360
    private val ID = Regex("^[a-z0-9]{6,24}\\.jpg$")
    private val lock = Any()

    fun dir(ctx: Context): File = File(ctx.filesDir, "photos").apply { mkdirs() }
    private fun thumbs(ctx: Context): File = File(dir(ctx), "thumbs").apply { mkdirs() }

    fun list(ctx: Context): List<File> =
        dir(ctx).listFiles { f -> f.isFile && ID.matches(f.name) }?.sortedBy { it.name } ?: emptyList()

    fun count(ctx: Context): Int = list(ctx).size

    fun thumb(ctx: Context, id: String): File? =
        if (ID.matches(id)) File(thumbs(ctx), id).takeIf { it.isFile } else null

    fun delete(ctx: Context, id: String): Boolean {
        if (!ID.matches(id)) return false
        File(thumbs(ctx), id).delete()
        return File(dir(ctx), id).delete()
    }

    /** Adds the photo in [src] (any size or orientation). Returns its id. */
    fun add(ctx: Context, src: File): String = synchronized(lock) {
        if (count(ctx) >= MAX) throw IOException("The screensaver holds $MAX photos. Remove some first.")
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(src.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IOException("That doesn't look like a photo the TV can read. Try a JPEG.")
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= LONG) sample *= 2
        val decoded = BitmapFactory.decodeFile(src.path, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: throw IOException("The TV couldn't read that photo")
        val rotated = upright(decoded, src)
        val big = fit(rotated, LONG)
        val id = newId()
        try {
            File(dir(ctx), id).outputStream().use { big.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            val small = fit(big, THUMB)
            File(thumbs(ctx), id).outputStream().use { small.compress(Bitmap.CompressFormat.JPEG, 82, it) }
            if (small !== big) small.recycle()
        } finally {
            if (big !== rotated) big.recycle()
            if (rotated !== decoded) rotated.recycle()
            decoded.recycle()
        }
        id
    }

    private fun upright(b: Bitmap, src: File): Bitmap {
        val deg = try {
            when (ExifInterface(src.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
        } catch (e: IOException) {
            0f
        }
        if (deg == 0f) return b
        return Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { postRotate(deg) }, true)
    }

    private fun fit(b: Bitmap, long: Int): Bitmap {
        val m = maxOf(b.width, b.height)
        if (m <= long) return b
        val s = long.toFloat() / m
        return Bitmap.createScaledBitmap(b, (b.width * s).toInt().coerceAtLeast(1), (b.height * s).toInt().coerceAtLeast(1), true)
    }

    private fun newId(): String {
        val r = SecureRandom()
        val tail = (1..6).map { "abcdefghijkmnpqrstuvwxyz23456789"[r.nextInt(32)] }.joinToString("")
        return java.lang.Long.toString(System.currentTimeMillis(), 36) + tail + ".jpg"
    }
}
