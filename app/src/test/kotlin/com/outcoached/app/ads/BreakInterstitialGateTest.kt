package com.outcoached.app.ads

import com.outcoached.app.data.model.Game
import com.outcoached.app.data.model.GameConfig
import com.outcoached.app.data.model.GameStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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

    @Test
    fun `a not-yet-loaded null before the first real value doesn't consume the first-observation guard`() {
        // GameHomeScreen's game state starts null. Before the fix, null was
        // treated as the first value, so a mid-break join saw null to "Half"
        // as a transition and fired immediately.
        val g = gate()
        assertFalse(g.onPeriodUpdate(null))
        assertFalse(g.onPeriodUpdate("Half"))
        assertTrue(g.onPeriodUpdate("End Q3"))
    }

    // ---- breakMarkerFor: crowd-run period vocabulary -----------------------

    private fun crowd(status: String, period: String) =
        Game(status = status, period = period, config = GameConfig(crowdMode = "live"))

    @Test
    fun `operator-run games pass their period marker through verbatim`() {
        assertEquals("Half", BreakInterstitialGate.breakMarkerFor(Game(status = GameStatus.LIVE, period = "Half")))
        assertNull(BreakInterstitialGate.breakMarkerFor(null))
    }

    @Test
    fun `crowd-run periods map onto the break they started from`() {
        assertEquals("", BreakInterstitialGate.breakMarkerFor(crowd(GameStatus.SCHEDULED, "")))
        assertEquals("", BreakInterstitialGate.breakMarkerFor(crowd(GameStatus.LIVE, "Q1")))
        assertEquals("End Q1", BreakInterstitialGate.breakMarkerFor(crowd(GameStatus.LIVE, "Q2")))
        assertEquals("Half", BreakInterstitialGate.breakMarkerFor(crowd(GameStatus.HALFTIME, "Q3")))
        assertEquals("Half", BreakInterstitialGate.breakMarkerFor(crowd(GameStatus.LIVE, "Q3")))
        assertEquals("End Q3", BreakInterstitialGate.breakMarkerFor(crowd(GameStatus.LIVE, "Q4")))
        assertEquals("OT", BreakInterstitialGate.breakMarkerFor(crowd(GameStatus.LIVE, "OT")))
        assertEquals("End Game", BreakInterstitialGate.breakMarkerFor(crowd(GameStatus.FINAL, "Q4")))
    }

    @Test
    fun `a full crowd-run game fires at each of the four breaks`() {
        // The backend's actual sequence (crowdHandlers.ts): Q1 to Q2, then
        // halftime with period Q3, then live Q3, Q4, final.
        val g = gate(minIntervalMillis = 60_000L)
        val sequence = listOf(
            crowd(GameStatus.SCHEDULED, ""),
            crowd(GameStatus.LIVE, "Q1"),
            crowd(GameStatus.LIVE, "Q2"),
            crowd(GameStatus.HALFTIME, "Q3"),
            crowd(GameStatus.LIVE, "Q3"),
            crowd(GameStatus.LIVE, "Q4"),
            crowd(GameStatus.FINAL, "Q4"),
        )
        var fires = 0
        sequence.forEach { game ->
            now += 10 * 60_000L
            if (g.onPeriodUpdate(BreakInterstitialGate.breakMarkerFor(game))) fires++
        }
        assertEquals(4, fires)
    }
}
