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
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.outcoached.app.ads.AdsController
import com.outcoached.app.crowd.CrowdMoments
import com.outcoached.app.data.model.GameStatus
import com.outcoached.app.data.model.PlayState
import com.outcoached.app.data.model.PlayType
import com.outcoached.app.data.model.WagerRevision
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

    // Nested inside GameHomeScreen's Scaffold, which already applies the
    // system-bar insets; applying them again here doubled the top gap.
    Scaffold(contentWindowInsets = WindowInsets(0)) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                // The ad banner (and, before kickoff, nothing) shares the
                // bottom bar with this content. On a tall play (crowd
                // controls and reporting expanded) that can leave less room
                // than the content needs, so scroll rather than clip. Every
                // child must therefore be non-lazy (see BucketGrid).
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // Keep the last banner around so the exit animation has
            // something to animate; state.resultBanner is already null by then.
            var lastBanner by remember { mutableStateOf<ResultBanner?>(null) }
            state.resultBanner?.let { lastBanner = it }
            AnimatedVisibility(
                visible = state.resultBanner != null,
                enter = fadeIn() + slideInVertically(),
                exit = fadeOut() + slideOutVertically(),
            ) {
                lastBanner?.let { banner ->
                    ResultBannerCard(banner, onDismiss = viewModel::dismissResultBanner)
                }
            }
            state.resultBanner?.let { banner ->
                LaunchedEffect(banner.dismissKey) {
                    delay(5_000)
                    viewModel.dismissResultBanner()
                }
            }

            when (state.game?.status) {
                // §12.10: nothing is wagerable until kickoff. A crowd-run game
                // starts "scheduled" with no play document yet, so the wager
                // picker below would just sit there disabled and confusing.
                // Show one clear call to action instead.
                GameStatus.SCHEDULED -> PreKickoffCard(onKickoff = { viewModel.sendMomentSignal(CrowdMoments.KICKOFF) })
                GameStatus.FINAL -> FinalCard(balance = state.player?.balance)
                else -> WagerPicker(state, viewModel)
            }

            state.error?.let { Text("Error: $it", color = MaterialTheme.colorScheme.error) }
        }
    }
}

@Composable
private fun WagerPicker(state: PlayerUiState, viewModel: PlayerViewModel) {
    StatusStrip(
        playId = state.game?.currentPlayId.orEmpty(),
        period = state.game?.period.orEmpty(),
        playState = state.play?.state,
        balance = state.player?.balance ?: 0,
        availableToStake = state.availableToStake,
    )

    state.currentWager?.let { wager ->
        PickChip(
            wager = wager,
            playState = state.play?.state,
            lockWindowSeconds = state.game?.config?.lockWindowSeconds ?: 10,
        )
    }

    TypeSelector(selected = state.selectedType, onSelect = viewModel::selectType)

    BucketGrid(
        buckets = state.availableBuckets,
        selected = state.selectedBucket,
        onSelect = viewModel::selectBucket,
        enabled = state.play?.state == PlayState.OPEN,
    )

    StakeRow(state, viewModel)
    Text(
        "Commits ${state.totalCommitment} (${state.typeStake} on run/pass + ${state.resultStake} on the bucket)",
        style = MaterialTheme.typography.bodySmall,
    )
    state.stakeError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }

    Button(onClick = viewModel::submitPick, enabled = state.canSubmit) {
        Text(
            when {
                state.isSubmitting -> "Submitting…"
                state.currentWager != null -> "Change pick"
                else -> "Lock in pick"
            },
        )
    }

    if (state.isCrowdRun) {
        CrowdControls(state, viewModel)
    }
}

/**
 * DESIGN.md §2.2's "safe" indicator. A revision younger than the lock
 * window won't count if the snap happens now ("pending"); once it has aged
 * past the window, it's "locked in". This is client-side cosmetics using the
 * same rule the server applies, so clock skew can make it slightly wrong.
 * It never gates input (CLAUDE.md rule #4: no client-side lockout).
 */
@Composable
private fun PickChip(wager: WagerRevision, playState: String?, lockWindowSeconds: Int) {
    val placedAtMillis = wager.placedAt?.toDate()?.time
    val lockWindowMillis = lockWindowSeconds * 1000L
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(placedAtMillis, lockWindowMillis) {
        now = System.currentTimeMillis()
        while (placedAtMillis != null && now - placedAtMillis < lockWindowMillis) {
            delay(250)
            now = System.currentTimeMillis()
        }
    }
    val (label, color) = when {
        playState != null && playState != PlayState.OPEN -> "SNAPPED" to MaterialTheme.colorScheme.surfaceVariant
        placedAtMillis == null -> "Sending…" to MaterialTheme.colorScheme.tertiaryContainer
        now - placedAtMillis < lockWindowMillis -> {
            val secondsLeft = ((lockWindowMillis - (now - placedAtMillis)) / 1000) + 1
            "Pending (${secondsLeft}s)" to MaterialTheme.colorScheme.tertiaryContainer
        }
        else -> "Locked in" to MaterialTheme.colorScheme.primaryContainer
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(color)
            .padding(12.dp),
    ) {
        Text(
            "Your pick: ${wager.typePick.uppercase()} · ${wager.bucketPick}",
            style = MaterialTheme.typography.titleSmall,
        )
        Text("${wager.typeStake} + ${wager.resultStake} staked · $label")
    }
}

/** The game is over: there's nothing left to pick, so show where the player ended up. */
@Composable
private fun FinalCard(balance: Long?) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("Final", style = MaterialTheme.typography.titleLarge)
        balance?.let { Text("Your final balance: $it") }
        Text("See the Leaderboard tab for the final standings.")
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
        if (state.play?.state == PlayState.OPEN) {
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
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
private fun StatusStrip(playId: String, period: String, playState: String?, balance: Long, availableToStake: Long) {
    Column {
        val periodText = period.takeIf { it.isNotEmpty() }?.let { " · $it" }.orEmpty()
        Text(
            if (playId.isEmpty() || playState == null) {
                "Waiting for the next play$periodText"
            } else {
                "Play $playId — ${playState.uppercase()}$periodText"
            },
        )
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

/**
 * DESIGN.md §4.1/§7.1: one amount on both pools by default, with presets and
 * all-in; "Split stakes" expands it to separate run/pass and bucket amounts.
 */
@Composable
private fun StakeRow(state: PlayerUiState, viewModel: PlayerViewModel) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (state.isSplit) {
            StakeField(label = "Run/pass stake", value = state.typeStake, onChange = viewModel::setTypeStake)
            StakeField(label = "Bucket stake", value = state.resultStake, onChange = viewModel::setResultStake)
        } else {
            StakeField(label = "Stake (each pool)", value = state.stake, onChange = viewModel::setStake)
            listOf(10L, 50L, 100L).forEach { preset ->
                Button(onClick = { viewModel.setStake(preset) }) { Text(preset.toString()) }
            }
        }
        Button(onClick = viewModel::setStakeAllIn) { Text("All-in") }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Switch(checked = state.isSplit, onCheckedChange = viewModel::setSplit)
        Text("Split stakes", style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun StakeField(label: String, value: Long, onChange: (Long) -> Unit) {
    // Local text state so the field can be empty mid-edit; mapping "" to 0
    // made it impossible to clear and jumped the cursor. It resyncs when the
    // value changes from outside (presets, all-in, mirroring the current wager).
    var text by remember { mutableStateOf(value.toString()) }
    if ((text.toLongOrNull() ?: 0L) != value) text = value.toString()

    OutlinedTextField(
        value = text,
        onValueChange = { input ->
            val digits = input.filter(Char::isDigit).take(9)
            text = digits
            onChange(digits.toLongOrNull() ?: 0)
        },
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
    )
}
