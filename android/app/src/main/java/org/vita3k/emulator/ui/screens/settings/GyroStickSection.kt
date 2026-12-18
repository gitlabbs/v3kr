package org.vita3k.emulator.ui.screens.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.vita3k.emulator.R
import org.vita3k.emulator.data.EmulatorConfig
import kotlin.math.roundToInt

/**
 * Gyroscope of the device moves the right stick (aiming by turning the device).
 * The values are part of the settings of the current scope, so a game can have its own.
 */
@Composable
internal fun GyroStickSection(
    cfg: EmulatorConfig,
    onUpdate: (EmulatorConfig.() -> Unit) -> Unit,
    onShowHelp: (SettingsHelpEntry) -> Unit
) {
    val help = SettingsHelpEntry(
        title = stringResource(R.string.settings_gyro_stick),
        body = stringResource(R.string.settings_gyro_stick_desc)
    )
    SettingsSectionCard(
        title = stringResource(R.string.settings_gyro_stick),
        summary = null,
        help = help,
        onShowHelp = onShowHelp
    ) {
        SettingsToggleRow(
            title = stringResource(R.string.settings_gyro_stick_enable),
            checked = cfg.gyroStick,
            onCheckedChange = { checked -> onUpdate { gyroStick = checked } },
            help = help,
            onShowHelp = onShowHelp
        )
        if (cfg.gyroStick) {
            val percent = (cfg.gyroStickSensitivity * 100f).roundToInt().coerceIn(10, 500)
            SettingsSliderRow(
                title = stringResource(R.string.settings_gyro_stick_sensitivity),
                valueLabel = stringResource(R.string.settings_gyro_stick_sensitivity_val, percent),
                value = percent.toFloat(),
                onValueChange = { newValue ->
                    onUpdate { gyroStickSensitivity = (newValue.roundToInt().coerceIn(10, 500) / 10 * 10) / 100f }
                },
                valueRange = 10f..500f,
                steps = 48,
                help = help,
                onShowHelp = onShowHelp
            )
            SettingsToggleRow(
                title = stringResource(R.string.settings_gyro_stick_invert_x),
                checked = cfg.gyroStickInvertX,
                onCheckedChange = { checked -> onUpdate { gyroStickInvertX = checked } },
                help = help,
                onShowHelp = onShowHelp
            )
            SettingsToggleRow(
                title = stringResource(R.string.settings_gyro_stick_invert_y),
                checked = cfg.gyroStickInvertY,
                onCheckedChange = { checked -> onUpdate { gyroStickInvertY = checked } },
                help = help,
                onShowHelp = onShowHelp
            )
        }
    }
}
