package org.vita3k.emulator.ui.screens.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Modifier
import org.vita3k.emulator.R

private class FaqTopic(@StringRes val title: Int, @StringRes val body: Int)

private val FAQ_TOPICS = listOf(
    FaqTopic(R.string.faq_hotkeys_title, R.string.faq_hotkeys_body),
    FaqTopic(R.string.faq_custom_title, R.string.faq_custom_body),
    FaqTopic(R.string.faq_bp_title, R.string.faq_bp_body),
    FaqTopic(R.string.faq_pause_title, R.string.faq_pause_body),
    FaqTopic(R.string.faq_screens_title, R.string.faq_screens_body),
    FaqTopic(R.string.faq_capture_title, R.string.faq_capture_body),
    FaqTopic(R.string.faq_cheats_title, R.string.faq_cheats_body)
)

/** Help: how the gamepad, the hotkeys and Big Picture work (the same text as the PDF guide). */
@Composable
internal fun FaqSection(onShowHelp: (SettingsHelpEntry) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        for (topic in FAQ_TOPICS) {
            SettingsSectionCard(title = stringResource(topic.title), summary = null, help = null, onShowHelp = onShowHelp) {
                Text(
                    text = stringResource(topic.body),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier
                )
            }
        }
    }
}
