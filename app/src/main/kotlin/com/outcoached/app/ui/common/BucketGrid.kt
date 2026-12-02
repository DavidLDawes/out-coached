package com.outcoached.app.ui.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

private const val COLUMNS = 3

/**
 * The run/pass outcome-bucket grid, shared between the player screen and
 * the operator's result-entry backlog for muscle-memory symmetry
 * (DESIGN.md §7.2). Buckets always come from game config, never hardcoded
 * here (CLAUDE.md rule #7).
 *
 * Deliberately *not* a LazyVerticalGrid. A bucket list is at most around ten
 * entries, and a lazy grid throws when it's measured inside a vertically
 * scrolling parent with unbounded height. The player screen scrolls, so it
 * crashed as soon as the grid appeared there.
 */
@Composable
fun BucketGrid(
    buckets: List<String>,
    selected: String?,
    onSelect: (String) -> Unit,
    enabled: Boolean = true,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        buckets.chunked(COLUMNS).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { bucket ->
                    FilterChip(
                        selected = bucket == selected,
                        onClick = { if (enabled) onSelect(bucket) },
                        label = { Text(bucket) },
                        enabled = enabled,
                        modifier = Modifier.weight(1f),
                    )
                }
                // Keep the last row's chips the same width as full rows.
                repeat(COLUMNS - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}
