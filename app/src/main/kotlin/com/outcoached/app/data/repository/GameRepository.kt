package com.outcoached.app.data.repository

import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.outcoached.app.data.model.Game
import com.outcoached.app.data.model.Leaderboard
import com.outcoached.app.data.model.Play
import com.outcoached.app.data.model.PlayResult
import com.outcoached.app.data.model.PlayState
import com.outcoached.app.data.model.Player
import com.outcoached.app.data.model.PlayerStats
import com.outcoached.app.data.model.WagerRevision
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.tasks.await

/**
 * All reads are snapshot listeners (Flow-wrapped) per CLAUDE.md conventions
 * — no polling. All writes here are the ones a client is actually allowed
 * to make per firestore.rules in out-coached-backend: wager revisions,
 * joining a game, and (phase 1 only, until the settlement function exists)
 * the operator's play-state transitions.
 */
class GameRepository(private val db: FirebaseFirestore) {

    private fun gameDoc(gameId: String) = db.collection("games").document(gameId)
    private fun playDoc(gameId: String, playId: String) =
        gameDoc(gameId).collection("plays").document(playId)

    private fun playerDoc(gameId: String, uid: String) =
        gameDoc(gameId).collection("players").document(uid)

    fun observeGame(gameId: String): Flow<Game?> = callbackFlow {
        val registration = gameDoc(gameId).addSnapshotListener { snapshot, error ->
            if (error != null) {
                close(error)
                return@addSnapshotListener
            }
            trySend(snapshot?.toObject(Game::class.java))
        }
        awaitClose { registration.remove() }
    }

    fun observePlay(gameId: String, playId: String): Flow<Play?> = callbackFlow {
        val registration = playDoc(gameId, playId).addSnapshotListener { snapshot, error ->
            if (error != null) {
                close(error)
                return@addSnapshotListener
            }
            trySend(snapshot?.toObject(Play::class.java))
        }
        awaitClose { registration.remove() }
    }

    fun observePlayer(gameId: String, uid: String): Flow<Player?> = callbackFlow {
        val registration = playerDoc(gameId, uid).addSnapshotListener { snapshot, error ->
            if (error != null) {
                close(error)
                return@addSnapshotListener
            }
            trySend(snapshot?.toObject(Player::class.java))
        }
        awaitClose { registration.remove() }
    }

    fun observeLeaderboard(gameId: String): Flow<Leaderboard?> = callbackFlow {
        val registration = gameDoc(gameId).collection("public").document("leaderboard")
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    close(error)
                    return@addSnapshotListener
                }
                trySend(snapshot?.toObject(Leaderboard::class.java))
            }
        awaitClose { registration.remove() }
    }

    /** My-own latest wager revisions on a play, newest first — for the pick chip and history screen. */
    fun observeOwnWagerRevisions(gameId: String, playId: String, uid: String): Flow<List<WagerRevision>> =
        callbackFlow {
            val registration = playDoc(gameId, playId).collection("wagers")
                .whereEqualTo("playerUid", uid)
                .orderBy("placedAt", com.google.firebase.firestore.Query.Direction.DESCENDING)
                .addSnapshotListener { snapshot, error ->
                    if (error != null) {
                        close(error)
                        return@addSnapshotListener
                    }
                    trySend(snapshot?.toObjects(WagerRevision::class.java) ?: emptyList())
                }
            awaitClose { registration.remove() }
        }

    /** Joining a game creates the player's own doc, seeded at the game's grubstake (rules-enforced). */
    suspend fun joinGame(gameId: String, uid: String, displayName: String, grubstake: Long) {
        val player = Player(displayName = displayName, balance = grubstake, stats = PlayerStats())
        playerDoc(gameId, uid).set(player).await()
    }

    /** Writes a new wager revision. This is a pick or a pick change — never an update. */
    suspend fun placeWager(
        gameId: String,
        playId: String,
        uid: String,
        typePick: String,
        bucketPick: String,
        typeStake: Long,
        resultStake: Long,
    ) {
        val revision = hashMapOf(
            "playerUid" to uid,
            "typePick" to typePick,
            "bucketPick" to bucketPick,
            "typeStake" to typeStake,
            "resultStake" to resultStake,
            "placedAt" to FieldValue.serverTimestamp(),
        )
        playDoc(gameId, playId).collection("wagers").add(revision).await()
    }

    // ---- Operator actions -------------------------------------------------
    // Phase 1 only: once the settlement Cloud Function ships (DESIGN.md §9
    // step 2), it takes over creating the next play and the
    // settling/settled transition. These calls stay valid for SNAP/VOID/
    // result-entry either way — see firestore.rules in out-coached-backend.

    suspend fun openPlay(gameId: String, playId: String) {
        val play = hashMapOf(
            "state" to PlayState.OPEN,
            "openedAt" to FieldValue.serverTimestamp(),
        )
        playDoc(gameId, playId).set(play).await()
    }

    /** Opens the next play and points the game at it. Phase 2 moves this into the settlement function. */
    suspend fun advanceToNextPlay(gameId: String, nextPlayId: String) {
        openPlay(gameId, nextPlayId)
        gameDoc(gameId).update("currentPlayId", nextPlayId).await()
    }

    suspend fun setPeriod(gameId: String, period: String) {
        gameDoc(gameId).update("period", period).await()
    }

    suspend fun setGameStatus(gameId: String, status: String) {
        gameDoc(gameId).update("status", status).await()
    }

    suspend fun snap(gameId: String, playId: String) {
        playDoc(gameId, playId).update(
            mapOf(
                "state" to PlayState.LOCKED,
                "snapAt" to FieldValue.serverTimestamp(),
            ),
        ).await()
    }

    suspend fun enterResult(gameId: String, playId: String, result: PlayResult) {
        playDoc(gameId, playId).update(
            mapOf(
                "state" to PlayState.LOCKED,
                "result" to mapOf("type" to result.type, "bucket" to result.bucket),
            ),
        ).await()
    }

    suspend fun voidPlay(gameId: String, playId: String) {
        playDoc(gameId, playId).update("state", PlayState.VOIDED).await()
    }
}
