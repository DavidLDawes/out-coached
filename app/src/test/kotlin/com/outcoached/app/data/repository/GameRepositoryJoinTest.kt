package com.outcoached.app.data.repository

import com.google.android.gms.tasks.Tasks
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.functions.FirebaseFunctions
import com.google.firebase.messaging.FirebaseMessaging
import com.outcoached.app.data.model.Player
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * REVIEW.md #1: rejoining a game must not rewrite the player doc. A set()
 * on an existing doc is an update, which firestore.rules rejects once
 * balance or stats have moved, and that locked players out of their own
 * game after the first settled play.
 */
class GameRepositoryJoinTest {

    private val gameId = "game-1"
    private val uid = "player-1"

    private lateinit var db: FirebaseFirestore
    private lateinit var messaging: FirebaseMessaging
    private lateinit var playerRef: DocumentReference
    private lateinit var repository: GameRepository

    @Before
    fun setUp() {
        db = mockk(relaxed = true)
        messaging = mockk(relaxed = true)
        playerRef = mockk(relaxed = true)
        every {
            db.collection("games").document(gameId).collection("players").document(uid)
        } returns playerRef
        every { playerRef.set(any()) } returns Tasks.forResult(null)
        every { messaging.subscribeToTopic("game_$gameId") } returns Tasks.forResult(null)
        repository = GameRepository(db, mockk<FirebaseFunctions>(relaxed = true), messaging)
    }

    private fun playerDocExists(exists: Boolean) {
        val snapshot = mockk<DocumentSnapshot> { every { exists() } returns exists }
        every { playerRef.get() } returns Tasks.forResult(snapshot)
    }

    @Test
    fun `first join creates the player doc at the grubstake`() = runTest {
        playerDocExists(false)

        val created = repository.joinGame(gameId, uid, "Pat", grubstake = 1000)

        assertTrue(created)
        verify(exactly = 1) { playerRef.set(Player(displayName = "Pat", balance = 1000)) }
        verify(exactly = 1) { messaging.subscribeToTopic("game_$gameId") }
    }

    @Test
    fun `rejoining an existing game does not rewrite the player doc`() = runTest {
        playerDocExists(true)

        val created = repository.joinGame(gameId, uid, "Pat", grubstake = 1000)

        assertFalse(created)
        verify(exactly = 0) { playerRef.set(any()) }
    }

    @Test
    fun `an FCM subscribe failure doesn't fail the join`() = runTest {
        playerDocExists(false)
        every { messaging.subscribeToTopic("game_$gameId") } returns Tasks.forException(RuntimeException("no play services"))

        val created = repository.joinGame(gameId, uid, "Pat", grubstake = 1000)

        assertTrue(created)
    }
}
