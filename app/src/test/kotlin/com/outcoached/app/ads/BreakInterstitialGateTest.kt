package com.outcoached.app.ads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BreakInterstitialGateTest {

    private var now = 0L
    private fun gate(minIntervalMillis: Long = 0L) =
        BreakInterstitialGate(minIntervalMillis) { now }

    @Test
    fun `first observed value never fires, even a break marker`() {
        // Joining mid-break (or process restart / rotation) must not show an ad.
        assertFalse(gate().onPeriodUpdate("Half"))
    }

    @Test
    fun `fires on transition to a break marker`() {
        val g = gate()
        assertFalse(g.onPeriodUpdate(""))
        assertTrue(g.onPeriodUpdate("End Q1"))
    }

    @Test
    fun `re-emission of the same marker does not re-fire`() {
        val g = gate()
        g.onPeriodUpdate("")
        assertTrue(g.onPeriodUpdate("End Q1"))
        assertFalse(g.onPeriodUpdate("End Q1"))
    }

    @Test
    fun `OT, null, and empty transitions never fire`() {
        val g = gate()
        g.onPeriodUpdate("")
        assertFalse(g.onPeriodUpdate("OT"))
        assertFalse(g.onPeriodUpdate(null))
        assertFalse(g.onPeriodUpdate(""))
    }

    @Test
    fun `break after OT still fires`() {
        val g = gate()
        g.onPeriodUpdate("")
        assertTrue(g.onPeriodUpdate("End Q1"))
        assertFalse(g.onPeriodUpdate("OT"))
        assertTrue(g.onPeriodUpdate("End Game"))
    }

    @Test
    fun `frequency cap blocks a second fire inside the interval`() {
        val g = gate(minIntervalMillis = 1_000L)
        g.onPeriodUpdate("")
        now = 0L
        assertTrue(g.onPeriodUpdate("End Q1"))
        now = 500L
        assertFalse(g.onPeriodUpdate("Half")) // operator fat-finger
        now = 2_000L
        assertTrue(g.onPeriodUpdate("End Q3"))
    }

    @Test
    fun `full game sequence fires exactly at the four break markers`() {
        val g = gate(minIntervalMillis = 60_000L)
        val sequence = listOf("", "End Q1", "Half", "End Q3", "OT", "End Game")
        var fires = 0
        sequence.forEach { period ->
            now += 10 * 60_000L // ten minutes between markers
            if (g.onPeriodUpdate(period)) fires++
        }
        assertEquals(4, fires)
    }
}
