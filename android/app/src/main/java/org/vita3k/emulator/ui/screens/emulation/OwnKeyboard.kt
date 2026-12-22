package org.vita3k.emulator.ui.screens.emulation

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.zIndex
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.vita3k.emulator.NativeLib
import org.vita3k.emulator.R
import org.vita3k.emulator.ui.bigpicture.BigPicture
import org.vita3k.emulator.ui.bigpicture.PadActs
import org.vita3k.emulator.ui.bigpicture.bpFrame

/**
 * The app's own on-screen keyboard (English / Russian / digits and symbols) for games and the PKGj store.
 * The phone keyboard is never used: text goes straight into the emulated IME ([NativeLib.imeOwnText],
 * [NativeLib.imeOwnKey]). It works by touch and by gamepad; the gamepad has its own channel ([OwnKeyboard.input])
 * and a cursor that is always drawn, so there is no doubt which key A will press.
 */
object OwnKeyboard {
    /** gamepad actions for the keyboard; the activity hands the keys over while [PadActs.visible] is true */
    @JvmField
    val input = PadActs()
}

private enum class Kind { TEXT, BACK, SHIFT, SYMBOLS, LANG, SPACE, ENTER, LEFT, RIGHT }

private class Key(val kind: Kind, val label: String, val weight: Float = 1f)

// codes of NativeLib.imeOwnKey
private const val KEY_BACKSPACE = 1
private const val KEY_ENTER = 2
private const val KEY_CANCEL = 3
private const val KEY_LEFT = 4
private const val KEY_RIGHT = 5

private fun buildRows(russian: Boolean, shift: Boolean, symbols: Boolean, enterLabel: String): List<List<Key>> {
    fun text(s: String) = s.map { Key(Kind.TEXT, if (shift) it.toString().uppercase() else it.toString()) }
    val enter = Key(Kind.ENTER, enterLabel, 2f)
    if (symbols) {
        fun plain(s: String) = s.map { Key(Kind.TEXT, it.toString()) }
        return listOf(
            plain("123+-*/"),
            plain("456=()_"),
            plain("789,.:;"),
            plain("!?@#$%&"),
            listOf(
                Key(Kind.SYMBOLS, "ABC", 1.6f), Key(Kind.LEFT, "◀"), Key(Kind.TEXT, "0", 1.6f), Key(Kind.RIGHT, "▶"),
                Key(Kind.BACK, "⌫", 1.6f), Key(Kind.SPACE, "␣", 2f), enter
            )
        )
    }
    val letters = if (russian) {
        listOf("йцукенгшщзхъ", "фывапролджэ", "ячсмитьбю")
    } else {
        listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
    }
    return listOf(
        text("1234567890"),
        text(letters[0]),
        text(letters[1]),
        text(letters[2]) + Key(Kind.BACK, "⌫", 1.6f),
        listOf(
            Key(Kind.SHIFT, "⇧", 1.3f), Key(Kind.SYMBOLS, "123", 1.3f),
            Key(Kind.LANG, if (russian) "RU→EN" else "EN→RU", 1.8f),
            Key(Kind.LEFT, "◀"), Key(Kind.TEXT, ","), Key(Kind.SPACE, "␣", 3f), Key(Kind.TEXT, "."), Key(Kind.RIGHT, "▶"),
            enter
        )
    )
}

@Composable
fun OwnKeyboardPanel(enterLabel: String, maxPanelHeight: Dp) {
    var russian by remember { mutableStateOf(false) }
    var shift by remember { mutableStateOf(false) }
    var symbols by remember { mutableStateOf(false) }
    var row by remember { mutableIntStateOf(1) }
    var col by remember { mutableIntStateOf(0) }
    var cx by remember { mutableStateOf(0.05f) } // where the cursor is horizontally (0..1): kept when moving up/down
    // two looks: gamepad (cursor, button hints, scaled selected key) and touch (big plain keys); follows the last input
    var padOn by remember { mutableStateOf(BigPicture.padConnected) }

    val label = enterLabel.ifBlank { "OK" }
    val rows = buildRows(russian, shift, symbols, label)
    val rowC = row.coerceIn(0, rows.lastIndex)
    val colC = col.coerceIn(0, rows[rowC].lastIndex)

    fun center(r: Int, c: Int): Float {
        val ks = rows[r]
        val total = ks.sumOf { it.weight.toDouble() }.toFloat()
        val before = ks.take(c).sumOf { it.weight.toDouble() }.toFloat()
        return (before + ks[c].weight / 2f) / total
    }

    fun press(k: Key) {
        when (k.kind) {
            Kind.TEXT -> {
                NativeLib.imeOwnText(k.label)
                shift = false
            }
            Kind.SPACE -> NativeLib.imeOwnText(" ")
            Kind.BACK -> NativeLib.imeOwnKey(KEY_BACKSPACE)
            Kind.ENTER -> NativeLib.imeOwnKey(KEY_ENTER)
            Kind.LEFT -> NativeLib.imeOwnKey(KEY_LEFT)
            Kind.RIGHT -> NativeLib.imeOwnKey(KEY_RIGHT)
            Kind.SHIFT -> shift = !shift
            Kind.SYMBOLS -> {
                symbols = !symbols
                row = 0; col = 0; cx = 0.05f
            }
            Kind.LANG -> {
                russian = !russian
                symbols = false
            }
        }
    }

    val handle: (BigPicture.Act) -> Unit = handle@{ a ->
        padOn = true
        when (a) {
            BigPicture.Act.Left -> {
                col = (colC - 1).coerceAtLeast(0)
                cx = center(rowC, col)
            }
            BigPicture.Act.Right -> {
                col = (colC + 1).coerceAtMost(rows[rowC].lastIndex)
                cx = center(rowC, col)
            }
            BigPicture.Act.Up, BigPicture.Act.Down -> {
                val nr = if (a == BigPicture.Act.Up) rowC - 1 else rowC + 1
                if (nr in rows.indices) {
                    // the key of the new row that covers the same horizontal position
                    var best = 0
                    var bestD = Float.MAX_VALUE
                    for (i in rows[nr].indices) {
                        val d = Math.abs(center(nr, i) - cx)
                        if (d < bestD) { bestD = d; best = i }
                    }
                    row = nr
                    col = best
                }
            }
            BigPicture.Act.Select -> press(rows[rowC][colC])
            BigPicture.Act.Secondary -> NativeLib.imeOwnKey(KEY_BACKSPACE) // X
            BigPicture.Act.Menu -> NativeLib.imeOwnText(" ") // Y
            BigPicture.Act.Start -> NativeLib.imeOwnKey(KEY_ENTER)
            BigPicture.Act.Back -> NativeLib.imeOwnKey(KEY_CANCEL) // B
            BigPicture.Act.Prev, BigPicture.Act.Next -> {
                russian = !russian
                symbols = false
            }
            BigPicture.Act.Rotate -> { // SELECT
                symbols = !symbols
                row = 0; col = 0; cx = 0.05f
            }
        }
        Unit
    }
    val handleState = rememberUpdatedState(handle)
    LaunchedEffect(Unit) { OwnKeyboard.input.acts.collect { handleState.value(it) } }

    val ring = MaterialTheme.colorScheme.primary
    val gap = if (padOn) 5.dp else 6.dp
    // touch: bigger keys; gamepad: room for the hint line
    val hintH = if (padOn) 30f else 0f
    val keyH = ((maxPanelHeight.value - 20f - hintH - 5 * gap.value) / 5f)
        .coerceIn(30f, if (padOn) 46f else 54f).dp

    Column(
        modifier = Modifier
            .widthIn(max = if (padOn) 720.dp else 780.dp)
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(listOf(Color(0xF2181B2C), Color(0xF50E1019))),
                RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp)
            )
            // the panel must not pass touches to the game under it
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(gap)
    ) {
        rows.forEachIndexed { r, keys ->
            Row(horizontalArrangement = Arrangement.spacedBy(gap), modifier = Modifier.fillMaxWidth()) {
                keys.forEachIndexed { c, k ->
                    val lit = (k.kind == Kind.SHIFT && shift) || (k.kind == Kind.SYMBOLS && symbols)
                    KbKey(
                        key = k,
                        height = keyH,
                        pad = padOn,
                        selected = padOn && r == rowC && c == colC,
                        lit = lit,
                        ring = ring,
                        modifier = Modifier.weight(k.weight)
                    ) {
                        padOn = false
                        row = r
                        col = c
                        cx = center(r, c)
                        press(k)
                    }
                }
            }
        }
        if (padOn) PadHints()
    }
}

@Composable
private fun KbKey(
    key: Key,
    height: Dp,
    pad: Boolean,
    selected: Boolean,
    lit: Boolean,
    ring: Color,
    modifier: Modifier,
    onClick: () -> Unit
) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val haptic = LocalHapticFeedback.current
    val scale by animateFloatAsState(
        when {
            selected -> 1.1f
            pressed -> 0.94f
            else -> 1f
        },
        label = "key"
    )
    val special = key.kind != Kind.TEXT && key.kind != Kind.SPACE
    val base = when {
        key.kind == Kind.ENTER -> ring
        lit -> ring.copy(alpha = 0.55f)
        special -> Color(0xFF3A3F58)
        else -> Color(0xFF2B2F42)
    }
    val face = when {
        selected -> lerp(base, Color.White, 0.18f)
        pressed -> lerp(base, Color.White, 0.28f)
        else -> base
    }
    val textColor = if (key.kind == Kind.ENTER && ring.luminance() > 0.5f) Color(0xFF101010) else Color.White
    Box(
        modifier = modifier
            .zIndex(if (selected) 1f else 0f)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .height(height)
            .clip(RoundedCornerShape(if (pad) 9.dp else 12.dp))
            .background(face)
            .clickable(interactionSource = source, indication = null) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            }
            .bpFrame(selected, ring, 9.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            key.label,
            color = textColor,
            fontSize = if (pad) 17.sp else if (key.kind == Kind.TEXT) 21.sp else 18.sp,
            fontWeight = if (key.kind == Kind.ENTER) FontWeight.Bold else FontWeight.Normal,
            maxLines = 1
        )
    }
}

/** the gamepad hint line: coloured button badges like on the controller */
@Composable
private fun PadHints() {
    val items = listOf(
        Triple("A", Color(0xFF2E9E5B), R.string.own_kb_h_type),
        Triple("B", Color(0xFFD9534F), R.string.own_kb_h_cancel),
        Triple("X", Color(0xFF3B7DD8), R.string.own_kb_h_erase),
        Triple("Y", Color(0xFFE0A020), R.string.own_kb_h_space),
        Triple("L1/R1", Color(0xFF5A5F7A), R.string.own_kb_h_lang),
        Triple("SELECT", Color(0xFF5A5F7A), R.string.own_kb_h_digits),
        Triple("START", Color(0xFF5A5F7A), R.string.own_kb_h_done)
    )
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically
    ) {
        items.forEach { (label, color, text) ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(color)
                        .padding(horizontal = 7.dp, vertical = 1.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(label, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                }
                Text(stringResource(text), color = Color(0xFFC4C7DA), fontSize = 10.sp, maxLines = 1)
            }
        }
    }
}
