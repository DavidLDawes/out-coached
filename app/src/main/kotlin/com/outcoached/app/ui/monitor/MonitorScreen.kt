package com.outcoached.app.ui.monitor

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay

/**
 * DESIGN.md §12.9 — the monitor console, v1: a role-gated screen in the
 * existing app (PLAN.md CR-4). Surfaces every crowd-run game with a basic
 * health line, pending grace-period holds (with countdown + one-tap
 * cancel), the flagged-play queue, and inline VOID/UNDO.
 */
@Composable
fun MonitorScreen(viewModel: MonitorViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    Scaffold(
        snackbarHost = {
            state.actionMessage?.let { message ->
                Snackbar(dismissAction = {
                    OutlinedButton(onClick = viewModel::dismissMessage) { Text("OK") }
                }) { Text(message) }
            }
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Text("Monitor console", style = MaterialTheme.typography.headlineSmall)
                Text(
                    "${state.games.size} crowd-run game(s)",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            if (state.games.isEmpty()) {
                item { Text("No crowd-run games right now.") }
            }
            items(state.games, key = { it.gameWithId.gameId }) { monitored ->
                MonitoredGameCard(monitored, viewModel)
            }
        }
    }
}

@Composable
private fun MonitoredGameCard(monitored: MonitoredGame, viewModel: MonitorViewModel) {
    val game = monitored.gameWithId.game
    val gameId = monitored.gameWithId.gameId
    val play = monitored.currentPlay
    val hasFlags = monitored.flagReasons.isNotEmpty()
    val hasHold = monitored.holdUntilMillis != null

    val background = when {
        hasHold -> MaterialTheme.colorScheme.errorContainer
        hasFlags -> MaterialTheme.colorScheme.tertiaryContainer
        else -> MaterialTheme.colorScheme.surfaceVariant
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(background)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(gameId, style = MaterialTheme.typography.titleMedium)
        Text("${game.status.uppercase()} · ${game.period} · ${game.config.crowdMode} mode")
        Text("Play ${game.currentPlayId}: ${play?.state?.uppercase() ?: "—"}")

        // §12.9 — the one time-critical monitor action: a pending hold.
        monitored.holdUntilMillis?.let { holdUntil ->
            HoldCountdown(
                holdType = game.endGameHoldType ?: "end_game",
                holdUntilMillis = holdUntil,
                onCancel = { viewModel.cancelHold(gameId) },
            )
        }

        if (hasFlags) {
            Text(
                "Flags: ${monitored.flagReasons.joinToString(", ")}",
                style = MaterialTheme.typography.bodySmall,
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { viewModel.voidPlay(gameId, game.currentPlayId) },
                enabled = monitored.canVoid,
            ) { Text("Void play") }
            // Settlement advances currentPlayId at once, so the undoable play
            // is the *previous* one. Targeting the current play (never
            // SETTLED) left this button permanently disabled.
            val undoable = monitored.undoablePlayId
            OutlinedButton(
                onClick = { undoable?.let { viewModel.undoLastSettlement(gameId, it) } },
                enabled = undoable != null,
            ) { Text(undoable?.let { "Undo play $it" } ?: "Undo last") }
        }
    }
}

@Composable
private fun HoldCountdown(holdType: String, holdUntilMillis: Long, onCancel: () -> Unit) {
    var remainingSeconds by remember(holdUntilMillis) {
        mutableLongStateOf(((holdUntilMillis - System.currentTimeMillis()) / 1000).coerceAtLeast(0))
    }
    LaunchedEffect(holdUntilMillis) {
        while (remainingSeconds > 0) {
            delay(1_000)
            remainingSeconds = ((holdUntilMillis - System.currentTimeMillis()) / 1000).coerceAtLeast(0)
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            // Server deadline vs device clock, so this is approximate under clock skew.
            "PENDING ${holdType.uppercase().replace('_', ' ')} — finalizes in ~${remainingSeconds}s",
            style = MaterialTheme.typography.titleSmall,
        )
        Button(onClick = onCancel) { Text("Cancel hold") }
    }
}
