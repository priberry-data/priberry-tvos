package com.priberry.tvos

import android.content.Intent
import android.content.pm.PackageManager
import android.accessibilityservice.AccessibilityService
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent

/**
 * Hold Menu (≡) on the remote, anywhere, and the control panel slides in over whatever is playing.
 *
 * It only looks at key presses (see res/xml/key_service.xml: no screen content, no screen events).
 * A short Menu press still reaches the app as normal; only a hold opens the panel. While the panel is
 * open, Menu closes it, and Home closes it on the way home.
 */
class KeyService : AccessibilityService() {

    private lateinit var panel: ControlPanel
    var still: StillWatching? = null
        private set
    private val handler = Handler(Looper.getMainLooper())
    private var menuDown = false
    /** This press of Menu opened the panel (so letting go must not close it again). */
    private var pressOpened = false
    /** This press of Menu began with the panel open, so letting go closes it. */
    private var closeOnUp = false

    private val hold = Runnable {
        if (menuDown && !panel.isOpen) {
            pressOpened = true
            panel.open()
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        panel = ControlPanel(this)
        instance = this
        Brightness.bind(this)
        still = StillWatching(this).also { it.start() }
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (!::panel.isInitialized) return false
        // Every press says someone is here; a press that answers "Still watching?" goes no further.
        if (still?.onKey(event) == true) return true
        when (event.keyCode) {
            KeyEvent.KEYCODE_MENU -> {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    if (menuDown) {
                        // The remote repeating a held key: that is a hold, whatever the clock says.
                        if (!closeOnUp && !pressOpened && (event.repeatCount > 0 || event.flags and KeyEvent.FLAG_LONG_PRESS != 0)) {
                            handler.removeCallbacks(hold)
                            hold.run()
                        }
                        return pressOpened || closeOnUp
                    }
                    menuDown = true
                    pressOpened = false
                    closeOnUp = panel.isOpen
                    if (closeOnUp) return true
                    handler.postDelayed(hold, HOLD_MS)
                    return false
                }
                if (event.action == KeyEvent.ACTION_UP) {
                    menuDown = false
                    handler.removeCallbacks(hold)
                    if (closeOnUp) {
                        closeOnUp = false
                        panel.close()
                        return true
                    }
                    return pressOpened
                }
            }
            KeyEvent.KEYCODE_HOME -> {
                if (panel.isOpen && event.action == KeyEvent.ACTION_DOWN) panel.close()
                // Where the TV's own launcher still owns Home (nothing is switched off on a new TV),
                // Home opens Priberry instead. Where Priberry is the home already, nothing changes.
                if (!isDefaultHome()) {
                    if (event.action == KeyEvent.ACTION_UP) {
                        startActivity(Intent(this, HomeActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
                    }
                    return true
                }
            }
        }
        return false
    }

    private fun isDefaultHome(): Boolean =
        packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY)
            ?.activityInfo?.packageName == packageName

    /** From the phone page or the home: open or close the panel without the remote. */
    fun togglePanel() = handler.post { if (panel.isOpen) panel.close() else panel.open() }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        still?.stop()
        if (::panel.isInitialized) panel.close(now = true)
        if (instance === this) instance = null
        super.onDestroy()
    }

    companion object {
        private const val HOLD_MS = 450L

        /** The running service, when turned on in Settings > Accessibility. */
        @Volatile var instance: KeyService? = null
            private set
    }
}
