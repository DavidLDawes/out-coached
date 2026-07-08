package com.outcoached.app.crowd

import com.google.firebase.Timestamp
import com.outcoached.app.data.model.AdMode
import com.outcoached.app.data.model.CrowdMode
import com.outcoached.app.data.model.Game
import com.outcoached.app.data.model.GameConfig
import com.outcoached.app.data.model.GameStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CrowdMomentsTest {

    private fun game(
        status: String = GameStatus.LIVE,
        period: String = "Q1",
        crowdMode: String = CrowdMode.LIVE,
        adMode: String? = null,
        holdUntil: Timestamp? = null,
    ) = Game(
        status = status,
        period = period,
        config = GameConfig(crowdMode = crowdMode),
        adMode = adMode,
        endGameHoldUntil = holdUntil,
    )

    @Test
    fun `crowdMode off offers nothing`() {
        assertEquals(emptyList<CrowdMoments.MomentOption>(), CrowdMoments.availableMoments(game(crowdMode = CrowdMode.OFF)))
        assertNull(CrowdMoments.commercialToggle(game(crowdMode = CrowdMode.OFF)))
    }

    @Test
    fun `scheduled game offers only kickoff`() {
        val moments = CrowdMoments.availableMoments(game(status = GameStatus.SCHEDULED))
        assertEquals(listOf(CrowdMoments.KICKOFF), moments.map { it.momentType })
    }

    @Test
    fun `each quarter offers its own boundary marker`() {
        assertEquals(listOf(CrowdMoments.END_Q1), CrowdMoments.availableMoments(game(period = "Q1")).map { it.momentType })
        assertEquals(listOf(CrowdMoments.HALF), CrowdMoments.availableMoments(game(period = "Q2")).map { it.momentType })
        assertEquals(listOf(CrowdMoments.END_Q3), CrowdMoments.availableMoments(game(period = "Q3")).map { it.momentType })
    }

    @Test
    fun `Q4 and OT offer both overtime and end game`() {
        for (period in listOf("Q4", "OT")) {
            assertEquals(
                listOf(CrowdMoments.START_OT, CrowdMoments.END_GAME),
                CrowdMoments.availableMoments(game(period = period)).map { it.momentType },
            )
        }
    }

    @Test
    fun `a pending hold suppresses further boundary signals`() {
        val held = game(period = "Q4", holdUntil = Timestamp(1_000, 0))
        assertEquals(emptyList<CrowdMoments.MomentOption>(), CrowdMoments.availableMoments(held))
    }

    @Test
    fun `halftime offers no boundary marker - the next snap resumes play`() {
        assertEquals(
            emptyList<CrowdMoments.MomentOption>(),
            CrowdMoments.availableMoments(game(status = GameStatus.HALFTIME, period = "Q3")),
        )
    }

    @Test
    fun `commercial toggle flips with adMode`() {
        assertEquals(CrowdMoments.COMMERCIAL_ENTER, CrowdMoments.commercialToggle(game())?.momentType)
        assertEquals(
            CrowdMoments.COMMERCIAL_EXIT,
            CrowdMoments.commercialToggle(game(adMode = AdMode.COMMERCIAL))?.momentType,
        )
    }

    @Test
    fun `commercial exit stays available even at halftime so nobody is stuck in ad mode`() {
        assertEquals(
            CrowdMoments.COMMERCIAL_EXIT,
            CrowdMoments.commercialToggle(game(status = GameStatus.HALFTIME, adMode = AdMode.COMMERCIAL))?.momentType,
        )
    }

    @Test
    fun `final game offers nothing`() {
        assertEquals(emptyList<CrowdMoments.MomentOption>(), CrowdMoments.availableMoments(game(status = GameStatus.FINAL)))
        assertNull(CrowdMoments.commercialToggle(game(status = GameStatus.FINAL)))
    }
}
