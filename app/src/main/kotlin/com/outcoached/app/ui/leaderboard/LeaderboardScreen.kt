package com.outcoached.app.ui.leaderboard

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** DESIGN.md §8 — renders the single leaderboard doc; both boards. */
@Composable
fun LeaderboardScreen(viewModel: LeaderboardViewModel) {
    val leaderboard by viewModel.leaderboard.collectAsState()

    Scaffold { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("Top balances", style = androidx.compose.material3.MaterialTheme.typography.titleMedium)
            LazyColumn {
                items(leaderboard?.topBalance.orEmpty()) { entry ->
                    Text("${entry.name} — ${entry.balance}")
                }
            }

            Text("Best coach", style = androidx.compose.material3.MaterialTheme.typography.titleMedium)
            val accuracy = leaderboard?.accuracy
            when (accuracy?.mode) {
                "perfect-count" -> Text("${accuracy.perfectCount ?: 0} players perfect")
                "top5" -> Column {
                    accuracy.entries.orEmpty().forEach { entry -> Text("${entry.name} — ${entry.wrong} wrong") }
                    accuracy.tieNote?.let { Text(it) }
                }
                else -> Text("No data yet")
            }
        }
    }
}
