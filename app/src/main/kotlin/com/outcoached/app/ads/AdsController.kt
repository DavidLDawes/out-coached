package com.outcoached.app.ads

import android.app.Activity
import android.content.Context
import android.os.SystemClock
import com.google.android.gms.ads.AdError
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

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
        set(value) {
            field = value
            _interstitialReady.value = value != null
        }
    @Volatile private var interstitialLoadedAt = 0L
    @Volatile private var loading = false

    /**
     * AdMob interstitials expire about an hour after loading, and the gaps
     * between breaks (kickoff to End Q1, End Q1 to Half) can come close to
     * that. Reload a little before expiry instead of showing a stale ad,
     * which would fail.
     */
    private const val INTERSTITIAL_MAX_AGE_MILLIS = 55 * 60_000L

    private val _interstitialReady = MutableStateFlow(false)

    /** Whether a preloaded interstitial is waiting; drives chained ads within a commercial break (§12.8). */
    val interstitialReady: StateFlow<Boolean> = _interstitialReady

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
        if (interstitial != null && isExpired()) {
            Obs.info(TAG, "Dropping an expired preloaded interstitial")
            interstitial = null
        }
        if (isPremium || !ConsentManager.canRequestAds.value || loading || interstitial != null) return
        // Covers entitlement flipping premium→free after a refund: MainActivity
        // skips init for users who were premium at launch.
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
                    interstitialLoadedAt = SystemClock.elapsedRealtime()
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

    private fun isExpired() = SystemClock.elapsedRealtime() - interstitialLoadedAt > INTERSTITIAL_MAX_AGE_MILLIS

    /**
     * Shows the preloaded interstitial if one is ready; otherwise skips this
     * break entirely and kicks a preload so the next break has one. Never
     * blocks waiting for a load: a late interstitial would collide with play
     * resuming, which is worse than showing nothing.
     *
     * @param onDone called once the ad is dismissed or fails to show (only
     *   if this returned true).
     * @return whether an ad was actually shown.
     */
    fun showInterstitialIfReady(activity: Activity, onDone: () -> Unit = {}): Boolean {
        if (isPremium) return false
        val ad = interstitial?.takeUnless { isExpired() }
        if (ad == null) {
            interstitial = null
            preloadInterstitial(activity)
            return false
        }
        interstitial = null
        val appContext = activity.applicationContext
        ad.fullScreenContentCallback = object : FullScreenContentCallback() {
            override fun onAdDismissedFullScreenContent() {
                onDone()
                preloadInterstitial(appContext)
            }

            override fun onAdFailedToShowFullScreenContent(error: AdError) {
                Obs.warn(TAG, "Interstitial failed to show: ${error.message} (code ${error.code})")
                onDone()
                preloadInterstitial(appContext)
            }
        }
        ad.show(activity)
        return true
    }
}
