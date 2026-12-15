package app.spotygram

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

private data class ManualSection(val title: Int, val body: Int)

private val manualSections =
    listOf(
        ManualSection(R.string.manual_section_what, R.string.manual_what_body),
        ManualSection(R.string.manual_section_start, R.string.manual_start_body),
        ManualSection(R.string.manual_section_destination, R.string.manual_destination_body),
        ManualSection(R.string.manual_section_music, R.string.manual_music_body),
        ManualSection(R.string.manual_section_delete, R.string.manual_delete_body),
        ManualSection(R.string.manual_section_mood_continuation, R.string.manual_mood_continuation_body),
        ManualSection(R.string.manual_section_radio, R.string.manual_radio_body),
        ManualSection(R.string.manual_section_podcasts, R.string.manual_podcast_body),
        ManualSection(R.string.manual_section_automations, R.string.manual_automations_body),
        ManualSection(R.string.manual_section_settings, R.string.manual_settings_body),
        ManualSection(R.string.manual_section_sync, R.string.manual_sync_body),
        ManualSection(R.string.manual_section_privacy, R.string.manual_privacy_body),
        ManualSection(R.string.manual_section_troubleshooting, R.string.manual_troubleshooting_body),
    )

@Composable
internal fun ManualScreen(
    app: SpotygramApp,
    onBack: () -> Unit,
    onClose: () -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        SettingsHeader(R.string.manual, onClose, onBack)
        LazyColumn(
            Modifier.fillMaxWidth().weight(1f, fill = false).navigationBarsPadding(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            item(key = "intro") {
                Text(
                    tr(R.string.manual_intro),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            items(manualSections, key = { it.title }) { section ->
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        tr(section.title),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        tr(section.body),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
