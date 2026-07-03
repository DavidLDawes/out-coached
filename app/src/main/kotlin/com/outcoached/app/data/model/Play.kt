package com.outcoached.app.data.model

import com.google.firebase.Timestamp

object PlayState {
    const val OPEN = "open"
    const val LOCKED = "locked"
    const val SETTLING = "settling"
    const val SETTLED = "settled"
    const val VOIDED = "voided"
}

object PlayType {
    const val RUN = "run"
    const val PASS = "pass"
}

data class PlayResult(
    val type: String = PlayType.RUN,
    val bucket: String = "",
)

data class PlaySettlement(
    val typePool: Long = 0,
    val resultPool: Long = 0,
    val typeWinners: Int = 0,
    val resultWinners: Int = 0,
    val settledAt: Timestamp? = null,
    val reversedBy: String? = null,
)

data class Play(
    val state: String = PlayState.OPEN,
    val openedAt: Timestamp? = null,
    val snapAt: Timestamp? = null,
    val cutoffAt: Timestamp? = null,
    val result: PlayResult? = null,
    val settlement: PlaySettlement? = null,
) {
    /**
     * Client-side "safe indicator" cosmetics only (DESIGN.md §2.2) — the
     * server's cutoffAt is the actual ruling. Never use this to decide
     * whether to accept/reject a write; the security rules and settlement
     * function are the only authority on that.
     */
    fun isPastLockWindow(placedAtMillis: Long, lockWindowSeconds: Int, nowMillis: Long): Boolean {
        return nowMillis - placedAtMillis > lockWindowSeconds * 1000L
    }
}
