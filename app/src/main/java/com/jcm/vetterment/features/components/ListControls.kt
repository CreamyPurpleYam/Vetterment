package com.jcm.vetterment.features.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
fun ListSearch(value: String, onChange: (String) -> Unit, label: String) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        modifier = Modifier.fillMaxWidth(),
        label = { Text(label) },
        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
        trailingIcon = {
            if (value.isNotEmpty()) {
                IconButton(onClick = { onChange("") }) {
                    Icon(Icons.Default.Close, contentDescription = "Clear search")
                }
            }
        },
        singleLine = true
    )
}

@Composable
fun ListFilters(options: List<String>, selected: String, onSelect: (String) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        for (option in options) {
            FilterChip(selected = option == selected, onClick = { onSelect(option) },
                label = { Text(if (option == option.uppercase()) option.replace('_', ' ').lowercase().replaceFirstChar { it.titlecase() } else option) })
        }
    }
}

@Composable
fun ListStatus(loading: Boolean, error: String, empty: Boolean, emptyText: String, onRetry: (() -> Unit)? = null) {
    when {
        loading -> Row(Modifier.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            Text("Loading...", style = MaterialTheme.typography.bodyMedium)
        }
        error.isNotBlank() -> Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(error, Modifier.weight(1f, fill = false),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            if (onRetry != null) TextButton(onClick = onRetry) { Text("Retry") }
        }
        empty -> Text(emptyText, Modifier.padding(vertical = 8.dp),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

fun matchesSearch(query: String, vararg values: String?): Boolean =
    query.isBlank() || values.any {
        it?.replace('_', ' ')?.contains(query.trim().replace('_', ' '), ignoreCase = true) == true
    }

fun LazyListScope.loadMoreItems(visible: Int, total: Int, onClick: () -> Unit) {
    if (visible < total) {
        item { TextButton(onClick = onClick) { Text("Load more") } }
    }
}
