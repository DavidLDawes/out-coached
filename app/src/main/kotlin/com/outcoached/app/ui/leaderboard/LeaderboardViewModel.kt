package com.outcoached.app.ui.leaderboard

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.outcoached.app.data.model.Leaderboard
import com.outcoached.app.data.repository.GameRepository
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn

class LeaderboardViewModel(
    gameId: String,
    gameRepository: GameRepository,
) : ViewModel() {

    val leaderboard = gameRepository.observeLeaderboard(gameId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null as Leaderboard?)

    class Factory(
        private val gameId: String,
        private val gameRepository: GameRepository,
    ) : ViewModelProvider.Factory {
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            @Suppress("UNCHECKED_CAST")
            return LeaderboardViewModel(gameId, gameRepository) as T
        }
    }
}
