package com.outcoached.app.billing

/** A Play Billing purchase distilled to what entitlement evaluation needs. */
data class PurchaseRecord(
    val productIds: List<String>,
    val state: PurchaseState,
    val isAcknowledged: Boolean,
    val token: String,
)

enum class PurchaseState { PURCHASED, PENDING, OTHER }

data class Entitlement(
    val isPremium: Boolean,
    val tokensNeedingAck: List<String>,
)

/**
 * Pure mapping from a purchase list to entitlement, kept free of billing SDK
 * types so the rules are unit-testable. PENDING grants nothing (Play may
 * still decline the payment); unacknowledged PURCHASED purchases must be
 * acknowledged within three days or Play refunds them automatically.
 */
object PurchaseEvaluator {
    const val PREMIUM_PRODUCT_ID = "premium_upgrade"

    fun evaluate(purchases: List<PurchaseRecord>): Entitlement {
        val purchased = purchases.filter { it.state == PurchaseState.PURCHASED }
        return Entitlement(
            isPremium = purchased.any { PREMIUM_PRODUCT_ID in it.productIds },
            tokensNeedingAck = purchased.filterNot { it.isAcknowledged }.map { it.token },
        )
    }
}
