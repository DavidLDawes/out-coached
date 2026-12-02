package com.outcoached.app.ads

import com.outcoached.app.data.model.AdMode

/**
 * DESIGN.md §12.8: interstitials during a crowd-confirmed commercial break.
 * Pure (no Android/ads imports), so the rules run under plain-JVM tests.
 *
 * - The flip to commercial mode opens a session and asks for one
 *   interstitial. The caller skips it for anyone who just touched the wager
 *   UI (WagerActivityTracker).
 * - Within that session, up to [maxChained] more preloaded interstitials can
 *   follow, each one only after the previous was actually shown and
 *   dismissed, and only while the game is still in commercial mode. The
 *   design says "start with 1, consider up to 2–3". This is not the
 *   period-break 3-minute rate limit, which spaces *separate* breaks.
 * - A session whose opening ad wasn't shown (none ready, or the player was
 *   mid-wager) never chains. A late first ad is what this avoids.
 * - The first observed mode is absorbed (a join during a commercial
 *   doesn't fire), the same way BreakInterstitialGate absorbs mid-break joins.
 */
class CommercialBreakSession(private val maxChained: Int = 1) {
    private var lastMode: String? = null
    private var active = false
    private var shown = 0
    private var showing = false

    /**
     * Feed every game emission's ad mode: null while the game isn't loaded,
     * otherwise the mode with an absent field normalized to [AdMode.GAME].
     * Returns true when the opening interstitial should be attempted.
     */
    fun onAdModeUpdate(mode: String?): Boolean {
        if (mode == null) return false
        val previous = lastMode
        lastMode = mode
        if (mode != AdMode.COMMERCIAL) {
            active = false
            shown = 0
            return false
        }
        if (previous == null || previous == AdMode.COMMERCIAL) return false
        active = true
        shown = 0
        return true
    }

    /** The caller just showed an interstitial for this session. */
    fun onShown() {
        if (!active) return
        shown++
        showing = true
    }

    /** That interstitial was dismissed (or failed to show). */
    fun onDone() {
        showing = false
    }

    /**
     * Whether to show a chained interstitial right now. If this returns
     * true and the ad shows, call [onShown].
     */
    fun shouldChain(adReady: Boolean, recentlyInteracted: Boolean): Boolean =
        active && !showing && shown in 1..maxChained && adReady && !recentlyInteracted
}
