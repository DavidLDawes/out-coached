package com.outcoached.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.outcoached.app.data.model.Game
import com.outcoached.app.data.repository.GameRepository
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.shareIn

/**
 * Game-scoped state shared by GameHomeScreen and its tabs. It's scoped to the
 * `game/{gameId}` back-stack entry, so it outlives tab switches.
 *
 * One Firestore listener on the game doc serves the host screen (ads,
 * operator gating) and every tab ViewModel. Before this, the host and each
 * tab opened their own and deserialized every update separately.
 *
 * A SharedFlow with replay, not a StateFlow: there's no synthetic initial
 * null, so a null here always means "the game doc doesn't exist".
 */
class GameSessionViewModel(gameId: String, gameRepository: GameRepository) : ViewModel() {

    val game: SharedFlow<Game?> = gameRepository.observeGame(gameId)
        .shareIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), replay = 1)

    class Factory(
        private val gameId: String,
        private val gameRepository: GameRepository,
    ) : ViewModelProvider.Factory {
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            @Suppress("UNCHECKED_CAST")
            return GameSessionViewModel(gameId, gameRepository) as T
        }
    }
}
