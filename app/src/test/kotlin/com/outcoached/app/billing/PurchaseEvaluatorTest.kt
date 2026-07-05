package com.outcoached.app.billing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PurchaseEvaluatorTest {

    private fun premium(state: PurchaseState, acked: Boolean, token: String = "tok") =
        PurchaseRecord(
            productIds = listOf(PurchaseEvaluator.PREMIUM_PRODUCT_ID),
            state = state,
            isAcknowledged = acked,
            token = token,
        )

    @Test
    fun `purchased and acknowledged grants premium with nothing to ack`() {
        val result = PurchaseEvaluator.evaluate(listOf(premium(PurchaseState.PURCHASED, acked = true)))
        assertTrue(result.isPremium)
        assertTrue(result.tokensNeedingAck.isEmpty())
    }

    @Test
    fun `purchased but unacknowledged grants premium and lists the token`() {
        val result = PurchaseEvaluator.evaluate(listOf(premium(PurchaseState.PURCHASED, acked = false, token = "t1")))
        assertTrue(result.isPremium)
        assertEquals(listOf("t1"), result.tokensNeedingAck)
    }

    @Test
    fun `pending grants nothing and is not acknowledged`() {
        val result = PurchaseEvaluator.evaluate(listOf(premium(PurchaseState.PENDING, acked = false)))
        assertFalse(result.isPremium)
        assertTrue(result.tokensNeedingAck.isEmpty())
    }

    @Test
    fun `other products do not grant premium but still get acknowledged`() {
        val other = PurchaseRecord(listOf("some_other_product"), PurchaseState.PURCHASED, isAcknowledged = false, token = "t2")
        val result = PurchaseEvaluator.evaluate(listOf(other))
        assertFalse(result.isPremium)
        assertEquals(listOf("t2"), result.tokensNeedingAck)
    }

    @Test
    fun `empty purchase list means not premium`() {
        // The refund case: an authoritative snapshot with no purchases revokes.
        val result = PurchaseEvaluator.evaluate(emptyList())
        assertFalse(result.isPremium)
        assertTrue(result.tokensNeedingAck.isEmpty())
    }
}
