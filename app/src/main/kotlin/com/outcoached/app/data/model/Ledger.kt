package com.outcoached.app.data.model

import com.google.firebase.Timestamp

object LedgerReason {
    const val SETTLEMENT = "settlement"
    const val REFUND = "refund"
    const val UNDO = "undo"
    const val TOPUP = "topup"
}

/** Mirrors the backend's LedgerEntry (DESIGN.md §6) — append-only, function-only writes. */
data class LedgerEntry(
    val delta: Long = 0,
    val balanceAfter: Long = 0,
    val reason: String = LedgerReason.SETTLEMENT,
    val playerUid: String = "",
    val playId: String = "",
    val createdAt: Timestamp? = null,
)
