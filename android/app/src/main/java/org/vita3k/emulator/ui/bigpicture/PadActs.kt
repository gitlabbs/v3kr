package org.vita3k.emulator.ui.bigpicture

import android.os.Handler
import android.os.Looper
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import kotlinx.coroutines.flow.MutableSharedFlow
import org.vita3k.emulator.ui.bigpicture.BigPicture.Act

/**
 * Gamepad buttons and sticks turned into [Act] values with auto-repeat for the directions. One instance per
 * screen that wants the gamepad for itself (Big Picture, the on-screen keyboard); the screen sets [visible]
 * while it is on top and the activity hands every key / motion event to [onKey] / [onMotion].
 */
class PadActs {
    /** actions for the screen */
    val acts = MutableSharedFlow<Act>(extraBufferCapacity = 64)

    /** set by the screen while it is on top: only then the keys are taken */
    @Volatile
    var visible = false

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
            KeyEvent.KEYCODE_BUTTON_Y -> Act.Menu
            KeyEvent.KEYCODE_BUTTON_START -> Act.Start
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
