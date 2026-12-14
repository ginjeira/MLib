package app.spotygram

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private const val MAX_VISIBLE_DIAGNOSTICS = 20
private const val DIAGNOSTIC_FAILOVER_APPLIED = "failover_applied"

@Composable
internal fun RadioSourcesDialog(
    app: SpotygramApp,
    station: RadioStation,
    onDismiss: () -> Unit,
) {
    val endpoints by app.radio.endpoints.collectAsStateWithLifecycle()
    val diagnostics by app.radio.diagnostics.collectAsStateWithLifecycle()
    val fallbacks = endpoints[station.uuid].orEmpty().take(RADIO_MAX_FALLBACK_ENDPOINTS)
    val recentDiagnostics =
        remember(diagnostics) { diagnostics.takeLast(MAX_VISIBLE_DIAGNOSTICS).reversed() }
    var addUrl by remember(station.uuid) { mutableStateOf("") }
    var addMessage by remember(station.uuid) { mutableStateOf<String?>(null) }
    var addMessageIsError by remember(station.uuid) { mutableStateOf(false) }
    var testing by remember(station.uuid) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun addFallback() {
        val result =
            try {
                app.radio.addRadioFallback(station.uuid, station.urlResolved, addUrl)
            } catch (exception: CancellationException) {
                throw exception
            } catch (_: Exception) {
                RadioFallbackAddResult.FAILED
            }
        if (result == RadioFallbackAddResult.ADDED) {
            addUrl = ""
            addMessage = tr(R.string.radio_sources_added)
            addMessageIsError = false
        } else {
            val message = fallbackAddMessage(result)
            addMessage = message
            addMessageIsError = true
            app.notices.tryEmit(message)
        }
    }

    GlassDialog(
        onDismissRequest = { if (!testing) onDismiss() },
        title = { Text(tr(R.string.radio_sources_title)) },
        text = {
            Column(
                Modifier.fillMaxWidth()
                    .heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    tr(R.string.radio_primary_source),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = station.urlResolved,
                    onValueChange = {},
                    readOnly = true,
                    maxLines = 2,
                    modifier = Modifier.fillMaxWidth(),
                )

                Text(
                    tr(R.string.radio_fallback_sources),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (fallbacks.isEmpty()) {
                    Text(
                        tr(R.string.radio_sources_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    fallbacks.forEach { endpoint ->
                        FallbackSourceRow(
                            endpoint = endpoint,
                            onRemove = {
                                val removed =
                                    try {
                                        app.radio.removeRadioFallback(station.uuid, endpoint.url)
                                    } catch (_: Exception) {
                                        false
                                    }
                                if (!removed) {
                                    app.notices.tryEmit(
                                        tr(R.string.radio_sources_remove_failed)
                                    )
                                }
                            },
                        )
                    }
                }

                OutlinedTextField(
                    value = addUrl,
                    onValueChange = {
                        addUrl = it
                        if (addMessageIsError) addMessage = null
                    },
                    label = { Text(tr(R.string.radio_sources_add_url)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        enabled = addUrl.isNotBlank(),
                        onClick = { addFallback() },
                    ) {
                        Text(tr(R.string.add_source))
                    }
                }
                addMessage?.let { message ->
                    Text(
                        message,
                        style = MaterialTheme.typography.bodySmall,
                        color =
                            if (addMessageIsError) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.primary,
                    )
                }

                GlassButton(
                    onClick = {
                        scope.launch {
                            testing = true
                            val failed =
                                try {
                                    app.radio.refreshRadioEndpoints(station, force = true)
                                    false
                                } catch (exception: CancellationException) {
                                    throw exception
                                } catch (_: Exception) {
                                    true
                                } finally {
                                    testing = false
                                }
                            app.notices.tryEmit(
                                tr(
                                    if (failed) R.string.radio_sources_test_failed
                                    else R.string.radio_sources_tested
                                )
                            )
                        }
                    },
                    enabled = !testing,
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                ) {
                    if (testing) {
                        CircularProgressIndicator(
                            Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(tr(R.string.radio_sources_testing), maxLines = 1)
                    } else {
                        Icon(Icons.Rounded.Refresh, null, Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(tr(R.string.radio_sources_test), maxLines = 1)
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)

                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        tr(R.string.radio_sources_diagnostics),
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    TextButton(
                        onClick = { app.radio.clearRadioDiagnostics() },
                        enabled = recentDiagnostics.isNotEmpty(),
                    ) {
                        Text(tr(R.string.clear))
                    }
                }
                if (recentDiagnostics.isEmpty()) {
                    Text(
                        tr(R.string.radio_sources_no_diagnostics),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    recentDiagnostics.forEach { event -> DiagnosticRow(event) }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !testing, onClick = onDismiss) {
                Text(tr(R.string.close))
            }
        },
    )
}

@Composable
private fun FallbackSourceRow(
    endpoint: RadioEndpoint,
    onRemove: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.padding(start = 12.dp, top = 6.dp, bottom = 6.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    endpoint.url,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "${originLabel(endpoint.origin)} · ${statusLabel(endpoint.status)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = onRemove) {
                Text(tr(R.string.remove))
            }
        }
    }
}

@Composable
private fun DiagnosticRow(event: RadioDiagnosticEvent) {
    val time =
        remember(event.timestampMillis) {
            if (event.timestampMillis <= 0L) ""
            else SimpleDateFormat("HH:mm:ss", Locale.getDefault())
                .format(Date(event.timestampMillis))
        }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                diagnosticLabel(event.event),
                Modifier.weight(1f),
                style = MaterialTheme.typography.labelMedium,
            )
            if (time.isNotEmpty()) {
                Text(
                    time,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (event.stationName.isNotBlank()) {
            Text(
                event.stationName,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (event.url.isNotBlank()) {
            Text(
                event.url,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        val extra =
            listOfNotNull(event.detail, event.errorCode)
                .filter { it.isNotBlank() }
                .distinct()
                .joinToString(" · ")
        if (extra.isNotBlank()) {
            Text(
                extra,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun fallbackAddMessage(result: RadioFallbackAddResult): String =
    when (result) {
        RadioFallbackAddResult.HTTPS_ONLY -> tr(R.string.radio_https_only)
        RadioFallbackAddResult.INVALID -> tr(R.string.radio_sources_invalid)
        RadioFallbackAddResult.DUPLICATE -> tr(R.string.radio_sources_duplicate)
        RadioFallbackAddResult.LIMIT ->
            tr(R.string.radio_sources_limit, RADIO_MAX_FALLBACK_ENDPOINTS)
        RadioFallbackAddResult.FAILED -> tr(R.string.radio_sources_add_failed)
        RadioFallbackAddResult.ADDED -> tr(R.string.radio_sources_added)
    }

private fun originLabel(origin: String): String =
    when (origin) {
        RADIO_ENDPOINT_ORIGIN_MANUAL -> tr(R.string.radio_sources_origin_manual)
        RADIO_ENDPOINT_ORIGIN_TUNEIN -> tr(R.string.radio_source_tunein)
        RADIO_ENDPOINT_ORIGIN_IMPORT -> tr(R.string.radio_sources_origin_import)
        else -> tr(R.string.radio_sources_origin_browser)
    }

private fun statusLabel(status: RadioHealthStatus): String =
    when (status) {
        RadioHealthStatus.HEALTHY -> tr(R.string.radio_sources_status_healthy)
        RadioHealthStatus.UNHEALTHY -> tr(R.string.radio_sources_status_unhealthy)
        RadioHealthStatus.UNKNOWN -> tr(R.string.radio_sources_status_unknown)
    }

private fun diagnosticLabel(event: String): String =
    when (event) {
        RadioDiagnosticEvent.LOAD_ERROR -> tr(R.string.radio_diag_load_error)
        RadioDiagnosticEvent.PLAYER_ERROR -> tr(R.string.radio_diag_player_error)
        RadioDiagnosticEvent.PROBE_OK -> tr(R.string.radio_diag_probe_ok)
        RadioDiagnosticEvent.PROBE_FAILED -> tr(R.string.radio_diag_probe_failed)
        RadioDiagnosticEvent.FAILOVER_SELECTED -> tr(R.string.radio_diag_failover_selected)
        DIAGNOSTIC_FAILOVER_APPLIED -> tr(R.string.radio_diag_failover_applied)
        else -> event
    }
