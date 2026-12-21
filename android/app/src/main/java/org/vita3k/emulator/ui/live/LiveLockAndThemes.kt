package org.vita3k.emulator.ui.live

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import org.vita3k.emulator.R
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date

/** Lock screen in the manner of the Vita: the picture of the theme, large time and date; tap or swipe up opens. */
@Composable
fun LiveLockScreen(theme: LiveTheme, apps: List<org.vita3k.emulator.data.AppInfo>, onUnlock: () -> Unit) {
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(10_000)
        }
    }
    val time = remember(now / 60_000) { DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(now)) }
    val date = remember(now / 60_000) { SimpleDateFormat("EEEE, d MMMM", java.util.Locale.getDefault()).format(Date(now)) }
    val lockFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    val lockContext = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(Unit) {
        delay(200)
        if (org.vita3k.emulator.ui.ConsoleMode.active(lockContext)) runCatching { lockFocus.requestFocus() }
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .focusRequester(lockFocus)
            .pointerInput(Unit) { detectVerticalDragGestures { _, drag -> if (drag < -20f) onUnlock() } }
            .clickable { onUnlock() }
    ) {
        val image = theme.lockImage
        if (image != null && image.isFile) {
            ThemePicture(image)
        } else {
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(theme.gradientTop, theme.gradientBottom))))
        }
        Column(
            modifier = Modifier.fillMaxSize().padding(top = 96.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            val dateTint = theme.dateColor ?: theme.textColor
            Text(time, color = dateTint, fontSize = 72.sp, fontWeight = FontWeight.Light)
            Text(date, color = dateTint.copy(alpha = 0.9f), fontSize = 18.sp)
        }
        // the notification panel in the colours of the theme: library size and the game played last
        val last = apps.filter { it.lastPlayed > 0 }.maxByOrNull { it.lastPlayed }
        val panelShape = RoundedCornerShape(14.dp)
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(start = 24.dp, end = 24.dp, bottom = 96.dp)
                .fillMaxWidth()
                .clip(panelShape)
                .background((theme.notifyBg ?: theme.barColor).copy(alpha = 0.8f))
                .border(1.5.dp, theme.notifyBorder ?: theme.accent, panelShape)
                .padding(14.dp)
        ) {
            val font = theme.notifyFont ?: theme.textColor
            Text(stringResource(R.string.live_notify_games, apps.size), color = font, fontWeight = FontWeight.SemiBold)
            if (last != null) {
                Text(stringResource(R.string.live_notify_last, last.title), color = font.copy(alpha = 0.85f), fontSize = 13.sp)
            }
        }
        Text(
            stringResource(R.string.live_unlock_hint),
            color = theme.textColor.copy(alpha = 0.8f),
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 48.dp)
        )
    }
}

@Composable
fun LiveThemeDialog(
    current: LiveTheme,
    autoLock: Boolean,
    onAutoLock: (Boolean) -> Unit,
    rotate: Boolean,
    onRotate: (Boolean) -> Unit,
    onSelect: (LiveTheme) -> Unit,
    onDismiss: () -> Unit
) {
    val themes = remember { listOf(LiveTheme.Default.copy(name = "")) + LiveThemes.installed() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.live_themes)) },
        text = {
            Column {
            if (themes.size == 1) {
                Text(stringResource(R.string.live_themes_none), modifier = Modifier.padding(bottom = 8.dp))
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(stringResource(R.string.live_auto_lock), modifier = Modifier.weight(1f))
                androidx.compose.material3.Switch(checked = autoLock, onCheckedChange = onAutoLock)
            }
            if (themes.size > 2) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(stringResource(R.string.live_rotate), modifier = Modifier.weight(1f))
                    androidx.compose.material3.Switch(checked = rotate, onCheckedChange = onRotate)
                }
            }
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(themes) { t ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { onSelect(t) }
                            .padding(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val img = t.backgroundImage
                        Box(modifier = Modifier.size(width = 64.dp, height = 40.dp).clip(RoundedCornerShape(6.dp))) {
                            if (img != null) {
                                AsyncImage(model = img, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                            } else {
                                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(t.gradientTop, t.gradientBottom))))
                            }
                        }
                        Text(
                            if (t.id.isEmpty()) stringResource(R.string.live_theme_default) else t.name,
                            modifier = Modifier.padding(start = 12.dp),
                            fontWeight = if (t.id == current.id) FontWeight.Bold else FontWeight.Normal
                        )
                    }
                }
            }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } }
    )
}
