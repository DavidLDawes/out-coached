package com.outcoached.app.ui.operator

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import com.outcoached.app.data.model.BucketConfig
import com.outcoached.app.data.model.Game
import com.outcoached.app.data.model.GameConfig
import com.outcoached.app.data.model.Play
import com.outcoached.app.data.model.PlaySettlement
import com.outcoached.app.data.model.PlayState
import com.outcoached.app.data.repository.GameRepository
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Compose smoke tests for the operator console (Robolectric, JVM). */
@RunWith(RobolectricTestRunner::class)
class OperatorScreenTest {

    @get:Rule
    val compose = createComposeRule()

    private val gameId = "game-1"

    private fun viewModel(play: Play, previous: Play): OperatorViewModel {
        val repo = mockk<GameRepository>(relaxed = true)
        val game = Game(
            status = "live",
            config = GameConfig(buckets = BucketConfig(run = listOf("Loss", "0-3", "4+"), pass = listOf("Inc", "0-9", "10+"))),
            currentPlayId = "0005",
            operatorUids = listOf("op-1"),
        )
        every { repo.observeGame(gameId) } returns MutableStateFlow(game)
        every { repo.observePlay(gameId, "0005") } returns MutableStateFlow(play)
        every { repo.observePlay(gameId, "0004") } returns MutableStateFlow(previous)
        return OperatorViewModel(gameId, repo, clock = { 0L })
    }

    @Test
    fun `result entry renders its bucket grid inside the scrolling console`() {
        val vm = viewModel(
            play = Play(state = PlayState.LOCKED),
            previous = Play(state = PlayState.SETTLED, settlement = PlaySettlement()),
        )
        compose.setContent { OperatorScreen(vm) }

        compose.onNodeWithText("Result entry").performScrollTo().assertExists()
        compose.onNodeWithText("4+").performScrollTo().assertExists()
        compose.onNodeWithText("SNAP").assertIsNotEnabled()
        compose.onNodeWithText("VOID play").performScrollTo().assertIsEnabled()
        compose.onNodeWithText("UNDO last").performScrollTo().assertIsEnabled()
    }

    @Test
    fun `UNDO is disabled when the previous play was voided`() {
        val vm = viewModel(play = Play(state = PlayState.OPEN), previous = Play(state = PlayState.VOIDED))
        compose.setContent { OperatorScreen(vm) }

        compose.onNodeWithText("SNAP").assertIsEnabled()
        compose.onNodeWithText("UNDO last").performScrollTo().assertIsNotEnabled()
    }
}
