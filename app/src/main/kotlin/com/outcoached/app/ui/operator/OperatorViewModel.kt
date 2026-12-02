package com.outcoached.app.ui.operator

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.outcoached.app.crowd.CrowdMoments
import com.outcoached.app.data.model.Game
import com.outcoached.app.data.model.GameStatus
import com.outcoached.app.data.model.Play
import com.outcoached.app.data.model.PlayIds
import com.outcoached.app.data.model.PlayResult
import com.outcoached.app.data.model.PlayState
import com.outcoached.app.data.repository.GameRepository
import com.outcoached.app.util.Obs
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

private const val TAG = "OperatorViewModel"

data class OperatorUiState(
    val game: Game? = null,
    val play: Play? = null,
    /** The current play's predecessor, the only candidate for UNDO. */
    val previousPlay: Play? = null,
    val error: String? = null,
) {
    val canSnap: Boolean get() = play?.state == PlayState.OPEN

    /** VOID applies to a play that hasn't settled yet: open (no snap) or locked (awaiting result). */
    val canVoid: Boolean get() = play?.state == PlayState.OPEN || play?.state == PlayState.LOCKED

    /** §12.10: crowd-run games start "scheduled"; this is the only pre-kickoff operator action. */
    val awaitingKickoff: Boolean get() = game?.isCrowdRun == true && game.status == GameStatus.SCHEDULED
    val awaitingResult: Boolean get() = play?.state == PlayState.LOCKED && play.result == null

    /**
     * DESIGN.md §3: only the most recently settled play can be undone from
     * the UI. Settlement advances currentPlayId to the next (open) play
     * right away, so "the last settled play" is the current play's
     * predecessor, and only if it really did settle (a voided predecessor
     * isn't undoable). undoLastSettlement re-validates this server-side.
     */
    val undoablePlayId: String?
        get() {
            val prevId = game?.currentPlayId?.let(PlayIds::previous) ?: return null
            val prev = previousPlay ?: return null
            return prevId.takeIf { prev.state == PlayState.SETTLED && prev.settlement?.reversedBy == null }
        }
}

/**
 * DESIGN.md §7.2: SNAP is a plain, function-free write so the hot path
 * stays fast; result entry, VOID, UNDO, and period markers follow. SNAP is
 * debounced 2s against double-taps here, on top of whatever cosmetic
 * disabling the button does while a write is in flight.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OperatorViewModel(
    private val gameId: String,
    private val gameRepository: GameRepository,
    private val clock: () -> Long = android.os.SystemClock::elapsedRealtime,
    /** The game doc stream; GameHomeScreen passes its shared session listener. */
    gameSource: Flow<Game?> = gameRepository.observeGame(gameId),
) : ViewModel() {

    /** Shared: one listener feeds the game state and both play chains. */
    private val gameFlow = gameSource
        .shareIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), replay = 1)
    private val currentPlayIdFlow = gameFlow.map { it?.currentPlayId }.distinctUntilChanged()

    private fun observeTagged(playId: String?): Flow<Pair<String?, Play?>> =
        if (playId.isNullOrEmpty()) flowOf(playId to null) else gameRepository.observePlay(gameId, playId).map { playId to it }

    private val playFlow = currentPlayIdFlow.flatMapLatest { observeTagged(it) }
    private val previousPlayFlow = currentPlayIdFlow.flatMapLatest { observeTagged(it?.let(PlayIds::previous)) }
    private val error = MutableStateFlow<String?>(null)

    val uiState = combine(gameFlow, playFlow, previousPlayFlow, error) { game, play, previous, err ->
        val currentId = game?.currentPlayId
        OperatorUiState(
            game = game,
            // Drop a stale pairing while the play chain catches up with a new currentPlayId.
            play = play.second.takeIf { play.first == currentId },
            previousPlay = previous.second.takeIf { previous.first == currentId?.let(PlayIds::previous) },
            error = err,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), OperatorUiState())

    private var lastSnapAtMillis: Long? = null

    /** Every operator action funnels through here so nothing fails silently: this is the live game clock. */
    private fun launchOperatorAction(actionName: String, block: suspend () -> Unit) {
        viewModelScope.launch {
            error.value = null
            runCatching { block() }
                .onSuccess { Obs.info(TAG, "$actionName succeeded") }
                .onFailure {
                    Obs.warn(TAG, "$actionName failed", it)
                    error.value = it.message
                }
        }
    }

    /** §7.2/§12.10: the operator's own KICKOFF button. Immediate, no crowd quorum, no confirmation. */
    fun forceKickoff() {
        launchOperatorAction("forceKickoff") { gameRepository.operatorForceMoment(gameId, CrowdMoments.KICKOFF) }
    }

    fun snap() {
        // Monotonic clock: a wall-clock adjustment mid-game can't disable or skip the debounce.
        val now = clock()
        val last = lastSnapAtMillis
        if (last != null && now - last < 2_000) return // debounce double-taps
        lastSnapAtMillis = now
        val playId = uiState.value.game?.currentPlayId?.takeIf { it.isNotEmpty() } ?: return
        launchOperatorAction("snap") { gameRepository.snap(gameId, playId) }
    }

    fun enterResult(type: String, bucket: String) {
        val playId = uiState.value.game?.currentPlayId?.takeIf { it.isNotEmpty() } ?: return
        launchOperatorAction("enterResult") { gameRepository.enterResult(gameId, playId, PlayResult(type, bucket)) }
    }

    fun voidPlay() {
        val state = uiState.value
        if (!state.canVoid) return
        val playId = state.game?.currentPlayId?.takeIf { it.isNotEmpty() } ?: return
        launchOperatorAction("voidPlay") { gameRepository.voidPlay(gameId, playId) }
    }

    fun undoLastSettlement() {
        val playId = uiState.value.undoablePlayId ?: return
        launchOperatorAction("undoLastSettlement") { gameRepository.undoLastSettlement(gameId, playId) }
    }

    fun setPeriod(period: String) {
        launchOperatorAction("setPeriod($period)") { gameRepository.setPeriod(gameId, period) }
    }

    class Factory(
        private val gameId: String,
        private val gameRepository: GameRepository,
        private val gameSource: Flow<Game?> = gameRepository.observeGame(gameId),
    ) : ViewModelProvider.Factory {
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            @Suppress("UNCHECKED_CAST")
            return OperatorViewModel(gameId, gameRepository, gameSource = gameSource) as T
        }
    }
}
