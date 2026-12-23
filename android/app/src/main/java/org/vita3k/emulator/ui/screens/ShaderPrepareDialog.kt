package org.vita3k.emulator.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import org.vita3k.emulator.ui.components.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.vita3k.emulator.R
import org.vita3k.emulator.data.AppInfo
import org.vita3k.emulator.data.ShaderCacheVault

/**
 * "Game preparation": checks the backup shader cache of the game and copies it back when it still fits.
 * The shaders themselves are compiled by the emulator when the game starts (its launch overlay).
 */
@Composable
fun ShaderPrepareDialog(
    app: AppInfo,
    onLaunch: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var verdict by remember(app.titleId) { mutableStateOf<ShaderCacheVault.Verdict?>(null) }

    LaunchedEffect(app.titleId) {
        withContext(Dispatchers.IO) {
            verdict = try {
                ShaderCacheVault.restoreTitle(context.applicationContext, app.titleId)
            } catch (_: Exception) {
                ShaderCacheVault.Verdict.NoBackup
            }
        }
    }

    val current = verdict
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.shader_prepare_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (current == null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                        Text(stringResource(R.string.shader_prepare_checking))
                    }
                } else {
                    Text(
                        when (current) {
                            is ShaderCacheVault.Verdict.Usable ->
                                stringResource(R.string.shader_prepare_usable, current.shaders, current.restored)
                            is ShaderCacheVault.Verdict.NoBackup -> stringResource(R.string.shader_prepare_none)
                            is ShaderCacheVault.Verdict.NoAccess -> stringResource(R.string.shader_prepare_no_access)
                            is ShaderCacheVault.Verdict.Stale -> when (current.reason) {
                                ShaderCacheVault.StaleReason.SHADER_VERSION -> stringResource(R.string.shader_prepare_stale_version)
                                ShaderCacheVault.StaleReason.GPU_FEATURES -> stringResource(R.string.shader_prepare_stale_gpu)
                                ShaderCacheVault.StaleReason.DAMAGED -> stringResource(R.string.shader_prepare_damaged)
                            }
                        }
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onLaunch, enabled = current != null) {
                Text(stringResource(R.string.shader_prepare_launch))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.shader_prepare_close))
            }
        }
    )
}
