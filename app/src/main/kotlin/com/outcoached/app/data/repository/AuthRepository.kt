package com.outcoached.app.data.repository

import android.content.Context
import android.util.Log
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.GoogleAuthProvider
import kotlinx.coroutines.tasks.await

private const val TAG = "AuthRepository"

/**
 * Anonymous auth by default (DESIGN.md §5.1); Google sign-in is offered as
 * an *upgrade* on top of the same account via `linkWithCredential`, never a
 * separate sign-in path — that's what keeps a player's uid (and therefore
 * balance/stats) stable across the upgrade instead of starting them over.
 */
class AuthRepository(private val auth: FirebaseAuth) {

    val currentUid: String?
        get() = auth.currentUid()

    val currentUserEmail: String?
        get() = auth.currentUser?.email

    val isLinkedToGoogle: Boolean
        get() = auth.currentUser?.providerData.orEmpty().any { it.providerId == GoogleAuthProvider.PROVIDER_ID }

    /**
     * DESIGN.md §12.9 — whether this user holds the global `monitor` custom
     * claim (granted via the backend's grantMonitor script). Gates the
     * monitor console the same way operatorUids gates the operator tab: a
     * UI convenience only — the Cloud Functions re-check the claim on every
     * monitor action.
     */
    suspend fun isMonitor(): Boolean {
        val result = auth.currentUser?.getIdToken(false)?.await() ?: return false
        return result.claims["monitor"] == true
    }

    suspend fun ensureSignedIn(): String {
        auth.currentUid()?.let { return it }
        Log.d(TAG, "No current user — signing in anonymously")
        val result = auth.signInAnonymously().await()
        val uid = requireNotNull(result.user?.uid) { "Anonymous sign-in returned no uid" }
        Log.d(TAG, "Anonymous sign-in succeeded: $uid")
        return uid
    }

    /**
     * Launches the Credential Manager account picker, then links the
     * resulting Google identity onto the current (anonymous) Firebase user.
     * `webClientId` is the auto-generated `default_web_client_id` string
     * resource — populated by the google-services plugin once Google
     * sign-in is enabled in the Firebase console (see the oauth_client
     * entry in google-services.json).
     */
    suspend fun linkGoogleAccount(context: Context, webClientId: String) {
        val option = GetGoogleIdOption.Builder()
            .setFilterByAuthorizedAccounts(false)
            .setServerClientId(webClientId)
            .build()

        val request = GetCredentialRequest.Builder()
            .addCredentialOption(option)
            .build()

        val response = CredentialManager.create(context).getCredential(context, request)
        val credential = response.credential

        require(credential is CustomCredential && credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
            "Unexpected credential type from Credential Manager: ${credential.type}"
        }

        val idToken = GoogleIdTokenCredential.createFrom(credential.data).idToken
        val firebaseCredential = GoogleAuthProvider.getCredential(idToken, null)

        val currentUser = auth.currentUser
        if (currentUser != null) {
            currentUser.linkWithCredential(firebaseCredential).await()
            Log.d(TAG, "Linked Google account onto existing uid ${currentUser.uid}")
        } else {
            val result = auth.signInWithCredential(firebaseCredential).await()
            Log.d(TAG, "Signed in fresh with Google credential: ${result.user?.uid}")
        }
    }

    private fun FirebaseAuth.currentUid() = currentUser?.uid
}
