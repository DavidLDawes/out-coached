package com.outcoached.app.ui.monitor

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.outcoached.app.data.model.Play
import com.outcoached.app.data.model.PlayIds
import com.outcoached.app.data.model.PlayState
import com.outcoached.app.data.repository.GameRepository
import com.outcoached.app.data.repository.GameWithId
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
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

private const val TAG = "MonitorViewModel"

/** One row of the monitor console: a crowd-run game plus its current and previous plays. */
data class MonitoredGame(
    val gameWithId: GameWithId,
    val currentPlay: Play? = null,
    /** The current play's predecessor, the only one UNDO can target (settlement advances currentPlayId at once). */
    val previousPlay: Play? = null,
) {
    val flagReasons: List<String>
        get() = currentPlay?.reportingFlag?.reasons.orEmpty()

    val holdUntilMillis: Long?
        get() = gameWithId.game.endGameHoldUntil?.toDate()?.time

    val canVoid: Boolean
        get() = currentPlay?.state == PlayState.OPEN || currentPlay?.state == PlayState.LOCKED

    /** The play UNDO would reverse, or null when there's nothing undoable. */
    val undoablePlayId: String?
        get() {
            val prevId = PlayIds.previous(gameWithId.game.currentPlayId) ?: return null
            val prev = previousPlay ?: return null
            return prevId.takeIf { prev.state == PlayState.SETTLED && prev.settlement?.reversedBy == null }
        }
}

data class MonitorUiState(
    val games: List<MonitoredGame> = emptyList(),
    val actionMessage: String? = null,
)

/**
 * DESIGN.md §12.9: the monitor console. One person on duty, watching every
 * currently-live crowd-run game. VOID/UNDO/cancel-hold all go through
 * monitor-claim-gated Cloud Functions; this screen holds no authority of
 * its own.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MonitorViewModel(
    private val gameRepository: GameRepository,
) : ViewModel() {

    private val actionMessage = MutableStateFlow<String?>(null)

    private data class PlayRef(val gameId: String, val playId: String)

    private val crowdGames = gameRepository.observeCrowdGames()
        .shareIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), replay = 1)

    /**
     * Play listeners, keyed by (gameId, playId) and reused across emissions.
     * Before this, *any* change to *any* crowd game doc (adMode flip, hold,
     * period) tore down and re-registered every game's play listener. Now
     * the set of plays to watch is recomputed only when some game's
     * currentPlayId moves, and listeners for plays still in the set carry
     * over. WhileSubscribed(5s) keeps them alive across the flatMapLatest
     * swap; entries no longer referenced are pruned.
     */
    private val playListeners = mutableMapOf<PlayRef, Flow<Play?>>()

    private fun playListener(ref: PlayRef): Flow<Play?> = playListeners.getOrPut(ref) {
        gameRepository.observePlay(ref.gameId, ref.playId)
            .shareIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), replay = 1)
    }

    private fun refsFor(game: GameWithId): List<PlayRef> {
        // A scheduled crowd game has no play yet (currentPlayId is "" until
        // the kickoff burst); observePlay would open a document at an empty
        // path and throw. Mirrors the same guard in Player/OperatorViewModel.
        val current = game.game.currentPlayId.takeIf { it.isNotEmpty() } ?: return emptyList()
        return listOfNotNull(current, PlayIds.previous(current)).map { PlayRef(game.gameId, it) }
    }

    private val playsByRef: Flow<Map<PlayRef, Play?>> = crowdGames
        .map { games -> games.flatMap(::refsFor) }
        .distinctUntilChanged()
        .flatMapLatest { refs ->
            playListeners.keys.retainAll(refs.toSet())
            if (refs.isEmpty()) {
                flowOf(emptyMap())
            } else {
                combine(refs.map { ref -> playListener(ref).map { ref to it } }) { it.toMap() }
            }
        }

    private val monitoredGamesFlow: Flow<List<MonitoredGame>> =
        combine(crowdGames, playsByRef) { games, plays ->
            games.map { g ->
                val current = g.game.currentPlayId.takeIf { it.isNotEmpty() }
                MonitoredGame(
                    gameWithId = g,
                    currentPlay = current?.let { plays[PlayRef(g.gameId, it)] },
                    previousPlay = current?.let(PlayIds::previous)?.let { plays[PlayRef(g.gameId, it)] },
                )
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

    /** [playId] is the *settled* play to reverse, normally [MonitoredGame.undoablePlayId]. */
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
                    Obs.info(TAG, successMessage)
                    actionMessage.value = successMessage
                }
                .onFailure {
                    Obs.warn(TAG, "Monitor action failed", it)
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
