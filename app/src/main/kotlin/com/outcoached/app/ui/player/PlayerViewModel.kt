package com.outcoached.app.ui.player

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.outcoached.app.data.model.Game
import kotlinx.coroutines.ExperimentalCoroutinesApi
import com.outcoached.app.data.model.Play
import com.outcoached.app.data.model.PlayType
import com.outcoached.app.data.model.Player
import com.outcoached.app.data.repository.AuthRepository
import com.outcoached.app.data.repository.GameRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class PlayerUiState(
    val game: Game? = null,
    val play: Play? = null,
    val player: Player? = null,
    val selectedType: String = PlayType.RUN,
    val selectedBucket: String? = null,
    val stake: Long = 0,
    val isSubmitting: Boolean = false,
    val error: String? = null,
) {
    val availableBuckets: List<String>
        get() = if (selectedType == PlayType.RUN) game?.config?.buckets?.run.orEmpty()
        else game?.config?.buckets?.pass.orEmpty()

    val availableToStake: Long
        get() = player?.balance ?: 0 // reserved-pending-stake display refinement comes with §4.4 wiring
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

    private val gameFlow = gameRepository.observeGame(gameId)

    private val playFlow = gameFlow
        .map { it?.currentPlayId }
        .distinctUntilChanged()
        .flatMapLatest { playId ->
            if (playId.isNullOrEmpty()) flowOf(null) else gameRepository.observePlay(gameId, playId)
        }

    private val playerFlow = authRepository.currentUid?.let { uid ->
        gameRepository.observePlayer(gameId, uid)
    } ?: flowOf(null)

    private val coreFlow = combine(gameFlow, playFlow, playerFlow) { game, play, player -> Triple(game, play, player) }
    private val inputsFlow = combine(selection, stake, isSubmitting, error) { sel, st, submitting, err ->
        PickInputs(sel.first, sel.second, st, submitting, err)
    }

    val uiState: StateFlow<PlayerUiState> = combine(coreFlow, inputsFlow) { (game, play, player), inputs ->
        PlayerUiState(
            game = game,
            play = play,
            player = player,
            selectedType = inputs.type,
            selectedBucket = inputs.bucket,
            stake = inputs.stake,
            isSubmitting = inputs.isSubmitting,
            error = inputs.error,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PlayerUiState())

    private data class PickInputs(
        val type: String,
        val bucket: String?,
        val stake: Long,
        val isSubmitting: Boolean,
        val error: String?,
    )

    init {
        viewModelScope.launch {
            authRepository.ensureSignedIn()
        }
    }

    fun selectType(type: String) {
        selection.value = type to null
    }

    fun selectBucket(bucket: String) {
        selection.value = selection.value.first to bucket
    }

    fun setStake(amount: Long) {
        stake.value = amount.coerceAtLeast(0)
    }

    fun submitPick() {
        val state = uiState.value
        val bucket = state.selectedBucket ?: return
        val playId = state.game?.currentPlayId ?: return
        val uid = authRepository.currentUid ?: return
        if (state.play?.state != com.outcoached.app.data.model.PlayState.OPEN) return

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
            }.onFailure { error.value = it.message }
            isSubmitting.value = false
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
