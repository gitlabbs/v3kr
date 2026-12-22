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
    enum class Act { Up, Down, Left, Right, Select, Back, Menu, Secondary, Prev, Next, Rotate }

    private const val PREFS = "big_picture"
    private const val KEY_AUTO = "auto"

    /** actions for the screen */
    val acts = MutableSharedFlow<Act>(extraBufferCapacity = 64)

    /** a real gamepad is connected (kept up to date by the device listener) */
    var padConnected by mutableStateOf(false)
        private set

    /** the mode opens by itself when a gamepad is connected */
    var auto by mutableStateOf(true)
        private set

    /** opened with the button, works without a gamepad */
    var manual by mutableStateOf(false)

    /** closed with B / the exit item: stays closed until the gamepad is replugged or the button is pressed */
    var dismissed by mutableStateOf(false)

    /** set by the screen while it is on top: only then the activity gives the keys to Big Picture */
    @Volatile
    var visible = false

    private var listener: InputManager.InputDeviceListener? = null

    fun init(context: Context) {
        auto = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_AUTO, true)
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

    // ---- input ----

    private val handler = Handler(Looper.getMainLooper())
    private var keyDir: Act? = null
    private var hatDir: Act? = null
    private var stickDir: Act? = null
    private var repeating: Act? = null

    private val repeatRun = object : Runnable {
        override fun run() {
            val d = repeating ?: return
            acts.tryEmit(d)
            handler.postDelayed(this, 110)
        }
    }

    private fun updateHold() {
        val d = keyDir ?: hatDir ?: stickDir
        if (d == repeating) return
        handler.removeCallbacks(repeatRun)
        repeating = d
        if (d != null) {
            acts.tryEmit(d)
            handler.postDelayed(repeatRun, 380)
        }
    }

    fun releaseAll() {
        keyDir = null; hatDir = null; stickDir = null
        updateHold()
    }

    private fun isController(source: Int): Boolean =
        (source and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
            (source and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK ||
            (source and InputDevice.SOURCE_DPAD) == InputDevice.SOURCE_DPAD

    /** @return true when Big Picture used (consumed) the key */
    fun onKey(e: KeyEvent): Boolean {
        if (!visible || !isController(e.source)) return false
        val down = e.action == KeyEvent.ACTION_DOWN
        val dir = when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> Act.Up
            KeyEvent.KEYCODE_DPAD_DOWN -> Act.Down
            KeyEvent.KEYCODE_DPAD_LEFT -> Act.Left
            KeyEvent.KEYCODE_DPAD_RIGHT -> Act.Right
            else -> null
        }
        if (dir != null) {
            keyDir = if (down) dir else if (keyDir == dir) null else keyDir
            updateHold()
            return true
        }
        val act = when (e.keyCode) {
            KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER -> Act.Select
            KeyEvent.KEYCODE_BUTTON_B -> Act.Back
            KeyEvent.KEYCODE_BUTTON_Y, KeyEvent.KEYCODE_BUTTON_START -> Act.Menu
            KeyEvent.KEYCODE_BUTTON_X -> Act.Secondary
            KeyEvent.KEYCODE_BUTTON_L1 -> Act.Prev
            KeyEvent.KEYCODE_BUTTON_R1 -> Act.Next
            KeyEvent.KEYCODE_BUTTON_SELECT -> Act.Rotate
            else -> return false
        }
        if (down && e.repeatCount == 0) acts.tryEmit(act)
        return true
    }

    /** left stick and hat (D-pad reported as an axis) */
    fun onMotion(e: MotionEvent): Boolean {
        if (!visible || (e.source and InputDevice.SOURCE_JOYSTICK) != InputDevice.SOURCE_JOYSTICK) return false
        if (e.action != MotionEvent.ACTION_MOVE) return false
        val x = e.getAxisValue(MotionEvent.AXIS_X)
        val y = e.getAxisValue(MotionEvent.AXIS_Y)
        stickDir = when {
            Math.abs(x) < 0.55f && Math.abs(y) < 0.55f -> null
            Math.abs(x) > Math.abs(y) -> if (x > 0) Act.Right else Act.Left
            else -> if (y > 0) Act.Down else Act.Up
        }
        val hx = e.getAxisValue(MotionEvent.AXIS_HAT_X)
        val hy = e.getAxisValue(MotionEvent.AXIS_HAT_Y)
        hatDir = when {
            hx > 0.5f -> Act.Right
            hx < -0.5f -> Act.Left
            hy > 0.5f -> Act.Down
            hy < -0.5f -> Act.Up
            else -> null
        }
        updateHold()
        return true
    }
}
