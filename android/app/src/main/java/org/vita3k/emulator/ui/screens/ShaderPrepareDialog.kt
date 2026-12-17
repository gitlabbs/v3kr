package org.vita3k.emulator.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.vita3k.emulator.R
import org.vita3k.emulator.data.AppInfo
import org.vita3k.emulator.data.GameProfiles
import org.vita3k.emulator.data.ShaderCacheVault

/**
 * "Game preparation": checks the backup shader cache of the game and copies it back when it still fits, and shows the
 * game profile (notes, known issues, recommended settings) when the extension database has one.
 * The shaders themselves are compiled by the emulator when the game starts (its launch overlay).
 */
@Composable
fun ShaderPrepareDialog(
    app: AppInfo,
    onLaunch: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var verdict by remember(app.titleId) { mutableStateOf<ShaderCacheVault.Verdict?>(null) }
    var profile by remember(app.titleId) { mutableStateOf<GameProfiles.Profile?>(null) }
    var appliedCount by remember(app.titleId) { mutableStateOf<Int?>(null) }

    LaunchedEffect(app.titleId) {
        withContext(Dispatchers.IO) {
            profile = try {
                GameProfiles.load(app.titleId)
            } catch (_: Exception) {
                null
            }
            verdict = try {
                ShaderCacheVault.restoreTitle(context.applicationContext, app.titleId)
            } catch (_: Exception) {
                ShaderCacheVault.Verdict.NoBackup
            }
        }
    }

    val current = verdict
    val currentProfile = profile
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

                if (currentProfile != null) {
                    ProfileSection(currentProfile)
                    if (currentProfile.settings.isNotEmpty()) {
                        val applied = appliedCount
                        TextButton(onClick = {
                            scope.launch {
                                val done = withContext(Dispatchers.IO) {
                                    try {
                                        GameProfiles.applySettings(app.titleId, currentProfile).size
                                    } catch (_: Exception) {
                                        -1
                                    }
                                }
                                appliedCount = done
                            }
                        }) {
                            Text(stringResource(R.string.profile_apply))
                        }
                        if (applied != null) {
                            Text(
                                if (applied > 0) stringResource(R.string.profile_applied, applied)
                                else stringResource(R.string.profile_apply_failed),
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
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

@Composable
private fun ProfileSection(profile: GameProfiles.Profile) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            if (profile.name.isNotEmpty()) "${stringResource(R.string.profile_header)}: ${profile.name}"
            else stringResource(R.string.profile_header),
            style = MaterialTheme.typography.titleSmall
        )
        if (profile.notes.isNotEmpty()) {
            Text(stringResource(R.string.profile_notes), style = MaterialTheme.typography.labelLarge)
            profile.notes.forEach { Text("• $it", style = MaterialTheme.typography.bodyMedium) }
        }
        if (profile.issues.isNotEmpty()) {
            Text(stringResource(R.string.profile_issues), style = MaterialTheme.typography.labelLarge)
            profile.issues.forEach { issue ->
                val mark = when (issue.level) {
                    "bug" -> "✖"
                    "warn" -> "⚠"
                    else -> "ℹ"
                }
                Text("$mark ${issue.text}", style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (profile.settings.isNotEmpty()) {
            Text(stringResource(R.string.profile_settings), style = MaterialTheme.typography.labelLarge)
            profile.settings.forEach { (key, value) ->
                Text("• ${settingLabel(key)}: ${settingValue(key, value)}", style = MaterialTheme.typography.bodyMedium)
            }
        }
        profile.tested?.let {
            Text(stringResource(R.string.profile_tested, it), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun settingLabel(key: String): String = when (key) {
    "resolution_multiplier" -> stringResource(R.string.settings_gpu_resolution)
    "screen_filter" -> stringResource(R.string.settings_gpu_screen_filter)
    "fsr_sharpness" -> stringResource(R.string.settings_gpu_fsr_sharpness)
    "anisotropic_filtering" -> stringResource(R.string.settings_gpu_anisotropic)
    "high_accuracy" -> stringResource(R.string.settings_gpu_accuracy)
    "disable_surface_sync" -> stringResource(R.string.settings_gpu_disable_surface_sync)
    "async_pipeline_compilation" -> stringResource(R.string.settings_gpu_async_pipeline)
    "accurate_thread_scheduling" -> stringResource(R.string.settings_gpu_accurate_scheduling)
    else -> key
}

@Composable
private fun settingValue(key: String, value: Any): String = when {
    value is Boolean -> stringResource(if (value) R.string.profile_on else R.string.profile_off)
    key == "resolution_multiplier" && value is Float -> String.format("%.2f×", value)
    key == "fsr_sharpness" && value is Float -> "${(value * 100).toInt()}%"
    else -> value.toString()
}
