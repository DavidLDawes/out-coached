package com.outcoached.app.ui.leaderboard

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/**
 * DESIGN.md §8: renders the single leaderboard doc, with both boards in one
 * LazyColumn, so a long balance list scrolls instead of pushing "Best coach"
 * off-screen.
 */
@Composable
fun LeaderboardScreen(viewModel: LeaderboardViewModel) {
    val leaderboard by viewModel.leaderboard.collectAsStateWithLifecycle()
    val topBalance = leaderboard?.topBalance.orEmpty()
    val accuracy = leaderboard?.accuracy

    // Nested in GameHomeScreen's Scaffold, which already applies system-bar insets.
    Scaffold(contentWindowInsets = WindowInsets(0)) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item { Text("Top balances", style = MaterialTheme.typography.titleMedium) }
            if (topBalance.isEmpty()) {
                item { Text("No plays settled yet.") }
            } else {
                itemsIndexed(topBalance) { index, entry ->
                    Text("${index + 1}. ${entry.name} — ${entry.balance}")
                }
            }

            item { Text("Best coach", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp)) }
            when {
                accuracy == null -> item { Text("No plays settled yet.") }
                accuracy.mode == "perfect-count" -> item { Text("${accuracy.perfectCount ?: 0} players perfect") }
                accuracy.mode == "top5" -> {
                    itemsIndexed(accuracy.entries.orEmpty()) { index, entry ->
                        Text("${index + 1}. ${entry.name} — ${entry.wrong} wrong")
                    }
                    accuracy.tieNote?.let { note -> item { Text(note) } }
                }
                else -> item { Text("No data yet") }
            }
        }
    }
}
