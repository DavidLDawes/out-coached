package com.outcoached.app.ui.monitor

import app.cash.turbine.test
import com.outcoached.app.data.model.Game
import com.outcoached.app.data.model.Play
import com.outcoached.app.data.model.PlayState
import com.outcoached.app.data.repository.GameRepository
import com.outcoached.app.data.repository.GameWithId
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MonitorViewModelTest {

    private val dispatcher = StandardTestDispatcher()
    private lateinit var gameRepository: GameRepository

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        gameRepository = mockk(relaxed = true)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun TestScope.buildViewModel(games: List<GameWithId> = emptyList()): MonitorViewModel {
        every { gameRepository.observeCrowdGames() } returns MutableStateFlow(games)
        val viewModel = MonitorViewModel(gameRepository)
        backgroundScope.launch { viewModel.uiState.collect {} }
        return viewModel
    }

    @Test
    fun `does not crash on a scheduled game with no current play yet`() = runTest(dispatcher) {
        // currentPlayId defaults to "" until the kickoff burst opens play
        // 0001 — observePlay must never be called with an empty playId.
        val scheduled = GameWithId("game-1", Game(currentPlayId = ""))
        val viewModel = buildViewModel(listOf(scheduled))
        dispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(1, state.games.size)
        assertNull(state.games[0].currentPlay)
        coVerify(exactly = 0) { gameRepository.observePlay(any(), "") }
    }

    @Test
    fun `fans out to one play listener per game in progress`() = runTest(dispatcher) {
        val gameA = GameWithId("game-a", Game(currentPlayId = "0001"))
        val gameB = GameWithId("game-b", Game(currentPlayId = "0003"))
        every { gameRepository.observePlay("game-a", "0001") } returns
            MutableStateFlow(Play(state = PlayState.OPEN))
        every { gameRepository.observePlay("game-b", "0003") } returns
            MutableStateFlow(Play(state = PlayState.LOCKED))

        val viewModel = buildViewModel(listOf(gameA, gameB))
        dispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(2, state.games.size)
        assertEquals(PlayState.OPEN, state.games.first { it.gameWithId.gameId == "game-a" }.currentPlay?.state)
        assertEquals(PlayState.LOCKED, state.games.first { it.gameWithId.gameId == "game-b" }.currentPlay?.state)
    }

    @Test
    fun `empty game list produces an empty state, not an error`() = runTest(dispatcher) {
        val viewModel = buildViewModel(emptyList())
        dispatcher.scheduler.advanceUntilIdle()

        assertTrue(viewModel.uiState.value.games.isEmpty())
    }

    @Test
    fun `voidPlay reports success through actionMessage`() = runTest(dispatcher) {
        coEvery { gameRepository.monitorVoidPlay("game-1", "0002") } returns Unit
        val viewModel = buildViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.uiState.test {
            skipItems(1)
            viewModel.voidPlay("game-1", "0002")
            val message = awaitItem().actionMessage
            assertTrue(message!!.contains("Voided"))
        }
        coVerify(exactly = 1) { gameRepository.monitorVoidPlay("game-1", "0002") }
    }

    @Test
    fun `a failed action surfaces the failure message, not a crash`() = runTest(dispatcher) {
        coEvery { gameRepository.cancelHold("game-1") } throws RuntimeException("permission-denied")
        val viewModel = buildViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.uiState.test {
            skipItems(1)
            viewModel.cancelHold("game-1")
            val message = awaitItem().actionMessage
            assertTrue(message!!.contains("permission-denied"))
        }
    }

    @Test
    fun `dismissMessage clears the action message`() = runTest(dispatcher) {
        coEvery { gameRepository.cancelHold("game-1") } returns Unit
        val viewModel = buildViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.uiState.test {
            skipItems(1)
            viewModel.cancelHold("game-1")
            assertTrue(awaitItem().actionMessage != null)
            viewModel.dismissMessage()
            assertNull(awaitItem().actionMessage)
        }
    }
}
