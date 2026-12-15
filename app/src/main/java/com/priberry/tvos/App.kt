package com.priberry.tvos

import android.app.Application

/** Runs first in every process of the app (home, app list, screensaver). */
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        // Open the window session now, so it can't reset the animation speed after we set it.
        try { Class.forName("android.view.WindowManagerGlobal").getMethod("getWindowSession").invoke(null) } catch (e: Throwable) { }
        Motion.fix()
    }
}
