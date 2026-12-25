package org.vita3k.emulator.ui.live

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.nativeKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.vita3k.emulator.R
import org.vita3k.emulator.data.AppInfo
import org.vita3k.emulator.data.PlaySessions
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.TextStyle
import java.util.Locale

private fun playTime(seconds: Long): String {
    val m = (seconds + 30) / 60
    return if (m >= 60) "${m / 60} ч ${m % 60} мин" else if (m >= 1) "$m мин" else "<1 мин"
}

/** A real calendar: the days of the month with the time played; a tap on a day lists the games played that day. */
@Composable
fun LiveCalendar(theme: LiveTheme, apps: List<AppInfo>, onClose: () -> Unit) {
    val context = LocalContext.current
    val sessions = remember { PlaySessions.all(context) }
    val byDay = remember(sessions) { sessions.groupBy { it.day } }
    var month by remember { mutableStateOf(YearMonth.now()) }
    var selected by remember { mutableStateOf<LocalDate?>(LocalDate.now()) }
    val today = LocalDate.now()
    val locale = Locale.getDefault()

    BackHandler { onClose() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xEE000000))
            // gamepad: L1 / R1 switch the month
            .onPreviewKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (e.nativeKeyEvent.keyCode) {
                    android.view.KeyEvent.KEYCODE_BUTTON_L1 -> { month = month.minusMonths(1); true }
                    android.view.KeyEvent.KEYCODE_BUTTON_R1 -> { month = month.plusMonths(1); true }
                    else -> false
                }
            }
            .padding(horizontal = 12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 4.dp)) {
            IconButton(onClick = onClose) {
                Icon(Icons.Default.ArrowBack, contentDescription = null, tint = Color.White)
            }
            Box(modifier = Modifier.weight(1f))
            IconButton(onClick = { month = month.minusMonths(1) }) {
                Icon(Icons.Default.ChevronLeft, contentDescription = null, tint = Color.White)
            }
            Text(
                month.month.getDisplayName(TextStyle.FULL_STANDALONE, locale).replaceFirstChar { it.uppercase() } + " " + month.year,
                color = Color.White,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center
            )
            IconButton(onClick = { month = month.plusMonths(1) }) {
                Icon(Icons.Default.ChevronRight, contentDescription = null, tint = Color.White)
            }
            Box(modifier = Modifier.weight(1f))
        }
        Row(modifier = Modifier.fillMaxWidth()) {
            for (i in 0 until 7) {
                val d = DayOfWeek.MONDAY.plus(i.toLong())
                Text(
                    d.getDisplayName(TextStyle.SHORT_STANDALONE, locale).uppercase(),
                    color = if (d == DayOfWeek.SUNDAY) Color(0xFFFF6B6B) else Color.White.copy(alpha = 0.7f),
                    fontSize = 12.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f)
                )
            }
        }
        val first = month.atDay(1)
        val lead = first.dayOfWeek.value - 1
        val cells = lead + month.lengthOfMonth()
        val rows = (cells + 6) / 7
        for (r in 0 until rows) {
            Row(modifier = Modifier.fillMaxWidth()) {
                for (c in 0 until 7) {
                    val dayNumber = r * 7 + c - lead + 1
                    Box(modifier = Modifier.weight(1f).aspectRatio(1.05f), contentAlignment = Alignment.Center) {
                        if (dayNumber in 1..month.lengthOfMonth()) {
                            val date = month.atDay(dayNumber)
                            val total = byDay[date]?.sumOf { it.seconds } ?: 0L
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier
                                    .padding(2.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .then(
                                        if (date == selected) Modifier.border(1.5.dp, theme.accent, RoundedCornerShape(10.dp))
                                        else Modifier
                                    )
                                    // moving the focus with the gamepad selects the day
                                    .onFocusChanged { if (it.isFocused) selected = date }
                                    .clickable { selected = date }
                                    .padding(horizontal = 6.dp, vertical = 4.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(if (date == today) theme.accent else Color.Transparent)
                                        .padding(horizontal = 7.dp, vertical = 2.dp)
                                ) {
                                    Text(
                                        dayNumber.toString(),
                                        color = if (date == today) Color.Black else if (date.dayOfWeek == DayOfWeek.SUNDAY) Color(0xFFFF6B6B) else Color.White,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                }
                                if (total > 0) {
                                    Text(
                                        playTime(total),
                                        color = theme.accent,
                                        fontSize = 9.sp,
                                        maxLines = 1
                                    )
                                } else {
                                    Box(modifier = Modifier.size(11.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
        val day = selected
        val list = day?.let { d ->
            byDay[d].orEmpty().groupBy { it.titleId }.map { (id, group) ->
                val title = apps.firstOrNull { it.titleId == id }?.title ?: group.first().title
                Triple(id, title, group.sumOf { it.seconds })
            }.sortedByDescending { it.third }
        }.orEmpty()
        Text(
            day?.let { "${it.dayOfMonth} ${it.month.getDisplayName(TextStyle.FULL, locale)}" }.orEmpty(),
            color = Color.White,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(top = 10.dp, bottom = 4.dp)
        )
        if (list.isEmpty()) {
            Text(stringResource(R.string.live_calendar_empty), color = Color.White.copy(alpha = 0.6f), fontSize = 13.sp)
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                items(list) { (_, title, seconds) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color.White.copy(alpha = 0.08f))
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(title, color = Color.White, modifier = Modifier.weight(1f), maxLines = 1)
                        Text(playTime(seconds), color = theme.accent, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}
