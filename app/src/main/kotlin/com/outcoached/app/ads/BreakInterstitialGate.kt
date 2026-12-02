package com.outcoached.app.ads

import com.outcoached.app.data.model.CrowdPeriod
import com.outcoached.app.data.model.Game
import com.outcoached.app.data.model.GameStatus
import com.outcoached.app.data.model.PeriodMarker

/**
 * Decides when a period-marker change justifies a full-screen interstitial.
 * Pure by design (injected clock, no Android/ads imports) so the rules run
 * under the plain-JVM unit test setup.
 *
 * DESIGN.md §3: period markers are only written at natural breaks, so gating
 * on period transitions alone guarantees an interstitial can never interrupt
 * an OPEN or LOCKED play.
 */
class BreakInterstitialGate(
    private val minIntervalMillis: Long = 3 * 60_000L,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private var seenFirst = false
    private var lastPeriod: String? = null
    private var lastFiredAt: Long? = null

    /**
     * Feed every game-doc emission's break marker (see [breakMarkerFor]);
     * true means show an interstitial now. `null` means "game not loaded
     * yet" and is ignored entirely — it must not count as the first
     * observation, or a mid-break join would see null → "Half" as a
     * transition and fire immediately. The first *real* value never fires
     * (absorbs mid-break joins, process restarts, and rotation), re-emissions
     * of the same value never fire (Firestore listeners can repeat
     * themselves), and fires are rate-limited by [minIntervalMillis]
     * (operator fat-fingers).
     */
    fun onPeriodUpdate(period: String?): Boolean {
        if (period == null && !seenFirst) return false
        val isFirst = !seenFirst
        val changed = period != lastPeriod
        seenFirst = true
        lastPeriod = period
        if (isFirst || !changed || period !in BREAK_MARKERS) return false
        val now = clock()
        val last = lastFiredAt
        if (last != null && now - last < minIntervalMillis) return false
        lastFiredAt = now
        return true
    }

    companion object {
        // "OT" resumes play, so it is deliberately not a break.
        val BREAK_MARKERS = setOf(PeriodMarker.END_Q1, PeriodMarker.HALF, PeriodMarker.END_Q3, PeriodMarker.END_GAME)

        /**
         * The most recent break a game has passed, in the operator-marker
         * vocabulary [onPeriodUpdate] understands, or null if [game] isn't
         * loaded yet.
         *
         * Operator-run games write the markers into `period` verbatim.
         * Crowd-run games instead advance `period` straight from "Q1" to "Q4"
         * (DESIGN.md §12.2), and none of those values is a break marker, so
         * without this mapping crowd games never fired a period-break
         * interstitial. Each crowd period maps to the break that *started* it,
         * so the Q1→Q2 transition reads as a change to "End Q1", and a join
         * partway through Q2 is just the first observation, absorbed as usual.
         */
        fun breakMarkerFor(game: Game?): String? {
            if (game == null) return null
            if (!game.isCrowdRun) return game.period
            return when {
                game.status == GameStatus.FINAL -> PeriodMarker.END_GAME
                game.status == GameStatus.HALFTIME -> PeriodMarker.HALF
                game.period == CrowdPeriod.Q2 -> PeriodMarker.END_Q1
                game.period == CrowdPeriod.Q3 -> PeriodMarker.HALF
                game.period == CrowdPeriod.Q4 -> PeriodMarker.END_Q3
                game.period == CrowdPeriod.OT -> PeriodMarker.OT
                else -> "" // scheduled, or Q1: no break passed yet
            }
        }
    }
}
