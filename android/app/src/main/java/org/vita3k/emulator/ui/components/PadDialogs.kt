package org.vita3k.emulator.ui.components

import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Window
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SheetState
import androidx.compose.material3.contentColorFor
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.ui.draw.clip
import android.view.Gravity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.foundation.ScrollState
import androidx.compose.ui.window.PopupProperties
import kotlinx.coroutines.delay
import org.vita3k.emulator.ui.bigpicture.BigPicture
import org.vita3k.emulator.ui.bigpicture.BigPicture.Act
import org.vita3k.emulator.ui.bigpicture.PadActs

/** gamepad acts turned into the keys the framework and Compose understand (A = centre, B = back) */
object PadNav {
    fun keyFor(act: Act): Int = when (act) {
        Act.Up -> KeyEvent.KEYCODE_DPAD_UP
        Act.Down -> KeyEvent.KEYCODE_DPAD_DOWN
        Act.Left -> KeyEvent.KEYCODE_DPAD_LEFT
        Act.Right -> KeyEvent.KEYCODE_DPAD_RIGHT
        Act.Select -> KeyEvent.KEYCODE_DPAD_CENTER
        Act.Back -> KeyEvent.KEYCODE_BACK
        // shoulder buttons: screens may use them (the calendar switches the month); Compose ignores them otherwise
        Act.Prev -> KeyEvent.KEYCODE_BUTTON_L1
        Act.Next -> KeyEvent.KEYCODE_BUTTON_R1
        else -> 0
    }

    /** a key press (down and up) for [act] handed to [sink] */
    fun send(act: Act, sink: (KeyEvent) -> Unit) {
        val code = keyFor(act)
        if (code == 0) return
        val t = SystemClock.uptimeMillis()
        sink(KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0))
        sink(KeyEvent(t, t, KeyEvent.ACTION_UP, code, 0))
    }
}

/**
 * Put this inside a dialog: the gamepad works in that dialog's window (it is a window of its own, so the
 * activity never sees its keys): A presses, B goes back, the D-pad and the left stick move the focus.
 */
@Composable
fun PadWindowKeys() {
    val view = LocalView.current
    if (view.isInEditMode) return
    val pad = remember { PadActs() }
    val target = remember { arrayOfNulls<Window.Callback>(1) }

    DisposableEffect(view) {
        val provider = (view as? DialogWindowProvider) ?: (view.parent as? DialogWindowProvider)
        val window = provider?.window
        val original = window?.callback
        if (window != null && original != null) {
            target[0] = original
            pad.visible = true
            window.callback = object : Window.Callback by original {
                override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                    PadInput.noteKey(event)
                    return pad.onKey(event) || original.dispatchKeyEvent(event)
                }

                override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                    PadInput.noteTouch(event)
                    return original.dispatchTouchEvent(event)
                }

                override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean =
                    pad.onMotion(event) || original.dispatchGenericMotionEvent(event)
            }
        }
        onDispose {
            pad.visible = false
            pad.releaseAll()
            if (window != null && original != null) {
                window.callback = original
            }
            target[0] = null
        }
    }

    LaunchedEffect(pad) {
        pad.acts.collect { act -> PadNav.send(act) { e -> target[0]?.dispatchKeyEvent(e) } }
    }

    // with a gamepad the first key press would only find the first element: do that at once
    LaunchedEffect(view) {
        if (BigPicture.padConnected) {
            delay(120)
            PadNav.send(Act.Down) { e -> target[0]?.dispatchKeyEvent(e) }
        }
    }
}

/** Same as Material's AlertDialog, plus the gamepad inside the dialog. */
@Composable
fun AlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: @Composable (() -> Unit)? = null,
    icon: @Composable (() -> Unit)? = null,
    title: @Composable (() -> Unit)? = null,
    text: @Composable (() -> Unit)? = null,
    shape: Shape = AlertDialogDefaults.shape,
    containerColor: Color = AlertDialogDefaults.containerColor,
    iconContentColor: Color = AlertDialogDefaults.iconContentColor,
    titleContentColor: Color = AlertDialogDefaults.titleContentColor,
    textContentColor: Color = AlertDialogDefaults.textContentColor,
    tonalElevation: Dp = AlertDialogDefaults.TonalElevation,
    properties: DialogProperties = DialogProperties()
) {
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = {
            PadWindowKeys()
            confirmButton()
        },
        modifier = modifier,
        dismissButton = dismissButton,
        icon = icon,
        title = title,
        text = text,
        shape = shape,
        containerColor = containerColor,
        iconContentColor = iconContentColor,
        titleContentColor = titleContentColor,
        textContentColor = textContentColor,
        tonalElevation = tonalElevation,
        properties = properties
    )
}

/**
 * Replaces Material's DropdownMenu (a pop-up the gamepad cannot reach) with a small centred dialog with the same
 * items: the gamepad moves over them and A picks one. The extra parameters only keep call sites unchanged.
 */
@Composable
fun DropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    offset: DpOffset = DpOffset(0.dp, 0.dp),
    scrollState: ScrollState = rememberScrollState(),
    properties: PopupProperties = PopupProperties(focusable = true),
    content: @Composable ColumnScope.() -> Unit
) {
    if (!expanded) return
    Dialog(onDismissRequest = onDismissRequest) {
        PadWindowKeys()
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
            modifier = modifier.width(IntrinsicSize.Max).padding(vertical = 8.dp)
        ) {
            Column(
                modifier = Modifier
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = 8.dp),
                content = content
            )
        }
    }
}

/**
 * Material's ModalBottomSheet lives in a window the gamepad cannot reach. With a gamepad connected the sheet becomes a
 * dialog at the bottom of the screen (same content, the gamepad moves over it); without one the normal sheet is used.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModalBottomSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    sheetState: SheetState = androidx.compose.material3.rememberModalBottomSheetState(),
    containerColor: Color = BottomSheetDefaults.ContainerColor,
    contentColor: Color = contentColorFor(containerColor),
    scrimColor: Color = BottomSheetDefaults.ScrimColor,
    content: @Composable ColumnScope.() -> Unit
) {
    if (!BigPicture.padConnected) {
        androidx.compose.material3.ModalBottomSheet(
            onDismissRequest = onDismissRequest,
            modifier = modifier,
            sheetState = sheetState,
            containerColor = containerColor,
            contentColor = contentColor,
            scrimColor = scrimColor,
            content = content
        )
        return
    }
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        PadWindowKeys()
        val view = LocalView.current
        DisposableEffect(view) {
            val window = ((view as? DialogWindowProvider) ?: (view.parent as? DialogWindowProvider))?.window
            window?.setGravity(Gravity.BOTTOM)
            onDispose { }
        }
        Surface(
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            color = containerColor,
            contentColor = contentColor,
            modifier = modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .heightIn(max = 560.dp)
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(bottom = 12.dp),
                content = content
            )
        }
    }
}
