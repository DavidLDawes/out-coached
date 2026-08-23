package com.outcoached.app.ui

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.SportsFootball
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.outcoached.app.AppContainer
import com.outcoached.app.ads.AdBanner
import com.outcoached.app.ads.AdsController
import com.outcoached.app.ads.BreakInterstitialGate
import com.outcoached.app.ads.ConsentManager
import com.outcoached.app.ads.WagerActivityTracker
import com.outcoached.app.data.model.AdMode
import com.outcoached.app.ui.leaderboard.LeaderboardScreen
import com.outcoached.app.ui.leaderboard.LeaderboardViewModel
import com.outcoached.app.ui.operator.OperatorScreen
import com.outcoached.app.ui.operator.OperatorViewModel
import com.outcoached.app.ui.player.PlayerScreen
import com.outcoached.app.ui.player.PlayerViewModel
import androidx.lifecycle.viewmodel.compose.viewModel

/**
 * Hosts the three in-game tabs. The Operator tab is role-gated by
 * `operatorUids` membership per DESIGN.md §1/§7.2 — it's a UI convenience
 * only; firestore.rules is what actually enforces it, so hiding the tab
 * here is not itself a security boundary.
 */
@Composable
fun GameHomeScreen(gameId: String) {
    val navController = rememberNavController()
    // remember(gameId), not a bare call: collectAsState keys its underlying
    // produceState on the Flow *instance*, so calling observeGame() directly
    // here would build a new callbackFlow — and re-add/re-remove the
    // Firestore snapshot listener — on every recomposition, not just when
    // gameId actually changes.
    val gameFlow = remember(gameId) { AppContainer.gameRepository.observeGame(gameId) }
    val game by gameFlow.collectAsStateWithLifecycle(initialValue = null)
    val uid = AppContainer.authRepository.currentUid
    val isOperator = uid != null && game?.operatorUids?.contains(uid) == true

    // Interstitials fire only on period-marker transitions (quarter/half/game
    // ends) — DESIGN.md §3 markers are only written at breaks, so this can
    // never interrupt a live play. Premium users: AdsController no-ops.
    val activity = LocalActivity.current
    val context = LocalContext.current
    val interstitialGate = remember { BreakInterstitialGate() }
    // Keyed on consent so the preload fires whenever the UMP flow finishes
    // after this screen composed (it's a no-op until ads are allowed).
    val canRequestAds by ConsentManager.canRequestAds.collectAsStateWithLifecycle()
    LaunchedEffect(canRequestAds) { AdsController.preloadInterstitial(context) }
    LaunchedEffect(game?.period) {
        if (interstitialGate.onPeriodUpdate(game?.period) && activity != null) {
            AdsController.showInterstitialIfReady(activity)
        }
    }

    // §12.8 — crowd-confirmed commercial mode forces an interstitial, but
    // never onto someone who just touched the wager UI (they're plausibly
    // watching a live play, not missing a real break). First emission is
    // absorbed the same way BreakInterstitialGate absorbs mid-break joins.
    val lockWindowMillis = (game?.config?.lockWindowSeconds ?: 10) * 1000L
    var seenAdMode by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(game?.adMode) {
        val newMode = game?.adMode
        val isFirstObservation = seenAdMode == null && newMode != null
        val changedToCommercial = seenAdMode != null && seenAdMode != newMode && newMode == AdMode.COMMERCIAL
        seenAdMode = newMode ?: seenAdMode
        if (changedToCommercial && !isFirstObservation && activity != null &&
            !WagerActivityTracker.interactedWithin(lockWindowMillis)
        ) {
            AdsController.showInterstitialIfReady(activity)
        }
    }

    Scaffold(
        bottomBar = {
            // Ads never show on the operator console — it's a working tool
            // an operator is watching one-thumb during a live broadcast,
            // not a screen to monetize, and every pixel there is load-bearing.
            val backStackEntry by navController.currentBackStackEntryAsState()
            val onOperatorTab = backStackEntry?.destination?.route == "operator"
            Column {
                if (!onOperatorTab) AdBanner()
                GameBottomBar(navController, isOperator)
            }
        },
    ) { padding ->
        NavHost(
            navController = navController,
            startDestination = "play",
            modifier = Modifier.padding(padding),
        ) {
            composable("play") {
                val vm: PlayerViewModel = viewModel(
                    factory = PlayerViewModel.Factory(gameId, AppContainer.gameRepository, AppContainer.authRepository),
                )
                PlayerScreen(vm)
            }
            composable("leaderboard") {
                val vm: LeaderboardViewModel = viewModel(
                    factory = LeaderboardViewModel.Factory(gameId, AppContainer.gameRepository),
                )
                LeaderboardScreen(vm)
            }
            if (isOperator) {
                composable("operator") {
                    val vm: OperatorViewModel = viewModel(
                        factory = OperatorViewModel.Factory(gameId, AppContainer.gameRepository),
                    )
                    OperatorScreen(vm)
                }
            }
        }
    }
}

@Composable
private fun GameBottomBar(navController: NavHostController, isOperator: Boolean) {
    val backStackEntry by navController.currentBackStackEntryAsState()
    val current = backStackEntry?.destination?.route

    NavigationBar {
        NavigationBarItem(
            selected = current == "play",
            onClick = { navController.navigate("play") },
            icon = { Icon(Icons.Filled.SportsFootball, contentDescription = null) },
            label = { Text("Play") },
        )
        NavigationBarItem(
            selected = current == "leaderboard",
            onClick = { navController.navigate("leaderboard") },
            icon = { Icon(Icons.Filled.EmojiEvents, contentDescription = null) },
            label = { Text("Leaderboard") },
        )
        if (isOperator) {
            NavigationBarItem(
                selected = current == "operator",
                onClick = { navController.navigate("operator") },
                icon = { Icon(Icons.Filled.RecordVoiceOver, contentDescription = null) },
                label = { Text("Operator") },
            )
        }
    }
}
