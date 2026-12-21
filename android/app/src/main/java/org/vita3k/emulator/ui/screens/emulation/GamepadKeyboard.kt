package org.vita3k.emulator.ui.screens.emulation

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.vita3k.emulator.R
import androidx.compose.ui.res.stringResource

private val EN = listOf("1234567890", "qwertyuiop", "asdfghjkl", "zxcvbnm")
private val RU = listOf("1234567890", "йцукенгшщзхъ", "фывапролджэ", "ячсмитьбю")

/**
 * The on-screen keyboard for a gamepad (English / Russian). A types, X = backspace, Y = space,
 * L1/R1 = language, START = done, B = close (handled by the game screen).
 */
@Composable
fun GamepadKeyboard(
    enterLabel: String,
    onText: (String) -> Unit,
    onBackspace: () -> Unit,
    onDone: () -> Unit
) {
    var russian by remember { mutableStateOf(false) }
    var shift by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(250)
        runCatching { focus.requestFocus() }
    }

    fun type(ch: String) {
        onText(if (shift) ch.uppercase() else ch)
        shift = false
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xF2101018), RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp)
            .focusRequester(focus)
            .focusGroup()
            .onPreviewKeyEvent { e ->
                if (e.type != KeyEventType.KeyUp && e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val down = e.type == KeyEventType.KeyDown
                when (e.key) {
                    Key.ButtonX -> { if (down) onBackspace(); true }
                    Key.Menu -> { if (down) onText(" "); true } // Y
                    Key.PageUp, Key.PageDown -> { if (down) russian = !russian; true }
                    Key.ButtonStart -> { if (!down) onDone(); true }
                    else -> false
                }
            },
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Text(
            stringResource(R.string.gamepad_kb_hint),
            color = Color(0xFFB8B8C8),
            fontSize = 11.sp,
            modifier = Modifier.fillMaxWidth(),
            textAlign = TextAlign.Center
        )
        val rows = if (russian) RU else EN
        rows.forEachIndexed { i, row ->
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
                row.forEach { c ->
                    val label = if (shift) c.toString().uppercase() else c.toString()
                    KbKey(label, Modifier.weight(1f)) { type(c.toString()) }
                }
                if (i == rows.lastIndex) KbKey("⌫", Modifier.weight(1.5f)) { onBackspace() }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
            KbKey("⇧", Modifier.weight(1.3f), highlight = shift) { shift = !shift }
            KbKey(if (russian) "RU" else "EN", Modifier.weight(1.3f)) { russian = !russian }
            KbKey(",", Modifier.weight(1f)) { onText(",") }
            KbKey("␣", Modifier.weight(5f)) { onText(" ") }
            KbKey(".", Modifier.weight(1f)) { onText(".") }
            KbKey("-", Modifier.weight(1f)) { onText("-") }
            KbKey(enterLabel.ifBlank { "OK" }, Modifier.weight(2f), highlight = true) { onDone() }
        }
    }
}

@Composable
private fun KbKey(label: String, modifier: Modifier, highlight: Boolean = false, onClick: () -> Unit) {
    Box(
        modifier = modifier
            .height(40.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (highlight) Color(0xFF3B5BA8) else Color(0xFF2A2A38))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(label, color = Color.White, fontSize = 17.sp, maxLines = 1)
    }
}
