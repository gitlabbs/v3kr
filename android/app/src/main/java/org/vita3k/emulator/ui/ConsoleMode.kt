package org.vita3k.emulator.ui

import android.content.Context
import android.hardware.input.InputManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DelegatingNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import kotlinx.coroutines.launch

/**
 * "Console mode": the whole app can be driven with a gamepad.
 * A = select, B = back, D-pad / left stick = move focus. On automatically while a gamepad is
 * connected; a switch in Settings > Controls turns it off.
 */
object ConsoleMode {
    private const val PREFS = "console_mode"
    private const val KEY_ENABLED = "enabled"

    @JvmStatic
    fun enabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, true)

    fun setEnabled(context: Context, value: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ENABLED, value).apply()
    }

    /** a real (non-virtual) gamepad is connected */
    @JvmStatic
    fun gamepadConnected(): Boolean {
        for (id in InputDevice.getDeviceIds()) {
            val d = InputDevice.getDevice(id) ?: continue
            if (d.isVirtual) continue
            val s = d.sources
            if ((s and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
                (s and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
            ) return true
        }
        return false
    }

    /** true while a screen needs the raw buttons (binding capture): no A/B remap then */
    @Volatile
    @JvmStatic
    var suspended = false

    // the gamepad's own keyboard is used (decided each time a keyboard opens: pad connected and the last input came from the pad)
    private val padKb = androidx.compose.runtime.mutableStateOf(false)

    @JvmStatic
    fun setPadKeyboard(value: Boolean) {
        padKb.value = value
    }

    @JvmStatic
    fun padKeyboard(): Boolean = true

    @JvmStatic
    fun active(context: Context): Boolean = !suspended && enabled(context) && gamepadConnected()

    @JvmStatic
    fun isController(source: Int): Boolean =
        (source and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
            (source and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK ||
            (source and InputDevice.SOURCE_DPAD) == InputDevice.SOURCE_DPAD

    /** A -> DPAD_CENTER, B -> BACK; other keys unchanged */
    @JvmStatic
    fun mapKey(event: KeyEvent): KeyEvent {
        val code = when (event.keyCode) {
            KeyEvent.KEYCODE_BUTTON_A -> KeyEvent.KEYCODE_DPAD_CENTER
            KeyEvent.KEYCODE_BUTTON_B -> KeyEvent.KEYCODE_BACK
            KeyEvent.KEYCODE_BUTTON_Y -> KeyEvent.KEYCODE_MENU
            KeyEvent.KEYCODE_BUTTON_L1 -> KeyEvent.KEYCODE_PAGE_UP
            KeyEvent.KEYCODE_BUTTON_R1 -> KeyEvent.KEYCODE_PAGE_DOWN
            else -> return event
        }
        return KeyEvent(
            event.downTime, event.eventTime, event.action, code, event.repeatCount,
            event.metaState, event.deviceId, event.scanCode, event.flags, event.source
        )
    }

    /**
     * Turns the left stick into D-pad key presses with auto-repeat. [send] gets down/up events.
     */
    class StickNavigator(private val send: (KeyEvent) -> Unit) {
        private val handler = Handler(Looper.getMainLooper())
        private var heldKey = 0
        private var deviceId = 0
        private var downTime = 0L

        private val repeat = object : Runnable {
            override fun run() {
                if (heldKey == 0) return
                emit(KeyEvent.ACTION_DOWN, 1)
                handler.postDelayed(this, 130)
            }
        }

        private fun emit(action: Int, count: Int) {
            val now = SystemClock.uptimeMillis()
            send(KeyEvent(downTime, now, action, heldKey, count, 0, deviceId, 0, 0, InputDevice.SOURCE_DPAD))
        }

        fun onMotion(event: MotionEvent): Boolean {
            if (event.action != MotionEvent.ACTION_MOVE) return false
            val x = event.getAxisValue(MotionEvent.AXIS_X)
            val y = event.getAxisValue(MotionEvent.AXIS_Y)
            val key = when {
                Math.abs(x) < 0.55f && Math.abs(y) < 0.55f -> 0
                Math.abs(x) > Math.abs(y) -> if (x > 0) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT
                else -> if (y > 0) KeyEvent.KEYCODE_DPAD_DOWN else KeyEvent.KEYCODE_DPAD_UP
            }
            if (key == heldKey) return key != 0
            if (heldKey != 0) {
                handler.removeCallbacks(repeat)
                emit(KeyEvent.ACTION_UP, 0)
            }
            heldKey = key
            if (key != 0) {
                deviceId = event.deviceId
                downTime = SystemClock.uptimeMillis()
                emit(KeyEvent.ACTION_DOWN, 0)
                handler.postDelayed(repeat, 380)
            }
            return key != 0
        }

        fun release() {
            if (heldKey != 0) {
                handler.removeCallbacks(repeat)
                emit(KeyEvent.ACTION_UP, 0)
                heldKey = 0
            }
        }
    }

    /** listener so the UI can react to a gamepad being plugged in or out */
    fun register(context: Context, onChange: () -> Unit): InputManager.InputDeviceListener {
        val im = context.getSystemService(Context.INPUT_SERVICE) as InputManager
        val l = object : InputManager.InputDeviceListener {
            override fun onInputDeviceAdded(deviceId: Int) = onChange()
            override fun onInputDeviceRemoved(deviceId: Int) = onChange()
            override fun onInputDeviceChanged(deviceId: Int) = onChange()
        }
        im.registerInputDeviceListener(l, Handler(Looper.getMainLooper()))
        return l
    }

    fun unregister(context: Context, l: InputManager.InputDeviceListener) {
        (context.getSystemService(Context.INPUT_SERVICE) as InputManager).unregisterInputDeviceListener(l)
    }
}

/** Ripple plus a coloured frame around the element that has keyboard / gamepad focus. */
private class FocusRingFactory(
    private val ring: Color,
    private val ripple: IndicationNodeFactory
) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode =
        FocusRingNode(interactionSource, ring, ripple)

    override fun equals(other: Any?) = other is FocusRingFactory && other.ring == ring
    override fun hashCode() = ring.hashCode()
}

private class FocusRingNode(
    private val source: InteractionSource,
    private val ring: Color,
    rippleFactory: IndicationNodeFactory
) : DelegatingNode(), DrawModifierNode {
    private var focused = false

    init {
        delegate(rippleFactory.create(source))
    }

    override fun onAttach() {
        coroutineScope.launch {
            source.interactions.collect {
                when (it) {
                    is FocusInteraction.Focus -> { focused = true; invalidateDraw() }
                    is FocusInteraction.Unfocus -> { focused = false; invalidateDraw() }
                    else -> {}
                }
            }
        }
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        if (focused) {
            // a bold two-colour frame (white outside, theme colour inside) that stays visible on any background
            val corner = CornerRadius(12.dp.toPx())
            drawRoundRect(color = ring.copy(alpha = 0.16f), cornerRadius = corner)
            val wo = 6.dp.toPx()
            drawRoundRect(
                color = Color.White,
                topLeft = androidx.compose.ui.geometry.Offset(wo / 2, wo / 2),
                size = androidx.compose.ui.geometry.Size(size.width - wo, size.height - wo),
                cornerRadius = corner,
                style = Stroke(width = wo)
            )
            val wi = 3.dp.toPx()
            val o = 1.5.dp.toPx() + wi / 2
            drawRoundRect(
                color = ring,
                topLeft = androidx.compose.ui.geometry.Offset(o, o),
                size = androidx.compose.ui.geometry.Size(size.width - 2 * o, size.height - 2 * o),
                cornerRadius = corner,
                style = Stroke(width = wi)
            )
        }
    }
}

@Composable
fun ConsoleFocusIndication(content: @Composable () -> Unit) {
    val ring = MaterialTheme.colorScheme.primary
    val factory = FocusRingFactory(ring, ripple())
    CompositionLocalProvider(LocalIndication provides factory, content = content)
}


/** Same A / B / stick handling for the window of a dialog or bottom sheet (they are separate windows). */
private class ConsoleWindowCallback(
    private val base: android.view.Window.Callback,
    private val context: Context
) : android.view.Window.Callback by base {
    private val stick = ConsoleMode.StickNavigator { base.dispatchKeyEvent(it) }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (ConsoleMode.isController(event.source) && ConsoleMode.active(context)) {
            val m = ConsoleMode.mapKey(event)
            if (m !== event) return base.dispatchKeyEvent(m)
        }
        return base.dispatchKeyEvent(event)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (ConsoleMode.isController(event.source)) {
            if (ConsoleMode.active(context)) stick.onMotion(event) else stick.release()
        }
        return base.dispatchGenericMotionEvent(event)
    }
}

@Composable
fun ConsoleDialogKeys() {
    val view = androidx.compose.ui.platform.LocalView.current
    androidx.compose.runtime.DisposableEffect(view) {
        var v: Any? = view
        var window: android.view.Window? = null
        while (v is android.view.View) {
            if (v is androidx.compose.ui.window.DialogWindowProvider) { window = v.window; break }
            v = v.parent
        }
        window?.let { w ->
            val cb = w.callback
            if (cb != null && cb !is ConsoleWindowCallback) w.callback = ConsoleWindowCallback(cb, view.context)
        }
        onDispose {}
    }
}

/** Marks the screen as needing raw gamepad buttons while it is shown. */
@Composable
fun ConsoleSuspendWhileShown() {
    androidx.compose.runtime.DisposableEffect(Unit) {
        ConsoleMode.suspended = true
        onDispose { ConsoleMode.suspended = false }
    }
}


/**
 * A dropdown menu. With a gamepad it is shown as a dialog (a separate popup window would not get the
 * A / B remap); otherwise it is the usual anchored menu.
 */
@Composable
fun ConsoleDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: androidx.compose.ui.Modifier = androidx.compose.ui.Modifier,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    if (expanded && ConsoleMode.active(context)) {
        androidx.compose.ui.window.Dialog(onDismissRequest = onDismissRequest) {
            org.vita3k.emulator.ui.theme.ApplyDialogDim()
            val first = remember { androidx.compose.ui.focus.FocusRequester() }
            androidx.compose.runtime.LaunchedEffect(Unit) {
                kotlinx.coroutines.delay(150)
                runCatching { first.requestFocus() }
            }
            androidx.compose.material3.Surface(
                shape = MaterialTheme.shapes.extraLarge,
                color = MaterialTheme.colorScheme.surfaceContainerHigh
            ) {
                androidx.compose.foundation.layout.Column(
                    modifier = Modifier
                        .focusRequester(first)
                        .focusGroup()
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(vertical = 8.dp),
                    content = content
                )
            }
        }
    } else {
        androidx.compose.material3.DropdownMenu(
            expanded = expanded,
            onDismissRequest = onDismissRequest,
            modifier = modifier,
            content = content
        )
    }
}

/** Gamepad Y (mapped to MENU) on the focused element = the same as a long press. */
fun Modifier.consoleLongPress(onLongClick: () -> Unit): Modifier = this.onPreviewKeyEvent { e ->
    if (e.key == Key.Menu) {
        if (e.type == KeyEventType.KeyUp) onLongClick()
        true
    } else false
}

/** Puts focus on the first focusable element of the screen when a gamepad is in use. */
@Composable
fun Modifier.consoleAutoFocus(): Modifier {
    val fr = remember { FocusRequester() }
    val context = androidx.compose.ui.platform.LocalContext.current
    androidx.compose.runtime.LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(300)
        if (ConsoleMode.active(context)) runCatching { fr.requestFocus() }
    }
    return this.focusRequester(fr).focusGroup()
}
