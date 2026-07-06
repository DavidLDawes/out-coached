package com.outcoached.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.outcoached.app.ads.AdsController
import com.outcoached.app.ads.ConsentManager
import com.outcoached.app.ui.GameHomeScreen
import com.outcoached.app.ui.join.JoinGameScreen
import com.outcoached.app.ui.theme.OutCoachedTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Premium users see no ads, so they have no ad consent to give;
        // everyone else goes through the UMP flow, and ads initialize only
        // once (and if) it permits ad requests.
        if (!AppContainer.premiumRepository.isPremium.value) {
            ConsentManager.gatherConsent(this) { AdsController.initialize(this) }
        }
        setContent {
            OutCoachedTheme {
                val navController = rememberNavController()
                NavHost(navController = navController, startDestination = "join") {
                    composable("join") {
                        JoinGameScreen(onJoined = { gameId ->
                            navController.navigate("game/$gameId")
                        })
                    }
                    composable("game/{gameId}") { backStackEntry ->
                        val gameId = backStackEntry.arguments?.getString("gameId").orEmpty()
                        GameHomeScreen(gameId)
                    }
                }
            }
        }
    }
}
