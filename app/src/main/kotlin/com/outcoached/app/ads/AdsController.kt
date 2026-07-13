package com.outcoached.app.ads

import android.app.Activity
import android.content.Context
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AgeRestrictedTreatment
import com.google.android.gms.ads.FullScreenContentCallback
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.MobileAds
import com.google.android.gms.ads.RequestConfiguration
import com.google.android.gms.ads.interstitial.InterstitialAd
import com.google.android.gms.ads.interstitial.InterstitialAdLoadCallback
import com.outcoached.app.AppContainer
import com.outcoached.app.R
import com.outcoached.app.util.Obs

private const val TAG = "AdsController"

/**
 * All AdMob traffic funnels through here so the premium check lives in one
 * place: every entry point no-ops when the remove-ads upgrade is owned.
 */
object AdsController {
    // Every call site (GameHomeScreen's LaunchedEffects, ad SDK callbacks) is
    // main-thread today, so this isn't a full concurrency fix — but @Volatile
    // guarantees a write on one thread is visible to a read on another if
    // that assumption is ever wrong, at negligible cost.
    @Volatile private var initialized = false
    @Volatile private var interstitial: InterstitialAd? = null
    @Volatile private var loading = false

    private val isPremium get() = AppContainer.premiumRepository.isPremium.value

    fun initialize(context: Context) {
        if (initialized || isPremium) return
        initialized = true
        // 13+ audience with betting mechanics: general audience (no child
        // treatment requested), but keep ad content rated Teen or below.
        MobileAds.setRequestConfiguration(
            RequestConfiguration.Builder()
                .setAgeRestrictedTreatment(AgeRestrictedTreatment.UNSPECIFIED)
                .setMaxAdContentRating(RequestConfiguration.MAX_AD_CONTENT_RATING_T)
                .build(),
        )
        MobileAds.initialize(context.applicationContext)
    }

    fun preloadInterstitial(context: Context) {
        if (isPremium || !ConsentManager.canRequestAds.value || loading || interstitial != null) return
        // Covers entitlement flipping premium→free after a refund, where the
        // premium-skipped Application.onCreate init never ran.
        initialize(context)
        loading = true
        InterstitialAd.load(
            context.applicationContext,
            context.getString(R.string.admob_interstitial_unit_id),
            AdRequest.Builder().build(),
            object : InterstitialAdLoadCallback() {
                override fun onAdLoaded(ad: InterstitialAd) {
                    loading = false
                    interstitial = ad
                }

                override fun onAdFailedToLoad(error: LoadAdError) {
                    loading = false
                    // No-fill is routine (especially in low-traffic/dev
                    // conditions), so this is a breadcrumb, not
                    // recordException — but it's now visible in Crashlytics
                    // logs instead of only logcat.
                    Obs.warn(TAG, "Interstitial load failed: ${error.message} (code ${error.code})")
                }
            },
        )
    }

    /**
     * Shows the preloaded interstitial if one is ready; otherwise skips this
     * break entirely and kicks a preload so the next break has one. Never
     * blocks waiting for a load — a late interstitial would collide with
     * play resuming, which is worse than showing nothing.
     */
    fun showInterstitialIfReady(activity: Activity) {
        if (isPremium) return
        val ad = interstitial
        if (ad == null) {
            preloadInterstitial(activity)
            return
        }
        interstitial = null
        ad.fullScreenContentCallback = object : FullScreenContentCallback() {
            override fun onAdDismissedFullScreenContent() {
                preloadInterstitial(activity)
            }
        }
        ad.show(activity)
    }
}
