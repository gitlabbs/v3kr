package org.vita3k.emulator.ui.screens.settings

import android.content.Context
import android.view.KeyEvent
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import org.vita3k.emulator.R

/**
 * Gamepad hotkeys of the game screen. SELECT + START always opens the menu; SELECT + a chosen button
 * switches the touch input on / off. A single switch turns the hotkeys off completely.
 */
object GamepadHotkeys {
    private const val PREFS = "gamepad_hotkeys"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_TOUCH = "touch_key"

    /** Buttons for the touch hotkey: the ones games use the least come first. */
    val TOUCH_KEYS = intArrayOf(
        KeyEvent.KEYCODE_BUTTON_THUMBR,
        KeyEvent.KEYCODE_BUTTON_THUMBL,
        KeyEvent.KEYCODE_BUTTON_R1,
        KeyEvent.KEYCODE_BUTTON_L1
    )
    val TOUCH_NAMES = listOf("R3", "L3", "R1", "L1")

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @JvmStatic
    fun enabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, true)

    fun setEnabled(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, value).apply()
    }

    fun touchChoice(context: Context): Int = prefs(context).getInt(KEY_TOUCH, 0).coerceIn(0, TOUCH_KEYS.size - 1)

    fun setTouchChoice(context: Context, value: Int) {
        prefs(context).edit().putInt(KEY_TOUCH, value).apply()
    }

    /** Key that, together with SELECT, opens the menu; -1 when the hotkeys are off. */
    @JvmStatic
    fun menuKey(context: Context): Int = if (enabled(context)) KeyEvent.KEYCODE_BUTTON_START else -1

    /** Key that, together with SELECT, switches the touch input; -1 when the hotkeys are off. */
    @JvmStatic
    fun touchKey(context: Context): Int = if (enabled(context)) TOUCH_KEYS[touchChoice(context)] else -1
}

@Composable
internal fun HotkeysSection(onShowHelp: (SettingsHelpEntry) -> Unit) {
    val context = LocalContext.current
    val help = SettingsHelpEntry(
        title = stringResource(R.string.settings_hotkeys),
        body = stringResource(R.string.settings_hotkeys_desc)
    )
    var enabled by remember { mutableStateOf(GamepadHotkeys.enabled(context)) }
    var touch by remember { mutableIntStateOf(GamepadHotkeys.touchChoice(context)) }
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
        if (enabled) {
            Text(stringResource(R.string.settings_hotkeys_menu_line))
            Text(stringResource(R.string.settings_hotkeys_touch_line, GamepadHotkeys.TOUCH_NAMES[touch]))
            SettingsChoiceChips(
                options = GamepadHotkeys.TOUCH_NAMES,
                selectedIndex = touch,
                onSelected = { touch = it; GamepadHotkeys.setTouchChoice(context, it) }
            )
        }
    }
}
