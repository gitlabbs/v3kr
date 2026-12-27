package org.vita3k.emulator.ui.screens.settings

import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Window
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import kotlinx.coroutines.delay
import org.vita3k.emulator.HotkeyAction
import org.vita3k.emulator.HotkeyBinding
import org.vita3k.emulator.HotkeyRecorder
import org.vita3k.emulator.Hotkeys
import org.vita3k.emulator.R
import org.vita3k.emulator.ui.bigpicture.BigPicture

@Composable
internal fun describeBinding(b: HotkeyBinding?, ps: Boolean): String = when {
    b == null -> stringResource(R.string.hk_not_set)
    b.hold -> stringResource(R.string.hk_hold_fmt, Hotkeys.keyName(b.a, ps))
    b.anyOrder -> stringResource(R.string.hk_pair_any_fmt, Hotkeys.keyName(b.a, ps), Hotkeys.keyName(b.b, ps))
    else -> stringResource(R.string.hk_pair_fmt, Hotkeys.keyName(b.a, ps), Hotkeys.keyName(b.b, ps))
}

/** the "this combination is taken, replace?" question; lives here so Big Picture and the settings share it */
internal object HotkeyUi {
    var pending by mutableStateOf<Triple<HotkeyAction, HotkeyBinding, HotkeyAction>?>(null)

    fun begin(ctx: android.content.Context, action: HotkeyAction) {
        Hotkeys.ensure(ctx)
        HotkeyRecorder.start(action) { binding ->
            val clash = Hotkeys.conflictOf(binding, action)
            if (clash == null) Hotkeys.set(ctx, action, binding)
            else pending = Triple(action, binding, clash)
        }
    }
}

/** The dialog window never reaches the activity's key handler: hand its gamepad keys to the recorder. */
@Composable
private fun HotkeyWindowKeys() {
    val view = LocalView.current
    if (view.isInEditMode) return
    DisposableEffect(view) {
        val provider = (view as? DialogWindowProvider) ?: (view.parent as? DialogWindowProvider)
        val window = provider?.window
        val original = window?.callback
        if (window != null && original != null) {
            window.callback = object : Window.Callback by original {
                override fun dispatchKeyEvent(event: KeyEvent): Boolean =
                    HotkeyRecorder.onKey(event) || original.dispatchKeyEvent(event)

                override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
                    HotkeyRecorder.onMotion(event)
                    return original.dispatchGenericMotionEvent(event)
                }
            }
        }
        onDispose {
            if (window != null && original != null) window.callback = original
        }
    }
}

@Composable
internal fun HotkeySettingsBlock(onShowHelp: (SettingsHelpEntry) -> Unit) {
    val ctx = LocalContext.current
    Hotkeys.ensure(ctx)
    val ps = BigPicture.layout == 2
    val bindings = Hotkeys.bindings

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.hotkeys_title), style = MaterialTheme.typography.titleSmall)
        SettingsNote(stringResource(R.string.hk_note))
        for (action in HotkeyAction.values()) {
            SettingsActionRow(
                title = stringResource(action.labelRes),
                value = describeBinding(bindings[action], ps),
                onClick = { HotkeyUi.begin(ctx, action) },
                actionLabel = stringResource(R.string.hk_default),
                onActionClick = { Hotkeys.resetToDefault(ctx, action) },
                onShowHelp = onShowHelp
            )
        }
        OutlinedButton(onClick = { Hotkeys.resetAll(ctx) }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.hk_reset_all))
        }
    }

    HotkeyDialogs()
}

/** the recording dialog and the replace question; shown wherever the hotkeys can be edited */
@Composable
internal fun HotkeyDialogs() {
    val ctx = LocalContext.current
    val ps = BigPicture.layout == 2
    val target = HotkeyRecorder.target
    if (target != null) {
        val pressed = HotkeyRecorder.pressed
        LaunchedEffect(target, pressed) {
            delay(20_000)
            HotkeyRecorder.cancel()
        }
        AlertDialog(
            onDismissRequest = { HotkeyRecorder.cancel() },
            title = { Text(stringResource(target.labelRes)) },
            text = {
                HotkeyWindowKeys()
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(stringResource(R.string.hk_dialog_prompt))
                    Text(stringResource(R.string.hk_dialog_timeout), style = MaterialTheme.typography.bodySmall)
                    Text(stringResource(R.string.hk_dialog_pad_hint), style = MaterialTheme.typography.bodySmall)
                    Text(
                        text = if (pressed.isEmpty()) "…" else pressed.joinToString(" + ") { Hotkeys.keyName(it, ps) },
                        style = MaterialTheme.typography.titleLarge
                    )
                    if (HotkeyRecorder.errorRes != 0) {
                        Text(stringResource(HotkeyRecorder.errorRes), color = MaterialTheme.colorScheme.error)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(stringResource(R.string.hk_any_order), modifier = Modifier.weight(1f).padding(end = 8.dp))
                        Switch(checked = HotkeyRecorder.anyOrder, onCheckedChange = { HotkeyRecorder.anyOrder = it })
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    Hotkeys.set(ctx, target, null)
                    HotkeyRecorder.cancel()
                }) { Text(stringResource(R.string.hk_turn_off)) }
            },
            dismissButton = {
                TextButton(onClick = { HotkeyRecorder.cancel() }) { Text(stringResource(R.string.action_cancel)) }
            }
        )
    }

    HotkeyUi.pending?.let { (action, binding, clash) ->
        org.vita3k.emulator.ui.components.AlertDialog(
            onDismissRequest = { HotkeyUi.pending = null },
            title = { Text(stringResource(action.labelRes)) },
            text = { Text(stringResource(R.string.hk_replace_q, stringResource(clash.labelRes))) },
            confirmButton = {
                TextButton(onClick = {
                    Hotkeys.set(ctx, clash, null)
                    Hotkeys.set(ctx, action, binding)
                    HotkeyUi.pending = null
                }) { Text(stringResource(R.string.hk_replace)) }
            },
            dismissButton = {
                TextButton(onClick = { HotkeyUi.pending = null }) { Text(stringResource(R.string.action_cancel)) }
            }
        )
    }
}
