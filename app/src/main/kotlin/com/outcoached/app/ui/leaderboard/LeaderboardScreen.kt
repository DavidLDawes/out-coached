package com.outcoached.app.ui.leaderboard

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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

/** DESIGN.md §8 — renders the single leaderboard doc; both boards. */
@Composable
fun LeaderboardScreen(viewModel: LeaderboardViewModel) {
    val leaderboard by viewModel.leaderboard.collectAsStateWithLifecycle()

    Scaffold { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("Top balances", style = MaterialTheme.typography.titleMedium)
            val topBalance = leaderboard?.topBalance.orEmpty()
            if (topBalance.isEmpty()) {
                Text("No plays settled yet.")
            } else {
                LazyColumn {
                    itemsIndexed(topBalance) { index, entry ->
                        Text("${index + 1}. ${entry.name} — ${entry.balance}")
                    }
                }
            }

            Text("Best coach", style = MaterialTheme.typography.titleMedium)
            when (val accuracy = leaderboard?.accuracy) {
                null -> Text("No plays settled yet.")
                else -> when (accuracy.mode) {
                    "perfect-count" -> Text("${accuracy.perfectCount ?: 0} players perfect")
                    "top5" -> Column {
                        accuracy.entries.orEmpty().forEachIndexed { index, entry ->
                            Text("${index + 1}. ${entry.name} — ${entry.wrong} wrong")
                        }
                        accuracy.tieNote?.let { Text(it) }
                    }
                    else -> Text("No data yet")
                }
            }
        }
    }
}
