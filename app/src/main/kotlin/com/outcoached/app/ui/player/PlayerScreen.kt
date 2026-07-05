package com.outcoached.app.ui.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.outcoached.app.data.model.PlayState
import com.outcoached.app.data.model.PlayType
import com.outcoached.app.ui.common.BucketGrid
import kotlinx.coroutines.delay

/**
 * DESIGN.md §7.1 — the screen players live on all game: status strip, type
 * selector, bucket grid, stake row, pick chip with the pending/locked-in
 * safe-indicator cosmetics (§2.2).
 */
@Composable
fun PlayerScreen(viewModel: PlayerViewModel) {
    val state by viewModel.uiState.collectAsState()

    Scaffold { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            AnimatedVisibility(
                visible = state.resultBanner != null,
                enter = fadeIn() + slideInVertically(),
                exit = fadeOut() + slideOutVertically(),
            ) {
                state.resultBanner?.let { banner ->
                    ResultBannerCard(banner, onDismiss = viewModel::dismissResultBanner)
                    LaunchedEffect(banner.playId) {
                        delay(5_000)
                        viewModel.dismissResultBanner()
                    }
                }
            }

            StatusStrip(
                playId = state.game?.currentPlayId.orEmpty(),
                playState = state.play?.state ?: PlayState.OPEN,
                balance = state.player?.balance ?: 0,
                availableToStake = state.availableToStake,
            )

            TypeSelector(selected = state.selectedType, onSelect = viewModel::selectType)

            BucketGrid(
                buckets = state.availableBuckets,
                selected = state.selectedBucket,
                onSelect = viewModel::selectBucket,
                enabled = state.play?.state == PlayState.OPEN,
            )

            StakeRow(stake = state.stake, onStakeChange = viewModel::setStake)

            Button(
                onClick = viewModel::submitPick,
                enabled = state.selectedBucket != null &&
                    state.play?.state == PlayState.OPEN &&
                    !state.isSubmitting,
            ) {
                Text(if (state.isSubmitting) "Submitting…" else "Lock in pick")
            }

            state.error?.let { Text("Error: $it") }
        }
    }
}

/** DESIGN.md §7.1: outcome, right/wrong per pool, payout, new balance — dismissed by tap or after 5s. */
@Composable
private fun ResultBannerCard(banner: ResultBanner, onDismiss: () -> Unit) {
    val backgroundColor = if (banner.delta >= 0) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.errorContainer
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(backgroundColor)
            .clickable(onClick = onDismiss)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            "Result: ${banner.resultType.uppercase()} · ${banner.resultBucket}",
            style = MaterialTheme.typography.titleMedium,
        )
        Text("Type pick: ${if (banner.typeCorrect) "✓ correct" else "✗ wrong"}")
        Text("Bucket pick: ${if (banner.resultCorrect) "✓ correct" else "✗ wrong"}")
        val deltaText = if (banner.delta >= 0) "+${banner.delta}" else "${banner.delta}"
        Text("Payout: $deltaText  ·  New balance: ${banner.newBalance}")
    }
}

@Composable
private fun StatusStrip(playId: String, playState: String, balance: Long, availableToStake: Long) {
    Column {
        Text("Play $playId — ${playState.uppercase()}")
        Text("Balance: $balance  ·  Available: $availableToStake")
    }
}

@Composable
private fun TypeSelector(selected: String, onSelect: (String) -> Unit) {
    val options = listOf(PlayType.RUN, PlayType.PASS)
    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
        options.forEachIndexed { index, type ->
            SegmentedButton(
                selected = selected == type,
                onClick = { onSelect(type) },
                shape = SegmentedButtonDefaults.itemShape(index = index, count = options.size),
            ) {
                Text(type.uppercase())
            }
        }
    }
}

@Composable
private fun StakeRow(stake: Long, onStakeChange: (Long) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = stake.toString(),
            onValueChange = { onStakeChange(it.toLongOrNull() ?: 0) },
            label = { Text("Stake") },
        )
        listOf(10L, 50L, 100L).forEach { preset ->
            Button(onClick = { onStakeChange(preset) }) { Text(preset.toString()) }
        }
    }
}
