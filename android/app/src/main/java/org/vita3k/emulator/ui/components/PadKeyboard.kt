package org.vita3k.emulator.ui.components

import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Window
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import org.vita3k.emulator.ui.bigpicture.PadActs
import org.vita3k.emulator.ui.screens.emulation.KEY_BACKSPACE
import org.vita3k.emulator.ui.screens.emulation.KEY_CANCEL
import org.vita3k.emulator.ui.screens.emulation.KEY_ENTER
import org.vita3k.emulator.ui.screens.emulation.KEY_LEFT
import org.vita3k.emulator.ui.screens.emulation.KEY_RIGHT
import org.vita3k.emulator.ui.screens.emulation.OwnKeyboardPanel
import org.vita3k.emulator.ui.screens.emulation.OwnKeyboardSink

/** which device the person used last in the app: while it is the gamepad, text fields do not call the phone keyboard */
object PadInput {
    var pad by mutableStateOf(false)

    /** call for every real key event of a window: a gamepad key means the gamepad is in use */
    fun noteKey(e: KeyEvent) {
        val src = e.source
        if ((src and android.view.InputDevice.SOURCE_GAMEPAD) == android.view.InputDevice.SOURCE_GAMEPAD ||
            (src and android.view.InputDevice.SOURCE_JOYSTICK) == android.view.InputDevice.SOURCE_JOYSTICK
        ) pad = true
    }

    fun noteTouch(e: MotionEvent) {
        if (e.action == MotionEvent.ACTION_DOWN) pad = false
    }
}

/**
 * Wraps a text field of the app: when the last input was the gamepad the field is read-only (no phone keyboard)
 * and A / Enter on it opens the app's own keyboard in a dialog; by touch the field works as usual.
 * [content] gets the modifier to put first on the field and whether it must be read-only.
 */
@Composable
fun PadKeyboardHost(
    value: String,
    onValueChange: (String) -> Unit,
    title: String,
    enabled: Boolean = true,
    content: @Composable (Modifier, Boolean) -> Unit
) {
    var open by remember { mutableStateOf(false) }
    val padMode = PadInput.pad && enabled
    val mod = Modifier.onPreviewKeyEvent { e ->
        val code = e.nativeKeyEvent.keyCode
        if (padMode && e.type == KeyEventType.KeyDown &&
            (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_BUTTON_A)
        ) {
            open = true
            true
        } else false
    }
    content(mod, padMode)
    if (open) {
        PadKeyboardDialog(
            initial = value,
            title = title,
            onDone = { onValueChange(it); open = false },
            onCancel = { open = false }
        )
    }
}

/** the gamepad inside this dialog's own window goes to [pad] (the activity never sees these keys) */
@Composable
private fun DialogPad(pad: PadActs) {
    val view = LocalView.current
    if (view.isInEditMode) return
    DisposableEffect(view) {
        val provider = (view as? DialogWindowProvider) ?: (view.parent as? DialogWindowProvider)
        val window = provider?.window
        val original = window?.callback
        if (window != null && original != null) {
            pad.visible = true
            window.callback = object : Window.Callback by original {
                override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                    PadInput.noteKey(event)
                    return pad.onKey(event) || original.dispatchKeyEvent(event)
                }

                override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean =
                    pad.onMotion(event) || original.dispatchGenericMotionEvent(event)

                override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                    PadInput.noteTouch(event)
                    return original.dispatchTouchEvent(event)
                }
            }
        }
        onDispose {
            pad.visible = false
            pad.releaseAll()
            if (window != null && original != null) window.callback = original
        }
    }
}

/** The app's own keyboard (see OwnKeyboardPanel) editing a string: X / the key = erase, START = done, B = cancel. */
@Composable
fun PadKeyboardDialog(initial: String, title: String, onDone: (String) -> Unit, onCancel: () -> Unit) {
    var text by remember { mutableStateOf(initial) }
    var cur by remember { mutableIntStateOf(initial.length) }
    val pad = remember { PadActs() }
    val sink = remember {
        object : OwnKeyboardSink {
            override fun text(s: String) {
                val c = cur.coerceIn(0, text.length)
                text = text.substring(0, c) + s + text.substring(c)
                cur = c + s.length
            }

            override fun key(code: Int) {
                when (code) {
                    KEY_BACKSPACE -> if (cur > 0) {
                        text = text.removeRange(cur - 1, cur)
                        cur -= 1
                    }
                    KEY_LEFT -> cur = (cur - 1).coerceAtLeast(0)
                    KEY_RIGHT -> cur = (cur + 1).coerceAtMost(text.length)
                    KEY_ENTER -> onDone(text)
                    KEY_CANCEL -> onCancel()
                }
            }
        }
    }
    Dialog(onDismissRequest = onCancel, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        DialogPad(pad)
        val maxH = (LocalConfiguration.current.screenHeightDp * 0.62f).dp
        Box(modifier = Modifier.fillMaxSize().background(Color(0x99000000)), contentAlignment = Alignment.BottomCenter) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        val c = cur.coerceIn(0, text.length)
                        Text(
                            text = text.substring(0, c) + "\u2502" + text.substring(c),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
                OwnKeyboardPanel(enterLabel = "OK", maxPanelHeight = maxH, sink = sink, input = pad)
            }
        }
    }
}
