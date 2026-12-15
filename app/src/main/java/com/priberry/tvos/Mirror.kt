package com.priberry.tvos

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent

/**
 * The TV's own screen-mirroring (Miracast) receiver. A Windows laptop (Win + K) or an Android phone
 * (Cast / Smart View) can show its screen on the TV while it's open. Chromecast needs nothing opened.
 */
object Mirror {
    private val RECEIVERS = listOf(
        "com.xiaomi.mitv.smartshare", // Xiaomi Mi TV: "Miracast"
    )

    fun available(context: Context): Boolean = RECEIVERS.any { intentFor(context, it) != null }

    fun open(context: Context): Boolean {
        for (pkg in RECEIVERS) {
            val intent = intentFor(context, pkg) ?: continue
            try {
                context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return true
            } catch (e: ActivityNotFoundException) {
                // Try the next.
            } catch (e: SecurityException) {
                // Try the next.
            }
        }
        return false
    }

    private fun intentFor(context: Context, pkg: String): Intent? {
        val pm = context.packageManager
        return pm.getLeanbackLaunchIntentForPackage(pkg) ?: pm.getLaunchIntentForPackage(pkg)
    }
}
