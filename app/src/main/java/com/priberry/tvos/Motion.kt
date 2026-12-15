package com.priberry.tvos

import android.animation.ValueAnimator
import android.util.Log

/**
 * Every animation in this app was timed on a TV whose animation speed is set to 0.5x, so its
 * durations are written doubled (360 ms plays as 180 ms). On a TV at the normal 1x they would play
 * twice as slowly. This sets this app's own animation speed to 0.5x, whatever the TV's setting, so
 * the app moves the same everywhere. If animations are switched off on the TV (0x), that is left
 * alone: someone switched them off on purpose.
 *
 * The speed lives in each process and is reset whenever a window session starts, so this runs at
 * start-up (App) and again when the home's window gets focus.
 */
object Motion {
    private const val SPEED = 0.5f

    fun fix() {
        val system = ValueAnimator.getDurationScale()
        if (system == 0f || system == SPEED) return
        try {
            ValueAnimator::class.java.getMethod("setDurationScale", Float::class.javaPrimitiveType).invoke(null, SPEED)
            Log.i("Priberry", "animation speed: TV $system, app $SPEED")
        } catch (e: Throwable) {
            Log.w("Priberry", "animation speed stays at the TV's $system")
        }
    }
}
