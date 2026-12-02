package com.outcoached.app.ui.join

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.core.content.edit
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.outcoached.app.AppContainer
import com.outcoached.app.R
import com.outcoached.app.ads.AdBanner
import com.outcoached.app.ads.ConsentManager
import com.outcoached.app.data.repository.GoogleLinkResult
import com.outcoached.app.util.Obs
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

private const val TAG = "JoinGameScreen"
private const val PREFS_NAME = "session"
private const val KEY_LAST_GAME_ID = "last_game_id"
private const val KEY_LAST_DISPLAY_NAME = "last_display_name"
private const val JOIN_TIMEOUT_MILLIS = 15_000L
private const val MAX_NAME_LENGTH = 40

/** A Firestore document ID can't contain '/' and can't be "." or "..". */
private fun validateGameCode(code: String): String? = when {
    code.isEmpty() -> "Enter a game code."
    '/' in code || code == "." || code == ".." -> "That isn't a valid game code."
    else -> null
}

private fun validateName(name: String): String? = when {
    name.isEmpty() -> "Enter your name."
    name.length > MAX_NAME_LENGTH -> "Keep your name to $MAX_NAME_LENGTH characters."
    else -> null
}

/**
 * DESIGN.md §7.1: "Join game" by code. Joining seeds a player doc at the
 * game's grubstake. Rejoining a game you're already in just takes you back
 * to it (GameRepository.joinGame is idempotent), and the last code and name
 * are remembered so getting back in after an app restart is a single tap.
 */
@Composable
fun JoinGameScreen(onJoined: (gameId: String) -> Unit, onOpenMonitor: () -> Unit = {}) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }
    var gameId by remember { mutableStateOf(prefs.getString(KEY_LAST_GAME_ID, "").orEmpty()) }
    var displayName by remember { mutableStateOf(prefs.getString(KEY_LAST_DISPLAY_NAME, "").orEmpty()) }
    var error by remember { mutableStateOf<String?>(null) }
    var info by remember { mutableStateOf<String?>(null) }
    var isJoining by remember { mutableStateOf(false) }
    var isLinkedToGoogle by remember { mutableStateOf(AppContainer.authRepository.isLinkedToGoogle) }
    var linkedEmail by remember { mutableStateOf(AppContainer.authRepository.currentUserEmail) }
    var isMonitor by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    // Resolved via stringResource (recomposes on locale/config change) rather
    // than context.getString() from inside the click handler below, which
    // wouldn't recompose at all, and isn't composable-callable there anyway.
    val defaultWebClientId = stringResource(R.string.default_web_client_id)

    // §12.9: show the monitor console entry point only to the claim
    // holder. A UI convenience; the Cloud Functions re-check on every action.
    LaunchedEffect(Unit) {
        runCatching { AppContainer.authRepository.isMonitor() }
            .onSuccess { isMonitor = it }
            .onFailure { Obs.warn(TAG, "isMonitor check failed", it) }
    }

    // DESIGN.md §9 step 3: FCM game-start pings need this on API 33+. A
    // denial just means no notification, not a broken join, so this is
    // fire-and-forget rather than gating the Join button on it.
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {}

    fun join() {
        val code = gameId.trim()
        val name = displayName.trim()
        val invalid = validateGameCode(code) ?: validateName(name)
        if (invalid != null) {
            error = invalid
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        isJoining = true
        error = null
        scope.launch {
            runCatching {
                // Firestore awaits a server ack, which never comes offline;
                // bound it so the button doesn't just hang.
                withTimeout(JOIN_TIMEOUT_MILLIS) {
                    val uid = AppContainer.authRepository.ensureSignedIn()
                    // One-shot read, not observeGame().first(): a listener
                    // retries forever on errors, which hung the join silently.
                    val game = AppContainer.gameRepository.getGame(code)
                        ?: throw IllegalStateException("No game found with code \"$code\".")
                    AppContainer.gameRepository.joinGame(code, uid, name, game.config.grubstake)
                }
            }.onSuccess { created ->
                Obs.info(TAG, if (created) "Joined game $code" else "Rejoined game $code")
                prefs.edit {
                    putString(KEY_LAST_GAME_ID, code)
                    putString(KEY_LAST_DISPLAY_NAME, name)
                }
                isJoining = false
                onJoined(code)
            }.onFailure {
                Obs.warn(TAG, "Join failed for game $code", it)
                isJoining = false
                error = when (it) {
                    is TimeoutCancellationException ->
                        "Couldn't reach the server. Check your connection and try again."
                    else -> it.message
                }
            }
        }
    }

    Scaffold(bottomBar = { AdBanner() }) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Join a game", style = MaterialTheme.typography.titleLarge)
            OutlinedTextField(
                value = gameId,
                onValueChange = { gameId = it },
                label = { Text("Game code") },
                singleLine = true,
                enabled = !isJoining,
            )
            OutlinedTextField(
                value = displayName,
                onValueChange = { displayName = it.take(MAX_NAME_LENGTH) },
                label = { Text("Your name") },
                singleLine = true,
                enabled = !isJoining,
            )
            Button(onClick = { join() }, enabled = !isJoining) { Text(if (isJoining) "Joining…" else "Join") }
            error?.let { Text("Error: $it", color = MaterialTheme.colorScheme.error) }
            info?.let { Text(it) }

            if (isLinkedToGoogle) {
                Text(if (linkedEmail.isNullOrBlank()) "Signed in with Google" else "Signed in as $linkedEmail")
            } else {
                OutlinedButton(onClick = {
                    error = null
                    scope.launch {
                        runCatching {
                            AppContainer.authRepository.ensureSignedIn()
                            AppContainer.authRepository.linkGoogleAccount(
                                context = context,
                                webClientId = defaultWebClientId,
                            )
                        }.onSuccess { result ->
                            Obs.info(TAG, "Google link result: $result")
                            info = when (result) {
                                GoogleLinkResult.LINKED -> null
                                GoogleLinkResult.SWITCHED_TO_EXISTING_ACCOUNT ->
                                    "Welcome back. You're signed in to your existing account."
                                GoogleLinkResult.CANCELLED -> null
                            }
                            isLinkedToGoogle = AppContainer.authRepository.isLinkedToGoogle
                            linkedEmail = AppContainer.authRepository.currentUserEmail
                        }.onFailure {
                            Obs.warn(TAG, "Google account link failed", it)
                            error = it.message
                        }
                    }
                }) { Text("Sign in with Google to keep your identity across devices") }
            }

            if (isMonitor) {
                OutlinedButton(onClick = onOpenMonitor) { Text("Monitor console") }
            }

            // Consent revocation entry point, required (and shown) only in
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
