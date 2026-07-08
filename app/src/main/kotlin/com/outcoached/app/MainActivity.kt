package com.outcoached.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.lifecycle.viewmodel.compose.viewModel
import com.outcoached.app.ads.AdsController
import com.outcoached.app.ads.ConsentManager
import com.outcoached.app.ui.GameHomeScreen
import com.outcoached.app.ui.join.JoinGameScreen
import com.outcoached.app.ui.monitor.MonitorScreen
import com.outcoached.app.ui.monitor.MonitorViewModel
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
                        JoinGameScreen(
                            onJoined = { gameId ->
                                navController.navigate("game/$gameId")
                            },
                            onOpenMonitor = { navController.navigate("monitor") },
                        )
                    }
                    composable("game/{gameId}") { backStackEntry ->
                        val gameId = backStackEntry.arguments?.getString("gameId").orEmpty()
                        GameHomeScreen(gameId)
                    }
                    // §12.9 — cross-game monitor console; the entry point is
                    // gated on the monitor claim, and every action re-checks
                    // it server-side.
                    composable("monitor") {
                        val vm: MonitorViewModel = viewModel(
                            factory = MonitorViewModel.Factory(AppContainer.gameRepository),
                        )
                        MonitorScreen(vm)
                    }
                }
            }
        }
    }
}
