package com.outcoached.app.ads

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
     * Feed every game-doc emission's period value; true means show an
     * interstitial now. The first observed value never fires (absorbs
     * mid-break joins, process restarts, and rotation), re-emissions of the
     * same value never fire (Firestore listeners can repeat themselves), and
     * fires are rate-limited by [minIntervalMillis] (operator fat-fingers).
     */
    fun onPeriodUpdate(period: String?): Boolean {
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
        // Must match OperatorScreen's period-marker buttons verbatim.
        // "OT" resumes play, so it is deliberately not a break.
        val BREAK_MARKERS = setOf("End Q1", "Half", "End Q3", "End Game")
    }
}
