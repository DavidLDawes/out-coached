package com.outcoached.app.data.repository

import android.content.Context
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthUserCollisionException
import com.google.firebase.auth.GoogleAuthProvider
import com.outcoached.app.util.Obs
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.tasks.await

private const val TAG = "AuthRepository"

/** Outcome of [AuthRepository.linkGoogleAccount]. */
enum class GoogleLinkResult {
    /** Google identity linked onto the current (anonymous) uid; the uid is unchanged. */
    LINKED,

    /**
     * That Google account already belonged to another uid (typically the same
     * person's previous device), so the app signed into *that* uid instead.
     * The throwaway anonymous uid from this device is abandoned.
     */
    SWITCHED_TO_EXISTING_ACCOUNT,

    /** The user dismissed the account picker; nothing changed. */
    CANCELLED,
}

/**
 * Anonymous auth by default (DESIGN.md §5.1); Google sign-in is offered as
 * an *upgrade* on top of the same account via `linkWithCredential`, so a
 * player's uid (and therefore balance/stats) stays stable across the
 * upgrade. On a new device the Google account is already linked to the old
 * device's uid, so linking collides; in that case the app signs into the
 * existing uid. That is what lets a player keep their identity across devices.
 */
class AuthRepository(private val auth: FirebaseAuth) {

    val currentUid: String?
        get() = auth.currentUid()

    /**
     * The signed-in uid as a stream. Consumers that need the uid for their
     * whole lifetime (ViewModels) should derive from this rather than read
     * [currentUid] once at construction, which stays null for good if
     * sign-in hadn't finished yet.
     */
    fun observeUid(): Flow<String?> = callbackFlow {
        val listener = FirebaseAuth.AuthStateListener { trySend(it.currentUser?.uid) }
        auth.addAuthStateListener(listener) // fires once immediately with the current state
        awaitClose { auth.removeAuthStateListener(listener) }
    }.distinctUntilChanged()

    val currentUserEmail: String?
        get() = auth.currentUser?.email

    val isLinkedToGoogle: Boolean
        get() = auth.currentUser?.providerData.orEmpty().any { it.providerId == GoogleAuthProvider.PROVIDER_ID }

    /**
     * DESIGN.md §12.9: whether this user holds the global `monitor` custom
     * claim (granted with the backend's grantMonitor script). Gates the
     * monitor console the same way operatorUids gates the operator tab, as a
     * UI convenience only: the Cloud Functions re-check the claim on every
     * monitor action.
     *
     * Forces a token refresh first, so a claim granted mid-session shows up
     * without waiting up to an hour for the cached ID token to expire. If
     * that fails (offline, say), it falls back to the cached token.
     */
    suspend fun isMonitor(): Boolean {
        val user = auth.currentUser ?: return false
        val result = runCatching { user.getIdToken(true).await() }
            .getOrElse { user.getIdToken(false).await() }
        return result.claims["monitor"] == true
    }

    suspend fun ensureSignedIn(): String {
        auth.currentUid()?.let { return it }
        Obs.info(TAG, "No current user — signing in anonymously")
        val result = auth.signInAnonymously().await()
        return requireNotNull(result.user?.uid) { "Anonymous sign-in returned no uid" }
    }

    /**
     * Launches the Credential Manager account picker, then links the
     * resulting Google identity onto the current (anonymous) Firebase user.
     * `webClientId` is the auto-generated `default_web_client_id` string
     * resource, which the google-services plugin populates once Google
     * sign-in is enabled in the Firebase console (see the oauth_client entry
     * in google-services.json).
     */
    suspend fun linkGoogleAccount(context: Context, webClientId: String): GoogleLinkResult {
        val option = GetGoogleIdOption.Builder()
            .setFilterByAuthorizedAccounts(false)
            .setServerClientId(webClientId)
            .build()

        val request = GetCredentialRequest.Builder()
            .addCredentialOption(option)
            .build()

        val response = try {
            CredentialManager.create(context).getCredential(context, request)
        } catch (e: GetCredentialCancellationException) {
            return GoogleLinkResult.CANCELLED
        }
        val credential = response.credential

        require(credential is CustomCredential && credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
            "Unexpected credential type from Credential Manager: ${credential.type}"
        }

        val idToken = GoogleIdTokenCredential.createFrom(credential.data).idToken
        val firebaseCredential = GoogleAuthProvider.getCredential(idToken, null)

        val currentUser = auth.currentUser
            ?: run {
                auth.signInWithCredential(firebaseCredential).await()
                return GoogleLinkResult.SWITCHED_TO_EXISTING_ACCOUNT
            }
        return try {
            currentUser.linkWithCredential(firebaseCredential).await()
            Obs.info(TAG, "Linked Google account onto the existing uid")
            GoogleLinkResult.LINKED
        } catch (e: FirebaseAuthUserCollisionException) {
            // ERROR_CREDENTIAL_ALREADY_IN_USE: this Google account already
            // owns a uid (the previous device's). Sign into that one.
            Obs.info(TAG, "Google account already linked elsewhere; switching to that uid")
            auth.signInWithCredential(e.updatedCredential ?: firebaseCredential).await()
            GoogleLinkResult.SWITCHED_TO_EXISTING_ACCOUNT
        }
    }

    private fun FirebaseAuth.currentUid() = currentUser?.uid
}
