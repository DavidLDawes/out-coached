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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.runtime.getValue
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.outcoached.app.ads.AdsController
import com.outcoached.app.crowd.CrowdMoments
import com.outcoached.app.data.model.GameStatus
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
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    Scaffold { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                // The ad banner (and, before kickoff, nothing) share the
                // bottom bar with this content — on a tall play (crowd
                // controls + reporting expanded) that can leave less room
                // than the content needs. Scroll rather than clip/obscure.
                .verticalScroll(rememberScrollState())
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

            // §12.10 — nothing wagerable until kickoff: a crowd-run game
            // starts "scheduled" with no play document yet, so the wager
            // picker below would just sit disabled and confusing. Show a
            // single clear call to action instead.
            if (state.game?.status == GameStatus.SCHEDULED) {
                PreKickoffCard(onKickoff = { viewModel.sendMomentSignal(CrowdMoments.KICKOFF) })
            } else {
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

                if (state.isCrowdRun) {
                    CrowdControls(state, viewModel)
                }
            }

            state.error?.let { Text("Error: $it") }
        }
    }
}

/**
 * DESIGN.md §12.10 — pre-kickoff lobby state: nothing is wagerable yet, so
 * this replaces the whole wager picker with one unmissable call to action
 * rather than the small KICKOFF entry the CrowdControls moments row would
 * otherwise render for it.
 */
@Composable
private fun PreKickoffCard(onKickoff: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("Waiting for kickoff", style = MaterialTheme.typography.titleLarge)
        Text("Wagers open once the ball is live.")
        Button(
            onClick = onKickoff,
            modifier = Modifier.fillMaxWidth().height(120.dp),
        ) {
            Text("KICKOFF", style = MaterialTheme.typography.headlineMedium)
        }
    }
}

/**
 * DESIGN.md §12 — the crowd signal/reporting surfaces, shown only for
 * crowd-run games. Deliberately visually distinct (secondary container)
 * from the wager picker above so "my bet" and "what I'm watching happen"
 * never blur (§12.3).
 */
@Composable
private fun CrowdControls(state: PlayerUiState, viewModel: PlayerViewModel) {
    val game = state.game ?: return

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.secondaryContainer)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("Crowd calls", style = MaterialTheme.typography.titleMedium)

        // §12.2 — SNAP, the most frequent signal, biggest button.
        if (state.play?.state == PlayState.OPEN && game.status != com.outcoached.app.data.model.GameStatus.SCHEDULED) {
            Button(onClick = viewModel::sendSnapSignal, modifier = Modifier.fillMaxWidth()) {
                Text("SNAP — ball is live")
            }
        }

        // §12.3 — post-snap reporting: what actually happened.
        if (state.play?.state == PlayState.LOCKED && state.play.result == null) {
            Text("What happened?", style = MaterialTheme.typography.labelLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(PlayType.RUN, PlayType.PASS).forEach { type ->
                    Button(
                        onClick = { viewModel.reportType(type) },
                        enabled = state.reportedType != type,
                    ) {
                        Text(if (state.reportedType == type) "✓ ${type.uppercase()}" else type.uppercase())
                    }
                }
            }
            if (state.reportedType != null) {
                BucketGrid(
                    buckets = state.reportableBuckets,
                    selected = state.reportedBucket,
                    onSelect = viewModel::reportBucket,
                    enabled = true,
                )
            }
        }

        // §12.2 — kickoff / period boundaries, contextual to game state.
        val moments = CrowdMoments.availableMoments(game)
        if (moments.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                moments.forEach { moment ->
                    Button(onClick = { viewModel.sendMomentSignal(moment.momentType) }) {
                        Text(moment.label)
                    }
                }
            }
        }

        // §12.8 — Commercial/Game toggle: personal effect immediately (the
        // interstitial shows right here), crowd effect via the adMode burst.
        val activity = LocalActivity.current
        CrowdMoments.commercialToggle(game)?.let { toggle ->
            Button(onClick = {
                viewModel.sendMomentSignal(toggle.momentType)
                if (toggle.momentType == CrowdMoments.COMMERCIAL_ENTER && activity != null) {
                    AdsController.showInterstitialIfReady(activity)
                }
            }) {
                Text(toggle.label)
            }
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
