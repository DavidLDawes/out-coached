package com.outcoached.app.ui.join

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.activity.compose.LocalActivity
import androidx.compose.material3.TextButton
import com.outcoached.app.AppContainer
import com.outcoached.app.R
import com.outcoached.app.ads.AdBanner
import com.outcoached.app.ads.ConsentManager
import com.outcoached.app.util.Obs
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private const val TAG = "JoinGameScreen"

/** DESIGN.md §7.1 — "Join game" by code; joining seeds a player doc at the game's grubstake. */
@Composable
fun JoinGameScreen(onJoined: (gameId: String) -> Unit, onOpenMonitor: () -> Unit = {}) {
    var gameId by remember { mutableStateOf("") }
    var displayName by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var isLinkedToGoogle by remember { mutableStateOf(AppContainer.authRepository.isLinkedToGoogle) }
    var linkedEmail by remember { mutableStateOf(AppContainer.authRepository.currentUserEmail) }
    var isMonitor by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    // Resolved via stringResource (recomposes on locale/config change) rather
    // than context.getString() from inside the click handler below, which
    // wouldn't recompose at all — it's not even composable-callable there.
    val defaultWebClientId = stringResource(R.string.default_web_client_id)

    // §12.9 — surface the monitor console entry point only for the claim
    // holder. UI convenience; the Cloud Functions re-check on every action.
    LaunchedEffect(Unit) {
        runCatching { AppContainer.authRepository.isMonitor() }
            .onSuccess { isMonitor = it }
            .onFailure { Obs.warn(TAG, "isMonitor check failed", it) }
    }

    // DESIGN.md §9 step 3: FCM game-start pings need this on API 33+; a
    // denial just means no notification, not a broken join, so this is
    // fire-and-forget rather than gating the Join button on it.
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {}

    Scaffold(bottomBar = { AdBanner() }) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Join a game")
            OutlinedTextField(value = gameId, onValueChange = { gameId = it }, label = { Text("Game code") })
            OutlinedTextField(value = displayName, onValueChange = { displayName = it }, label = { Text("Your name") })
            Button(onClick = {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                    PackageManager.PERMISSION_GRANTED
                ) {
                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
                scope.launch {
                    runCatching {
                        val uid = AppContainer.authRepository.ensureSignedIn()
                        val grubstake = AppContainer.gameRepository.observeGame(gameId).first()?.config?.grubstake ?: 1000
                        AppContainer.gameRepository.joinGame(gameId, uid, displayName, grubstake)
                    }.onSuccess {
                        Log.d(TAG, "Joined game $gameId")
                        onJoined(gameId)
                    }.onFailure {
                        Log.e(TAG, "Join failed for game $gameId", it)
                        error = it.message
                    }
                }
            }) { Text("Join") }
            error?.let { Text("Error: $it") }

            if (isLinkedToGoogle) {
                Text(if (linkedEmail.isNullOrBlank()) "Signed in with Google" else "Signed in as $linkedEmail")
            } else {
                OutlinedButton(onClick = {
                    scope.launch {
                        runCatching {
                            AppContainer.authRepository.ensureSignedIn()
                            AppContainer.authRepository.linkGoogleAccount(
                                context = context,
                                webClientId = defaultWebClientId,
                            )
                        }.onSuccess {
                            Log.d(TAG, "Google account linked")
                            isLinkedToGoogle = AppContainer.authRepository.isLinkedToGoogle
                            linkedEmail = AppContainer.authRepository.currentUserEmail
                        }.onFailure {
                            Log.e(TAG, "Google account link failed", it)
                            error = it.message
                        }
                    }
                }) { Text("Sign in with Google to keep your identity across devices") }
            }

            if (isMonitor) {
                OutlinedButton(onClick = onOpenMonitor) { Text("Monitor console") }
            }

            // Consent revocation entry point — required (and shown) only in
            // regions whose consent framework demands it, e.g. EEA/UK under
            // GDPR. Google's Privacy & messaging program requires this link.
            val privacyOptionsRequired by ConsentManager.privacyOptionsRequired.collectAsStateWithLifecycle()
            val activity = LocalActivity.current
            if (privacyOptionsRequired) {
                TextButton(onClick = { activity?.let { ConsentManager.showPrivacyOptions(it) } }) {
                    Text("Privacy options (ads consent)")
                }
            }
        }
    }
}
