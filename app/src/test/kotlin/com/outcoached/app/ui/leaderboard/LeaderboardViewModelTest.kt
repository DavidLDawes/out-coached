package com.outcoached.app.ui.leaderboard

import app.cash.turbine.test
import com.outcoached.app.data.model.Leaderboard
import com.outcoached.app.data.model.LeaderboardBalanceEntry
import com.outcoached.app.data.repository.GameRepository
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
class LeaderboardViewModelTest {

    private val dispatcher = StandardTestDispatcher()
    private val gameId = "game-1"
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

    /**
     * leaderboard uses SharingStarted.WhileSubscribed, so the underlying flow
     * never starts — and `.value` never leaves its seed default — until
     * something actually collects it. backgroundScope keeps a collector alive
     * for the rest of the test without needing manual cancellation.
     */
    private fun TestScope.buildViewModel(): LeaderboardViewModel {
        val viewModel = LeaderboardViewModel(gameId, gameRepository)
        backgroundScope.launch { viewModel.leaderboard.collect {} }
        return viewModel
    }

    @Test
    fun `leaderboard starts null before the repository emits`() = runTest(dispatcher) {
        every { gameRepository.observeLeaderboard(gameId) } returns MutableStateFlow(null)
        val viewModel = buildViewModel()

        viewModel.leaderboard.test {
            assertNull(awaitItem())
        }
    }

    @Test
    fun `leaderboard reflects the repository's current doc`() = runTest(dispatcher) {
        val board = Leaderboard(topBalance = listOf(LeaderboardBalanceEntry(uid = "A", name = "A", balance = 1200)))
        every { gameRepository.observeLeaderboard(gameId) } returns MutableStateFlow(board)
        val viewModel = buildViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals(board, viewModel.leaderboard.value)
        assertEquals(1200L, viewModel.leaderboard.value?.topBalance?.first()?.balance)
    }

    @Test
    fun `leaderboard updates when the repository emits again`() = runTest(dispatcher) {
        val flow = MutableStateFlow<Leaderboard?>(Leaderboard())
        every { gameRepository.observeLeaderboard(gameId) } returns flow
        val viewModel = buildViewModel()

        viewModel.leaderboard.test {
            skipItems(1) // stateIn's seed default, before the source flow catches up
            assertEquals(Leaderboard(), awaitItem())
            val updated = Leaderboard(topBalance = listOf(LeaderboardBalanceEntry(uid = "B", balance = 500)))
            flow.value = updated
            assertEquals(updated, awaitItem())
        }
    }
}
