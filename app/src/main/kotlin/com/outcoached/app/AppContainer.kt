package com.outcoached.app

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.functions.FirebaseFunctions
import com.google.firebase.messaging.FirebaseMessaging
import com.outcoached.app.billing.PremiumRepository
import com.outcoached.app.data.repository.AuthRepository
import com.outcoached.app.data.repository.GameRepository

/**
 * Deliberately not a DI framework — this is a three-repository app. Swap for
 * Hilt if/when the object graph actually grows past "a couple of
 * singletons."
 */
object AppContainer {
    val gameRepository: GameRepository by lazy {
        GameRepository(FirebaseFirestore.getInstance(), FirebaseFunctions.getInstance(), FirebaseMessaging.getInstance())
    }
    val authRepository: AuthRepository by lazy { AuthRepository(FirebaseAuth.getInstance()) }
    val premiumRepository: PremiumRepository by lazy { PremiumRepository() }
}
