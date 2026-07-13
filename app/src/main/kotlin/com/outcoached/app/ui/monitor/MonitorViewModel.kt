package com.outcoached.app.ui.monitor

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.outcoached.app.data.model.Play
import com.outcoached.app.data.repository.GameRepository
import com.outcoached.app.data.repository.GameWithId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

private const val TAG = "MonitorViewModel"

/** One row of the monitor console: a crowd-run game plus its current play. */
data class MonitoredGame(
    val gameWithId: GameWithId,
    val currentPlay: Play? = null,
) {
    val flagReasons: List<String>
        get() = currentPlay?.reportingFlag?.reasons.orEmpty()

    val holdUntilMillis: Long?
        get() = gameWithId.game.endGameHoldUntil?.toDate()?.time
}

data class MonitorUiState(
    val games: List<MonitoredGame> = emptyList(),
    val actionMessage: String? = null,
)

/**
 * DESIGN.md §12.9 — the monitor console: one person on duty, watching every
 * currently-live crowd-run game. VOID/UNDO/cancel-hold all go through
 * monitor-claim-gated Cloud Functions; this screen holds no authority of
 * its own.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MonitorViewModel(
    private val gameRepository: GameRepository,
) : ViewModel() {

    private val actionMessage = MutableStateFlow<String?>(null)

    private val monitoredGamesFlow: Flow<List<MonitoredGame>> =
        gameRepository.observeCrowdGames().flatMapLatest { games ->
            if (games.isEmpty()) {
                flowOf(emptyList())
            } else {
                val perGame: List<Flow<MonitoredGame>> = games.map { gameWithId ->
                    val playId = gameWithId.game.currentPlayId
                    // A scheduled crowd game has no play yet (currentPlayId is
                    // "" until the kickoff burst) — observePlay would try to
                    // open a document at an empty path and throw. Mirrors the
                    // same guard in Player/OperatorViewModel.
                    if (playId.isEmpty()) {
                        flowOf(MonitoredGame(gameWithId, null))
                    } else {
                        gameRepository.observePlay(gameWithId.gameId, playId)
                            .map { play -> MonitoredGame(gameWithId, play) }
                    }
                }
                combine(perGame) { it.toList() }
            }
        }

    val uiState: StateFlow<MonitorUiState> =
        combine(monitoredGamesFlow, actionMessage) { games, message ->
            MonitorUiState(games = games, actionMessage = message)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), MonitorUiState())

    fun cancelHold(gameId: String) = runAction("Hold cancelled for $gameId") {
        gameRepository.cancelHold(gameId)
    }

    fun voidPlay(gameId: String, playId: String) = runAction("Voided $gameId/$playId") {
        gameRepository.monitorVoidPlay(gameId, playId)
    }

    fun undoLastSettlement(gameId: String, playId: String) = runAction("Undid $gameId/$playId") {
        gameRepository.undoLastSettlement(gameId, playId)
    }

    fun dismissMessage() {
        actionMessage.value = null
    }

    private fun runAction(successMessage: String, action: suspend () -> Unit) {
        viewModelScope.launch {
            runCatching { action() }
                .onSuccess {
                    Log.i(TAG, successMessage)
                    actionMessage.value = successMessage
                }
                .onFailure {
                    Log.e(TAG, "Monitor action failed", it)
                    actionMessage.value = "Failed: ${it.message}"
                }
        }
    }

    class Factory(private val gameRepository: GameRepository) : ViewModelProvider.Factory {
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            @Suppress("UNCHECKED_CAST")
            return MonitorViewModel(gameRepository) as T
        }
    }
}
