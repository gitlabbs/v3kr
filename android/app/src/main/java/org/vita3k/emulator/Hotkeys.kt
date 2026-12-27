package org.vita3k.emulator

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** What a gamepad hotkey can do while a game is running. */
enum class HotkeyAction(val prefKey: String, val labelRes: Int) {
    PAUSE_MENU("pause", R.string.hk_pause),
    TOUCH("touch", R.string.hk_touch),
    SCREENSHOT("shot", R.string.hk_shot),
    RECORD("rec", R.string.hk_rec)
}

/**
 * Either a long press of one button ([hold]) or a pair: [a] held, then [b] pressed (and, with [anyOrder],
 * also [b] held, then [a] pressed).
 */
data class HotkeyBinding(val hold: Boolean, val a: Int, val b: Int = 0, val anyOrder: Boolean = false) {
    fun encode(): String = if (hold) "H:$a" else "P:$a,$b,${if (anyOrder) 1 else 0}"

    fun sameTrigger(o: HotkeyBinding): Boolean = when {
        hold && o.hold -> a == o.a
        !hold && !o.hold -> (a == o.a && b == o.b) || ((anyOrder || o.anyOrder) && a == o.b && b == o.a)
        else -> false
    }

    fun keys(): List<Int> = if (hold) listOf(a) else listOf(a, b)

    companion object {
        fun decode(s: String): HotkeyBinding? = try {
            when {
                s.startsWith("H:") -> HotkeyBinding(true, s.substring(2).toInt())
                s.startsWith("P:") -> {
                    val p = s.substring(2).split(',')
                    HotkeyBinding(false, p[0].toInt(), p[1].toInt(), p.getOrNull(2) == "1")
                }
                else -> null
            }
        } catch (e: Exception) {
            null
        }
    }
}

/**
 * Analog triggers (L2 / R2) as buttons: some pads send them only as axes. A pad that sends both a key and an axis
 * is counted once: while the real key is held (or the axis already counted), the other source is ignored.
 */
class TriggerAxes {
    val down = HashSet<Int>()

    fun update(e: MotionEvent, keyHeld: Set<Int>, emit: (Int, Boolean) -> Unit) {
        check(KeyEvent.KEYCODE_BUTTON_L2, maxOf(e.getAxisValue(MotionEvent.AXIS_LTRIGGER), e.getAxisValue(MotionEvent.AXIS_BRAKE)), keyHeld, emit)
        check(KeyEvent.KEYCODE_BUTTON_R2, maxOf(e.getAxisValue(MotionEvent.AXIS_RTRIGGER), e.getAxisValue(MotionEvent.AXIS_GAS)), keyHeld, emit)
    }

    private fun check(code: Int, v: Float, keyHeld: Set<Int>, emit: (Int, Boolean) -> Unit) {
        val isDown = code in down
        if (!isDown && v > 0.6f && code !in keyHeld) {
            down.add(code)
            emit(code, true)
        } else if (isDown && v < 0.3f) {
            down.remove(code)
            emit(code, false)
        }
    }

    fun clear() = down.clear()
}

fun interface HotkeyRunner {
    fun run(action: HotkeyAction)
}

object Hotkeys {
    const val HOLD_MS = 800L
    private const val PREFS = "hotkeys"
    private const val OFF = "-"

    private fun defaults(): Map<HotkeyAction, HotkeyBinding?> = mapOf(
        HotkeyAction.PAUSE_MENU to HotkeyBinding(false, KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_BUTTON_START),
        HotkeyAction.TOUCH to HotkeyBinding(false, KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_BUTTON_SELECT),
        HotkeyAction.SCREENSHOT to HotkeyBinding(true, KeyEvent.KEYCODE_BUTTON_SELECT),
        HotkeyAction.RECORD to HotkeyBinding(true, KeyEvent.KEYCODE_BUTTON_START)
    )

    /** the current bindings (null = switched off); read by the key handler and by the settings screen */
    var bindings by mutableStateOf(defaults())
        private set

    @Volatile
    private var loaded = false

    fun ensure(context: Context) {
        if (loaded) return
        loaded = true
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val map = defaults().toMutableMap()
        for (action in HotkeyAction.values()) {
            val raw = prefs.getString(action.prefKey, null) ?: continue
            map[action] = if (raw == OFF) null else HotkeyBinding.decode(raw) ?: map[action]
        }
        bindings = map
    }

    fun set(context: Context, action: HotkeyAction, binding: HotkeyBinding?) {
        ensure(context)
        bindings = bindings + (action to binding)
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(action.prefKey, binding?.encode() ?: OFF).apply()
    }

    fun resetToDefault(context: Context, action: HotkeyAction) {
        ensure(context)
        bindings = bindings + (action to defaults()[action])
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove(action.prefKey).apply()
    }

    fun resetAll(context: Context) {
        for (action in HotkeyAction.values()) resetToDefault(context, action)
    }

    /** the action that already uses this trigger, ignoring [except] */
    fun conflictOf(binding: HotkeyBinding, except: HotkeyAction): HotkeyAction? =
        bindings.entries.firstOrNull { (act, b) -> act != except && b != null && b.sameTrigger(binding) }?.key

    // ---- button names ----------------------------------------------------------------------------------------

    fun isCapturable(code: Int): Boolean =
        code != KeyEvent.KEYCODE_BUTTON_MODE &&
            (KeyEvent.isGamepadButton(code) ||
                code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN ||
                code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT)

    fun keyName(code: Int, ps: Boolean): String = when (code) {
        KeyEvent.KEYCODE_BUTTON_A -> if (ps) "\u2715" else "A"
        KeyEvent.KEYCODE_BUTTON_B -> if (ps) "\u25CB" else "B"
        KeyEvent.KEYCODE_BUTTON_X -> if (ps) "\u25A1" else "X"
        KeyEvent.KEYCODE_BUTTON_Y -> if (ps) "\u25B3" else "Y"
        KeyEvent.KEYCODE_BUTTON_L1 -> "L1"
        KeyEvent.KEYCODE_BUTTON_R1 -> "R1"
        KeyEvent.KEYCODE_BUTTON_L2 -> "L2"
        KeyEvent.KEYCODE_BUTTON_R2 -> "R2"
        KeyEvent.KEYCODE_BUTTON_THUMBL -> "L3"
        KeyEvent.KEYCODE_BUTTON_THUMBR -> "R3"
        KeyEvent.KEYCODE_BUTTON_SELECT -> "SELECT"
        KeyEvent.KEYCODE_BUTTON_START -> "START"
        KeyEvent.KEYCODE_DPAD_UP -> "\u2191"
        KeyEvent.KEYCODE_DPAD_DOWN -> "\u2193"
        KeyEvent.KEYCODE_DPAD_LEFT -> "\u2190"
        KeyEvent.KEYCODE_DPAD_RIGHT -> "\u2192"
        else -> KeyEvent.keyCodeToString(code).removePrefix("KEYCODE_BUTTON_").removePrefix("KEYCODE_")
    }

    // ---- the key handler (main thread) -----------------------------------------------------------------------

    private val handler = Handler(Looper.getMainLooper())
    private val held = LinkedHashSet<Int>()
    private val swallowed = HashSet<Int>()
    private val holdTimers = HashMap<Int, Runnable>()
    private val realDown = HashSet<Int>()
    private val axes = TriggerAxes()

    private fun isController(source: Int): Boolean =
        (source and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
            (source and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK

    private fun used(code: Int): Boolean = bindings.values.any { it != null && code in it.keys() }

    private fun cancelTimers() {
        for (r in holdTimers.values) handler.removeCallbacks(r)
        holdTimers.clear()
    }

    /** forget everything that is held (the window lost focus, a menu opened, ...) */
    fun reset() {
        cancelTimers()
        held.clear()
        swallowed.clear()
        realDown.clear()
        axes.clear()
    }

    /**
     * @return true when the event was taken by a hotkey (the second button of a pair is not passed to the game).
     * The first button of a pair and the held button of a long press still reach the game.
     */
    fun onKey(event: KeyEvent, runner: HotkeyRunner): Boolean {
        if (!isController(event.source)) return false
        val code = event.keyCode
        if (event.action == KeyEvent.ACTION_DOWN) realDown.add(code)
        else if (event.action == KeyEvent.ACTION_UP) realDown.remove(code)
        if (code in axes.down) return false // this trigger is already counted from its axis
        return handle(code, event.action, event.repeatCount, runner)
    }

    /** analog triggers of pads that report them only as axes */
    fun onMotion(event: MotionEvent, runner: HotkeyRunner) {
        if (!isController(event.source)) return
        axes.update(event, realDown) { code, isDown ->
            handle(code, if (isDown) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP, 0, runner)
        }
    }

    private fun handle(code: Int, action: Int, repeat: Int, runner: HotkeyRunner): Boolean {
        when (action) {
            KeyEvent.ACTION_DOWN -> {
                if (repeat != 0) return code in swallowed
                if (!used(code)) return false
                for ((act, b) in bindings) {
                    if (b == null || b.hold) continue
                    val hit = (code == b.b && b.a in held) || (b.anyOrder && code == b.a && b.b in held)
                    if (hit) {
                        cancelTimers()
                        swallowed.add(code)
                        runner.run(act)
                        return true
                    }
                }
                held.add(code)
                for ((act, b) in bindings) {
                    if (b == null || !b.hold || b.a != code) continue
                    val r = Runnable {
                        holdTimers.remove(code)
                        if (code in held && held.size == 1) runner.run(act)
                    }
                    holdTimers[code]?.let { handler.removeCallbacks(it) }
                    holdTimers[code] = r
                    handler.postDelayed(r, HOLD_MS)
                }
                return false
            }
            KeyEvent.ACTION_UP -> {
                holdTimers.remove(code)?.let { handler.removeCallbacks(it) }
                held.remove(code)
                return swallowed.remove(code)
            }
        }
        return false
    }
}

/** Records the gesture for a new hotkey: the settings dialog sets [target]; the dialog window feeds the keys. */
object HotkeyRecorder {
    var target by mutableStateOf<HotkeyAction?>(null)
        private set

    /** the buttons pressed so far, in the order they were pressed (for the dialog) */
    var pressed by mutableStateOf<List<Int>>(emptyList())
        private set

    /** string resource of the last mistake, 0 = none */
    var errorRes by mutableStateOf(0)
        private set

    var anyOrder by mutableStateOf(false)

    private var onResult: ((HotkeyBinding) -> Unit)? = null
    private val downAt = HashMap<Int, Long>()
    private val upAt = HashMap<Int, Long>()
    private val order = ArrayList<Int>()
    private val down = HashSet<Int>()

    fun start(action: HotkeyAction, callback: (HotkeyBinding) -> Unit) {
        clear()
        errorRes = 0
        anyOrder = Hotkeys.bindings[action]?.takeIf { !it.hold }?.anyOrder ?: false
        onResult = callback
        target = action
    }

    fun cancel() {
        target = null
        onResult = null
        clear()
    }

    private fun clear() {
        downAt.clear(); upAt.clear(); order.clear(); down.clear(); realDown.clear(); axes.clear()
        pressed = emptyList()
    }

    private val realDown = HashSet<Int>()
    private val axes = TriggerAxes()

    /** @return true when the key was taken (every gamepad key while the dialog is open) */
    fun onKey(event: KeyEvent): Boolean {
        if (target == null) return false
        val source = event.source
        val pad = (source and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
            (source and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
        val code = event.keyCode
        // the Guide / Home button can not be bound to anything: from the pad it closes the dialog (like "Cancel")
        if (pad && code == KeyEvent.KEYCODE_BUTTON_MODE) {
            if (event.action == KeyEvent.ACTION_UP) cancel()
            return true
        }
        if (!pad || !Hotkeys.isCapturable(code)) return false
        if (event.action == KeyEvent.ACTION_DOWN) realDown.add(code) else if (event.action == KeyEvent.ACTION_UP) realDown.remove(code)
        if (code in axes.down) return true
        handle(code, event.action == KeyEvent.ACTION_DOWN, event.action == KeyEvent.ACTION_UP, event.repeatCount)
        return true
    }

    /** L2 / R2 of pads that send them only as axes */
    fun onMotion(event: MotionEvent) {
        if (target == null) return
        axes.update(event, realDown) { code, isDown -> handle(code, isDown, !isDown, 0) }
    }

    private fun handle(code: Int, isDown: Boolean, isUp: Boolean, repeat: Int) {
        val now = SystemClock.uptimeMillis()
        if (isDown) {
            if (repeat == 0 && down.add(code)) {
                errorRes = 0
                if (code !in order) order.add(code)
                downAt[code] = now
                upAt.remove(code)
                pressed = order.toList()
            }
        } else if (isUp && down.remove(code)) {
            upAt[code] = now
            if (down.isEmpty()) finish()
        }
    }

    private fun finish() {
        val keys = order.toList()
        val result: HotkeyBinding? = when {
            keys.isEmpty() -> null
            keys.size == 1 -> {
                val held = (upAt[keys[0]] ?: 0L) - (downAt[keys[0]] ?: 0L)
                if (held >= 500L) HotkeyBinding(true, keys[0]) else { errorRes = R.string.hk_err_single; null }
            }
            else -> {
                val first = keys[0]
                val second = keys[1]
                val overlapped = (downAt[second] ?: 0L) < (upAt[first] ?: 0L)
                if (overlapped) HotkeyBinding(false, first, second, anyOrder) else { errorRes = R.string.hk_err_pair; null }
            }
        }
        order.clear(); downAt.clear(); upAt.clear()
        if (result != null) {
            val cb = onResult
            target = null
            onResult = null
            pressed = emptyList()
            cb?.invoke(result)
        }
    }
}
