package com.outcoached.app.ui.operator

import app.cash.turbine.test
import com.outcoached.app.data.model.Game
import com.outcoached.app.data.model.Play
import com.outcoached.app.data.model.PlayState
import com.outcoached.app.data.model.PlayType
import com.outcoached.app.data.repository.GameRepository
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
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class OperatorViewModelTest {

    private val dispatcher = StandardTestDispatcher()
    private val gameId = "game-1"
    private lateinit var gameRepository: GameRepository

    private fun game(currentPlayId: String) = Game(currentPlayId = currentPlayId, operatorUids = listOf("op-1"))

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        gameRepository = mockk(relaxed = true)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    /**
     * uiState uses SharingStarted.WhileSubscribed, so the underlying combine
     * never runs — and `.value` never updates from its empty default — until
     * something actually collects it. backgroundScope keeps a collector
     * alive for the rest of the test without needing manual cancellation.
     */
    private fun TestScope.buildViewModel(
        currentPlayId: String = "0002",
        play: Play = Play(state = PlayState.OPEN),
    ): OperatorViewModel {
        every { gameRepository.observeGame(gameId) } returns MutableStateFlow(game(currentPlayId))
        every { gameRepository.observePlay(gameId, currentPlayId) } returns MutableStateFlow(play)
        val viewModel = OperatorViewModel(gameId, gameRepository)
        backgroundScope.launch { viewModel.uiState.collect {} }
        return viewModel
    }

    @Test
    fun `snap calls the repository for the current play`() = runTest(dispatcher) {
        coEvery { gameRepository.snap(gameId, "0002") } returns Unit
        val viewModel = buildViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.snap()
        dispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 1) { gameRepository.snap(gameId, "0002") }
    }

    @Test
    fun `snap is debounced against a rapid double-tap`() = runTest(dispatcher) {
        coEvery { gameRepository.snap(gameId, "0002") } returns Unit
        val viewModel = buildViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.snap()
        viewModel.snap() // immediate second tap, well within the 2s debounce window
        dispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 1) { gameRepository.snap(gameId, "0002") }
    }

    @Test
    fun `enterResult writes the type and bucket for the current play`() = runTest(dispatcher) {
        coEvery { gameRepository.enterResult(gameId, "0002", any()) } returns Unit
        val viewModel = buildViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.enterResult(PlayType.PASS, "16+")
        dispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 1) {
            gameRepository.enterResult(gameId, "0002", match { it.type == PlayType.PASS && it.bucket == "16+" })
        }
    }

    @Test
    fun `voidPlay voids the current play`() = runTest(dispatcher) {
        coEvery { gameRepository.voidPlay(gameId, "0002") } returns Unit
        val viewModel = buildViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.voidPlay()
        dispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 1) { gameRepository.voidPlay(gameId, "0002") }
    }

    @Test
    fun `undoLastSettlement targets the play before the current one`() = runTest(dispatcher) {
        coEvery { gameRepository.undoLastSettlement(gameId, "0004") } returns Unit
        val viewModel = buildViewModel(currentPlayId = "0005")
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.undoLastSettlement()
        dispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 1) { gameRepository.undoLastSettlement(gameId, "0004") }
    }

    @Test
    fun `undoLastSettlement does nothing on the very first play`() = runTest(dispatcher) {
        val viewModel = buildViewModel(currentPlayId = "0001")
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.undoLastSettlement()
        dispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 0) { gameRepository.undoLastSettlement(any(), any()) }
    }

    @Test
    fun `undoLastSettlement surfaces a repository failure as an error`() = runTest(dispatcher) {
        coEvery { gameRepository.undoLastSettlement(gameId, "0004") } throws RuntimeException("already undone")
        val viewModel = buildViewModel(currentPlayId = "0005")
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.uiState.test {
            skipItems(1)
            viewModel.undoLastSettlement()
            assertEquals("already undone", awaitItem().error)
        }
    }

    @Test
    fun `snap surfaces a repository failure as an error`() = runTest(dispatcher) {
        coEvery { gameRepository.snap(gameId, "0002") } throws RuntimeException("offline")
        val viewModel = buildViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.uiState.test {
            skipItems(1)
            viewModel.snap()
            assertEquals("offline", awaitItem().error)
        }
    }

    @Test
    fun `OperatorUiState undoablePlayId decrements the zero-padded currentPlayId`() {
        assertEquals("0004", OperatorUiState(game = game("0005")).undoablePlayId)
        assertNull(OperatorUiState(game = game("0001")).undoablePlayId)
        assertNull(OperatorUiState(game = null).undoablePlayId)
    }
}
