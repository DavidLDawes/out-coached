package com.outcoached.app.ui.player

import app.cash.turbine.test
import com.outcoached.app.data.model.BucketConfig
import com.outcoached.app.data.model.Game
import com.outcoached.app.data.model.GameConfig
import com.outcoached.app.data.model.LedgerEntry
import com.outcoached.app.data.model.Play
import com.outcoached.app.data.model.PlayResult
import com.outcoached.app.data.model.PlayState
import com.outcoached.app.data.model.PlayType
import com.outcoached.app.data.model.Player
import com.outcoached.app.data.model.WagerRevision
import com.outcoached.app.data.repository.AuthRepository
import com.outcoached.app.data.repository.GameRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
        // No wager on the current play by default — availableToStake tests override this.
        every { gameRepository.observeOwnWagerRevisions(gameId, "0001", uid) } returns MutableStateFlow(emptyList())
        coEvery { authRepository.ensureSignedIn() } returns uid
        every { authRepository.observeUid() } returns MutableStateFlow(uid)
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
    fun `availableToStake is the full balance with no wager on the current play`() = runTest(dispatcher) {
        val viewModel = buildViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals(500, viewModel.uiState.value.availableToStake)
    }

    @Test
    fun `availableToStake subtracts a pending wager's stakes from balance`() = runTest(dispatcher) {
        // DESIGN.md §4.4: stakes deduct at settlement, not placement, so
        // balance still reads 500 here — the UI must subtract the pending
        // amount itself to avoid showing a visual double-spend.
        every { gameRepository.observeOwnWagerRevisions(gameId, "0001", uid) } returns
            MutableStateFlow(listOf(WagerRevision(playerUid = uid, typeStake = 30, resultStake = 30)))

        val viewModel = buildViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals(440, viewModel.uiState.value.availableToStake) // 500 - (30 + 30)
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

    // ---- Settlement banner (DESIGN.md §7.1) --------------------------------

    @Test
    fun `a settled previous play produces a result banner, dismissible per play`() = runTest(dispatcher) {
        val gameFlow = MutableStateFlow(game) // currentPlayId starts at "0001"
        every { gameRepository.observeGame(gameId) } returns gameFlow
        every { gameRepository.observePlay(gameId, "0001") } returns MutableStateFlow(
            Play(state = PlayState.SETTLED, result = PlayResult(type = PlayType.RUN, bucket = "5+")),
        )
        every { gameRepository.observeOwnWagerRevisions(gameId, "0001", uid) } returns MutableStateFlow(
            listOf(WagerRevision(playerUid = uid, typePick = PlayType.RUN, bucketPick = "5+")),
        )
        every { gameRepository.observeLedgerEntry(gameId, "0001", uid) } returns MutableStateFlow(
            LedgerEntry(delta = 40, balanceAfter = 540, playerUid = uid, playId = "0001"),
        )
        // The now-current play ("0002") is open with no wager yet — from setUp()'s default stub.
        every { gameRepository.observePlay(gameId, "0002") } returns MutableStateFlow(Play(state = PlayState.OPEN))
        every { gameRepository.observeOwnWagerRevisions(gameId, "0002", uid) } returns MutableStateFlow(emptyList())

        val viewModel = buildViewModel()
        dispatcher.scheduler.advanceUntilIdle()
        assertNull(viewModel.uiState.value.resultBanner) // still on "0001" — no "previous" play yet

        gameFlow.value = game.copy(currentPlayId = "0002") // settlement advances the game
        dispatcher.scheduler.advanceUntilIdle()

        val banner = viewModel.uiState.value.resultBanner
        assertEquals("0001", banner?.playId)
        assertEquals(PlayType.RUN, banner?.resultType)
        assertEquals("5+", banner?.resultBucket)
        assertTrue(banner!!.typeCorrect)
        assertTrue(banner.resultCorrect)
        assertEquals(40, banner.delta)
        assertEquals(540, banner.newBalance)

        viewModel.dismissResultBanner()
        dispatcher.scheduler.advanceUntilIdle()
        assertNull(viewModel.uiState.value.resultBanner)
    }

    // ---- Stake validation, wager mirroring, offline, stale pairing ---------

    @Test
    fun `a stake whose type plus result total exceeds the balance is rejected client-side`() = runTest(dispatcher) {
        val viewModel = buildViewModel() // balance 500
        dispatcher.scheduler.advanceUntilIdle()
        viewModel.selectBucket("5+")
        viewModel.setStake(300) // commits 600
        dispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(600, state.totalCommitment)
        assertNotNull(state.stakeError)
        assertFalse(state.canSubmit)

        viewModel.submitPick()
        dispatcher.scheduler.advanceUntilIdle()
        coVerify(exactly = 0) { gameRepository.placeWager(any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `a stake below minStake is rejected, but zero is allowed`() = runTest(dispatcher) {
        every { gameRepository.observeGame(gameId) } returns MutableStateFlow(game.copy(config = game.config.copy(minStake = 5)))
        val viewModel = buildViewModel()
        dispatcher.scheduler.advanceUntilIdle()
        viewModel.selectBucket("5+")

        viewModel.setStake(3)
        dispatcher.scheduler.advanceUntilIdle()
        assertNotNull(viewModel.uiState.value.stakeError)

        viewModel.setStake(0)
        dispatcher.scheduler.advanceUntilIdle()
        assertNull(viewModel.uiState.value.stakeError)
        assertTrue(viewModel.uiState.value.canSubmit)
    }

    @Test
    fun `all-in sets the largest stake whose total fits the balance`() = runTest(dispatcher) {
        val viewModel = buildViewModel() // balance 500
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.setStakeAllIn()
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals(250, viewModel.uiState.value.stake)
        assertNull(viewModel.uiState.value.stakeError)
    }

    @Test
    fun `an existing wager is mirrored into the picker until the player edits it`() = runTest(dispatcher) {
        every { gameRepository.observeOwnWagerRevisions(gameId, "0001", uid) } returns MutableStateFlow(
            listOf(WagerRevision(playerUid = uid, typePick = PlayType.PASS, bucketPick = "16+", typeStake = 40, resultStake = 40)),
        )
        val viewModel = buildViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        val mirrored = viewModel.uiState.value
        assertEquals(PlayType.PASS, mirrored.selectedType)
        assertEquals("16+", mirrored.selectedBucket)
        assertEquals(40, mirrored.stake)

        // Editing starts from what's shown, not from the empty defaults.
        viewModel.selectBucket("sack")
        dispatcher.scheduler.advanceUntilIdle()
        val edited = viewModel.uiState.value
        assertEquals(PlayType.PASS, edited.selectedType)
        assertEquals("sack", edited.selectedBucket)
        assertEquals(40, edited.stake)
    }

    @Test
    fun `a wager write that never gets a server ack reports a queued-offline message`() = runTest(dispatcher) {
        coEvery { gameRepository.placeWager(any(), any(), any(), any(), any(), any(), any()) } coAnswers { awaitCancellation() }
        val viewModel = buildViewModel()
        dispatcher.scheduler.advanceUntilIdle()
        viewModel.selectBucket("1")
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.submitPick()
        dispatcher.scheduler.advanceTimeBy(SUBMIT_TIMEOUT_MILLIS + 1)
        dispatcher.scheduler.advanceUntilIdle()

        assertTrue(viewModel.uiState.value.error!!.contains("queued"))
        assertFalse(viewModel.uiState.value.isSubmitting)
    }

    @Test
    fun `the player and wager flows wire up once sign-in completes, not only if it had already`() = runTest(dispatcher) {
        val uidFlow = MutableStateFlow<String?>(null)
        every { authRepository.observeUid() } returns uidFlow
        every { authRepository.currentUid } returns null
        val viewModel = PlayerViewModel(gameId, gameRepository, authRepository)
        backgroundScope.launch { viewModel.uiState.collect {} }
        dispatcher.scheduler.advanceUntilIdle()
        assertNull(viewModel.uiState.value.player)

        uidFlow.value = uid
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(500L, viewModel.uiState.value.player?.balance)
    }

    @Test
    fun `a new currentPlayId is never paired with the previous play's state`() = runTest(dispatcher) {
        val gameFlow = MutableStateFlow(game)
        every { gameRepository.observeGame(gameId) } returns gameFlow
        every { gameRepository.observePlay(gameId, "0001") } returns MutableStateFlow(Play(state = PlayState.SETTLED))
        every { gameRepository.observePlay(gameId, "0002") } returns MutableSharedFlow() // not delivered yet
        every { gameRepository.observeOwnWagerRevisions(gameId, "0002", uid) } returns MutableStateFlow(emptyList())
        val viewModel = buildViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        gameFlow.value = game.copy(currentPlayId = "0002")
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals("0002", viewModel.uiState.value.game?.currentPlayId)
        assertNull(viewModel.uiState.value.play)
    }

    @Test
    fun `a corrected re-settlement shows a new banner even if the original was dismissed`() {
        val original = ResultBanner("0001", PlayType.RUN, "5+", true, true, 40, 540, settledAtMillis = 1_000)
        val corrected = original.copy(resultBucket = "1", resultCorrect = false, delta = -20, settledAtMillis = 2_000)
        assertFalse(original.dismissKey == corrected.dismissKey)
    }

    // ---- Split stakes (DESIGN.md §4.1) -------------------------------------

    @Test
    fun `split stakes are placed independently and validated on their sum`() = runTest(dispatcher) {
        val viewModel = buildViewModel() // balance 500
        dispatcher.scheduler.advanceUntilIdle()
        viewModel.selectBucket("5+")
        viewModel.setSplit(true)
        viewModel.setTypeStake(300)
        viewModel.setResultStake(50)
        dispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(state.isSplit)
        assertEquals(350, state.totalCommitment)
        assertNull(state.stakeError)

        viewModel.submitPick()
        dispatcher.scheduler.advanceUntilIdle()
        coVerify(exactly = 1) { gameRepository.placeWager(gameId, "0001", uid, PlayType.RUN, "5+", 300, 50) }
    }

    @Test
    fun `split stakes over the balance or below the minimum are rejected`() = runTest(dispatcher) {
        every { gameRepository.observeGame(gameId) } returns MutableStateFlow(game.copy(config = game.config.copy(minStake = 5)))
        val viewModel = buildViewModel() // balance 500
        dispatcher.scheduler.advanceUntilIdle()
        viewModel.setSplit(true)

        viewModel.setTypeStake(400)
        viewModel.setResultStake(200)
        dispatcher.scheduler.advanceUntilIdle()
        assertNotNull(viewModel.uiState.value.stakeError)

        viewModel.setTypeStake(100)
        viewModel.setResultStake(2)
        dispatcher.scheduler.advanceUntilIdle()
        assertNotNull(viewModel.uiState.value.stakeError)

        viewModel.setResultStake(0) // sitting the bucket pool out is fine
        dispatcher.scheduler.advanceUntilIdle()
        assertNull(viewModel.uiState.value.stakeError)
    }

    @Test
    fun `turning the split off evens the stakes back to the type stake`() = runTest(dispatcher) {
        val viewModel = buildViewModel()
        dispatcher.scheduler.advanceUntilIdle()
        viewModel.setSplit(true)
        viewModel.setTypeStake(40)
        viewModel.setResultStake(10)
        viewModel.setSplit(false)
        dispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertFalse(state.isSplit)
        assertEquals(40, state.typeStake)
        assertEquals(40, state.resultStake)
    }

    @Test
    fun `all-in with split stakes keeps their proportions and uses the whole balance`() = runTest(dispatcher) {
        val viewModel = buildViewModel() // balance 500
        dispatcher.scheduler.advanceUntilIdle()
        viewModel.setSplit(true)
        viewModel.setTypeStake(30)
        viewModel.setResultStake(10)
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.setStakeAllIn()
        dispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(375, state.typeStake)
        assertEquals(125, state.resultStake)
        assertNull(state.stakeError)
    }

    @Test
    fun `an existing uneven wager is mirrored as a split`() = runTest(dispatcher) {
        every { gameRepository.observeOwnWagerRevisions(gameId, "0001", uid) } returns MutableStateFlow(
            listOf(WagerRevision(playerUid = uid, typePick = PlayType.RUN, bucketPick = "1", typeStake = 60, resultStake = 5)),
        )
        val viewModel = buildViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(state.isSplit)
        assertEquals(60, state.typeStake)
        assertEquals(5, state.resultStake)
    }

    @Test
    fun `a game source passed in replaces the ViewModel's own game listener`() = runTest(dispatcher) {
        every { authRepository.currentUid } returns uid
        val shared = MutableStateFlow(game)
        val viewModel = PlayerViewModel(gameId, gameRepository, authRepository, gameSource = shared)
        backgroundScope.launch { viewModel.uiState.collect {} }
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals("0001", viewModel.uiState.value.game?.currentPlayId)
        io.mockk.verify(exactly = 0) { gameRepository.observeGame(any()) }
    }
}
