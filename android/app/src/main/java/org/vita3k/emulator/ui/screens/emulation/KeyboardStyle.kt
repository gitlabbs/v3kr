package org.vita3k.emulator.ui.screens.emulation

import android.content.Context
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.vita3k.emulator.R
import org.vita3k.emulator.ui.screens.settings.settingsFilterChipColors

/**
 * Which look the on-screen keyboard has: one of three for touch (1..3) and one of three for the gamepad (1..3).
 * Defaults: touch 1 (glass), gamepad 1 (frame). Saved in the app's preferences, read lazily.
 */
object KeyboardStyle {
    private const val PREFS = "own_keyboard"
    private var loaded = false

    var touch by mutableIntStateOf(1)
        private set
    var pad by mutableIntStateOf(1)
        private set

    fun ensure(context: Context) {
        if (loaded) return
        loaded = true
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        touch = p.getInt("touch", 1).coerceIn(1, 3)
        pad = p.getInt("pad", 1).coerceIn(1, 3)
    }

    fun setTouch(context: Context, value: Int) {
        ensure(context)
        touch = value.coerceIn(1, 3)
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt("touch", touch).apply()
    }

    fun setPad(context: Context, value: Int) {
        ensure(context)
        pad = value.coerceIn(1, 3)
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt("pad", pad).apply()
    }

    val touchNames = intArrayOf(R.string.kb_look_t1, R.string.kb_look_t2, R.string.kb_look_t3)
    val padNames = intArrayOf(R.string.kb_look_g1, R.string.kb_look_g2, R.string.kb_look_g3)
}

/** two rows of chips: the touch look and the gamepad look of the keyboard */
@Composable
fun KeyboardStylePicker() {
    val context = LocalContext.current
    KeyboardStyle.ensure(context)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
        Text(
            stringResource(R.string.kb_style_title),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface
        )
        StyleRow(stringResource(R.string.kb_style_touch), KeyboardStyle.touchNames, KeyboardStyle.touch) {
            KeyboardStyle.setTouch(context, it)
        }
        StyleRow(stringResource(R.string.kb_style_pad), KeyboardStyle.padNames, KeyboardStyle.pad) {
            KeyboardStyle.setPad(context, it)
        }
    }
}

@Composable
private fun StyleRow(title: String, names: IntArray, current: Int, onPick: (Int) -> Unit) {
    Text(title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        names.forEachIndexed { i, res ->
            FilterChip(
                selected = current == i + 1,
                onClick = { onPick(i + 1) },
                colors = settingsFilterChipColors(),
                label = { Text(stringResource(res), maxLines = 1) }
            )
        }
    }
}
