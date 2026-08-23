package com.outcoached.app.ui.operator

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.outcoached.app.data.model.BucketConfig
import com.outcoached.app.data.model.PlayType
import com.outcoached.app.ui.common.BucketGrid

/** DESIGN.md §7.2 — one thumb, ~zero glances away from the radio. */
@Composable
fun OperatorScreen(viewModel: OperatorViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var showVoidConfirm by remember { mutableStateOf(false) }
    var showPeriodConfirm by remember { mutableStateOf<String?>(null) }
    var showUndoConfirm by remember { mutableStateOf(false) }

    Scaffold { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("Play ${state.game?.currentPlayId.orEmpty()} — ${state.play?.state.orEmpty()}")

            // §12.10 — crowd-run games start "scheduled"; the operator can force
            // kickoff immediately here instead of waiting on crowd quorum. No
            // confirmation dialog — same immediacy as SNAP.
            if (state.awaitingKickoff) {
                Button(
                    onClick = viewModel::forceKickoff,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(160.dp),
                ) {
                    Text("KICKOFF", style = androidx.compose.material3.MaterialTheme.typography.displaySmall)
                }
            } else {
                Button(
                    onClick = viewModel::snap,
                    enabled = state.canSnap,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(160.dp),
                ) {
                    Text("SNAP", style = androidx.compose.material3.MaterialTheme.typography.displaySmall)
                }
            }

            if (state.awaitingResult) {
                ResultEntry(
                    buckets = state.game?.config?.buckets ?: BucketConfig(),
                    onConfirm = viewModel::enterResult,
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { showVoidConfirm = true }) { Text("VOID play") }
                OutlinedButton(
                    onClick = { showUndoConfirm = true },
                    enabled = state.undoablePlayId != null,
                ) { Text("UNDO last") }
            }
            state.error?.let { Text("Error: $it") }

            Text("Period markers")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("End Q1", "Half", "End Q3", "End Game", "OT").forEach { marker ->
                    OutlinedButton(onClick = { showPeriodConfirm = marker }) { Text(marker) }
                }
            }
        }
    }

    if (showVoidConfirm) {
        AlertDialog(
            onDismissRequest = { showVoidConfirm = false },
            title = { Text("Void this play?") },
            text = { Text("All stakes on this play will be refunded in full.") },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.voidPlay()
                    showVoidConfirm = false
                }) { Text("Void") }
            },
            dismissButton = { TextButton(onClick = { showVoidConfirm = false }) { Text("Cancel") } },
        )
    }

    if (showUndoConfirm) {
        AlertDialog(
            onDismissRequest = { showUndoConfirm = false },
            title = { Text("Undo the last settled play?") },
            text = { Text("Reverses its payouts and stats, and returns it to LOCKED for you to re-enter the result.") },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.undoLastSettlement()
                    showUndoConfirm = false
                }) { Text("Undo") }
            },
            dismissButton = { TextButton(onClick = { showUndoConfirm = false }) { Text("Cancel") } },
        )
    }

    showPeriodConfirm?.let { marker ->
        AlertDialog(
            onDismissRequest = { showPeriodConfirm = null },
            title = { Text("Mark \"$marker\"?") },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.setPeriod(marker)
                    showPeriodConfirm = null
                }) { Text("Confirm") }
            },
            dismissButton = { TextButton(onClick = { showPeriodConfirm = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun ResultEntry(buckets: BucketConfig, onConfirm: (type: String, bucket: String) -> Unit) {
    var type by remember { mutableStateOf(PlayType.RUN) }
    var bucket by remember { mutableStateOf<String?>(null) }
    val options = if (type == PlayType.RUN) buckets.run else buckets.pass

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Result entry")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(PlayType.RUN, PlayType.PASS).forEach { option ->
                val isSelected = type == option
                Button(
                    onClick = { type = option; bucket = null },
                    colors = if (isSelected) ButtonDefaults.buttonColors() else ButtonDefaults.outlinedButtonColors(),
                ) { Text(option.uppercase()) }
            }
        }
        BucketGrid(buckets = options, selected = bucket, onSelect = { bucket = it })
        Button(
            onClick = { bucket?.let { onConfirm(type, it) } },
            enabled = bucket != null,
        ) { Text("Confirm result") }
    }
}
