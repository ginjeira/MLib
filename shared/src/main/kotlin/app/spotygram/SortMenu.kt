package app.spotygram

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.SortByAlpha
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

data class SortOption(
    val field: SortField,
    val label: Int,
    val defaultDirection: SortDirection = SortDirection.ASC,
)

@Composable
fun LibrarySortButton(
    spec: SortSpec,
    default: SortSpec,
    options: List<SortOption>,
    onSelect: (SortSpec) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    val currentLabel = options.firstOrNull { it.field == spec.field }?.label ?: R.string.sort_custom_order
    val directionLabel =
        if (spec.direction == SortDirection.ASC) R.string.sort_ascending else R.string.sort_descending
    val description =
        tr(R.string.sort_by) + ": " + tr(currentLabel) + ", " + tr(directionLabel)
    Box(modifier) {
        IconButton(onClick = { expanded = true }) {
            Icon(
                Icons.Rounded.SortByAlpha,
                contentDescription = description,
                tint =
                    if (spec != default) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            Text(
                tr(R.string.sort_by),
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            options.forEach { option ->
                DropdownMenuItem(
                    text = { Text(tr(option.label)) },
                    trailingIcon = {
                        if (option.field == spec.field) {
                            Icon(
                                if (spec.direction == SortDirection.ASC) Icons.Rounded.ArrowUpward
                                else Icons.Rounded.ArrowDownward,
                                contentDescription = null,
                            )
                        }
                    },
                    onClick = {
                        val next =
                            if (option.field == spec.field) spec.reversed()
                            else SortSpec(option.field, option.defaultDirection)
                        expanded = false
                        onSelect(next)
                    },
                )
            }
        }
    }
}
