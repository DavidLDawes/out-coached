package com.outcoached.app.ui.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * The run/pass outcome-bucket grid, shared between the player screen and
 * the operator's result-entry backlog for muscle-memory symmetry
 * (DESIGN.md §7.2). Buckets always come from game config, never hardcoded
 * here — see CLAUDE.md rule #7.
 */
@Composable
fun BucketGrid(
    buckets: List<String>,
    selected: String?,
    onSelect: (String) -> Unit,
    enabled: Boolean = true,
) {
    LazyVerticalGrid(
        columns = GridCells.Fixed(3),
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(buckets) { bucket ->
            FilterChip(
                selected = bucket == selected,
                onClick = { if (enabled) onSelect(bucket) },
                label = { Text(bucket) },
                enabled = enabled,
            )
        }
    }
}
