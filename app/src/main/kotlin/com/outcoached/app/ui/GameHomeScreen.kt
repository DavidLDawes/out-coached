package com.outcoached.app.ui

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.outcoached.app.AppContainer
import com.outcoached.app.ads.AdBanner
import com.outcoached.app.ads.AdsController
import com.outcoached.app.ads.BreakInterstitialGate
import com.outcoached.app.ads.CommercialBreakSession
import com.outcoached.app.ads.ConsentManager
import com.outcoached.app.ads.WagerActivityTracker
import com.outcoached.app.data.model.AdMode
import com.outcoached.app.data.model.GameStatus
import com.outcoached.app.ui.leaderboard.LeaderboardScreen
import com.outcoached.app.ui.leaderboard.LeaderboardViewModel
import com.outcoached.app.ui.operator.OperatorScreen
import com.outcoached.app.ui.operator.OperatorViewModel
import com.outcoached.app.ui.player.PlayerScreen
import com.outcoached.app.ui.player.PlayerViewModel

private const val ROUTE_PLAY = "play"
private const val ROUTE_LEADERBOARD = "leaderboard"
private const val ROUTE_OPERATOR = "operator"

/**
 * Hosts the three in-game tabs. The Operator tab is role-gated by
 * `operatorUids` membership per DESIGN.md §1/§7.2. That's a UI convenience
 * only: firestore.rules is what actually enforces it, so hiding the tab here
 * is not itself a security boundary.
 */
@Composable
fun GameHomeScreen(gameId: String) {
    val navController = rememberNavController()
    // One game-doc listener for this screen and every tab, scoped to the
    // game/{gameId} back-stack entry (see GameSessionViewModel).
    val session: GameSessionViewModel = viewModel(
        factory = GameSessionViewModel.Factory(gameId, AppContainer.gameRepository),
    )
    val game by session.game.collectAsStateWithLifecycle(initialValue = null)
    val uid = AppContainer.authRepository.currentUid
    val isOperator = uid != null && game?.operatorUids?.contains(uid) == true

    // Interstitials fire only on period-marker transitions (quarter, half and
    // game ends). DESIGN.md §3 markers are only written at breaks, so this
    // can never interrupt a live play. AdsController no-ops for premium users.
    val activity = LocalActivity.current
    val context = LocalContext.current
    val interstitialGate = remember { BreakInterstitialGate() }
    // Keyed on consent so the preload fires whenever the UMP flow finishes
    // after this screen composed (it's a no-op until ads are allowed).
    val canRequestAds by ConsentManager.canRequestAds.collectAsStateWithLifecycle()
    LaunchedEffect(canRequestAds) { AdsController.preloadInterstitial(context) }
    // breakMarkerFor is null until the game loads, and the gate ignores
    // null, so the initial empty state can't use up its first-observation
    // guard and make a mid-break join fire immediately. It also maps
    // crowd-run periods ("Q1".."Q4") onto the operator break markers.
    val breakMarker = BreakInterstitialGate.breakMarkerFor(game)
    LaunchedEffect(breakMarker) {
        if (interstitialGate.onPeriodUpdate(breakMarker) && activity != null) {
            AdsController.showInterstitialIfReady(activity)
        }
    }

    // §12.8: crowd-confirmed commercial mode forces an interstitial, but
    // never onto someone who just touched the wager UI (they're plausibly
    // watching a live play, not missing a real break), and can chain one
    // more within the same break. CommercialBreakSession holds the rules. An
    // absent adMode field means "game", and normalizing it here matters: a
    // raw null used to look like "not observed yet", so a game's *first*
    // commercial break never fired.
    val lockWindowMillis = (game?.config?.lockWindowSeconds ?: 10) * 1000L
    val commercialSession = remember { CommercialBreakSession() }
    val adMode = game?.let { it.adMode ?: AdMode.GAME }
    LaunchedEffect(adMode) {
        if (commercialSession.onAdModeUpdate(adMode) && activity != null &&
            !WagerActivityTracker.interactedWithin(lockWindowMillis)
        ) {
            if (AdsController.showInterstitialIfReady(activity, commercialSession::onDone)) commercialSession.onShown()
        }
    }
    val interstitialReady by AdsController.interstitialReady.collectAsStateWithLifecycle()
    LaunchedEffect(interstitialReady, adMode) {
        if (activity != null &&
            commercialSession.shouldChain(interstitialReady, WagerActivityTracker.interactedWithin(lockWindowMillis))
        ) {
            if (AdsController.showInterstitialIfReady(activity, commercialSession::onDone)) commercialSession.onShown()
        }
    }

    // A finished game will never send another game-live ping, so drop its
    // FCM topic rather than let subscriptions pile up game after game.
    LaunchedEffect(gameId, game?.status) {
        if (game?.status == GameStatus.FINAL) AppContainer.gameRepository.leaveGameNotifications(gameId)
    }

    Scaffold(
        bottomBar = {
            // Ads never show on the operator console. It's a working tool an
            // operator watches one-thumbed during a live broadcast, not a
            // screen to monetize, and every pixel there matters.
            val backStackEntry by navController.currentBackStackEntryAsState()
            val onOperatorTab = backStackEntry?.destination?.route == ROUTE_OPERATOR
            Column {
                if (!onOperatorTab) AdBanner()
                GameBottomBar(navController, isOperator)
            }
        },
    ) { padding ->
        NavHost(
            navController = navController,
            startDestination = ROUTE_PLAY,
            modifier = Modifier.padding(padding),
        ) {
            composable(ROUTE_PLAY) {
                val vm: PlayerViewModel = viewModel(
                    factory = PlayerViewModel.Factory(
                        gameId,
                        AppContainer.gameRepository,
                        AppContainer.authRepository,
                        gameSource = session.game,
                    ),
                )
                PlayerScreen(vm)
            }
            composable(ROUTE_LEADERBOARD) {
                val vm: LeaderboardViewModel = viewModel(
                    factory = LeaderboardViewModel.Factory(gameId, AppContainer.gameRepository),
                )
                LeaderboardScreen(vm)
            }
            // Registered unconditionally so the graph never changes shape
            // under the current destination (conditionally adding the route
            // rebuilt the graph whenever operatorUids changed). The content
            // is gated instead.
            composable(ROUTE_OPERATOR) {
                if (isOperator) {
                    val vm: OperatorViewModel = viewModel(
                        factory = OperatorViewModel.Factory(gameId, AppContainer.gameRepository, gameSource = session.game),
                    )
                    OperatorScreen(vm)
                } else {
                    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("You're not an operator for this game.")
                    }
                }
            }
        }
    }
}

/**
 * Standard bottom-nav navigation: one back-stack entry per tab, with state
 * saved and restored across switches. A bare navigate(route) pushed a new
 * entry (and a fresh ViewModel with its own Firestore listeners) on every
 * tap, grew the back stack without bound, lost the in-progress pick, and
 * made Back step through tab history.
 */
private fun NavHostController.navigateToTab(route: String) {
    navigate(route) {
        popUpTo(graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}

@Composable
private fun GameBottomBar(navController: NavHostController, isOperator: Boolean) {
    val backStackEntry by navController.currentBackStackEntryAsState()
    val current = backStackEntry?.destination?.route

    NavigationBar {
        NavigationBarItem(
            selected = current == ROUTE_PLAY,
            onClick = { navController.navigateToTab(ROUTE_PLAY) },
            icon = { Icon(Icons.Filled.SportsFootball, contentDescription = null) },
            label = { Text("Play") },
        )
        NavigationBarItem(
            selected = current == ROUTE_LEADERBOARD,
            onClick = { navController.navigateToTab(ROUTE_LEADERBOARD) },
            icon = { Icon(Icons.Filled.EmojiEvents, contentDescription = null) },
            label = { Text("Leaderboard") },
        )
        if (isOperator) {
            NavigationBarItem(
                selected = current == ROUTE_OPERATOR,
                onClick = { navController.navigateToTab(ROUTE_OPERATOR) },
                icon = { Icon(Icons.Filled.RecordVoiceOver, contentDescription = null) },
                label = { Text("Operator") },
            )
        }
    }
}
