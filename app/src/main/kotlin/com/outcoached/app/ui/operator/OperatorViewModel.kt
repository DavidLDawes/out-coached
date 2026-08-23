package com.outcoached.app.ui.operator

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.outcoached.app.data.model.Game
import com.outcoached.app.data.model.GameStatus
import com.outcoached.app.data.model.Play
import com.outcoached.app.data.model.PlayResult
import com.outcoached.app.data.model.PlayState
import com.outcoached.app.data.repository.GameRepository
import com.outcoached.app.crowd.CrowdMoments
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

private const val TAG = "OperatorViewModel"

data class OperatorUiState(
    val game: Game? = null,
    val play: Play? = null,
    val error: String? = null,
) {
    val canSnap: Boolean get() = play?.state == PlayState.OPEN

    /** §12.10 — crowd-run games start "scheduled"; this is the only pre-kickoff operator action. */
    val awaitingKickoff: Boolean get() = game?.isCrowdRun == true && game.status == GameStatus.SCHEDULED
    val awaitingResult: Boolean get() = play?.state == PlayState.LOCKED && play.result == null

    /**
     * DESIGN.md §3: only the most recently settled play is undoable from the
     * UI. Since settlement auto-advances currentPlayId to the next (open)
     * play, "the last settled play" is the current play's predecessor — the
     * settlePlay function itself re-validates this server-side too.
     */
    val undoablePlayId: String?
        get() = game?.currentPlayId?.let { previousPlayId(it) }
}

private fun previousPlayId(playId: String): String? {
    val width = playId.length
    val prev = playId.toIntOrNull()?.minus(1) ?: return null
    if (prev < 1) return null
    return prev.toString().padStart(width, '0')
}

/**
 * DESIGN.md §7.2 — SNAP is a plain, function-free write (the hot path stays
 * fast); result entry, VOID, UNDO, and period markers follow. SNAP is
 * debounced 2s against double-taps here, in addition to whatever cosmetic
 * disabling the button does while a write is in flight.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OperatorViewModel(
    private val gameId: String,
    private val gameRepository: GameRepository,
) : ViewModel() {

    private val gameFlow = gameRepository.observeGame(gameId)
    private val playFlow = gameFlow
        .map { it?.currentPlayId }
        .distinctUntilChanged()
        .flatMapLatest { playId ->
            if (playId.isNullOrEmpty()) flowOf(null) else gameRepository.observePlay(gameId, playId)
        }
    private val error = MutableStateFlow<String?>(null)

    val uiState = combine(gameFlow, playFlow, error) { game, play, err ->
        OperatorUiState(game, play, err)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), OperatorUiState())

    private var lastSnapAtMillis = 0L

    /** Every operator action funnels through here so nothing fails silently — this is the live game clock. */
    private fun launchOperatorAction(actionName: String, block: suspend () -> Unit) {
        viewModelScope.launch {
            error.value = null
            runCatching { block() }
                .onSuccess { Log.d(TAG, "$actionName succeeded") }
                .onFailure {
                    Log.e(TAG, "$actionName failed", it)
                    error.value = it.message
                }
        }
    }

    /** §7.2/§12.10 — operator's own KICKOFF button: immediate, no crowd quorum, no confirmation. */
    fun forceKickoff() {
        launchOperatorAction("forceKickoff") { gameRepository.operatorForceMoment(gameId, CrowdMoments.KICKOFF) }
    }

    fun snap() {
        val now = System.currentTimeMillis()
        if (now - lastSnapAtMillis < 2_000) return // debounce double-taps
        lastSnapAtMillis = now
        val playId = uiState.value.game?.currentPlayId ?: return
        launchOperatorAction("snap") { gameRepository.snap(gameId, playId) }
    }

    fun enterResult(type: String, bucket: String) {
        val playId = uiState.value.game?.currentPlayId ?: return
        launchOperatorAction("enterResult") { gameRepository.enterResult(gameId, playId, PlayResult(type, bucket)) }
    }

    fun voidPlay() {
        val playId = uiState.value.game?.currentPlayId ?: return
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
    ) : ViewModelProvider.Factory {
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            @Suppress("UNCHECKED_CAST")
            return OperatorViewModel(gameId, gameRepository) as T
        }
    }
}
