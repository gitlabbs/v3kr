package org.vita3k.emulator.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.vita3k.emulator.R
import org.vita3k.emulator.data.TranslationInstaller

/** Lists the games that have a translation installed by the app and puts the original files back on request. */
@Composable
fun TranslationRemoveDialog(onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var titles by remember { mutableStateOf<List<String>?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    val removedText = stringResource(R.string.translation_removed)
    val failedText = stringResource(R.string.translation_remove_failed)

    LaunchedEffect(Unit) {
        titles = withContext(Dispatchers.IO) { TranslationInstaller.installedTitles() }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.translation_remove_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val list = titles
                if (list != null && list.isEmpty()) {
                    Text(stringResource(R.string.translation_remove_none))
                } else if (list != null) {
                    Text(stringResource(R.string.translation_remove_desc))
                    list.forEach { id ->
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    val ok = TranslationInstaller.remove(id)
                                    message = if (ok) "$id: $removedText" else "$id: $failedText"
                                    titles = withContext(Dispatchers.IO) { TranslationInstaller.installedTitles() }
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text(id) }
                    }
                }
                message?.let { Text(it) }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.shader_prepare_close)) }
        }
    )
}
