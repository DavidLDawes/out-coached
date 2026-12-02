package com.outcoached.app.ads

import com.outcoached.app.data.model.AdMode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CommercialBreakSessionTest {

    @Test
    fun `the first observed mode is absorbed, even commercial`() {
        val session = CommercialBreakSession()
        assertFalse(session.onAdModeUpdate(AdMode.COMMERCIAL)) // joined during a break
    }

    @Test
    fun `null means not loaded and doesn't count as the first observation`() {
        val session = CommercialBreakSession()
        assertFalse(session.onAdModeUpdate(null))
        assertFalse(session.onAdModeUpdate(AdMode.GAME))
        assertTrue(session.onAdModeUpdate(AdMode.COMMERCIAL))
    }

    @Test
    fun `game to commercial opens a session, and repeats of commercial don't re-fire`() {
        val session = CommercialBreakSession()
        session.onAdModeUpdate(AdMode.GAME)
        assertTrue(session.onAdModeUpdate(AdMode.COMMERCIAL))
        assertFalse(session.onAdModeUpdate(AdMode.COMMERCIAL))
    }

    @Test
    fun `one chained ad follows a shown and dismissed opener, then the cap holds`() {
        val session = CommercialBreakSession(maxChained = 1)
        session.onAdModeUpdate(AdMode.GAME)
        session.onAdModeUpdate(AdMode.COMMERCIAL)
        session.onShown()
        assertFalse("not while the opener is still on screen", session.shouldChain(adReady = true, recentlyInteracted = false))
        session.onDone()
        assertFalse("not without a loaded ad", session.shouldChain(adReady = false, recentlyInteracted = false))
        assertTrue(session.shouldChain(adReady = true, recentlyInteracted = false))
        session.onShown()
        session.onDone()
        assertFalse("cap reached", session.shouldChain(adReady = true, recentlyInteracted = false))
    }

    @Test
    fun `no chaining when the opener wasn't shown, the player is mid-wager, or the break ended`() {
        val notShown = CommercialBreakSession()
        notShown.onAdModeUpdate(AdMode.GAME)
        notShown.onAdModeUpdate(AdMode.COMMERCIAL)
        assertFalse(notShown.shouldChain(adReady = true, recentlyInteracted = false))

        val midWager = CommercialBreakSession()
        midWager.onAdModeUpdate(AdMode.GAME)
        midWager.onAdModeUpdate(AdMode.COMMERCIAL)
        midWager.onShown()
        midWager.onDone()
        assertFalse(midWager.shouldChain(adReady = true, recentlyInteracted = true))

        val ended = CommercialBreakSession()
        ended.onAdModeUpdate(AdMode.GAME)
        ended.onAdModeUpdate(AdMode.COMMERCIAL)
        ended.onShown()
        ended.onDone()
        ended.onAdModeUpdate(AdMode.GAME)
        assertFalse(ended.shouldChain(adReady = true, recentlyInteracted = false))
    }

    @Test
    fun `each new break gets its own opener and chain allowance`() {
        val session = CommercialBreakSession(maxChained = 1)
        session.onAdModeUpdate(AdMode.GAME)
        repeat(2) {
            assertTrue(session.onAdModeUpdate(AdMode.COMMERCIAL))
            session.onShown()
            session.onDone()
            assertTrue(session.shouldChain(adReady = true, recentlyInteracted = false))
            session.onShown()
            session.onDone()
            assertFalse(session.onAdModeUpdate(AdMode.GAME))
        }
    }
}
