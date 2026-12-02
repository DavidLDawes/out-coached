package com.outcoached.app.ads

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView
import com.outcoached.app.AppContainer
import com.outcoached.app.R

/**
 * Anchored adaptive banner with a "Remove ads" upgrade affordance — the
 * upgrade button lives exactly where the ads are, visible iff ads are.
 * Emits nothing for premium users, so it recomposes away (no layout gap)
 * the moment a purchase completes.
 */
@Composable
fun AdBanner(modifier: Modifier = Modifier) {
    val isPremium by AppContainer.premiumRepository.isPremium.collectAsStateWithLifecycle()
    val canRequestAds by ConsentManager.canRequestAds.collectAsStateWithLifecycle()
    if (isPremium || !canRequestAds) return

    val activity = LocalActivity.current
    val adView = remember { mutableStateOf<AdView?>(null) }
    // AdMob expects pause/resume to follow the host lifecycle, so the banner
    // stops refreshing while the app is in the background.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> adView.value?.pause()
                Lifecycle.Event.ON_RESUME -> adView.value?.resume()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            adView.value?.destroy()
        }
    }

    Column(modifier = modifier.fillMaxWidth()) {
        TextButton(
            onClick = { activity?.let { AppContainer.premiumRepository.launchPurchase(it) } },
            modifier = Modifier.align(Alignment.End),
        ) {
            Text("Remove ads", style = MaterialTheme.typography.labelSmall)
        }
        AndroidView(
            modifier = Modifier.fillMaxWidth(),
            factory = { context ->
                AdView(context).apply {
                    val metrics = context.resources.displayMetrics
                    val adWidthDp = (metrics.widthPixels / metrics.density).toInt()
                    setAdSize(AdSize.getLargeAnchoredAdaptiveBannerAdSize(context, adWidthDp))
                    adUnitId = context.getString(R.string.admob_banner_unit_id)
                    loadAd(AdRequest.Builder().build())
                    adView.value = this
                }
            },
        )
    }
}
