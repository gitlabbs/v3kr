package org.vita3k.emulator.ui.components

import android.os.Environment
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import org.vita3k.emulator.R
import java.io.File

class PickerRequest(
    val folder: Boolean,
    val extensions: Set<String>,
    val onResult: (String?) -> Unit
)

/** The app's own file / folder chooser for the gamepad (the system one is hard to drive without a touch screen). */
object PadPicker {
    var request by mutableStateOf<PickerRequest?>(null)
        private set

    fun pick(folder: Boolean, extensions: Set<String>, onResult: (String?) -> Unit) {
        request = PickerRequest(folder, extensions, onResult)
    }

    fun finish(path: String?) {
        val r = request ?: return
        request = null
        r.onResult(path)
    }

    /** files of [dir] that have one of [extensions] (all files when it is empty), sorted */
    fun filesIn(dir: File, extensions: Set<String>): List<String> =
        (dir.listFiles() ?: emptyArray()).filter { it.isFile && matches(it.name, extensions) }.map { it.absolutePath }.sorted()

    internal fun matches(name: String, extensions: Set<String>): Boolean =
        extensions.isEmpty() || extensions.any { name.lowercase().endsWith(it.lowercase()) }
}

private fun listDir(dir: File, req: PickerRequest): List<File> =
    (dir.listFiles() ?: emptyArray())
        .filter { it.isDirectory || (!req.folder && PadPicker.matches(it.name, req.extensions)) }
        .sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))

@Composable
fun PadFilePickerHost() {
    val req = PadPicker.request ?: return
    val root = remember { Environment.getExternalStorageDirectory() }
    var dir by remember(req) { mutableStateOf(root) }
    val entries = remember(dir, req) { listDir(dir, req) }
    val canGoUp = dir.parentFile != null && dir.path != "/storage"

    fun up() {
        if (canGoUp && dir.path != root.path) dir = dir.parentFile!! else PadPicker.finish(null)
    }

    Dialog(onDismissRequest = { up() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        PadWindowKeys()
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    stringResource(if (req.folder) R.string.picker_title_folder else R.string.picker_title_file),
                    style = MaterialTheme.typography.titleLarge
                )
                Text(
                    dir.path,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                LazyColumn(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    if (canGoUp) {
                        item { PickerRow(stringResource(R.string.picker_up)) { up() } }
                    }
                    if (entries.isEmpty()) {
                        item {
                            Text(
                                stringResource(R.string.picker_empty),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                    }
                    items(entries, key = { it.absolutePath }) { f ->
                        PickerRow((if (f.isDirectory) "\u25B8  " else "      ") + f.name) {
                            if (f.isDirectory) dir = f else PadPicker.finish(f.absolutePath)
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                    TextButton(onClick = { PadPicker.finish(null) }) { Text(stringResource(R.string.action_cancel)) }
                    if (req.folder) {
                        Button(onClick = { PadPicker.finish(dir.absolutePath) }) {
                            Text(stringResource(R.string.picker_select_folder))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PickerRow(text: String, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Text(
        text = text,
        style = MaterialTheme.typography.bodyLarge,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .fillMaxWidth()
            .onFocusChanged { focused = it.isFocused }
            .background(if (focused) MaterialTheme.colorScheme.primary.copy(alpha = 0.22f) else androidx.compose.ui.graphics.Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 12.dp)
    )
}
