package com.outcoached.app.crowd

import com.outcoached.app.data.model.AdMode
import com.outcoached.app.data.model.Game
import com.outcoached.app.data.model.GameStatus

/**
 * DESIGN.md §12.2 — which game-level moment signals are currently valid.
 * Pure by design (no Android/Firebase imports) so the gating runs under the
 * plain-JVM unit test setup. Mirrors the backend's `momentApplies` and the
 * firestore.rules state gates exactly — a stale client's tap is rejected
 * server-side anyway; this just keeps the UI from offering it.
 */
object CrowdMoments {

    const val KICKOFF = "kickoff"
    const val END_Q1 = "end_q1"
    const val HALF = "half"
    const val END_Q3 = "end_q3"
    const val START_OT = "start_ot"
    const val END_GAME = "end_game"
    const val COMMERCIAL_ENTER = "commercial_enter"
    const val COMMERCIAL_EXIT = "commercial_exit"

    data class MomentOption(val momentType: String, val label: String)

    /**
     * The period/game-boundary buttons valid right now, in display order.
     * Commercial enter/exit is handled separately ([commercialToggle]) since
     * it's a mode toggle, not a boundary.
     */
    fun availableMoments(game: Game): List<MomentOption> {
        if (!game.isCrowdRun) return emptyList()
        // A pending §12.9 hold means an irreversible marker is already in its
        // grace period — don't offer more boundary signals until it resolves.
        if (game.endGameHoldUntil != null) return emptyList()
        return when {
            game.status == GameStatus.SCHEDULED -> listOf(MomentOption(KICKOFF, "KICKOFF"))
            game.status == GameStatus.LIVE && game.period == "Q1" -> listOf(MomentOption(END_Q1, "END Q1"))
            game.status == GameStatus.LIVE && game.period == "Q2" -> listOf(MomentOption(HALF, "HALFTIME"))
            game.status == GameStatus.LIVE && game.period == "Q3" -> listOf(MomentOption(END_Q3, "END Q3"))
            game.status == GameStatus.LIVE && (game.period == "Q4" || game.period == "OT") ->
                listOf(MomentOption(START_OT, "OVERTIME"), MomentOption(END_GAME, "END GAME"))
            else -> emptyList()
        }
    }

    /** The Commercial/Game toggle currently offered, or null when not applicable (§12.8). */
    fun commercialToggle(game: Game): MomentOption? {
        if (!game.isCrowdRun) return null
        return when {
            game.status == GameStatus.LIVE && game.adMode != AdMode.COMMERCIAL ->
                MomentOption(COMMERCIAL_ENTER, "COMMERCIAL")
            game.adMode == AdMode.COMMERCIAL -> MomentOption(COMMERCIAL_EXIT, "GAME'S BACK ON")
            else -> null
        }
    }
}
