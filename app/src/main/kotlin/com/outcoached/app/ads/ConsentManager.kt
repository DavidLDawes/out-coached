package com.outcoached.app.ads

import android.app.Activity
import com.google.android.ump.ConsentInformation
import com.google.android.ump.ConsentRequestParameters
import com.google.android.ump.UserMessagingPlatform
import com.outcoached.app.util.Obs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

private const val TAG = "ConsentManager"

/**
 * UMP consent flow (GDPR et al.). Google's rules of the road:
 * request a consent-info update on every launch, show the form only where
 * required, and never request ads until [canRequestAds] — which is true
 * immediately for users outside consent regions and, once consent has been
 * gathered, from cache on later launches.
 */
object ConsentManager {
    private val _canRequestAds = MutableStateFlow(false)
    val canRequestAds: StateFlow<Boolean> = _canRequestAds

    /**
     * True only for users in regions whose consent framework requires a
     * revocation entry point (e.g. EEA/UK under GDPR) — gate the in-app
     * "Privacy options" link on this, per Google's reference pattern.
     */
    private val _privacyOptionsRequired = MutableStateFlow(false)
    val privacyOptionsRequired: StateFlow<Boolean> = _privacyOptionsRequired

    /** The latest gatherConsent caller's callback, reused when the privacy-options form changes consent. */
    private var onCanRequestAds: () -> Unit = {}

    /**
     * Runs the consent flow; [onCanRequestAds] fires at most once per launch,
     * as soon as ad requests become allowed (possibly immediately, from the
     * previous session's cached consent).
     */
    fun gatherConsent(activity: Activity, onCanRequestAds: () -> Unit) {
        this.onCanRequestAds = onCanRequestAds
        val consentInfo = UserMessagingPlatform.getConsentInformation(activity)

        // Cached consent from a previous session lets ads start now; the
        // update below still runs, as required, to refresh the status.
        if (consentInfo.canRequestAds()) {
            _canRequestAds.value = true
            onCanRequestAds()
        }

        consentInfo.requestConsentInfoUpdate(
            activity,
            ConsentRequestParameters.Builder().build(),
            {
                UserMessagingPlatform.loadAndShowConsentFormIfRequired(activity) { formError ->
                    formError?.let { Obs.warn(TAG, "Consent form error: ${it.message}") }
                    publish(consentInfo, onCanRequestAds)
                }
            },
            { requestError ->
                // Offline etc. — cached consent (if any) already applied above.
                Obs.warn(TAG, "Consent info update failed: ${requestError.message}")
                publish(consentInfo, onCanRequestAds)
            },
        )
    }

    private fun publish(consentInfo: ConsentInformation, onCanRequestAds: () -> Unit) {
        _privacyOptionsRequired.value =
            consentInfo.privacyOptionsRequirementStatus ==
                ConsentInformation.PrivacyOptionsRequirementStatus.REQUIRED
        val allowed = consentInfo.canRequestAds()
        val newlyAllowed = allowed && !_canRequestAds.value
        _canRequestAds.value = allowed
        Obs.info(
            TAG,
            "Consent resolved: canRequestAds=$allowed, privacyOptionsRequired=${_privacyOptionsRequired.value}",
        )
        if (newlyAllowed) onCanRequestAds()
    }

    /**
     * Consent revocation: shows the same form again for changing choices.
     * Re-publishes afterwards, so a revocation stops ad requests now instead
     * of on the next launch.
     */
    fun showPrivacyOptions(activity: Activity) {
        UserMessagingPlatform.showPrivacyOptionsForm(activity) { formError ->
            formError?.let { Obs.warn(TAG, "Privacy options form error: ${it.message}") }
            publish(UserMessagingPlatform.getConsentInformation(activity), onCanRequestAds)
        }
    }
}
