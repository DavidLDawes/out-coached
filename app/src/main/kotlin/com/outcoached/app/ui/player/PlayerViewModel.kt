package com.outcoached.app.ui.player

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.outcoached.app.ads.WagerActivityTracker
import com.outcoached.app.data.model.Game
import com.outcoached.app.data.model.Play
import com.outcoached.app.data.model.PlayState
import com.outcoached.app.data.model.PlayType
import com.outcoached.app.data.model.Player
import com.outcoached.app.data.model.WagerRevision
import com.outcoached.app.data.repository.AuthRepository
import com.outcoached.app.data.repository.GameRepository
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
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

private const val TAG = "PlayerViewModel"

/** DESIGN.md §7.1 — shown when the play a player was just watching settles. */
data class ResultBanner(
    val playId: String,
    val resultType: String,
    val resultBucket: String,
    val typeCorrect: Boolean,
    val resultCorrect: Boolean,
    val delta: Long,
    val newBalance: Long,
)

data class PlayerUiState(
    val game: Game? = null,
    val play: Play? = null,
    val player: Player? = null,
    val selectedType: String = PlayType.RUN,
    val selectedBucket: String? = null,
    val stake: Long = 0,
    val isSubmitting: Boolean = false,
    val error: String? = null,
    val resultBanner: ResultBanner? = null,
    // DESIGN.md §4.4: the player's own latest wager revision on the *current*
    // play, if any — stakes deduct at settlement, not at placement, so this
    // hasn't left `player.balance` yet but is no less committed.
    val currentWager: WagerRevision? = null,
    // §12.3 — the player's own current crowd reports (local echo; the vote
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

    /** §12 — whether this game shows the crowd signal/reporting surfaces at all. */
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
) : ViewModel() {

    private val selection = MutableStateFlow(PlayType.RUN to null as String?)
    private val stake = MutableStateFlow(0L)
    private val error = MutableStateFlow<String?>(null)
    private val isSubmitting = MutableStateFlow(false)
    private val dismissedBannerPlayId = MutableStateFlow<String?>(null)

    /** §12.3 — local echo of this player's latest crowd reports, keyed by playId so they reset per play. */
    private val crowdReports = MutableStateFlow(CrowdReportInputs())

    private data class CrowdReportInputs(
        val playId: String? = null,
        val reportedType: String? = null,
        val reportedBucket: String? = null,
    )

    private val gameFlow = gameRepository.observeGame(gameId)

    private val currentPlayIdFlow = gameFlow.map { it?.currentPlayId }.distinctUntilChanged()

    private val playFlow = currentPlayIdFlow
        .flatMapLatest { playId ->
            if (playId.isNullOrEmpty()) flowOf(null) else gameRepository.observePlay(gameId, playId)
        }

    private val playerFlow = authRepository.currentUid?.let { uid ->
        gameRepository.observePlayer(gameId, uid)
    } ?: flowOf(null)

    /** DESIGN.md §4.4 — this player's own latest wager on the *current* play, for availableToStake. */
    private val currentWagerFlow: Flow<WagerRevision?> = authRepository.currentUid?.let { uid ->
        currentPlayIdFlow.flatMapLatest { playId ->
            if (playId.isNullOrEmpty()) {
                flowOf(null)
            } else {
                gameRepository.observeOwnWagerRevisions(gameId, playId, uid).map { it.firstOrNull() }
            }
        }
    } ?: flowOf(null)

    /** The play the client was watching immediately before currentPlayId last advanced. */
    private val previousPlayIdFlow = currentPlayIdFlow
        .scan(null as String? to null as String?) { (_, prevCurrent), newCurrent -> prevCurrent to newCurrent }
        .map { it.first }
        .distinctUntilChanged()

    private val bannerFlow: Flow<ResultBanner?> = authRepository.currentUid?.let { uid ->
        previousPlayIdFlow.flatMapLatest { prevPlayId ->
            if (prevPlayId == null) {
                flowOf(null)
            } else {
                combine(
                    gameRepository.observePlay(gameId, prevPlayId),
                    gameRepository.observeOwnWagerRevisions(gameId, prevPlayId, uid),
                    gameRepository.observeLedgerEntry(gameId, prevPlayId, uid),
                ) { play, revisions, ledger ->
                    val result = play?.result
                    val wager = revisions.firstOrNull() // newest-first, per observeOwnWagerRevisions
                    if (play?.state == PlayState.SETTLED && result != null && wager != null && ledger != null) {
                        Log.d(TAG, "Settlement banner ready for play $prevPlayId (delta=${ledger.delta})")
                        ResultBanner(
                            playId = prevPlayId,
                            resultType = result.type,
                            resultBucket = result.bucket,
                            typeCorrect = wager.typePick == result.type,
                            resultCorrect = wager.typePick == result.type && wager.bucketPick == result.bucket,
                            delta = ledger.delta,
                            newBalance = ledger.balanceAfter,
                        )
                    } else {
                        null
                    }
                }
            }
        }
    } ?: flowOf(null)

    private val coreFlow = combine(gameFlow, playFlow, playerFlow, currentWagerFlow) { game, play, player, wager ->
        CoreState(game, play, player, wager)
    }
    private val inputsFlow = combine(selection, stake, isSubmitting, error) { sel, st, submitting, err ->
        PickInputs(sel.first, sel.second, st, submitting, err)
    }
    private val bannerAndDismissFlow = combine(bannerFlow, dismissedBannerPlayId) { banner, dismissedId ->
        banner?.takeIf { it.playId != dismissedId }
    }

    val uiState: StateFlow<PlayerUiState> = combine(
        coreFlow,
        inputsFlow,
        bannerAndDismissFlow,
        crowdReports,
    ) { core, inputs, banner, reports ->
        // Reports echo only for the play they were made on — a new play
        // resets the reporting surface.
        val reportsApply = reports.playId != null && reports.playId == core.game?.currentPlayId
        PlayerUiState(
            game = core.game,
            play = core.play,
            player = core.player,
            selectedType = inputs.type,
            selectedBucket = inputs.bucket,
            stake = inputs.stake,
            isSubmitting = inputs.isSubmitting,
            error = inputs.error,
            resultBanner = banner,
            currentWager = core.currentWager,
            reportedType = if (reportsApply) reports.reportedType else null,
            reportedBucket = if (reportsApply) reports.reportedBucket else null,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PlayerUiState())

    private data class CoreState(
        val game: Game?,
        val play: Play?,
        val player: Player?,
        val currentWager: WagerRevision?,
    )

    private data class PickInputs(
        val type: String,
        val bucket: String?,
        val stake: Long,
        val isSubmitting: Boolean,
        val error: String?,
    )

    init {
        viewModelScope.launch {
            runCatching { authRepository.ensureSignedIn() }
                .onFailure { Log.e(TAG, "ensureSignedIn failed", it) }
        }
    }

    fun selectType(type: String) {
        WagerActivityTracker.recordInteraction()
        selection.value = type to null
    }

    fun selectBucket(bucket: String) {
        WagerActivityTracker.recordInteraction()
        selection.value = selection.value.first to bucket
    }

    fun setStake(amount: Long) {
        WagerActivityTracker.recordInteraction()
        stake.value = amount.coerceAtLeast(0)
    }

    fun dismissResultBanner() {
        uiState.value.resultBanner?.let {
            Log.d(TAG, "Settlement banner dismissed for play ${it.playId}")
            dismissedBannerPlayId.value = it.playId
        }
    }

    fun submitPick() {
        WagerActivityTracker.recordInteraction()
        val state = uiState.value
        val bucket = state.selectedBucket ?: return
        val playId = state.game?.currentPlayId ?: return
        val uid = authRepository.currentUid ?: return
        if (state.play?.state != PlayState.OPEN) return

        viewModelScope.launch {
            isSubmitting.value = true
            error.value = null
            runCatching {
                gameRepository.placeWager(
                    gameId = gameId,
                    playId = playId,
                    uid = uid,
                    typePick = state.selectedType,
                    bucketPick = bucket,
                    typeStake = state.stake,
                    resultStake = state.stake,
                )
            }.onFailure {
                Log.e(TAG, "submitPick failed", it)
                error.value = it.message
            }
            isSubmitting.value = false
        }
    }

    // ---- Crowd signals & reports (DESIGN.md §12) ---------------------------
    // Fire-and-forget writes; the backend decides everything (burst
    // detection, votes, quorum). Failures are logged but not surfaced as
    // blocking errors — one lost press among a crowd is by design survivable.

    /** §12.2 — SNAP press while the play is open. */
    fun sendSnapSignal() {
        val state = uiState.value
        val playId = state.game?.currentPlayId ?: return
        val uid = authRepository.currentUid ?: return
        if (state.play?.state != PlayState.OPEN) return
        viewModelScope.launch {
            runCatching { gameRepository.sendReport(gameId, playId, uid, "snap", "") }
                .onFailure { Log.w(TAG, "snap signal failed", it) }
        }
    }

    /** §12.2 — kickoff / period markers / commercial mode (momentType from CrowdMoments). */
    fun sendMomentSignal(momentType: String) {
        val uid = authRepository.currentUid ?: return
        viewModelScope.launch {
            runCatching { gameRepository.sendMomentSignal(gameId, uid, momentType) }
                .onFailure { Log.w(TAG, "moment signal $momentType failed", it) }
        }
    }

    /** §12.3 — corrigible run/pass report; switching type clears the bucket report echo. */
    fun reportType(type: String) {
        val state = uiState.value
        val playId = state.game?.currentPlayId ?: return
        val uid = authRepository.currentUid ?: return
        if (state.play?.state != PlayState.LOCKED || state.play.result != null) return
        crowdReports.value = CrowdReportInputs(playId = playId, reportedType = type, reportedBucket = null)
        viewModelScope.launch {
            runCatching { gameRepository.sendReport(gameId, playId, uid, "type", type) }
                .onFailure { Log.w(TAG, "type report failed", it) }
        }
    }

    /** §12.3 — corrigible outcome-bucket report, within the reported type's list. */
    fun reportBucket(bucket: String) {
        val state = uiState.value
        val playId = state.game?.currentPlayId ?: return
        val uid = authRepository.currentUid ?: return
        if (state.play?.state != PlayState.LOCKED || state.play.result != null) return
        crowdReports.value = crowdReports.value.copy(playId = playId, reportedBucket = bucket)
        viewModelScope.launch {
            runCatching { gameRepository.sendReport(gameId, playId, uid, "result", bucket) }
                .onFailure { Log.w(TAG, "result report failed", it) }
        }
    }

    class Factory(
        private val gameId: String,
        private val gameRepository: GameRepository,
        private val authRepository: AuthRepository,
    ) : ViewModelProvider.Factory {
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            @Suppress("UNCHECKED_CAST")
            return PlayerViewModel(gameId, gameRepository, authRepository) as T
        }
    }
}
