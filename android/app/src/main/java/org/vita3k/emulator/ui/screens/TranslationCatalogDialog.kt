package org.vita3k.emulator.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.vita3k.emulator.R
import org.vita3k.emulator.data.TranslationCatalog
import org.vita3k.emulator.ui.components.AlertDialog

private const val COMMUNITY_CATALOG_URL = "https://4pda.to/forum/index.php?showtopic=771459"

/** Translations of the catalog that fit [titleId]; picking one hands it to [onInstall] (download and install). */
@Composable
fun TranslationCatalogDialog(
    titleId: String,
    gameTitle: String,
    onDismiss: () -> Unit,
    onInstall: (TranslationCatalog.Entry) -> Unit
) {
    var loading by remember(titleId) { mutableStateOf(true) }
    var entries by remember(titleId) { mutableStateOf<List<TranslationCatalog.Entry>?>(null) }
    LaunchedEffect(titleId) {
        entries = TranslationCatalog.entriesFor(titleId)
        loading = false
    }

    val uriHandler = LocalUriHandler.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.translation_catalog_title)) },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.verticalScroll(rememberScrollState())
            ) {
                Text(gameTitle, style = MaterialTheme.typography.bodySmall)
                val list = entries
                when {
                    loading -> Text(stringResource(R.string.translation_catalog_loading))
                    list == null -> Text(stringResource(R.string.translation_catalog_error))
                    list.isEmpty() -> Text(stringResource(R.string.translation_catalog_none))
                    else -> list.forEach { entry ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onInstall(entry) }
                                .padding(vertical = 8.dp)
                        ) {
                            Text(entry.name, style = MaterialTheme.typography.titleMedium)
                            val meta = listOfNotNull(
                                entry.version.takeIf { it.isNotBlank() },
                                entry.sizeBytes.takeIf { it > 0 }?.let { "%.1f MB".format(it / 1048576.0) }
                            ).joinToString(" · ")
                            if (meta.isNotEmpty()) Text(meta, style = MaterialTheme.typography.bodySmall)
                            if (entry.note.isNotBlank()) Text(entry.note, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                // translations the list does not have yet: the community catalog, an archive from there is picked by hand
                // (Install -> Translation) and goes through the same installer
                Text(stringResource(R.string.translation_catalog_manual), style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { runCatching { uriHandler.openUri(COMMUNITY_CATALOG_URL) } }) {
                    Text(stringResource(R.string.translation_catalog_open_4pda))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) }
        }
    )
}
