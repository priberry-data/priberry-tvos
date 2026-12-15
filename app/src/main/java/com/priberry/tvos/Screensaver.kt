package com.priberry.tvos

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent

/** Starts the TV's screensaver now, through the system's own "start dreaming" screen. */
object Screensaver {
    private val SOMNAMBULATOR = ComponentName("com.android.systemui", "com.android.systemui.Somnambulator")

    /** Our screensaver while it's showing, so a phone press can end it the way a remote key does. */
    @Volatile var running: android.service.dreams.DreamService? = null

    /** Ends our screensaver if it's up. True if it was. */
    fun end(): Boolean {
        val d = running ?: return false
        running = null
        android.os.Handler(android.os.Looper.getMainLooper()).post { try { d.finish() } catch (e: Exception) { } }
        return true
    }

    fun start(ctx: Context): Boolean = try {
        ctx.startActivity(Intent(Intent.ACTION_MAIN).setComponent(SOMNAMBULATOR).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (e: ActivityNotFoundException) {
        false
    } catch (e: SecurityException) {
        false
    }
}
