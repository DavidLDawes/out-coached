package com.outcoached.app.data.repository

import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.functions.FirebaseFunctions
import com.google.firebase.messaging.FirebaseMessaging
import com.outcoached.app.data.model.Game
import com.outcoached.app.data.model.Leaderboard
import com.outcoached.app.data.model.LedgerEntry
import com.outcoached.app.data.model.Play
import com.outcoached.app.data.model.PlayResult
import com.outcoached.app.data.model.PlayState
import com.outcoached.app.data.model.Player
import com.outcoached.app.data.model.PlayerStats
import com.outcoached.app.data.model.WagerRevision
import com.outcoached.app.util.Obs
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.tasks.await

private const val TAG = "GameRepository"

/**
 * A raw snapshot-listener Flow calls `close(error)` on any Firestore error
 * (see the callbackFlows below), which — left alone — permanently cancels
 * whatever `stateIn`/`combine` a ViewModel built on top of it. The screen
 * then silently freezes on its last value: no crash, no error surfaced, no
 * way to recover short of navigating away and back. Retry with capped
 * exponential backoff instead, logging every attempt (including to
 * Crashlytics) so a transient blip is recoverable and a persistent one is
 * at least visible.
 */
private fun <T> Flow<T>.withListenerRetry(tag: String): Flow<T> = retryWhen { cause, attempt ->
    val delayMillis = (1_000L shl attempt.toInt().coerceAtMost(5)).coerceAtMost(30_000L)
    Obs.warn(TAG, "$tag: listener failed (attempt ${attempt + 1}), retrying in ${delayMillis}ms", cause)
    delay(delayMillis)
    true
}

/**
 * All reads are snapshot listeners (Flow-wrapped) per CLAUDE.md conventions
 * — no polling. All writes here are the ones a client is actually allowed
 * to make per firestore.rules in out-coached-backend: wager revisions,
 * joining a game, and (phase 1 only, until the settlement function exists)
 * the operator's play-state transitions.
 */
class GameRepository(
    private val db: FirebaseFirestore,
    private val functions: FirebaseFunctions,
    private val messaging: FirebaseMessaging,
) {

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
    }.withListenerRetry("observeGame($gameId)")

    fun observePlay(gameId: String, playId: String): Flow<Play?> = callbackFlow {
        val registration = playDoc(gameId, playId).addSnapshotListener { snapshot, error ->
            if (error != null) {
                close(error)
                return@addSnapshotListener
            }
            trySend(snapshot?.toObject(Play::class.java))
        }
        awaitClose { registration.remove() }
    }.withListenerRetry("observePlay($gameId, $playId)")

    fun observePlayer(gameId: String, uid: String): Flow<Player?> = callbackFlow {
        val registration = playerDoc(gameId, uid).addSnapshotListener { snapshot, error ->
            if (error != null) {
                close(error)
                return@addSnapshotListener
            }
            trySend(snapshot?.toObject(Player::class.java))
        }
        awaitClose { registration.remove() }
    }.withListenerRetry("observePlayer($gameId, $uid)")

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
    }.withListenerRetry("observeLeaderboard($gameId)")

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
        }.withListenerRetry("observeOwnWagerRevisions($gameId, $playId, $uid)")

    /** My ledger entry for a specific play, if settlement has reached it yet — for the result banner (DESIGN.md §7.1). */
    fun observeLedgerEntry(gameId: String, playId: String, uid: String): Flow<LedgerEntry?> = callbackFlow {
        val registration = gameDoc(gameId).collection("ledger").document("${playId}_$uid")
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    close(error)
                    return@addSnapshotListener
                }
                trySend(snapshot?.toObject(LedgerEntry::class.java))
            }
        awaitClose { registration.remove() }
    }.withListenerRetry("observeLedgerEntry($gameId, $playId, $uid)")

    /**
     * Joining a game creates the player's own doc, seeded at the game's
     * grubstake (rules-enforced), and subscribes to the game's FCM topic so
     * the "game is live" ping (DESIGN.md §5.1/§9 step 3) reaches this device.
     */
    suspend fun joinGame(gameId: String, uid: String, displayName: String, grubstake: Long) {
        val player = Player(displayName = displayName, balance = grubstake, stats = PlayerStats())
        playerDoc(gameId, uid).set(player).await()
        messaging.subscribeToTopic("game_$gameId").await()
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
    // Opening the next play and the settling/settled transition are owned by
    // the settlePlay/advanceAfterVoid Cloud Functions as of phase 2 — the
    // client no longer creates play documents (firestore.rules denies it).
    // SNAP/VOID/result-entry below remain direct client writes.

    suspend fun setPeriod(gameId: String, period: String) {
        gameDoc(gameId).update("period", period).await()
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

    /**
     * Reverses the most recent settled play (DESIGN.md §3/§7.2). Server-side
     * (undoLastSettlement Cloud Function) enforces operator-only and
     * latest-play-only; this is a thin wrapper, not where those checks live.
     */
    suspend fun undoLastSettlement(gameId: String, playId: String) {
        functions.getHttpsCallable("undoLastSettlement")
            .call(mapOf("gameId" to gameId, "playId" to playId))
            .await()
    }

    // ---- Crowd-run games (DESIGN.md §12) ------------------------------------
    // All crowd inputs are append-only, server-timestamped writes — the same
    // trust model as wagers. Burst detection, votes, quorum, and every state
    // transition live in the backend's crowdHandlers; nothing here decides
    // anything.

    /** §12.2 — game-level moment signal (kickoff, period markers, commercial mode). */
    suspend fun sendMomentSignal(gameId: String, uid: String, momentType: String) {
        val signal = hashMapOf(
            "playerUid" to uid,
            "momentType" to momentType,
            "signaledAt" to FieldValue.serverTimestamp(),
        )
        gameDoc(gameId).collection("momentSignals").add(signal).await()
    }

    /** §12.2/§12.3 — per-play report: SNAP press, or a type/result vote. */
    suspend fun sendReport(gameId: String, playId: String, uid: String, phase: String, value: String) {
        val report = hashMapOf(
            "playerUid" to uid,
            "phase" to phase,
            "value" to value,
            "reportedAt" to FieldValue.serverTimestamp(),
        )
        playDoc(gameId, playId).collection("reports").add(report).await()
    }

    /**
     * §12.9 — monitor console: every crowd-run game, for the cross-game list.
     * Capped at 25 — this is a human-scale console for one person on duty,
     * not a paginated admin table.
     */
    fun observeCrowdGames(): Flow<List<GameWithId>> = callbackFlow {
        val registration = db.collection("games")
            .whereIn("config.crowdMode", listOf("shadow", "live"))
            .limit(25)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    close(error)
                    return@addSnapshotListener
                }
                val games = snapshot?.documents.orEmpty().mapNotNull { doc ->
                    doc.toObject(Game::class.java)?.let { GameWithId(doc.id, it) }
                }
                trySend(games)
            }
        awaitClose { registration.remove() }
    }.withListenerRetry("observeCrowdGames()")

    /** §12.9 — monitor-only: cancel a pending end_game/start_ot grace hold. */
    suspend fun cancelHold(gameId: String) {
        functions.getHttpsCallable("cancelHold").call(mapOf("gameId" to gameId)).await()
    }

    /** §12.9 — monitor-only: void an open/locked play from the console. */
    suspend fun monitorVoidPlay(gameId: String, playId: String) {
        functions.getHttpsCallable("monitorVoidPlay")
            .call(mapOf("gameId" to gameId, "playId" to playId))
            .await()
    }

    /**
     * §7.2/§12.10 — operator console: force a moment (currently just
     * KICKOFF) immediately. Operator authority, not a crowd vote — bypasses
     * burst quorum the same way SNAP/result-entry are direct operator
     * actions rather than crowd-tallied ones.
     */
    suspend fun operatorForceMoment(gameId: String, momentType: String) {
        functions.getHttpsCallable("operatorForceMoment")
            .call(mapOf("gameId" to gameId, "momentType" to momentType))
            .await()
    }
}

data class GameWithId(val gameId: String, val game: Game)
