package com.outcoached.app.ads

/**
 * DESIGN.md §12.8's fairness mitigation: a crowd-forced switch to commercial
 * mode must not hide the live game from someone who's plausibly mid-decision
 * on a wager. The player screen records wager-UI interactions here; the
 * forced interstitial path checks recency before showing. The *personal*
 * Commercial button is never gated by this — tapping it is the interaction.
 */
object WagerActivityTracker {
    @Volatile
    var lastInteractionMillis: Long = 0L
        private set

    fun recordInteraction(nowMillis: Long = System.currentTimeMillis()) {
        lastInteractionMillis = nowMillis
    }

    fun interactedWithin(windowMillis: Long, nowMillis: Long = System.currentTimeMillis()): Boolean {
        return nowMillis - lastInteractionMillis < windowMillis
    }

    /** Test hook — resets the shared state between unit tests. */
    fun reset() {
        lastInteractionMillis = 0L
    }
}
