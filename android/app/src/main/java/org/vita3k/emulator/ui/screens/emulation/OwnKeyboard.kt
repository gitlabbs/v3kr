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
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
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

/** the six looks: three for touch (T_*), three for the gamepad (P_*); see [KeyboardStyle] */
private enum class KbLook(val pad: Boolean) {
    T_GLASS(false), T_LIGHT(false), T_FLAT(false), P_FRAME(true), P_ROW(true), P_TV(true)
}

// codes of NativeLib.imeOwnKey
internal const val KEY_BACKSPACE = 1
internal const val KEY_ENTER = 2
internal const val KEY_CANCEL = 3
internal const val KEY_LEFT = 4
internal const val KEY_RIGHT = 5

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

/** where the keyboard's text and keys go: the emulated IME of a game, or an ordinary text field of the app */
interface OwnKeyboardSink {
    fun text(s: String)
    fun key(code: Int)
}

/** the emulated IME of the running game / the PKGj store */
object NativeKeyboardSink : OwnKeyboardSink {
    override fun text(s: String) { NativeLib.imeOwnText(s) }
    override fun key(code: Int) { NativeLib.imeOwnKey(code) }
}

@Composable
fun OwnKeyboardPanel(
    enterLabel: String,
    maxPanelHeight: Dp,
    sink: OwnKeyboardSink = NativeKeyboardSink,
    input: PadActs = OwnKeyboard.input
) {
    var russian by remember { mutableStateOf(false) }
    var shift by remember { mutableStateOf(false) }
    var symbols by remember { mutableStateOf(false) }
    var row by remember { mutableIntStateOf(1) }
    var col by remember { mutableIntStateOf(0) }
    var cx by remember { mutableStateOf(0.05f) } // where the cursor is horizontally (0..1): kept when moving up/down
    // two looks: gamepad (cursor, button hints, scaled selected key) and touch (big plain keys); follows the last input
    var padOn by remember { mutableStateOf(BigPicture.padConnected) }

    val context = LocalContext.current
    KeyboardStyle.ensure(context)
    val look = if (padOn) {
        when (KeyboardStyle.pad) { 2 -> KbLook.P_ROW; 3 -> KbLook.P_TV; else -> KbLook.P_FRAME }
    } else {
        when (KeyboardStyle.touch) { 2 -> KbLook.T_LIGHT; 3 -> KbLook.T_FLAT; else -> KbLook.T_GLASS }
    }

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
                sink.text(k.label)
                shift = false
            }
            Kind.SPACE -> sink.text(" ")
            Kind.BACK -> sink.key(KEY_BACKSPACE)
            Kind.ENTER -> sink.key(KEY_ENTER)
            Kind.LEFT -> sink.key(KEY_LEFT)
            Kind.RIGHT -> sink.key(KEY_RIGHT)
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
            BigPicture.Act.Secondary -> sink.key(KEY_BACKSPACE) // X
            BigPicture.Act.Menu -> sink.text(" ") // Y
            BigPicture.Act.Start -> sink.key(KEY_ENTER)
            BigPicture.Act.Back -> sink.key(KEY_CANCEL) // B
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
    LaunchedEffect(Unit) { input.acts.collect { handleState.value(it) } }

    val ring = MaterialTheme.colorScheme.primary
    val gap = when (look) {
        KbLook.T_FLAT -> 0.dp
        KbLook.P_TV -> 7.dp
        KbLook.P_FRAME, KbLook.P_ROW -> 5.dp
        else -> 6.dp
    }
    // the gamepad looks with a hint line need room for it; touch looks get bigger keys
    val hintH = when (look) { KbLook.P_FRAME -> 30f; KbLook.P_TV -> 36f; else -> 0f }
    val maxKey = when (look) { KbLook.P_FRAME, KbLook.P_ROW -> 46f; KbLook.P_TV -> 48f; else -> 54f }
    val keyH = ((maxPanelHeight.value - 20f - hintH - 5 * gap.value) / 5f).coerceIn(30f, maxKey).dp
    val panelBrush = when (look) {
        KbLook.T_LIGHT -> Brush.verticalGradient(listOf(Color(0xF2E4E6EE), Color(0xF5D3D6E2)))
        KbLook.T_FLAT -> Brush.verticalGradient(listOf(Color(0xF2111319), Color(0xF50B0C11)))
        KbLook.P_TV -> Brush.verticalGradient(listOf(Color(0xF2050608), Color(0xF5000000)))
        else -> Brush.verticalGradient(listOf(Color(0xF2181B2C), Color(0xF50E1019)))
    }

    Column(
        modifier = Modifier
            .widthIn(max = if (look.pad) 720.dp else 780.dp)
            .fillMaxWidth()
            .background(panelBrush, RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp))
            // the panel must not pass touches to the game under it
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(gap)
    ) {
        rows.forEachIndexed { r, keys ->
            val rowLit = look == KbLook.P_ROW && r == rowC
            Row(
                horizontalArrangement = Arrangement.spacedBy(gap),
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (rowLit) Modifier.background(ring.copy(alpha = 0.16f), RoundedCornerShape(12.dp)) else Modifier)
            ) {
                keys.forEachIndexed { c, k ->
                    val lit = (k.kind == Kind.SHIFT && shift) || (k.kind == Kind.SYMBOLS && symbols)
                    KbKey(
                        key = k,
                        height = keyH,
                        look = look,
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
        when (look) {
            KbLook.P_FRAME -> PadHints(big = false)
            KbLook.P_TV -> PadHints(big = true)
            else -> Unit
        }
    }
}

@Composable
private fun KbKey(
    key: Key,
    height: Dp,
    look: KbLook,
    selected: Boolean,
    lit: Boolean,
    ring: Color,
    modifier: Modifier,
    onClick: () -> Unit
) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val haptic = LocalHapticFeedback.current
    val light = look == KbLook.T_LIGHT
    val flat = look == KbLook.T_FLAT
    val tv = look == KbLook.P_TV
    val rowLook = look == KbLook.P_ROW
    val scale by animateFloatAsState(
        when {
            selected -> if (tv) 1.12f else if (rowLook) 1.05f else 1.1f
            pressed && !light -> 0.94f
            else -> 1f
        },
        label = "key"
    )
    val special = key.kind != Kind.TEXT && key.kind != Kind.SPACE
    val enter = key.kind == Kind.ENTER
    val base = when {
        enter -> ring
        lit -> ring.copy(alpha = 0.55f)
        flat || tv -> Color.Transparent
        light -> if (special) Color(0xFFC3C7D6) else Color.White
        special -> Color(0xFF3A3F58)
        else -> Color(0xFF2B2F42)
    }
    val face = when {
        tv && selected -> Color.White
        rowLook && selected -> ring
        flat && pressed && !enter -> Color.White.copy(alpha = 0.16f)
        light && pressed -> lerp(base, ring, 0.25f)
        flat || tv -> base
        selected -> lerp(base, Color.White, 0.18f)
        pressed -> lerp(base, Color.White, 0.28f)
        else -> base
    }
    val onRing = if (ring.luminance() > 0.5f) Color(0xFF101010) else Color.White
    val textColor = when {
        tv && selected -> Color(0xFF101010)
        rowLook && selected -> onRing
        enter -> onRing
        light -> Color(0xFF1B1E2B)
        else -> Color.White
    }
    val shape = RoundedCornerShape(
        when (look) { KbLook.T_FLAT -> 0.dp; KbLook.T_LIGHT -> 8.dp; KbLook.T_GLASS -> 12.dp; KbLook.P_TV -> 10.dp; else -> 9.dp }
    )
    val legend = if (rowLook) when (key.kind) {
        Kind.BACK -> "X"
        Kind.SPACE -> "Y"
        Kind.LANG -> "L1"
        Kind.SYMBOLS -> "SEL"
        Kind.ENTER -> "START"
        else -> null
    } else null
    val fontSize = when {
        flat -> if (key.kind == Kind.TEXT) 26.sp else 18.sp
        tv -> 18.sp
        look.pad -> 17.sp
        key.kind == Kind.TEXT -> 21.sp
        else -> 18.sp
    }

    Box(modifier = modifier.zIndex(if (selected) 1f else 0f)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(height)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationY = if (light && pressed) 2.dp.toPx() else 0f
                }
                .then(
                    when {
                        // a physical key: a darker edge under the cap
                        light -> Modifier.drawBehind {
                            drawRoundRect(
                                Color(0xFF9DA2B6),
                                topLeft = Offset(0f, 3.dp.toPx()),
                                size = size,
                                cornerRadius = CornerRadius(8.dp.toPx())
                            )
                        }
                        // no keys, only thin dividers
                        flat -> Modifier.drawBehind {
                            val line = Color.White.copy(alpha = 0.10f)
                            drawLine(line, Offset(size.width, 0f), Offset(size.width, size.height), 1.dp.toPx())
                            drawLine(line, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx())
                        }
                        else -> Modifier
                    }
                )
                .clip(shape)
                .background(face)
                .then(
                    if (tv && !selected && !enter) {
                        Modifier.border(1.5.dp, Color.White.copy(alpha = 0.35f), shape)
                    } else {
                        Modifier
                    }
                )
                .clickable(interactionSource = source, indication = null) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onClick()
                }
                .bpFrame(selected && look == KbLook.P_FRAME, ring, 9.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                key.label,
                color = textColor,
                fontSize = fontSize,
                fontWeight = if (enter || (flat && key.kind == Kind.TEXT)) FontWeight.Medium else FontWeight.Normal,
                maxLines = 1
            )
            if (legend != null) {
                Text(
                    legend,
                    color = textColor.copy(alpha = 0.75f),
                    fontSize = 8.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    modifier = Modifier.align(Alignment.TopEnd).padding(end = 3.dp, top = 1.dp)
                )
            }
        }
        // TV look: the letter under the cursor, magnified above the key
        if (tv && selected && key.kind == Kind.TEXT) {
            // zero-size anchor: the bubble overflows it and never changes the size of the key (or of the row)
            Box(modifier = Modifier.align(Alignment.TopCenter).size(0.dp)) {
                Box(
                    modifier = Modifier
                        .requiredSize(54.dp)
                        .offset(x = (-27).dp, y = -(54.dp + 10.dp))
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color.White),
                    contentAlignment = Alignment.Center
                ) {
                    Text(key.label, color = Color(0xFF101010), fontSize = 32.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                }
            }
        }
    }
}

/** the gamepad hint line: coloured button badges like on the controller */
@Composable
private fun PadHints(big: Boolean) {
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
                        .padding(horizontal = if (big) 9.dp else 7.dp, vertical = if (big) 2.dp else 1.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(label, color = Color.White, fontSize = if (big) 13.sp else 10.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                }
                Text(stringResource(text), color = Color(0xFFC4C7DA), fontSize = if (big) 13.sp else 10.sp, maxLines = 1)
            }
        }
    }
}
