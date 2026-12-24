package org.vita3k.emulator.ui.bigpicture

import android.content.Context
import android.hardware.input.InputManager
import android.os.Handler
import android.os.Looper
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.flow.MutableSharedFlow

/**
 * Big Picture: the full-screen gamepad mode of the app.
 *
 * Input does not go through Compose focus: the activity hands every gamepad key and stick move to
 * [onKey] / [onMotion], which turn them into [Act] values; the Big Picture screen moves its own,
 * always visible cursor on those.
 */
object BigPicture {
    enum class Act { Up, Down, Left, Right, Select, Back, Menu, Secondary, Prev, Next, Rotate, Start }

    private const val PREFS = "big_picture"
    private const val KEY_AUTO = "auto"
    private const val KEY_LAYOUT = "layout"
    private const val KEY_THEME_BG = "theme_bg"

    private val pad = PadActs()

    /** actions for the screen */
    val acts get() = pad.acts

    /** a real gamepad is connected (kept up to date by the device listener) */
    var padConnected by mutableStateOf(false)
        private set

    /** the mode opens by itself when a gamepad is connected */
    var auto by mutableStateOf(true)
        private set

    /** gamepad layout used for button names: 0 = not chosen yet (asked on the first entry), 1 = Xbox, 2 = PlayStation */
    var layout by mutableStateOf(0)
        private set

    fun setLayout(context: Context, value: Int) {
        layout = value
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY_LAYOUT, value).apply()
    }

    /** the name of a button as the chosen layout calls it; names are given in the Xbox way (A B X Y, L1/R1) */
    fun btn(xbox: String): String = if (layout != 2) xbox else when (xbox) {
        "A" -> "\u2715"
        "B" -> "\u25CB"
        "X" -> "\u25A1"
        "Y" -> "\u25B3"
        else -> xbox
    }

    /** the background is the picture of the chosen Live theme (otherwise the plain dark one) */
    var themeBg by mutableStateOf(true)
        private set

    fun setThemeBg(context: Context, value: Boolean) {
        themeBg = value
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_THEME_BG, value).apply()
    }

    /** opened with the button, works without a gamepad */
    var manual by mutableStateOf(false)

    /** closed with B / the exit item: stays closed until the gamepad is replugged or the button is pressed */
    var dismissed by mutableStateOf(false)

    /** set by the screen while it is on top: only then the activity gives the keys to Big Picture */
    var visible: Boolean
        get() = pad.visible
        set(value) { pad.visible = value }

    fun releaseAll() = pad.releaseAll()

    fun onKey(e: android.view.KeyEvent): Boolean = pad.onKey(e)

    fun onMotion(e: android.view.MotionEvent): Boolean = pad.onMotion(e)

    private var listener: InputManager.InputDeviceListener? = null

    fun init(context: Context) {
        auto = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_AUTO, true)
        layout = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_LAYOUT, 0)
        themeBg = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_THEME_BG, true)
        refreshPads()
        if (listener != null) return
        val im = context.applicationContext.getSystemService(Context.INPUT_SERVICE) as InputManager
        val l = object : InputManager.InputDeviceListener {
            override fun onInputDeviceAdded(deviceId: Int) = refreshPads()
            override fun onInputDeviceRemoved(deviceId: Int) = refreshPads()
            override fun onInputDeviceChanged(deviceId: Int) = refreshPads()
        }
        im.registerInputDeviceListener(l, Handler(Looper.getMainLooper()))
        listener = l
    }

    fun setAuto(context: Context, value: Boolean) {
        auto = value
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_AUTO, value).apply()
    }

    /** the on-screen button: open now (even without a gamepad) */
    fun open() {
        dismissed = false
        manual = true
    }

    fun close() {
        dismissed = true
        manual = false
    }

    private fun refreshPads() {
        var found = false
        for (id in InputDevice.getDeviceIds()) {
            val d = InputDevice.getDevice(id) ?: continue
            if (d.isVirtual) continue
            val s = d.sources
            if ((s and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
                (s and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
            ) {
                found = true
                break
            }
        }
        if (!found) dismissed = false // a new connection opens the mode again
        padConnected = found
    }
}
