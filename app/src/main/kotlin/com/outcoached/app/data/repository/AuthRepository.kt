package com.outcoached.app.data.repository

import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.tasks.await

/**
 * Anonymous auth only for now (DESIGN.md §5.1) — upgrading to Google
 * sign-in for persistent identity is a later, optional step.
 */
class AuthRepository(private val auth: FirebaseAuth) {

    val currentUid: String?
        get() = auth.currentUid()

    suspend fun ensureSignedIn(): String {
        auth.currentUid()?.let { return it }
        val result = auth.signInAnonymously().await()
        return requireNotNull(result.user?.uid) { "Anonymous sign-in returned no uid" }
    }

    private fun FirebaseAuth.currentUid() = currentUser?.uid
}
