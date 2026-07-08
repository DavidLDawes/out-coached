package com.outcoached.app.ui.player

import app.cash.turbine.test
import com.outcoached.app.data.model.BucketConfig
import com.outcoached.app.data.model.Game
import com.outcoached.app.data.model.GameConfig
import com.outcoached.app.data.model.Play
import com.outcoached.app.data.model.PlayState
import com.outcoached.app.data.model.PlayType
import com.outcoached.app.data.model.Player
import com.outcoached.app.data.repository.AuthRepository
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
class PlayerViewModelTest {

    private val dispatcher = StandardTestDispatcher()
    private val gameId = "game-1"
    private val uid = "player-1"

    private lateinit var gameRepository: GameRepository
    private lateinit var authRepository: AuthRepository

    private val game = Game(
        status = "live",
        config = GameConfig(buckets = BucketConfig(run = listOf("0", "1", "5+"), pass = listOf("sack", "16+"))),
        currentPlayId = "0001",
    )
    private val openPlay = Play(state = PlayState.OPEN)

    /**
     * uiState uses SharingStarted.WhileSubscribed, so the underlying combine
     * never runs — and `.value` never updates from its empty default — until
     * something actually collects it. backgroundScope keeps a collector
     * alive for the rest of the test without needing manual cancellation.
     */
    private fun TestScope.buildViewModel(): PlayerViewModel {
        every { authRepository.currentUid } returns uid
        val viewModel = PlayerViewModel(gameId, gameRepository, authRepository)
        backgroundScope.launch { viewModel.uiState.collect {} }
        return viewModel
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        gameRepository = mockk(relaxed = true)
        authRepository = mockk(relaxed = true)
        every { gameRepository.observeGame(gameId) } returns MutableStateFlow(game)
        every { gameRepository.observePlay(gameId, "0001") } returns MutableStateFlow(openPlay)
        every { gameRepository.observePlayer(gameId, uid) } returns MutableStateFlow(Player(balance = 500))
        coEvery { authRepository.ensureSignedIn() } returns uid
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `selectType switches type and clears any selected bucket`() = runTest(dispatcher) {
        val viewModel = buildViewModel()
        viewModel.uiState.test {
            skipItems(1) // stateIn's seed default, before the real combine catches up
            viewModel.selectBucket("5+")
            assertEquals("5+", awaitItem().selectedBucket)

            viewModel.selectType(PlayType.PASS)
            val state = awaitItem()
            assertEquals(PlayType.PASS, state.selectedType)
            assertNull(state.selectedBucket)
        }
    }

    @Test
    fun `availableBuckets reflects the selected type from game config`() = runTest(dispatcher) {
        val viewModel = buildViewModel()
        viewModel.uiState.test {
            skipItems(1) // stateIn's seed default, before the real combine catches up
            val initial = awaitItem()
            assertEquals(listOf("0", "1", "5+"), initial.availableBuckets)

            viewModel.selectType(PlayType.PASS)
            assertEquals(listOf("sack", "16+"), awaitItem().availableBuckets)
        }
    }

    @Test
    fun `setStake coerces negative amounts to zero`() = runTest(dispatcher) {
        val viewModel = buildViewModel()
        viewModel.uiState.test {
            skipItems(1)
            viewModel.setStake(-50)
            assertEquals(0, awaitItem().stake)
        }
    }

    @Test
    fun `submitPick places a wager with the selected pick and stake when the play is open`() = runTest(dispatcher) {
        coEvery {
            gameRepository.placeWager(gameId, "0001", uid, PlayType.RUN, "5+", 20, 20)
        } returns Unit

        val viewModel = buildViewModel()
        dispatcher.scheduler.advanceUntilIdle()
        viewModel.selectBucket("5+")
        viewModel.setStake(20)
        dispatcher.scheduler.advanceUntilIdle() // let the combine chain propagate selectedBucket/stake into uiState.value
        viewModel.submitPick()
        dispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 1) {
            gameRepository.placeWager(gameId, "0001", uid, PlayType.RUN, "5+", 20, 20)
        }
    }

    @Test
    fun `submitPick does nothing once the play has locked`() = runTest(dispatcher) {
        every { gameRepository.observePlay(gameId, "0001") } returns
            MutableStateFlow(Play(state = PlayState.LOCKED))

        val viewModel = buildViewModel()
        dispatcher.scheduler.advanceUntilIdle()
        viewModel.selectBucket("5+")
        viewModel.submitPick()
        dispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 0) { gameRepository.placeWager(any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `submitPick surfaces a repository failure as an error`() = runTest(dispatcher) {
        coEvery {
            gameRepository.placeWager(any(), any(), any(), any(), any(), any(), any())
        } throws RuntimeException("network down")

        val viewModel = buildViewModel()
        dispatcher.scheduler.advanceUntilIdle()
        viewModel.selectBucket("1")
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.submitPick()
        dispatcher.scheduler.advanceUntilIdle()

        // isSubmitting is a fleeting mid-flight flag — StateFlow only
        // guarantees the *latest* value to a subscriber, not every
        // intermediate one, so we only assert the settled end state here.
        assertEquals("network down", viewModel.uiState.value.error)
        assertEquals(false, viewModel.uiState.value.isSubmitting)
    }

    // ---- Crowd signals & reports (DESIGN.md §12) ---------------------------

    @Test
    fun `sendSnapSignal writes a snap report only while the play is open`() = runTest(dispatcher) {
        val viewModel = buildViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.sendSnapSignal()
        dispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 1) { gameRepository.sendReport(gameId, "0001", uid, "snap", "") }
    }

    @Test
    fun `sendSnapSignal does nothing once the play has locked`() = runTest(dispatcher) {
        every { gameRepository.observePlay(gameId, "0001") } returns
            MutableStateFlow(Play(state = PlayState.LOCKED))

        val viewModel = buildViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.sendSnapSignal()
        dispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 0) { gameRepository.sendReport(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `reportType writes a type report on a locked play and echoes locally`() = runTest(dispatcher) {
        every { gameRepository.observePlay(gameId, "0001") } returns
            MutableStateFlow(Play(state = PlayState.LOCKED))

        val viewModel = buildViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.reportType(PlayType.RUN)
        dispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 1) { gameRepository.sendReport(gameId, "0001", uid, "type", PlayType.RUN) }
        assertEquals(PlayType.RUN, viewModel.uiState.value.reportedType)
        assertEquals(listOf("0", "1", "5+"), viewModel.uiState.value.reportableBuckets)
    }

    @Test
    fun `reportType is rejected while the play is still open — no vote before the snap`() = runTest(dispatcher) {
        val viewModel = buildViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.reportType(PlayType.RUN)
        dispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 0) { gameRepository.sendReport(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `reportBucket writes a result report and switching type clears the bucket echo`() = runTest(dispatcher) {
        every { gameRepository.observePlay(gameId, "0001") } returns
            MutableStateFlow(Play(state = PlayState.LOCKED))

        val viewModel = buildViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.reportType(PlayType.RUN)
        dispatcher.scheduler.advanceUntilIdle()
        viewModel.reportBucket("5+")
        dispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 1) { gameRepository.sendReport(gameId, "0001", uid, "result", "5+") }
        assertEquals("5+", viewModel.uiState.value.reportedBucket)

        // Corrigible (§12.3): flipping the type report resets the bucket echo.
        viewModel.reportType(PlayType.PASS)
        dispatcher.scheduler.advanceUntilIdle()
        assertNull(viewModel.uiState.value.reportedBucket)
        assertEquals(listOf("sack", "16+"), viewModel.uiState.value.reportableBuckets)
    }

    @Test
    fun `sendMomentSignal forwards the momentType to the repository`() = runTest(dispatcher) {
        val viewModel = buildViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.sendMomentSignal("end_q1")
        dispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 1) { gameRepository.sendMomentSignal(gameId, uid, "end_q1") }
    }
}
