package com.outcoached.app.ui.player

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.outcoached.app.data.model.BucketConfig
import com.outcoached.app.data.model.Game
import com.outcoached.app.data.model.GameConfig
import com.outcoached.app.data.model.GameStatus
import com.outcoached.app.data.model.Play
import com.outcoached.app.data.model.PlayState
import com.outcoached.app.data.model.Player
import com.outcoached.app.data.repository.AuthRepository
import com.outcoached.app.data.repository.GameRepository
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Compose smoke tests for the player screen, run on the JVM with Robolectric.
 * REVIEW.md #2: a LazyVerticalGrid nested in the screen's verticalScroll
 * threw as soon as the wager picker rendered, and no ViewModel test could
 * catch that. Rendering the real screen does.
 */
@RunWith(RobolectricTestRunner::class)
class PlayerScreenTest {

    @get:Rule
    val compose = createComposeRule()

    private val gameId = "game-1"
    private val uid = "player-1"
    private val buckets = BucketConfig(
        run = listOf("Loss", "0-3", "4-9", "10+"),
        pass = listOf("Sack", "Incomplete", "0-9", "10-19", "20+"),
    )

    private fun viewModel(game: Game, play: Play? = Play(state = PlayState.OPEN)): PlayerViewModel {
        val gameRepository = mockk<GameRepository>(relaxed = true)
        val authRepository = mockk<AuthRepository>(relaxed = true)
        every { authRepository.currentUid } returns uid
        every { authRepository.observeUid() } returns MutableStateFlow(uid)
        coEvery { authRepository.ensureSignedIn() } returns uid
        every { gameRepository.observeGame(gameId) } returns MutableStateFlow(game)
        if (game.currentPlayId.isNotEmpty()) {
            every { gameRepository.observePlay(gameId, game.currentPlayId) } returns MutableStateFlow(play)
            every { gameRepository.observeOwnWagerRevisions(gameId, game.currentPlayId, uid) } returns
                MutableStateFlow(emptyList())
        }
        every { gameRepository.observePlayer(gameId, uid) } returns MutableStateFlow(Player(balance = 500))
        return PlayerViewModel(gameId, gameRepository, authRepository)
    }

    private fun liveGame() = Game(
        status = GameStatus.LIVE,
        config = GameConfig(buckets = buckets),
        currentPlayId = "0001",
        period = "Q1",
    )

    @Test
    fun `the wager picker renders inside the scrolling screen without crashing`() {
        val vm = viewModel(liveGame())
        compose.setContent { PlayerScreen(vm) }

        compose.onNodeWithText("Play 0001 — OPEN · Q1").assertExists()
        compose.onNodeWithText("10+").performScrollTo().assertExists()
        compose.onNodeWithText("Lock in pick").performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun `picking a bucket enables the submit button`() {
        val vm = viewModel(liveGame())
        compose.setContent { PlayerScreen(vm) }

        compose.onNodeWithText("4-9").performScrollTo().performClick()
        compose.onNodeWithText("Lock in pick").performScrollTo().assertIsEnabled()
    }

    @Test
    fun `switching to pass shows the pass buckets from config`() {
        val vm = viewModel(liveGame())
        compose.setContent { PlayerScreen(vm) }

        compose.onNodeWithText("PASS").performClick()
        compose.onNodeWithText("Incomplete").performScrollTo().assertExists()
    }

    @Test
    fun `a scheduled game shows the kickoff card instead of the picker`() {
        val vm = viewModel(Game(status = GameStatus.SCHEDULED, config = GameConfig(buckets = buckets, crowdMode = "live")), play = null)
        compose.setContent { PlayerScreen(vm) }

        compose.onNodeWithText("Waiting for kickoff").assertExists()
        compose.onNodeWithText("Lock in pick").assertDoesNotExist()
    }

    @Test
    fun `a final game shows the final card`() {
        val vm = viewModel(liveGame().copy(status = GameStatus.FINAL))
        compose.setContent { PlayerScreen(vm) }

        compose.onNodeWithText("Your final balance: 500").assertExists()
        compose.onNodeWithText("Lock in pick").assertDoesNotExist()
    }

    @Test
    fun `split stakes expose separate run-pass and bucket fields`() {
        val vm = viewModel(liveGame())
        compose.setContent { PlayerScreen(vm) }

        compose.onNodeWithText("Split stakes").performScrollTo()
        vm.setSplit(true)
        compose.onNodeWithText("Run/pass stake").performScrollTo().assertExists()
        compose.onNodeWithText("Bucket stake").performScrollTo().assertExists()
    }
}
