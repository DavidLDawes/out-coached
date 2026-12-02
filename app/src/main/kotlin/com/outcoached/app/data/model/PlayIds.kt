package com.outcoached.app.data.model

/**
 * Play IDs are zero-padded sequence numbers ("0001", "0002", …) minted by
 * the backend's settlePlay/advanceAfterVoid. Settlement advances
 * `currentPlayId` immediately, so "the last settled play" — the only one
 * UNDO may target (DESIGN.md §3) — is always the current play's
 * predecessor. Shared by the operator and monitor consoles.
 */
object PlayIds {
    /** The play before [playId], or null for the first play or a non-numeric ID. */
    fun previous(playId: String): String? {
        val prev = playId.toIntOrNull()?.minus(1) ?: return null
        if (prev < 1) return null
        return prev.toString().padStart(playId.length, '0')
    }
}

/**
 * The operator console's period-marker buttons (DESIGN.md §7.2), written
 * verbatim into `games/{gameId}.period` for operator-run games. Crowd-run
 * games use a different vocabulary ("Q1".."Q4", "OT" — DESIGN.md §12.2);
 * see BreakInterstitialGate.breakMarkerFor for how the two are reconciled.
 */
object PeriodMarker {
    const val END_Q1 = "End Q1"
    const val HALF = "Half"
    const val END_Q3 = "End Q3"
    const val END_GAME = "End Game"
    const val OT = "OT"

    /** Display order of the operator's period bar. */
    val OPERATOR_BUTTONS = listOf(END_Q1, HALF, END_Q3, END_GAME, OT)
}

/** Crowd-run games' `period` values, advanced by the backend's moment handlers (DESIGN.md §12.2). */
object CrowdPeriod {
    const val Q1 = "Q1"
    const val Q2 = "Q2"
    const val Q3 = "Q3"
    const val Q4 = "Q4"
    const val OT = "OT"
}
