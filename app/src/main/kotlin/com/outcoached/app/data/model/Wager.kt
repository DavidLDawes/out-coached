package com.outcoached.app.data.model

import com.google.firebase.Timestamp

/**
 * One revision in the append-only wagers subcollection
 * (games/{gameId}/plays/{playId}/wagers/{autoId}). Writing a new document is
 * how a player changes their pick — see CLAUDE.md rule #3. `placedAt` must
 * be `FieldValue.serverTimestamp()`; the security rules reject anything
 * else.
 */
data class WagerRevision(
    val playerUid: String = "",
    val typePick: String = PlayType.RUN,
    val bucketPick: String = "",
    val typeStake: Long = 0,
    val resultStake: Long = 0,
    val placedAt: Timestamp? = null,
)
