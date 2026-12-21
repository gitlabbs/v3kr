package org.vita3k.emulator.ui.screens.settings

import android.content.Context
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import org.vita3k.emulator.R

/**
 * Gamepad hotkeys of the game screen: hold SELECT and press START = menu,
 * hold START and press SELECT = touch on / off. One switch turns them off.
 */
object GamepadHotkeys {
    private const val PREFS = "gamepad_hotkeys"
    private const val KEY_ENABLED = "enabled"

    @JvmStatic
    fun enabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, true)

    fun setEnabled(context: Context, value: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ENABLED, value).apply()
    }
}

@Composable
internal fun HotkeysSection(onShowHelp: (SettingsHelpEntry) -> Unit) {
    val context = LocalContext.current
    val help = SettingsHelpEntry(
        title = stringResource(R.string.settings_hotkeys),
        body = stringResource(R.string.settings_hotkeys_desc)
    )
    var enabled by remember { mutableStateOf(GamepadHotkeys.enabled(context)) }
    SettingsSectionCard(
        title = stringResource(R.string.settings_hotkeys),
        summary = null,
        help = help,
        onShowHelp = onShowHelp
    ) {
        SettingsToggleRow(
            title = stringResource(R.string.settings_hotkeys_enable),
            checked = enabled,
            onCheckedChange = { enabled = it; GamepadHotkeys.setEnabled(context, it) },
            help = help,
            onShowHelp = onShowHelp
        )
        var consoleOn by remember { mutableStateOf(org.vita3k.emulator.ui.ConsoleMode.enabled(context)) }
        SettingsToggleRow(
            title = stringResource(R.string.settings_console_mode),
            checked = consoleOn,
            onCheckedChange = { consoleOn = it; org.vita3k.emulator.ui.ConsoleMode.setEnabled(context, it) },
            help = SettingsHelpEntry(
                title = stringResource(R.string.settings_console_mode),
                body = stringResource(R.string.settings_console_mode_desc)
            ),
            onShowHelp = onShowHelp
        )
        Text(stringResource(R.string.settings_hotkeys_menu_line))
        Text(stringResource(R.string.settings_hotkeys_touch_line))
        Text(stringResource(R.string.settings_hotkeys_photo_line))
        Text(stringResource(R.string.settings_hotkeys_video_line))
        Text(stringResource(R.string.settings_hotkeys_rotate_line))
    }
}
