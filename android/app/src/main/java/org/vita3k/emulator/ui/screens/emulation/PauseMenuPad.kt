package org.vita3k.emulator.ui.screens.emulation

import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DelegatingNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.vita3k.emulator.R
import kotlinx.coroutines.launch
import org.vita3k.emulator.ui.bigpicture.BigPicture.Act
import org.vita3k.emulator.ui.bigpicture.PadActs

/**
 * The gamepad for the in-game pause menu. The activity hands the controller events to [input] while the menu
 * (or one of its dialogs) is on screen; the menu turns them into key presses for its own Compose focus search, so
 * every row, chip, switch and slider works the way it does with a D-pad on a TV.
 */
object PauseMenuPad {
    @JvmField
    val input = PadActs()
}

/** the dialog on top (if any) takes the pad acts first; the menu gets them only when no dialog is shown */
internal class PadDialogRoute {
    var handler: ((Act) -> Unit)? = null
}

/** a key press for Compose's focus search / click handling */
internal fun View.sendPadKey(keyCode: Int) {
    val t = SystemClock.uptimeMillis()
    dispatchKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, keyCode, 0))
    dispatchKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP, keyCode, 0))
}

/** keeps the usual ripple and adds a white + accent frame around the element the pad cursor is on */
internal class PadFocusIndication(
    private val base: IndicationNodeFactory,
    private val accent: Color
) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode =
        FrameNode(interactionSource, base.create(interactionSource), accent)

    override fun equals(other: Any?): Boolean =
        other is PadFocusIndication && other.accent == accent && other.base == base

    override fun hashCode(): Int = 31 * base.hashCode() + accent.hashCode()

    private class FrameNode(
        private val source: InteractionSource,
        baseNode: DelegatableNode,
        private val accent: Color
    ) : DelegatingNode(), DrawModifierNode {
        private var focused = false

        init {
            delegate(baseNode)
        }

        override fun onAttach() {
            coroutineScope.launch {
                source.interactions.collect { interaction ->
                    when (interaction) {
                        is FocusInteraction.Focus -> focused = true
                        is FocusInteraction.Unfocus -> focused = false
                        else -> return@collect
                    }
                    invalidateDraw()
                }
            }
        }

        override fun ContentDrawScope.draw() {
            drawContent()
            if (!focused) return
            val radius = CornerRadius(14.dp.toPx())
            inset(1.5.dp.toPx()) {
                drawRoundRect(Color.White, cornerRadius = radius, style = Stroke(3.dp.toPx()))
                inset(3.dp.toPx()) {
                    drawRoundRect(accent, cornerRadius = radius, style = Stroke(1.5.dp.toPx()))
                }
            }
        }
    }
}

@Composable
internal fun rememberPadFocusIndication(): IndicationNodeFactory {
    val accent = MaterialTheme.colorScheme.primary
    val base = ripple()
    return remember(accent) { PadFocusIndication(base, accent) }
}

/**
 * A dialog drawn inside the menu instead of its own window, so the pad reaches it: left / right (or up / down)
 * choose a button, A presses it, B is "cancel".
 */
@Composable
internal fun PadDialog(
    route: PadDialogRoute,
    title: String,
    confirmText: String,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
    dismissText: String? = null,
    onDismiss: (() -> Unit)? = null,
    confirmColor: Color = MaterialTheme.colorScheme.primary,
    body: @Composable () -> Unit
) {
    val confirmNow by rememberUpdatedState(onConfirm)
    val dismissNow by rememberUpdatedState(onDismiss)
    val hasDismiss = dismissText != null
    // the first button is the safe one when there are two
    var selected by remember { mutableIntStateOf(0) }

    DisposableEffect(route, hasDismiss) {
        route.handler = { act ->
            when (act) {
                Act.Left, Act.Up -> selected = (selected - 1).coerceAtLeast(0)
                Act.Right, Act.Down -> selected = (selected + 1).coerceAtMost(if (hasDismiss) 1 else 0)
                Act.Select -> if (hasDismiss && selected == 0) (dismissNow ?: confirmNow)() else confirmNow()
                Act.Back -> (dismissNow ?: confirmNow)()
                else -> Unit
            }
        }
        onDispose { route.handler = null }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.55f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = { (dismissNow ?: confirmNow)() }
            ),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier
                .padding(24.dp)
                .widthIn(max = 440.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {}
                ),
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surface,
            contentColor = MaterialTheme.colorScheme.onSurface
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Text(text = title, style = MaterialTheme.typography.headlineSmall)
                Box(
                    modifier = Modifier
                        .heightIn(max = 260.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    body()
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)
                ) {
                    if (dismissText != null) {
                        PadDialogButton(
                            text = dismissText,
                            selected = selected == 0,
                            color = MaterialTheme.colorScheme.onSurface,
                            onClick = { (dismissNow ?: confirmNow)() }
                        )
                    }
                    PadDialogButton(
                        text = confirmText,
                        selected = selected == (if (hasDismiss) 1 else 0),
                        color = confirmColor,
                        onClick = { confirmNow() }
                    )
                }
            }
        }
    }
}

@Composable
private fun PadDialogButton(
    text: String,
    selected: Boolean,
    color: Color,
    onClick: () -> Unit
) {
    FilledTonalButton(
        onClick = onClick,
        border = if (selected) BorderStroke(3.dp, Color.White) else null
    ) {
        Text(text = text, color = color)
    }
}

/** a frame around a control (a slider, say) while the gamepad focus is on it */
@Composable
fun Modifier.padFocusFrame(source: InteractionSource, shape: androidx.compose.ui.graphics.Shape = RoundedCornerShape(14.dp)): Modifier {
    val focused by source.collectIsFocusedAsState()
    val accent = MaterialTheme.colorScheme.primary
    return if (focused) {
        this.border(3.dp, Color.White, shape).border(1.5.dp, accent, shape)
    } else {
        this
    }
}

/** a line in the emulator log (the exported log files), for tracing what the gamepad does in the menu */
internal fun padDiag(text: String) {
    try {
        if (org.vita3k.emulator.NativeLib.isInitialized()) org.vita3k.emulator.NativeLib.logDiagnostics(text)
    } catch (_: Throwable) {
    }
}

/** gamepad hints for the pause menu (Xbox button names), shown while a gamepad is connected */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun PauseHints() {
    val chips = listOf(
        Triple("D-pad", Color(0xFF5A5F78), R.string.pm_h_move),
        Triple("A", Color(0xFF2E9E57), R.string.pm_h_press),
        Triple("B", Color(0xFFD64F4F), R.string.pm_h_close),
        Triple("L1/R1", Color(0xFF5A5F78), R.string.pm_h_tabs)
    )
    androidx.compose.foundation.layout.FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        chips.forEach { (label, color, text) ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Box(
                    modifier = Modifier
                        .background(color, RoundedCornerShape(50))
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    val sym = if (org.vita3k.emulator.ui.bigpicture.BigPicture.layout == 2)
                        org.vita3k.emulator.ui.bigpicture.psGlyphOf(label) else null
                    if (sym != null) {
                        org.vita3k.emulator.ui.bigpicture.PsGlyph(sym, 16.dp, Color.White)
                    } else {
                        Text(label, color = Color.White, fontSize = 11.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                    }
                }
                Text(
                    androidx.compose.ui.res.stringResource(text),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.sp
                )
            }
        }
    }
}
