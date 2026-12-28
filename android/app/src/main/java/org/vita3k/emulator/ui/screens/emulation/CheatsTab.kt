package org.vita3k.emulator.ui.screens.emulation

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.vita3k.emulator.NativeLib
import org.vita3k.emulator.R
import org.vita3k.emulator.Emulator
import org.vita3k.emulator.ui.components.PadKeyboardDialog

// The value types, in the order of cheat::ScanType.
private const val TYPE_BYTES = 9
private val TYPE_LABELS = listOf("u8", "s8", "u16", "s16", "u32", "s32", "s64", "float", "double")

// The modes, in the order of cheat::ScanMode.
private const val MODE_BETWEEN = 4
private const val MODE_UNKNOWN = 5
private val FIRST_MODES = listOf(0, 1, 2, 3, 4, 5)
private val ALL_MODES = (0..11).toList()

private fun modeLabel(mode: Int): Int = when (mode) {
    0 -> R.string.cheat_mode_exact
    1 -> R.string.cheat_mode_not_equal
    2 -> R.string.cheat_mode_greater
    3 -> R.string.cheat_mode_less
    4 -> R.string.cheat_mode_between
    5 -> R.string.cheat_mode_unknown
    6 -> R.string.cheat_mode_changed
    7 -> R.string.cheat_mode_unchanged
    8 -> R.string.cheat_mode_increased
    9 -> R.string.cheat_mode_decreased
    10 -> R.string.cheat_mode_increased_by
    else -> R.string.cheat_mode_decreased_by
}

private fun modeNeedsValue(mode: Int) = mode in 0..4 || mode == 10 || mode == 11

private data class ScanStatus(
    val state: Int = 0,
    val error: Int = 0,
    val permille: Int = 0,
    val count: Long = 0,
    val truncated: Boolean = false,
    val snapshot: Boolean = false,
    val canUndo: Boolean = false,
    val type: Int = 5,
    val size: Int = 4
) {
    val running get() = state == 1
    val searched get() = count > 0 || snapshot
}

private data class Hit(val address: Long, val value: String, val previous: String, val valid: Boolean)

private data class Watched(
    val id: Int,
    val name: String,
    val address: Long,
    val type: Int,
    val offsets: String,
    val freeze: Int,
    val size: Int,
    val now: String,
    val frozen: String,
    val resolved: String
)

private data class CheatItem(val index: Int, val name: String, val on: Boolean, val broken: Boolean)

private data class PointerHit(val address: Long, val value: Long, val offset: Long)

private fun parseHex(text: String): Long? =
    text.trim().removePrefix("0x").removePrefix("0X").toLongOrNull(16)?.takeIf { it in 0..0xFFFFFFFFL }

private fun hex(value: Long) = java.lang.Long.toHexString(value).uppercase()

private fun readStatus(): ScanStatus {
    val s = NativeLib.cheatScanStatus()
    if (s.size < 9) return ScanStatus()
    return ScanStatus(
        s[0].toInt(), s[1].toInt(), s[2].toInt(), s[3], s[4] != 0L, s[5] != 0L, s[6] != 0L, s[7].toInt(), s[8].toInt()
    )
}

private fun readHits(offset: Int, count: Int): List<Hit> = NativeLib.cheatScanPage(offset, count).mapNotNull { line ->
    val p = line.split('\t')
    if (p.size < 4) null else Hit(parseHex(p[0]) ?: return@mapNotNull null, p[1], p[2], p[3] == "1")
}

private fun readWatch(): List<Watched> = NativeLib.cheatWatchList().mapNotNull { line ->
    val p = line.split('\t')
    if (p.size < 10) return@mapNotNull null
    Watched(
        p[0].toIntOrNull() ?: return@mapNotNull null, p[1], parseHex(p[2]) ?: return@mapNotNull null,
        p[3].toIntOrNull() ?: 5, p[4], p[5].toIntOrNull() ?: 0, p[6].toIntOrNull() ?: 4, p[7], p[8], p[9]
    )
}

private fun readCheats(): List<CheatItem> = NativeLib.cheatList().mapNotNull { line ->
    val p = line.split('\t')
    if (p.size < 4) null else CheatItem(p[0].toIntOrNull() ?: return@mapNotNull null, p[1], p[2] == "1", p[3] == "1")
}

/** the search settings live here so that leaving the tab (or the menu) does not lose them */
private object CheatsUi {
    var page by mutableIntStateOf(0)
    var type by mutableIntStateOf(5)
    var mode by mutableIntStateOf(0)
    var patternKind by mutableIntStateOf(0)
    var value by mutableStateOf("")
    var upper by mutableStateOf("")
    var aligned by mutableStateOf(true)
    var message by mutableStateOf<String?>(null)
}

@Composable
internal fun CheatsTab(activity: Emulator) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("cheats_ui", Context.MODE_PRIVATE) }
    var warned by remember { mutableStateOf(prefs.getBoolean("warned", false)) }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!warned) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.8f)
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.cheat_warning_title), fontWeight = FontWeight.Bold)
                    Text(stringResource(R.string.cheat_warning_text), style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = {
                        prefs.edit().putBoolean("warned", true).apply()
                        warned = true
                    }) { Text(stringResource(R.string.cheat_warning_ok)) }
                }
            }
        }

        val pages = listOf(
            R.string.cheat_page_search, R.string.cheat_page_results, R.string.cheat_page_watch,
            R.string.cheat_page_cheats, R.string.cheat_page_memory
        )
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            pages.forEachIndexed { index, label ->
                FilterChip(
                    selected = CheatsUi.page == index,
                    onClick = { CheatsUi.page = index },
                    label = { Text(stringResource(label), maxLines = 1) }
                )
            }
        }

        CheatsUi.message?.let {
            Text(it, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyMedium)
        }

        when (CheatsUi.page) {
            0 -> SearchPage()
            1 -> ResultsPage()
            2 -> WatchPage()
            3 -> CheatsPage(activity)
            else -> MemoryPage()
        }

        StateExperiment()
    }
}

/** experimental: a snapshot of the game in memory with a report of what would stand in the way of restoring it */
@Composable
private fun StateExperiment() {
    val context = LocalContext.current
    var report by remember { mutableStateOf<String?>(null) }
    // 0 = idle, 1 = taking a snapshot, 2 = loading it
    var busy by remember { mutableStateOf(0) }
    var hasSnapshot by remember { mutableStateOf(false) }
    Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.state_experiment_title), fontWeight = FontWeight.Bold)
            Text(stringResource(R.string.state_experiment_text), style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(enabled = busy == 0, onClick = {
                    busy = 1
                }) { Text(stringResource(R.string.state_experiment_take)) }
                OutlinedButton(enabled = busy == 0 && hasSnapshot, onClick = {
                    busy = 2
                }) { Text(stringResource(R.string.state_experiment_load)) }
                if (report != null) {
                    OutlinedButton(onClick = {
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, report)
                        }
                        context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }) { Text(stringResource(R.string.cheat_share)) }
                }
            }
            report?.let { Text(it, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, fontSize = 11.sp) }
        }
    }
    LaunchedEffect(busy) {
        if (busy != 0) {
            report = withContext(Dispatchers.IO) {
                if (busy == 1) NativeLib.stateDebugSnapshot() else NativeLib.stateDebugRestore()
            }
            hasSnapshot = withContext(Dispatchers.IO) { NativeLib.stateDebugHas() }
            busy = 0
        }
    }
    LaunchedEffect(Unit) {
        hasSnapshot = withContext(Dispatchers.IO) { NativeLib.stateDebugHas() }
    }
}

/** a field that takes its value from the app's own keyboard (touch or pad): the phone keyboard never opens in the pause menu */
@Composable
private fun ValueField(label: String, value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        OutlinedTextField(
            value = value,
            onValueChange = {},
            readOnly = true,
            label = { Text(label) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().focusProperties { canFocus = false }
        )
        // the tap target: focusable for the pad (A presses it), the text field under it never takes focus
        Box(Modifier.matchParentSize().clickable { open = true })
    }
    if (open) {
        PadKeyboardDialog(
            initial = value,
            title = label,
            onDone = { onChange(it); open = false },
            onCancel = { open = false }
        )
    }
}

private fun scanErrorRes(code: Int): Int? = when (code) {
    0 -> null
    1 -> R.string.cheat_err_busy
    2 -> R.string.cheat_err_request
    3 -> R.string.cheat_err_no_scan
    4 -> R.string.cheat_err_snapshot
    5 -> R.string.cheat_err_value
    else -> R.string.cheat_err_no_game
}

// ---------------------------------------------------------------- search

@Composable
private fun SearchPage() {
    val context = LocalContext.current
    var status by remember { mutableStateOf(readStatus()) }

    LaunchedEffect(Unit) {
        while (true) {
            status = withContext(Dispatchers.Default) { readStatus() }
            delay(if (status.running) 150L else 600L)
        }
    }

    // the narrowing modes only exist once there is something to narrow down
    val narrowing = status.searched
    LaunchedEffect(narrowing) {
        if (!narrowing && CheatsUi.mode !in FIRST_MODES) CheatsUi.mode = 0
    }
    val effectiveType = CheatsUi.type
    val isBytes = effectiveType == TYPE_BYTES

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(stringResource(R.string.cheat_value_type), style = MaterialTheme.typography.labelLarge)
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            (TYPE_LABELS + stringResource(R.string.cheat_type_bytes)).forEachIndexed { index, label ->
                FilterChip(
                    selected = effectiveType == index,
                    onClick = { CheatsUi.type = index },
                    label = { Text(label, maxLines = 1) }
                )
            }
        }
        if (narrowing && status.type != CheatsUi.type) {
            Text(
                stringResource(R.string.cheat_type_differs, TYPE_LABELS.getOrNull(status.type) ?: stringResource(R.string.cheat_type_bytes)),
                style = MaterialTheme.typography.bodySmall
            )
        }

        if (isBytes) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(R.string.cheat_kind_ascii, R.string.cheat_kind_utf16, R.string.cheat_kind_hex).forEachIndexed { index, label ->
                    FilterChip(
                        selected = CheatsUi.patternKind == index,
                        onClick = { CheatsUi.patternKind = index },
                        label = { Text(stringResource(label), maxLines = 1) }
                    )
                }
            }
        } else {
            Text(stringResource(R.string.cheat_mode), style = MaterialTheme.typography.labelLarge)
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                (if (narrowing) ALL_MODES else FIRST_MODES).forEach { mode ->
                    FilterChip(
                        selected = CheatsUi.mode == mode,
                        onClick = { CheatsUi.mode = mode },
                        label = { Text(stringResource(modeLabel(mode)), maxLines = 1) }
                    )
                }
            }
        }

        if (isBytes || modeNeedsValue(CheatsUi.mode)) {
            ValueField(
                label = stringResource(if (isBytes) R.string.cheat_pattern else R.string.cheat_value),
                value = CheatsUi.value,
                onChange = { CheatsUi.value = it },
                modifier = Modifier.fillMaxWidth()
            )
            if (isBytes && CheatsUi.patternKind == 2) {
                Text(stringResource(R.string.cheat_hex_hint), style = MaterialTheme.typography.bodySmall)
            }
        }
        if (!isBytes && CheatsUi.mode == MODE_BETWEEN) {
            ValueField(
                label = stringResource(R.string.cheat_upper),
                value = CheatsUi.upper,
                onChange = { CheatsUi.upper = it },
                modifier = Modifier.fillMaxWidth()
            )
        }
        if (!narrowing) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Switch(checked = CheatsUi.aligned, onCheckedChange = { CheatsUi.aligned = it })
                Text(stringResource(R.string.cheat_aligned), style = MaterialTheme.typography.bodyMedium)
            }
        }

        scanErrorRes(if (status.state == 4) status.error else 0)?.let {
            Text(stringResource(it), color = MaterialTheme.colorScheme.error)
        }

        if (status.running) {
            LinearProgressIndicator(progress = { status.permille / 1000f }, modifier = Modifier.fillMaxWidth())
            Text(stringResource(R.string.cheat_scanning, status.permille / 10), style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = { NativeLib.cheatScanCancel() }) { Text(stringResource(R.string.cheat_cancel)) }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                Button(onClick = {
                    val mode = if (isBytes) 0 else CheatsUi.mode.takeIf { it in FIRST_MODES } ?: 0
                    val rc = NativeLib.cheatScanStart(
                        effectiveType, mode, CheatsUi.value, CheatsUi.upper, CheatsUi.patternKind, CheatsUi.aligned, 0L, 0L
                    )
                    CheatsUi.message = scanErrorRes(rc)?.let { context.getString(it) }
                }) { Text(stringResource(R.string.cheat_new_search)) }
                FilledTonalButton(
                    enabled = narrowing,
                    onClick = {
                        val rc = NativeLib.cheatScanNext(CheatsUi.mode, CheatsUi.value, CheatsUi.upper)
                        CheatsUi.message = scanErrorRes(rc)?.let { context.getString(it) }
                    }
                ) { Text(stringResource(R.string.cheat_narrow)) }
                OutlinedButton(enabled = status.canUndo, onClick = { NativeLib.cheatScanUndo() }) {
                    Text(stringResource(R.string.cheat_undo))
                }
                OutlinedButton(enabled = narrowing, onClick = { NativeLib.cheatScanClear(); CheatsUi.message = null }) {
                    Text(stringResource(R.string.cheat_clear))
                }
            }
        }

        if (!status.running && status.state != 0) {
            val text = when {
                status.snapshot -> stringResource(R.string.cheat_snapshot_taken)
                else -> stringResource(R.string.cheat_found, status.count.toInt())
            }
            Text(text, fontWeight = FontWeight.Bold)
            if (status.truncated) Text(stringResource(R.string.cheat_truncated), style = MaterialTheme.typography.bodySmall)
            if (status.count > 0) {
                TextButton(onClick = { CheatsUi.page = 1 }) { Text(stringResource(R.string.cheat_show_results)) }
            }
        }
        Text(stringResource(R.string.cheat_search_hint), style = MaterialTheme.typography.bodySmall)
    }
}

// ---------------------------------------------------------------- results

@Composable
private fun ResultsPage() {
    var status by remember { mutableStateOf(readStatus()) }
    var hits by remember { mutableStateOf<List<Hit>>(emptyList()) }
    var shown by remember { mutableIntStateOf(50) }
    var editing by remember { mutableStateOf<Long?>(null) }
    var text by remember { mutableStateOf("") }
    val context = LocalContext.current

    LaunchedEffect(shown) {
        while (true) {
            val (s, h) = withContext(Dispatchers.Default) {
                val st = readStatus()
                st to (if (st.running) emptyList() else readHits(0, shown))
            }
            status = s
            if (!s.running) hits = h
            delay(900L)
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (status.count == 0L) {
            Text(
                stringResource(if (status.snapshot) R.string.cheat_snapshot_taken else R.string.cheat_no_results),
                style = MaterialTheme.typography.bodyMedium
            )
            return@Column
        }
        Text(stringResource(R.string.cheat_found, status.count.toInt()), fontWeight = FontWeight.Bold)
        val type = status.type
        hits.forEach { hit ->
            Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)) {
                Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(hex(hit.address), fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                        Text(hit.value, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f))
                        Text("(${hit.previous})", fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                        FilledTonalButton(onClick = {
                            editing = if (editing == hit.address) null else hit.address
                            text = hit.value
                        }) { Text(stringResource(R.string.cheat_edit)) }
                        OutlinedButton(onClick = {
                            val id = NativeLib.cheatWatchAdd(hit.address, type, status.size, "", "")
                            CheatsUi.message = if (id != 0) context.getString(R.string.cheat_added_to_watch) else context.getString(R.string.cheat_watch_full)
                        }) { Text(stringResource(R.string.cheat_to_watch)) }
                    }
                    if (editing == hit.address) {
                        ValueField(stringResource(R.string.cheat_value), text, { text = it }, Modifier.fillMaxWidth())
                        Button(onClick = {
                            val ok = NativeLib.cheatWriteValue(hit.address, type, text)
                            CheatsUi.message = context.getString(if (ok) R.string.cheat_written else R.string.cheat_write_failed)
                            if (ok) editing = null
                        }) { Text(stringResource(R.string.cheat_write)) }
                    }
                }
            }
        }
        if (status.count > shown) {
            OutlinedButton(onClick = { shown = (shown + 50).coerceAtMost(500) }, enabled = shown < 500) {
                Text(stringResource(R.string.cheat_more))
            }
        }
    }
}

// ---------------------------------------------------------------- watched addresses

private val FREEZE_LABELS = listOf(R.string.cheat_freeze_off, R.string.cheat_freeze_exact, R.string.cheat_freeze_min, R.string.cheat_freeze_max)

@Composable
private fun WatchPage() {
    val context = LocalContext.current
    var items by remember { mutableStateOf<List<Watched>>(emptyList()) }
    var editing by remember { mutableStateOf<Int?>(null) }
    var text by remember { mutableStateOf("") }
    var renaming by remember { mutableStateOf<Int?>(null) }
    var nameText by remember { mutableStateOf("") }
    var pointerFor by remember { mutableStateOf<Int?>(null) }
    var pointers by remember { mutableStateOf<List<PointerHit>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var addOpen by remember { mutableStateOf(false) }
    var addAddress by remember { mutableStateOf("") }
    var addType by remember { mutableIntStateOf(5) }

    LaunchedEffect(Unit) {
        while (true) {
            items = withContext(Dispatchers.Default) { readWatch() }
            delay(500L)
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { addOpen = !addOpen }) { Text(stringResource(R.string.cheat_add_address)) }
        if (addOpen) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ValueField(stringResource(R.string.cheat_address), addAddress, { addAddress = it }, Modifier.fillMaxWidth())
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TYPE_LABELS.forEachIndexed { index, label ->
                        FilterChip(selected = addType == index, onClick = { addType = index }, label = { Text(label) })
                    }
                }
                Button(onClick = {
                    val address = parseHex(addAddress)
                    if (address == null) {
                        CheatsUi.message = context.getString(R.string.cheat_err_value)
                    } else {
                        val id = NativeLib.cheatWatchAdd(address, addType, 0, "", "")
                        CheatsUi.message = context.getString(if (id != 0) R.string.cheat_added_to_watch else R.string.cheat_watch_full)
                        if (id != 0) addOpen = false
                    }
                }) { Text(stringResource(R.string.cheat_add)) }
            }
        }

        if (items.isEmpty()) {
            Text(stringResource(R.string.cheat_watch_empty), style = MaterialTheme.typography.bodyMedium)
        }

        items.forEach { entry ->
            Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)) {
                Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(entry.name.ifBlank { hex(entry.address) }, fontWeight = FontWeight.Bold, maxLines = 1)
                            val chain = if (entry.offsets.isBlank()) "" else " -> +${entry.offsets.replace(",", " -> +")}"
                            Text(
                                (TYPE_LABELS.getOrNull(entry.type) ?: "bytes") + "  " + hex(entry.address) + chain + "  = " + entry.resolved,
                                fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Text(entry.now, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                    }
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FREEZE_LABELS.forEachIndexed { mode, label ->
                            FilterChip(
                                selected = entry.freeze == mode,
                                onClick = {
                                    val value = if (mode == 0) "" else entry.frozen.ifBlank { entry.now }
                                    val ok = NativeLib.cheatWatchFreeze(entry.id, mode, value)
                                    if (!ok) CheatsUi.message = context.getString(R.string.cheat_freeze_failed)
                                },
                                label = { Text(stringResource(label), maxLines = 1) }
                            )
                        }
                    }
                    if (entry.freeze != 0) {
                        Text(
                            stringResource(R.string.cheat_frozen_at, entry.frozen),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = {
                            editing = if (editing == entry.id) null else entry.id
                            text = if (entry.freeze != 0 && entry.frozen.isNotBlank()) entry.frozen else entry.now
                        }) { Text(stringResource(R.string.cheat_edit)) }
                        OutlinedButton(onClick = {
                            renaming = if (renaming == entry.id) null else entry.id
                            nameText = entry.name
                        }) { Text(stringResource(R.string.cheat_rename)) }
                        OutlinedButton(onClick = {
                            val ok = NativeLib.cheatWatchSave(entry.id, entry.name.ifBlank { hex(entry.address) }, "")
                            CheatsUi.message = context.getString(if (ok) R.string.cheat_saved else R.string.cheat_save_failed)
                        }) { Text(stringResource(R.string.cheat_save)) }
                        OutlinedButton(onClick = {
                            if (pointerFor == entry.id) {
                                pointerFor = null
                            } else {
                                pointerFor = entry.id
                                pointers = emptyList()
                                searching = true
                            }
                        }) { Text(stringResource(R.string.cheat_pointers)) }
                        TextButton(onClick = { NativeLib.cheatWatchRemove(entry.id) }) { Text(stringResource(R.string.cheat_delete)) }
                    }
                    if (editing == entry.id) {
                        ValueField(stringResource(R.string.cheat_value), text, { text = it }, Modifier.fillMaxWidth())
                        Button(onClick = {
                            var ok = NativeLib.cheatWatchWrite(entry.id, text)
                            // a frozen value follows what was typed, otherwise it would be written back at once
                            if (ok && entry.freeze != 0) ok = NativeLib.cheatWatchFreeze(entry.id, entry.freeze, text)
                            CheatsUi.message = context.getString(if (ok) R.string.cheat_written else R.string.cheat_write_failed)
                            if (ok) editing = null
                        }) { Text(stringResource(R.string.cheat_write)) }
                    }
                    if (renaming == entry.id) {
                        ValueField(stringResource(R.string.cheat_name), nameText, { nameText = it }, Modifier.fillMaxWidth())
                        Button(onClick = {
                            NativeLib.cheatWatchRename(entry.id, nameText)
                            renaming = null
                        }) { Text(stringResource(R.string.cheat_rename)) }
                    }
                    if (pointerFor == entry.id) {
                        PointerSection(entry, searching, pointers, onDone = { searching = false; pointers = it })
                    }
                }
            }
        }
    }
}

@Composable
private fun PointerSection(entry: Watched, searching: Boolean, hits: List<PointerHit>, onDone: (List<PointerHit>) -> Unit) {
    val context = LocalContext.current
    LaunchedEffect(entry.id, searching) {
        if (searching) {
            val result = withContext(Dispatchers.Default) {
                NativeLib.cheatFindPointers(entry.address, 0x400, 30).mapNotNull { line ->
                    val p = line.split('\t')
                    if (p.size < 3) null else PointerHit(parseHex(p[0]) ?: return@mapNotNull null, parseHex(p[1]) ?: 0, parseHex(p[2]) ?: 0)
                }
            }
            onDone(result)
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(stringResource(R.string.cheat_pointers_hint), style = MaterialTheme.typography.bodySmall)
        if (searching) {
            Text(stringResource(R.string.cheat_pointers_searching))
        } else if (hits.isEmpty()) {
            Text(stringResource(R.string.cheat_pointers_none))
        }
        hits.forEach { hit ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "[${hex(hit.address)}] + ${hex(hit.offset)}",
                    fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f), fontSize = 13.sp
                )
                OutlinedButton(onClick = {
                    // a chain read from the pointer: the old chain continues after the new first step
                    val chain = (listOf(hex(hit.offset)) + entry.offsets.split(',').filter { it.isNotBlank() }).joinToString(",")
                    val id = NativeLib.cheatWatchAdd(hit.address, entry.type, entry.size, entry.name, chain)
                    CheatsUi.message = context.getString(if (id != 0) R.string.cheat_added_to_watch else R.string.cheat_watch_full)
                }) { Text(stringResource(R.string.cheat_use)) }
            }
        }
    }
}

// ---------------------------------------------------------------- cheats of the game

@Composable
private fun CheatsPage(activity: Emulator) {
    val context = LocalContext.current
    var items by remember { mutableStateOf<List<CheatItem>>(emptyList()) }
    var global by remember { mutableStateOf(NativeLib.cheatGetGlobalEnabled()) }

    LaunchedEffect(Unit) {
        while (true) {
            items = withContext(Dispatchers.Default) { readCheats() }
            delay(700L)
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Switch(checked = global, onCheckedChange = {
                global = it
                NativeLib.cheatSetGlobalEnabled(it)
            })
            Text(stringResource(R.string.cheat_global), modifier = Modifier.weight(1f))
        }
        if (!global) Text(stringResource(R.string.cheat_global_off), style = MaterialTheme.typography.bodySmall)

        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { NativeLib.cheatSetAllEnabled(true) }) { Text(stringResource(R.string.cheat_all_on)) }
            OutlinedButton(onClick = { NativeLib.cheatSetAllEnabled(false) }) { Text(stringResource(R.string.cheat_all_off)) }
            FilledTonalButton(onClick = {
                val ok = NativeLib.cheatSaveState()
                CheatsUi.message = context.getString(if (ok) R.string.cheat_state_saved else R.string.cheat_save_failed)
            }) { Text(stringResource(R.string.cheat_save_state)) }
            OutlinedButton(onClick = {
                val ok = NativeLib.cheatReload()
                CheatsUi.message = context.getString(if (ok) R.string.cheat_reloaded else R.string.cheat_no_cheats)
            }) { Text(stringResource(R.string.cheat_reload)) }
        }

        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { activity.pickCheatFile() }) { Text(stringResource(R.string.cheat_import)) }
            OutlinedButton(onClick = {
                val text = NativeLib.cheatExportText()
                if (text == null) {
                    CheatsUi.message = context.getString(R.string.cheat_no_cheats)
                } else {
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, text)
                    }
                    context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }) { Text(stringResource(R.string.cheat_share)) }
        }

        if (items.isEmpty()) Text(stringResource(R.string.cheat_no_cheats), style = MaterialTheme.typography.bodyMedium)
        items.forEach { item ->
            Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(item.name, fontWeight = FontWeight.Medium)
                        if (item.broken) Text(stringResource(R.string.cheat_broken), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(checked = item.on, enabled = !item.broken, onCheckedChange = { NativeLib.cheatSetEnabled(item.index, it) })
                }
            }
        }
    }
}

// ---------------------------------------------------------------- memory

@Composable
private fun MemoryPage() {
    val context = LocalContext.current
    var addressText by remember { mutableStateOf("") }
    var base by remember { mutableStateOf<Long?>(null) }
    var bytes by remember { mutableStateOf<ByteArray?>(null) }
    var editRow by remember { mutableStateOf<Long?>(null) }
    var editText by remember { mutableStateOf("") }
    val rowSize = 16
    val rows = 16

    suspend fun load() {
        val start = base ?: return
        bytes = withContext(Dispatchers.Default) { NativeLib.cheatReadBytes(start, rowSize * rows) }
    }

    LaunchedEffect(base) {
        while (base != null) {
            load()
            delay(800L)
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ValueField(stringResource(R.string.cheat_address), addressText, { addressText = it }, Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
            Button(onClick = {
                val address = parseHex(addressText)
                if (address == null) CheatsUi.message = context.getString(R.string.cheat_err_value) else base = address and 0xFFFFFFF0L
            }) { Text(stringResource(R.string.cheat_show)) }
            OutlinedButton(enabled = base != null, onClick = { base = ((base ?: 0L) - rowSize * rows).coerceAtLeast(0L) }) {
                Text(stringResource(R.string.cheat_prev))
            }
            OutlinedButton(enabled = base != null, onClick = { base = ((base ?: 0L) + rowSize * rows).coerceAtMost(0xFFFFFFF0L) }) {
                Text(stringResource(R.string.cheat_next))
            }
        }

        val data = bytes
        val start = base
        if (start != null && data != null) {
            if (data.isEmpty()) Text(stringResource(R.string.cheat_unmapped), color = MaterialTheme.colorScheme.error)
            for (row in 0 until rows) {
                val offset = row * rowSize
                if (offset >= data.size) break
                val count = minOf(rowSize, data.size - offset)
                val chunk = data.copyOfRange(offset, offset + count)
                val address = start + offset
                val hexText = chunk.joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }
                val ascii = chunk.map { b -> val c = b.toInt() and 0xFF; if (c in 32..126) c.toChar() else '.' }.joinToString("")
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                    modifier = Modifier.fillMaxWidth().clickable {
                        editRow = if (editRow == address) null else address
                        editText = hexText
                    }
                ) {
                    Column(Modifier.fillMaxWidth().padding(8.dp)) {
                        Text(hex(address).padStart(8, '0') + "  " + ascii, fontFamily = FontFamily.Monospace, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        Text(hexText, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                    }
                }
                if (editRow == address) {
                    ValueField(stringResource(R.string.cheat_hex_bytes), editText, { editText = it }, Modifier.fillMaxWidth())
                    Button(onClick = {
                        val parsed = editText.split(' ', ',').filter { it.isNotBlank() }.map { it.toIntOrNull(16) }
                        if (parsed.isEmpty() || parsed.any { it == null || it !in 0..255 }) {
                            CheatsUi.message = context.getString(R.string.cheat_err_value)
                        } else {
                            val ok = NativeLib.cheatWriteBytes(address, ByteArray(parsed.size) { parsed[it]!!.toByte() })
                            CheatsUi.message = context.getString(if (ok) R.string.cheat_written else R.string.cheat_write_failed)
                            if (ok) editRow = null
                        }
                    }) { Text(stringResource(R.string.cheat_write)) }
                }
            }
        }
    }
}
