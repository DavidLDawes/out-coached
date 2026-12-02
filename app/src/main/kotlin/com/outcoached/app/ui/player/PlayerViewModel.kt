package com.outcoached.app.ui.player

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.outcoached.app.ads.WagerActivityTracker
import com.outcoached.app.data.model.Game
import com.outcoached.app.data.model.LedgerEntry
import com.outcoached.app.data.model.Play
import com.outcoached.app.data.model.PlayState
import com.outcoached.app.data.model.PlayType
import com.outcoached.app.data.model.Player
import com.outcoached.app.data.model.WagerRevision
import com.outcoached.app.data.repository.AuthRepository
import com.outcoached.app.data.repository.GameRepository
import com.outcoached.app.util.Obs
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.scan
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private const val TAG = "PlayerViewModel"

/** How long a wager write may wait for the server before the UI calls it queued-offline. */
internal const val SUBMIT_TIMEOUT_MILLIS = 10_000L

/** DESIGN.md §7.1: shown when the play a player was just watching settles. */
data class ResultBanner(
    val playId: String,
    val resultType: String,
    val resultBucket: String,
    val typeCorrect: Boolean,
    val resultCorrect: Boolean,
    val delta: Long,
    val newBalance: Long,
    /** Distinguishes a re-settlement after UNDO from the original, so dismissing one doesn't hide the other. */
    val settledAtMillis: Long? = null,
) {
    val dismissKey: String get() = "$playId@${settledAtMillis ?: 0}"
}

data class PlayerUiState(
    val game: Game? = null,
    val play: Play? = null,
    val player: Player? = null,
    val selectedType: String = PlayType.RUN,
    val selectedBucket: String? = null,
    /** DESIGN.md §4.1: run/pass-pool stake. Equal to [resultStake] unless [isSplit]. */
    val typeStake: Long = 0,
    /** DESIGN.md §4.1: bucket-pool stake. */
    val resultStake: Long = 0,
    /** The "advanced" split: separate type and result stakes instead of one amount on both. */
    val isSplit: Boolean = false,
    val isSubmitting: Boolean = false,
    val error: String? = null,
    val resultBanner: ResultBanner? = null,
    // DESIGN.md §4.4: the player's own latest wager revision on the *current*
    // play, if any. Stakes deduct at settlement, not at placement, so this
    // hasn't left `player.balance` yet but is no less committed.
    val currentWager: WagerRevision? = null,
    // §12.3: the player's own current crowd reports (a local echo; the vote
    // itself is tallied server-side from the append-only reports).
    val reportedType: String? = null,
    val reportedBucket: String? = null,
) {
    val availableBuckets: List<String>
        get() = if (selectedType == PlayType.RUN) game?.config?.buckets?.run.orEmpty()
        else game?.config?.buckets?.pass.orEmpty()

    /** CLAUDE.md rule #6: available = balance − pending stakes, so the UI can't visually double-spend. */
    val availableToStake: Long
        get() = (player?.balance ?: 0) - ((currentWager?.typeStake ?: 0) + (currentWager?.resultStake ?: 0))

    /** The single-amount stake field's value: both pools get it unless [isSplit]. */
    val stake: Long
        get() = typeStake

    /**
     * DESIGN.md §4.1: the single stake field puts the same amount on both
     * pools, so the real commitment is twice the number typed; split stakes
     * commit their sum.
     */
    val totalCommitment: Long
        get() = typeStake + resultStake

    /**
     * Client-side mirror of DESIGN.md §4.3's stake limits: minimum stake
     * `config.minStake`, or 0 to stay on the accuracy board without risking
     * credits, and no debt. A new revision *replaces* the current one, so it
     * checks against the full balance, not `availableToStake`. Display-only:
     * the server still clamps at settlement (§4.4).
     */
    val stakeError: String?
        get() {
            val minStake = game?.config?.minStake ?: 1
            val balance = player?.balance
            val belowMinimum = listOf(typeStake, resultStake).any { it in 1 until minStake }
            return when {
                belowMinimum -> "Minimum stake is $minStake per pool (or 0 to sit that pool out)."
                balance != null && totalCommitment > balance ->
                    "Type + result stakes ($typeStake + $resultStake = $totalCommitment) exceed your balance of $balance."
                else -> null
            }
        }

    val canSubmit: Boolean
        get() = selectedBucket != null && play?.state == PlayState.OPEN && !isSubmitting && stakeError == null

    /** §12: whether this game shows the crowd signal/reporting surfaces at all. */
    val isCrowdRun: Boolean
        get() = game?.isCrowdRun == true

    /** Buckets for the *reporting* surface, keyed off the reported type (not the wager pick). */
    val reportableBuckets: List<String>
        get() = when (reportedType) {
            PlayType.RUN -> game?.config?.buckets?.run.orEmpty()
            PlayType.PASS -> game?.config?.buckets?.pass.orEmpty()
            else -> emptyList()
        }
}

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerViewModel(
    private val gameId: String,
    private val gameRepository: GameRepository,
    private val authRepository: AuthRepository,
    /** The game doc stream; GameHomeScreen passes its shared session listener. */
    gameSource: Flow<Game?> = gameRepository.observeGame(gameId),
) : ViewModel() {

    /**
     * Local pick inputs. `touched` stays false until the player interacts,
     * and while it's false the screen mirrors their existing wager on the
     * current play, so after a restart they see what they locked in rather
     * than an empty RUN selection.
     */
    private data class Selection(
        val type: String = PlayType.RUN,
        val bucket: String? = null,
        val typeStake: Long = 0,
        val resultStake: Long = 0,
        val split: Boolean = false,
        val touched: Boolean = false,
    )

    private val selection = MutableStateFlow(Selection())
    private val error = MutableStateFlow<String?>(null)
    private val isSubmitting = MutableStateFlow(false)
    private val dismissedBannerKey = MutableStateFlow<String?>(null)

    /** §12.3: local echo of this player's latest crowd reports, keyed by playId so they reset per play. */
    private val crowdReports = MutableStateFlow(CrowdReportInputs())

    private data class CrowdReportInputs(
        val playId: String? = null,
        val reportedType: String? = null,
        val reportedBucket: String? = null,
    )

    /**
     * Shared: the game doc feeds four downstream chains (core state, current
     * play, current wager, banner). As a bare cold flow, each one opened its
     * own snapshot listener and deserialized every update separately.
     */
    private val gameFlow = gameSource
        .shareIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), replay = 1)

    /** Derived from auth state rather than read once, so a late sign-in still wires everything up. */
    private val uidFlow = authRepository.observeUid()
        .shareIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), replay = 1)

    private val currentPlayIdFlow = gameFlow.map { it?.currentPlayId }.distinctUntilChanged()

    /** Tagged with its playId so the combine below can drop a stale pairing (new game doc + old play). */
    private val playFlow: Flow<Tagged<Play>> = currentPlayIdFlow
        .flatMapLatest { playId ->
            if (playId.isNullOrEmpty()) {
                flowOf(Tagged(playId, null))
            } else {
                gameRepository.observePlay(gameId, playId).map { Tagged(playId, it) }
            }
        }

    private val playerFlow: Flow<Player?> = uidFlow.flatMapLatest { uid ->
        if (uid == null) flowOf(null) else gameRepository.observePlayer(gameId, uid)
    }

    /** DESIGN.md §4.4: this player's own latest wager on the *current* play, for availableToStake. */
    private val currentWagerFlow: Flow<Tagged<WagerRevision>> =
        combine(uidFlow, currentPlayIdFlow) { uid, playId -> uid to playId }
            .distinctUntilChanged()
            .flatMapLatest { (uid, playId) ->
                if (uid == null || playId.isNullOrEmpty()) {
                    flowOf(Tagged(playId, null))
                } else {
                    gameRepository.observeOwnWagerRevisions(gameId, playId, uid)
                        .map { Tagged(playId, it.firstOrNull()) }
                }
            }

    /** The play the client was watching immediately before currentPlayId last advanced. */
    private val previousPlayIdFlow = currentPlayIdFlow
        .scan(null as String? to null as String?) { (_, prevCurrent), newCurrent -> prevCurrent to newCurrent }
        .map { it.first }
        .distinctUntilChanged()

    private val bannerFlow: Flow<ResultBanner?> =
        combine(uidFlow, previousPlayIdFlow) { uid, prev -> uid to prev }
            .distinctUntilChanged()
            .flatMapLatest { (uid, prevPlayId) ->
                if (uid == null || prevPlayId == null) {
                    flowOf(null)
                } else {
                    combine(
                        gameRepository.observePlay(gameId, prevPlayId),
                        gameRepository.observeOwnWagerRevisions(gameId, prevPlayId, uid),
                        gameRepository.observeLedgerEntry(gameId, prevPlayId, uid),
                    ) { play, revisions, ledger -> buildBanner(prevPlayId, play, revisions.firstOrNull(), ledger) }
                }
            }

    private fun buildBanner(
        playId: String,
        play: Play?,
        wager: WagerRevision?, // newest-first, per observeOwnWagerRevisions
        ledger: LedgerEntry?,
    ): ResultBanner? {
        val result = play?.result
        if (play?.state != PlayState.SETTLED || result == null || wager == null || ledger == null) return null
        return ResultBanner(
            playId = playId,
            resultType = result.type,
            resultBucket = result.bucket,
            typeCorrect = wager.typePick == result.type,
            resultCorrect = wager.typePick == result.type && wager.bucketPick == result.bucket,
            delta = ledger.delta,
            newBalance = ledger.balanceAfter,
            settledAtMillis = play.settlement?.settledAt?.toDate()?.time,
        )
    }

    private val coreFlow = combine(gameFlow, playFlow, playerFlow, currentWagerFlow) { game, play, player, wager ->
        val currentId = game?.currentPlayId
        CoreState(
            game = game,
            // The chains emit independently; never pair the new currentPlayId
            // with the previous play's state or wager for a frame.
            play = play.value.takeIf { play.playId == currentId },
            player = player,
            currentWager = wager.value.takeIf { wager.playId == currentId },
        )
    }
    private val inputsFlow = combine(selection, isSubmitting, error) { sel, submitting, err ->
        PickInputs(sel, submitting, err)
    }
    private val bannerAndDismissFlow = combine(bannerFlow, dismissedBannerKey) { banner, dismissedKey ->
        banner?.takeIf { it.dismissKey != dismissedKey }
    }

    val uiState: StateFlow<PlayerUiState> = combine(
        coreFlow,
        inputsFlow,
        bannerAndDismissFlow,
        crowdReports,
    ) { core, inputs, banner, reports ->
        // Reports echo only for the play they were made on, so a new play
        // resets the reporting surface.
        val reportsApply = reports.playId != null && reports.playId == core.game?.currentPlayId
        val sel = inputs.selection
        // Until the player touches the picker, mirror their existing wager.
        val mirror = core.currentWager?.takeIf { !sel.touched }
        PlayerUiState(
            game = core.game,
            play = core.play,
            player = core.player,
            selectedType = mirror?.typePick ?: sel.type,
            selectedBucket = mirror?.bucketPick ?: sel.bucket,
            typeStake = mirror?.typeStake ?: sel.typeStake,
            resultStake = mirror?.resultStake ?: sel.resultStake,
            isSplit = mirror?.let { it.typeStake != it.resultStake } ?: sel.split,
            isSubmitting = inputs.isSubmitting,
            error = inputs.error,
            resultBanner = banner,
            currentWager = core.currentWager,
            reportedType = if (reportsApply) reports.reportedType else null,
            reportedBucket = if (reportsApply) reports.reportedBucket else null,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PlayerUiState())

    private data class Tagged<T>(val playId: String?, val value: T?)

    private data class CoreState(
        val game: Game?,
        val play: Play?,
        val player: Player?,
        val currentWager: WagerRevision?,
    )

    private data class PickInputs(
        val selection: Selection,
        val isSubmitting: Boolean,
        val error: String?,
    )

    init {
        viewModelScope.launch {
            runCatching { authRepository.ensureSignedIn() }
                .onFailure { Obs.warn(TAG, "ensureSignedIn failed", it) }
        }
    }

    /** Starts from what's on screen (possibly the mirrored wager) so the first edit doesn't discard it. */
    private fun editSelection(transform: (Selection) -> Selection) {
        WagerActivityTracker.recordInteraction()
        val shown = uiState.value
        val base = if (selection.value.touched) {
            selection.value
        } else {
            Selection(
                type = shown.selectedType,
                bucket = shown.selectedBucket,
                typeStake = shown.typeStake,
                resultStake = shown.resultStake,
                split = shown.isSplit,
            )
        }
        selection.value = transform(base).copy(touched = true)
    }

    fun selectType(type: String) = editSelection { it.copy(type = type, bucket = null) }

    fun selectBucket(bucket: String) = editSelection { it.copy(bucket = bucket) }

    /** Sets both pools' stakes to [amount] (the single-amount field and the presets). */
    fun setStake(amount: Long) = editSelection {
        val stake = amount.coerceAtLeast(0)
        it.copy(typeStake = stake, resultStake = stake)
    }

    /** Split mode only: the run/pass pool's stake. */
    fun setTypeStake(amount: Long) = editSelection { it.copy(typeStake = amount.coerceAtLeast(0)) }

    /** Split mode only: the bucket pool's stake. */
    fun setResultStake(amount: Long) = editSelection { it.copy(resultStake = amount.coerceAtLeast(0)) }

    /**
     * DESIGN.md §4.1's "advanced" split. Turning it off evens the stakes back
     * out to the type stake, so the single field shows what's committed.
     */
    fun setSplit(enabled: Boolean) = editSelection {
        if (enabled) it.copy(split = true) else it.copy(split = false, resultStake = it.typeStake)
    }

    /**
     * DESIGN.md §7.1's "all-in" preset: the whole balance. With equal stakes
     * that's half on each pool. With split stakes the current type/result
     * proportions are kept (an even split if both are 0).
     */
    fun setStakeAllIn() {
        val state = uiState.value
        val balance = state.player?.balance ?: 0
        if (!state.isSplit) return setStake(balance / 2)
        val total = state.typeStake + state.resultStake
        val type = if (total == 0L) balance / 2 else balance * state.typeStake / total
        editSelection { it.copy(typeStake = type, resultStake = balance - type) }
    }

    fun dismissResultBanner() {
        uiState.value.resultBanner?.let {
            Obs.info(TAG, "Settlement banner dismissed for play ${it.playId}")
            dismissedBannerKey.value = it.dismissKey
        }
    }

    fun submitPick() {
        WagerActivityTracker.recordInteraction()
        val state = uiState.value
        if (!state.canSubmit) return
        val bucket = state.selectedBucket ?: return
        val playId = state.game?.currentPlayId?.takeIf { it.isNotEmpty() } ?: return
        val uid = authRepository.currentUid ?: return

        viewModelScope.launch {
            isSubmitting.value = true
            error.value = null
            runCatching {
                // The write is queued locally the moment placeWager calls
                // add(); only the wait for the server ack is bounded here.
                withTimeoutOrNull(SUBMIT_TIMEOUT_MILLIS) {
                    gameRepository.placeWager(
                        gameId = gameId,
                        playId = playId,
                        uid = uid,
                        typePick = state.selectedType,
                        bucketPick = bucket,
                        typeStake = state.typeStake,
                        resultStake = state.resultStake,
                    )
                }
            }.onSuccess { placed ->
                if (placed == null) {
                    error.value = "Offline? Your pick is queued and is sent when you reconnect. " +
                        "It only counts if it reaches the server before the snap."
                }
            }.onFailure {
                Obs.warn(TAG, "submitPick failed", it)
                error.value = it.message
            }
            isSubmitting.value = false
        }
    }

    // ---- Crowd signals & reports (DESIGN.md §12) ---------------------------
    // Fire-and-forget writes; the backend decides everything (burst
    // detection, votes, quorum). Failures are logged but not surfaced as
    // blocking errors: one lost press among a crowd is survivable by design.

    /** §12.2: SNAP press while the play is open. */
    fun sendSnapSignal() {
        val state = uiState.value
        val playId = state.game?.currentPlayId ?: return
        val uid = authRepository.currentUid ?: return
        if (state.play?.state != PlayState.OPEN) return
        viewModelScope.launch {
            runCatching { gameRepository.sendReport(gameId, playId, uid, "snap", "") }
                .onFailure { Obs.warn(TAG, "snap signal failed", it) }
        }
    }

    /** §12.2: kickoff / period markers / commercial mode (momentType from CrowdMoments). */
    fun sendMomentSignal(momentType: String) {
        val uid = authRepository.currentUid ?: return
        viewModelScope.launch {
            runCatching { gameRepository.sendMomentSignal(gameId, uid, momentType) }
                .onFailure { Obs.warn(TAG, "moment signal $momentType failed", it) }
        }
    }

    /** §12.3: corrigible run/pass report; switching type clears the bucket report echo. */
    fun reportType(type: String) {
        val state = uiState.value
        val playId = state.game?.currentPlayId ?: return
        val uid = authRepository.currentUid ?: return
        if (state.play?.state != PlayState.LOCKED || state.play.result != null) return
        crowdReports.value = CrowdReportInputs(playId = playId, reportedType = type, reportedBucket = null)
        viewModelScope.launch {
            runCatching { gameRepository.sendReport(gameId, playId, uid, "type", type) }
                .onFailure { Obs.warn(TAG, "type report failed", it) }
        }
    }

    /** §12.3: corrigible outcome-bucket report, within the reported type's list. */
    fun reportBucket(bucket: String) {
        val state = uiState.value
        val playId = state.game?.currentPlayId ?: return
        val uid = authRepository.currentUid ?: return
        if (state.play?.state != PlayState.LOCKED || state.play.result != null) return
        crowdReports.value = crowdReports.value.copy(playId = playId, reportedBucket = bucket)
        viewModelScope.launch {
            runCatching { gameRepository.sendReport(gameId, playId, uid, "result", bucket) }
                .onFailure { Obs.warn(TAG, "result report failed", it) }
        }
    }

    class Factory(
        private val gameId: String,
        private val gameRepository: GameRepository,
        private val authRepository: AuthRepository,
        private val gameSource: Flow<Game?> = gameRepository.observeGame(gameId),
    ) : ViewModelProvider.Factory {
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            @Suppress("UNCHECKED_CAST")
            return PlayerViewModel(gameId, gameRepository, authRepository, gameSource) as T
        }
    }
}
