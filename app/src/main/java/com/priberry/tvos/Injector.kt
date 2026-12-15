package com.priberry.tvos

import android.os.SystemClock
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.view.KeyEvent
import java.io.BufferedReader
import java.io.InputStreamReader

/**
 * The phone remote's key presser. It does NOT run inside the home app: the home app starts it through the
 * TV's own debug connection (see AdbLink), as the shell user, which Android allows to press keys in any app:
 *
 *   CLASSPATH=<this apk> app_process / com.priberry.tvos.Injector
 *
 * It reads one command per line and presses nothing else:
 *   k <code>   a short press         d <code> / u <code>   hold down / let go
 *   t <text>   types text (the line is URL-encoded so spaces and symbols arrive intact)
 *   x <pkg> / e <pkg>   switches an app off / on, only if Speed.safeName allows it
 * Only the key codes in ALLOWED get through, even if something else is sent.
 */
object Injector {
    private val ALLOWED = setOf(
        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_HOME, KeyEvent.KEYCODE_MENU,
        KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_SEARCH, KeyEvent.KEYCODE_WAKEUP,
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
    )

    private lateinit var manager: Any
    private lateinit var inject: java.lang.reflect.Method

    @JvmStatic
    fun main(args: Array<String>) {
        val cls = Class.forName("android.hardware.input.InputManager")
        manager = cls.getMethod("getInstance").invoke(null)!!
        inject = cls.getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
        println("ready")
        System.out.flush()
        val input = BufferedReader(InputStreamReader(System.`in`))
        while (true) {
            val line = input.readLine() ?: break
            try {
                handle(line.trim())
                println("ok")
            } catch (e: Exception) {
                println("err")
            }
            System.out.flush()
        }
    }

    private fun handle(line: String) {
        if (line.length < 3) return
        val arg = line.substring(2)
        when (line[0]) {
            'k' -> arg.toInt().takeIf { it in ALLOWED }?.let { press(it, KeyEvent.ACTION_DOWN); press(it, KeyEvent.ACTION_UP) }
            'd' -> arg.toInt().takeIf { it in ALLOWED }?.let { hold(it) }
            'u' -> arg.toInt().takeIf { it in ALLOWED }?.let { release(it) }
            't' -> type(java.net.URLDecoder.decode(arg, "UTF-8").take(500))
            // Speed up: switch an app off or on. Arguments go to pm as a list, never through a shell.
            'x' -> if (Speed.safeName(arg) && (!BuildConfig.PUBLIC || Speed.known(arg) || thirdParty(arg)))
                Runtime.getRuntime().exec(arrayOf("pm", "disable-user", "--user", "0", arg)).waitFor()
            'e' -> if (Speed.safeName(arg)) Runtime.getRuntime().exec(arrayOf("pm", "enable", arg)).waitFor()
        }
    }

    private var downAt = 0L

    /** True for an app the owner installed (pm list packages -3), asked of the TV itself. */
    private fun thirdParty(pkg: String): Boolean {
        val p = Runtime.getRuntime().exec(arrayOf("pm", "list", "packages", "-3"))
        val listed = p.inputStream.bufferedReader().readLines().any { it.trim() == "package:$pkg" }
        p.waitFor()
        return listed
    }
    @Volatile private var holding = -1

    private fun hold(code: Int) {
        press(code, KeyEvent.ACTION_DOWN)
        holding = code
        val start = downAt
        Thread {
            // Like a real remote: first repeat after 400 ms, then every 50 ms, flagged long press at the first.
            Thread.sleep(400)
            var n = 1
            while (holding == code && downAt == start && n < 200) {
                val flags = if (n == 1) KeyEvent.FLAG_LONG_PRESS else 0
                send(KeyEvent(start, SystemClock.uptimeMillis(), KeyEvent.ACTION_DOWN, code, n, 0,
                    KeyCharacterMap.VIRTUAL_KEYBOARD, 0, flags, InputDevice.SOURCE_KEYBOARD))
                n++
                Thread.sleep(50)
            }
        }.start()
    }

    private fun release(code: Int) {
        holding = -1
        press(code, KeyEvent.ACTION_UP)
    }

    private fun press(code: Int, action: Int) {
        val now = SystemClock.uptimeMillis()
        if (action == KeyEvent.ACTION_DOWN) downAt = now
        send(KeyEvent(downAt, now, action, code, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD))
    }

    private fun type(text: String) {
        val map = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD)
        for (ch in text) {
            // Letters, digits and ordinary symbols map to key presses; anything else is skipped.
            val events = map.getEvents(charArrayOf(ch)) ?: continue
            for (e in events) send(KeyEvent.changeTimeRepeat(e, SystemClock.uptimeMillis(), 0))
        }
    }

    private fun send(e: KeyEvent) {
        inject.invoke(manager, e, 0) // 0: don't wait for the app
    }
}
