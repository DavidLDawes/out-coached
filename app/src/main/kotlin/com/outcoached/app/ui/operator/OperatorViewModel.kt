package com.outcoached.app.ui.operator

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.outcoached.app.data.model.Game
import com.outcoached.app.data.model.Play
import com.outcoached.app.data.model.PlayResult
import com.outcoached.app.data.model.PlayState
import com.outcoached.app.data.repository.GameRepository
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

data class OperatorUiState(
    val game: Game? = null,
    val play: Play? = null,
    val undoError: String? = null,
) {
    val canSnap: Boolean get() = play?.state == PlayState.OPEN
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
    private val undoError = MutableStateFlow<String?>(null)

    val uiState = combine(gameFlow, playFlow, undoError) { game, play, error ->
        OperatorUiState(game, play, error)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), OperatorUiState())

    private var lastSnapAtMillis = 0L

    fun snap() {
        val now = System.currentTimeMillis()
        if (now - lastSnapAtMillis < 2_000) return // debounce double-taps
        lastSnapAtMillis = now
        val playId = uiState.value.game?.currentPlayId ?: return
        viewModelScope.launch { runCatching { gameRepository.snap(gameId, playId) } }
    }

    fun enterResult(type: String, bucket: String) {
        val playId = uiState.value.game?.currentPlayId ?: return
        viewModelScope.launch {
            runCatching { gameRepository.enterResult(gameId, playId, PlayResult(type, bucket)) }
        }
    }

    fun voidPlay() {
        val playId = uiState.value.game?.currentPlayId ?: return
        viewModelScope.launch { runCatching { gameRepository.voidPlay(gameId, playId) } }
    }

    fun undoLastSettlement() {
        val playId = uiState.value.undoablePlayId ?: return
        viewModelScope.launch {
            undoError.value = null
            runCatching { gameRepository.undoLastSettlement(gameId, playId) }
                .onFailure { undoError.value = it.message }
        }
    }

    fun setPeriod(period: String) {
        viewModelScope.launch { runCatching { gameRepository.setPeriod(gameId, period) } }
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
