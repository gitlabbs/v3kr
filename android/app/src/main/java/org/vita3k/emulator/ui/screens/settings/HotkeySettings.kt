package org.vita3k.emulator.ui.screens.settings

import android.content.Context
import android.view.KeyEvent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import org.vita3k.emulator.R

/** Gamepad hotkeys of the game screen: each action is off or SELECT + one more button. */
object GamepadHotkeys {
    const val ACTION_MENU = "menu"
    const val ACTION_TOUCH = "touch"           // touch input on / off
    const val ACTION_TOUCH_MODE = "touch_mode" // front -> rear -> both

    private const val PREFS = "gamepad_hotkeys"
    private val KEYS = intArrayOf(
        -1,                                // 0: off
        KeyEvent.KEYCODE_BUTTON_START,     // 1: SELECT + START
        KeyEvent.KEYCODE_BUTTON_R1,        // 2: SELECT + R1
        KeyEvent.KEYCODE_BUTTON_THUMBR     // 3: SELECT + R3
    )

    private fun defaultFor(action: String) = when (action) { ACTION_MENU -> 1; ACTION_TOUCH -> 2; else -> 0 }

    @JvmStatic
    fun choice(context: Context, action: String): Int =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getInt(action, defaultFor(action)).coerceIn(0, KEYS.size - 1)

    fun setChoice(context: Context, action: String, value: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(action, value).apply()
    }

    /** Android key code that, together with SELECT, triggers the action; -1 when it is off. */
    @JvmStatic
    fun secondKey(context: Context, action: String): Int = KEYS[choice(context, action)]
}

@Composable
internal fun HotkeysSection(onShowHelp: (SettingsHelpEntry) -> Unit) {
    val context = LocalContext.current
    val help = SettingsHelpEntry(
        title = stringResource(R.string.settings_hotkeys),
        body = stringResource(R.string.settings_hotkeys_desc)
    )
    val options = listOf(
        stringResource(R.string.settings_hotkeys_off),
        "SELECT + START",
        "SELECT + R1",
        "SELECT + R3"
    )
    var menu by remember { mutableIntStateOf(GamepadHotkeys.choice(context, GamepadHotkeys.ACTION_MENU)) }
    var mode by remember { mutableIntStateOf(GamepadHotkeys.choice(context, GamepadHotkeys.ACTION_TOUCH_MODE)) }
    var touch by remember { mutableIntStateOf(GamepadHotkeys.choice(context, GamepadHotkeys.ACTION_TOUCH)) }
    SettingsSectionCard(
        title = stringResource(R.string.settings_hotkeys),
        summary = null,
        help = help,
        onShowHelp = onShowHelp
    ) {
        androidx.compose.material3.Text(stringResource(R.string.settings_hotkeys_menu))
        SettingsChoiceChips(options = options, selectedIndex = menu, onSelected = {
            menu = it; GamepadHotkeys.setChoice(context, GamepadHotkeys.ACTION_MENU, it)
        })
        androidx.compose.material3.Text(stringResource(R.string.settings_hotkeys_touch))
        SettingsChoiceChips(options = options, selectedIndex = touch, onSelected = {
            touch = it; GamepadHotkeys.setChoice(context, GamepadHotkeys.ACTION_TOUCH, it)
        })
        androidx.compose.material3.Text(stringResource(R.string.settings_hotkeys_touch_mode))
        SettingsChoiceChips(options = options, selectedIndex = mode, onSelected = {
            mode = it; GamepadHotkeys.setChoice(context, GamepadHotkeys.ACTION_TOUCH_MODE, it)
        })
    }
}
