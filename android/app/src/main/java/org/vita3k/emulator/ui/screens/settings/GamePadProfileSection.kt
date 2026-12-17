package org.vita3k.emulator.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.vita3k.emulator.ConnectedGamepad
import org.vita3k.emulator.NativeLib
import org.vita3k.emulator.R
import org.vita3k.emulator.data.EmulatorConfig

/**
 * Gamepad profile of one game: button and axis binds, analog multiplier and trigger swap that apply only to this game.
 * It is stored by the emulator in its own file, so the global gamepad settings are never touched.
 * Without a profile the game uses the global settings.
 */
@Composable
internal fun GamePadProfileSection(
    titleId: String,
    connectedGamepads: List<ConnectedGamepad>,
    onShowHelp: (SettingsHelpEntry) -> Unit
) {
    var loaded by remember(titleId) { mutableStateOf(false) }
    var profile by remember(titleId) { mutableStateOf<EmulatorConfig?>(null) }
    var failed by remember(titleId) { mutableStateOf(false) }

    LaunchedEffect(titleId) {
        profile = withContext(Dispatchers.IO) { runCatching { NativeLib.getPadProfile(titleId) }.getOrNull() }
        loaded = true
    }

    val help = SettingsHelpEntry(
        title = stringResource(R.string.settings_pad_profile),
        body = stringResource(R.string.settings_pad_profile_desc),
        scope = SettingsScope.PerApp
    )
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        SettingsSectionCard(
            title = stringResource(R.string.settings_pad_profile),
            summary = null,
            help = help,
            onShowHelp = onShowHelp
        ) {
            SettingsToggleRow(
                title = stringResource(R.string.settings_pad_profile_enable),
                checked = profile != null,
                enabled = loaded,
                summary = stringResource(
                    if (profile != null) R.string.settings_pad_profile_on else R.string.settings_pad_profile_off
                ),
                onCheckedChange = { enable ->
                    failed = false
                    if (enable) {
                        // the profile starts as a copy of the global gamepad settings
                        val start = runCatching { NativeLib.getGlobalConfig() }.getOrNull()
                        if (start != null && runCatching { NativeLib.savePadProfile(titleId, start) }.getOrDefault(false)) {
                            profile = runCatching { NativeLib.getPadProfile(titleId) }.getOrNull()
                        } else {
                            failed = true
                        }
                    } else {
                        runCatching { NativeLib.deletePadProfile(titleId) }
                        profile = null
                    }
                },
                onShowHelp = onShowHelp
            )
            if (failed) {
                SettingsNote(text = stringResource(R.string.settings_pad_profile_failed))
            }
        }

        val current = profile
        if (current != null) {
            ControllerMappingSections(
                cfg = current,
                connectedGamepads = connectedGamepads,
                onUpdate = { change ->
                    val edited = current.copy()
                    edited.change()
                    if (NativeLib.savePadProfile(titleId, edited)) {
                        profile = runCatching { NativeLib.getPadProfile(titleId) }.getOrNull() ?: edited
                    } else {
                        failed = true
                    }
                },
                onShowHelp = onShowHelp
            )
        }
    }
}
