package com.outcoached.app.billing

import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import com.outcoached.app.util.Obs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

private const val TAG = "PremiumRepository"
private const val PREFS_NAME = "premium"
private const val KEY_PREMIUM_OWNED = "premium_owned"

/**
 * Owns the "has the user bought the remove-ads upgrade?" question.
 *
 * Entitlement is tied to the Google Play account (not the app's Firebase
 * identity), so it survives reinstalls and follows the user to new devices
 * via the queryPurchasesAsync refresh on every connect. A SharedPreferences
 * cache seeds [isPremium] at cold start so ad gating works instantly and
 * offline. Client-side only by design: stakes are cosmetic in a credits-only
 * game, so server-side purchase verification isn't worth its ops cost yet.
 */
class PremiumRepository {
    private val _isPremium = MutableStateFlow(false)
    val isPremium: StateFlow<Boolean> = _isPremium

    private var prefs: SharedPreferences? = null
    private var billingClient: BillingClient? = null
    private var reconnectDelayMs = 1_000L

    private val purchasesUpdatedListener = PurchasesUpdatedListener { result, purchases ->
        if (result.responseCode == BillingClient.BillingResponseCode.OK && purchases != null) {
            applyPurchases(purchases)
        }
        // USER_CANCELED and errors leave entitlement unchanged; nothing to do.
    }

    /** Call once from Application.onCreate. */
    fun connect(context: Context) {
        if (billingClient != null) return
        prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        _isPremium.value = prefs?.getBoolean(KEY_PREMIUM_OWNED, false) ?: false
        val client = BillingClient.newBuilder(context.applicationContext)
            .setListener(purchasesUpdatedListener)
            .enablePendingPurchases(
                PendingPurchasesParams.newBuilder().enableOneTimeProducts().build(),
            )
            .build()
        billingClient = client
        startConnection(client)
    }

    private fun startConnection(client: BillingClient) {
        client.startConnection(object : BillingClientStateListener {
            override fun onBillingSetupFinished(result: BillingResult) {
                if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                    reconnectDelayMs = 1_000L
                    refreshPurchases(client)
                } else {
                    Obs.warn(TAG, "Billing setup failed: ${result.debugMessage} (code ${result.responseCode})")
                }
            }

            override fun onBillingServiceDisconnected() {
                // Play services hiccup; retry with capped exponential backoff.
                val delay = reconnectDelayMs
                reconnectDelayMs = (reconnectDelayMs * 2).coerceAtMost(60_000L)
                Handler(Looper.getMainLooper()).postDelayed({ startConnection(client) }, delay)
            }
        })
    }

    /**
     * Re-queries owned purchases. Call it on app resume to pick up refunds,
     * and purchases or pending payments completed outside the app, without
     * waiting for a reconnect.
     */
    fun refresh() {
        val client = billingClient ?: return
        if (client.isReady) refreshPurchases(client)
    }

    private fun refreshPurchases(client: BillingClient) {
        val params = QueryPurchasesParams.newBuilder()
            .setProductType(BillingClient.ProductType.INAPP)
            .build()
        client.queryPurchasesAsync(params) { result, purchases ->
            if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                applyPurchases(purchases, authoritative = true)
            }
        }
    }

    /**
     * A purchase-flow update can only add entitlement; only the full
     * queryPurchasesAsync snapshot ([authoritative]) may take it away
     * (the refund case).
     */
    private fun applyPurchases(purchases: List<Purchase>, authoritative: Boolean = false) {
        val entitlement = PurchaseEvaluator.evaluate(purchases.map { it.toRecord() })
        entitlement.tokensNeedingAck.forEach { token ->
            billingClient?.acknowledgePurchase(
                AcknowledgePurchaseParams.newBuilder().setPurchaseToken(token).build(),
            ) { ackResult ->
                if (ackResult.responseCode != BillingClient.BillingResponseCode.OK) {
                    Obs.warn(TAG, "Acknowledge failed: ${ackResult.debugMessage} (code ${ackResult.responseCode})")
                }
            }
        }
        if (entitlement.isPremium || authoritative) {
            // The money path had zero logging before this — a grant or a
            // refund-driven revocation should both be visible, not silent.
            if (entitlement.isPremium != _isPremium.value) {
                Obs.info(TAG, if (entitlement.isPremium) "Premium entitlement granted" else "Premium entitlement revoked")
            }
            _isPremium.value = entitlement.isPremium
            prefs?.edit()?.putBoolean(KEY_PREMIUM_OWNED, entitlement.isPremium)?.apply()
        }
    }

    /** Launches the Play purchase sheet; the result lands in [purchasesUpdatedListener]. */
    fun launchPurchase(activity: Activity) {
        val client = billingClient
        if (client == null || !client.isReady) {
            Obs.warn(TAG, "Purchase requested while billing isn't connected")
            showPurchaseUnavailable(activity)
            // Setup failures (unlike disconnects) aren't retried automatically.
            if (client?.connectionState == BillingClient.ConnectionState.DISCONNECTED) startConnection(client)
            return
        }
        val product = QueryProductDetailsParams.Product.newBuilder()
            .setProductId(PurchaseEvaluator.PREMIUM_PRODUCT_ID)
            .setProductType(BillingClient.ProductType.INAPP)
            .build()
        val params = QueryProductDetailsParams.newBuilder()
            .setProductList(listOf(product))
            .build()
        client.queryProductDetailsAsync(params) { result, detailsResult ->
            val details = detailsResult.productDetailsList.firstOrNull()
            if (result.responseCode != BillingClient.BillingResponseCode.OK || details == null) {
                Obs.warn(TAG, "Product details unavailable: ${result.debugMessage} (code ${result.responseCode})")
                showPurchaseUnavailable(activity)
                return@queryProductDetailsAsync
            }
            val flowParams = BillingFlowParams.newBuilder()
                .setProductDetailsParamsList(
                    listOf(
                        BillingFlowParams.ProductDetailsParams.newBuilder()
                            .setProductDetails(details)
                            .build(),
                    ),
                )
                .build()
            client.launchBillingFlow(activity, flowParams)
        }
    }

    /** The "Remove ads" tap used to do nothing visible on failure; say so instead. */
    private fun showPurchaseUnavailable(activity: Activity) {
        activity.runOnUiThread {
            Toast.makeText(activity, "Purchases aren't available right now. Please try again later.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun Purchase.toRecord() = PurchaseRecord(
        productIds = products,
        state = when (purchaseState) {
            Purchase.PurchaseState.PURCHASED -> PurchaseState.PURCHASED
            Purchase.PurchaseState.PENDING -> PurchaseState.PENDING
            else -> PurchaseState.OTHER
        },
        isAcknowledged = isAcknowledged,
        token = purchaseToken,
    )
}
