package com.outcoached.app.ads

import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WagerActivityTrackerTest {

    @After
    fun tearDown() {
        WagerActivityTracker.reset()
    }

    @Test
    fun `interactedWithin is false before any interaction is recorded`() {
        assertFalse(WagerActivityTracker.interactedWithin(windowMillis = 10_000, nowMillis = 10_000))
    }

    @Test
    fun `interactedWithin is true just inside the window`() {
        WagerActivityTracker.recordInteraction(nowMillis = 1_000)
        assertTrue(WagerActivityTracker.interactedWithin(windowMillis = 10_000, nowMillis = 10_999))
    }

    @Test
    fun `interactedWithin is false once the window has elapsed`() {
        WagerActivityTracker.recordInteraction(nowMillis = 1_000)
        assertFalse(WagerActivityTracker.interactedWithin(windowMillis = 10_000, nowMillis = 11_000))
    }
}
