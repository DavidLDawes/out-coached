# Code review — out-coached (Android client)

Reviewed: `main` @ `05dff59`, 2026-12-01. Scope: everything tracked in this
repo (app sources, tests, build/CI config, resources, docs). The sibling
`out-coached-backend` repo was only read to confirm client-side findings
(rules, handler behaviour); it was not reviewed in its own right.

Line numbers are against `05dff59`.

**Status (2026-12-01):** all numbered findings are fixed, as are the
lower-severity items, the test gaps and the opportunities, except the
two items listed under "Still open" below. Fixes landed in PR #68
(`fix/review-findings`) and the follow-up PR (`feat/review-followups`),
which added the game-scoped session ViewModel, chained commercial-break
interstitials, split stakes, Robolectric Compose tests and the Gradle
configuration cache.

### Still open
- **String resources / localization:** UI text is still hard-coded in
  composables. That's deferred until there's a localization or Play-listing
  need.
- **Release smoke test:** R8 is on, with keep rules for `data.model`, but a
  minified build hasn't been exercised against Firestore on a device yet.

## Summary

| # | Severity | Area | Finding | Status |
|---|----------|------|---------|--------|
| 1 | **Critical** | Join | Rejoining a game after any settlement fails with PERMISSION_DENIED, and the app always starts on the Join screen | Fixed (#68) |
| 2 | **Critical** | Player UI | `LazyVerticalGrid` inside a `verticalScroll` Column will probably crash the player screen | Fixed (#68) |
| 3 | High | Monitor | Monitor "Undo last" can't be used: it targets the current play, which is never SETTLED | Fixed (#68) |
| 4 | High | Monitor | The crowd-games query has no status filter: finished games pile up and `limit(25)` eventually hides live ones | Fixed (#68) |
| 5 | High | Ads | The first null game emission uses up the gate's "first value" guard, so an interstitial fires as soon as someone joins during a break | Fixed (#68) |
| 6 | High | Ads | Crowd games never set the period to a `BREAK_MARKERS` value, so period-break interstitials never fire there | Fixed (#68) |
| 7 | High | Auth | "Sign in with Google" can't bring an identity back on a new device (credential-already-in-use isn't handled) | Fixed (#68) |
| 8 | High | Navigation | Bottom-bar navigation adds to the back stack on every tap: ViewModels and listeners pile up, and back walks through tab history | Fixed (#68) |
| 9 | Medium | Data | `withListenerRetry` retries permanent errors forever and records a Crashlytics non-fatal each time. Its backoff never resets | Fixed (#68) |
| 10 | Medium | Perf/correctness | Each screen collects the cold game flow 4–5 times: duplicate listeners, repeated deserialization, and glitchy mixed-state UI frames | Fixed (#68 + follow-up) |
| 11 | Medium | Monitor perf | Any change to any crowd game tears down and rebuilds every per-game play listener | Fixed (#68) |
| 12 | Medium | Wagering UX | No client-side stake validation. The single stake is applied to both pools (2× commitment), and the pick chip isn't implemented | Fixed (#68 + follow-up) |
| 13 | Medium | Observability | Operator, player, monitor and join failures use bare `Log.*` instead of `Obs` (breaks a CLAUDE.md convention) | Fixed (#68) |
| 14 | Medium | Docs/rules | CLAUDE.md says interstitials never fire mid-play, but the §12.8 commercial path does so by design | Fixed (#68) |
| 15+ | Low / nit | various | See "Lower-severity issues" and "Opportunities" below | Fixed, except string resources |

---

## Critical

### 1. Rejoin is denied by the rules, and there is no other way back into a game
`ui/join/JoinGameScreen.kt:89-101`, `data/repository/GameRepository.kt:142-146`

`joinGame` always calls `playerDoc.set(Player(balance = grubstake, stats = PlayerStats()))`.
On a doc that already exists, that is an **update**. The backend rule
(`firestore.rules`, `players/{uid}` `allow update`) requires
`balance == resource.data.balance && stats == resource.data.stats`. Once the
player's first play settles, their balance and stats no longer equal the
grubstake and zero, so the write is rejected.

`MainActivity` always starts at `"join"`, and nothing remembers the last game.
So a player who backgrounds the app and loses the process, or simply
navigates back, can never get back into the game they're playing. They see
`Error: PERMISSION_DENIED…`.

A related problem: if `subscribeToTopic` fails after the `set()` succeeded
(offline, no Play Services), the join reports failure. The retry then hits the
same rejection.

**Fix:** read the player doc first and only `set()` it if it doesn't exist
(a transaction, or `get()` + `set()` and accept that the rules break any
race). Make the FCM subscription best-effort: log it through `Obs` and don't
fail the join. Also persist the last joined `gameId`, or route straight to
`game/{id}` when a player doc already exists.

### 2. Player screen: lazy grid nested in a vertical scroll
`ui/player/PlayerScreen.kt:63` (`.verticalScroll(rememberScrollState())`) →
`ui/common/BucketGrid.kt:27` (`LazyVerticalGrid`, no bounded height)

Compose throws `IllegalStateException: Vertically scrollable component was
measured with an infinity maximum height constraints` when a lazy vertical
layout is measured inside `verticalScroll`. That covers every non-SCHEDULED
state of the player screen, plus the crowd reporting grid. The scroll was
added in `e0351a0` ("More player input/control"). No UI test covers the
screen, so CI wouldn't catch it. **Confirm on a device.**

**Fix:** buckets number at most ~10, so make `BucketGrid` non-lazy (a
`FlowRow`, or chunked `Row`s). That also fixes the operator `ResultEntry`
grid, which has the same latent problem if that Column is ever made
scrollable.

---

## High

### 3. Monitor "Undo last" can't be used
`ui/monitor/MonitorScreen.kt:122-125`

The button is enabled only when `currentPlay.state == SETTLED`, and it passes
`game.currentPlayId`. Settlement advances `currentPlayId` to the next OPEN
play immediately (backend `handlers.ts:353`), so the current play is never
SETTLED. `OperatorUiState.undoablePlayId` already describes this ("the last
settled play is the current play's predecessor"); the monitor doesn't apply
it. **Fix:** observe the previous play, or track the last settled play ID on
the game doc, and undo that one.

### 4. Monitor list never drops finished games
`data/repository/GameRepository.kt:244-247`

`whereIn("config.crowdMode", ["shadow","live"]).limit(25)` has no status
filter and no ordering. Every crowd game ever created matches, `final` ones
included. Once 25 exist, a live game can be left out of the console entirely,
with no indication. **Fix:** also filter `status in [scheduled, live,
halftime]`, order deterministically (for example by `scheduledStartAt`), and
add the composite index.

### 5. A mid-break join fires an interstitial at once
`ui/GameHomeScreen.kt:59,73-77`, `ads/BreakInterstitialGate.kt:27-37`

`collectAsStateWithLifecycle(initialValue = null)` makes the first value fed
to `onPeriodUpdate` `null`, and that call uses up the "first observed value
never fires" guard. When the real period (say `"Half"`) arrives, it counts as
a change and fires straight away. This is exactly the mid-break join the gate
claims to absorb. `BreakInterstitialGateTest` doesn't catch it because every
test seeds with `""` first. **Fix:** don't feed the gate until `game != null`
(`LaunchedEffect(game?.period) { if (game == null) return@LaunchedEffect … }`),
or have the gate ignore `null` before its first real value. Add a test that
starts with `null` → `"Half"`.

### 6. Period-break interstitials never fire in crowd-run games
`ads/BreakInterstitialGate.kt:43` vs backend `crowdHandlers.ts:107-113`

Crowd moments move `period` straight through `Q1 → Q2 → Q3 → Q4` (status
`halftime` at the half). None of those values is in
`BREAK_MARKERS = {"End Q1","Half","End Q3","End Game"}`, which are the
operator console's button labels. DESIGN.md §12.2 says `end_q1`/`end_q3`
"trigger the interstitial break (`BreakInterstitialGate`)". In practice they
don't, and crowd games, the default operating model, lose all
period-break inventory. **Fix:** trigger the gate on moment transitions
(`Q1→Q2`, `Q2→Q3`/status `halftime`, `Q3→Q4`, status `final`) for crowd
games. Better still, have the backend and the operator console share one
period vocabulary. Move the marker strings into a shared constant so
`OperatorScreen.kt:89` and the gate can't drift apart.

### 7. Google sign-in can't restore an identity on a new device
`data/repository/AuthRepository.kt:82-89`, `ui/join/JoinGameScreen.kt:108-125`

The button promises to "keep your identity across devices". But
`ensureSignedIn()` always runs first, so `currentUser` is never null (the
`signInWithCredential` branch is dead code), and `linkWithCredential` throws
`FirebaseAuthUserCollisionException` (`ERROR_CREDENTIAL_ALREADY_IN_USE`) when
that Google account is already linked to the uid from the old device. The
user sees a raw error and stays on a fresh anonymous uid. **Fix:** catch the
collision and `signInWithCredential(e.updatedCredential ?: credential)`,
accepting that the throwaway anonymous uid is abandoned. Ideally confirm with
the user first if that uid has already joined games. Treat
`GetCredentialCancellationException` as a silent cancel, not an error.

### 8. Bottom-nav back stack grows without bound
`ui/GameHomeScreen.kt:147,153,160`

`navController.navigate("play")` with no options pushes a new entry on every
tab tap. Each entry gets its own `ViewModel`, and the `PlayerViewModel`
alone holds up to ~10 Firestore listener registrations while subscribed.
Unselected entries stay in memory for the whole session. Each tap also loses
the player's in-progress pick, because a new VM starts from defaults. The
system back button then steps through tab history instead of leaving the
game. **Fix:** use the standard pattern:
```kotlin
navController.navigate(route) {
    popUpTo(navController.graph.findStartDestination().id) { saveState = true }
    launchSingleTop = true
    restoreState = true
}
```
Related: the `operator` destination is added conditionally
(`GameHomeScreen.kt:127`). If `operatorUids` changes while the operator tab
is showing, the rebuilt graph no longer contains the current destination.
Register the route unconditionally and gate its content instead.

---

## Medium

### 9. Listener retry: permanent errors, Crashlytics noise, backoff never resets
`data/repository/GameRepository.kt:36-41`

- `PERMISSION_DENIED`, `INVALID_ARGUMENT` and similar errors won't clear by
  retrying, yet the flow retries forever (every 30 s once capped) and calls
  `recordException` each time. A single bad listener on an open screen
  produces ~120 non-fatals per hour per device, which can swamp real signal
  and Crashlytics quotas. Stop retrying, or only `log` without
  `recordException`, for non-transient `FirebaseFirestoreException.Code`s,
  and surface an error state.
- `retryWhen`'s `attempt` never resets after a successful re-subscription.
  After about five blips in a long game, every later blip waits the full
  30 s. Reset the counter when a value arrives (a custom operator, or
  `retryWhen` around a flow that tracks success).
- Because `JoinGameScreen.kt:92` calls `observeGame(gameId).first()`, a
  permanent error makes the Join button hang silently forever. Use a one-shot
  `get().await()` there.

### 10. The same game doc is collected many times per screen
`ui/player/PlayerViewModel.kt:105-166`, `ui/operator/OperatorViewModel.kt:67-78`, `ui/GameHomeScreen.kt:58`

`gameFlow` is a cold `callbackFlow`. `PlayerViewModel` collects it four times
(`coreFlow`, and via `currentPlayIdFlow` in `playFlow`, `currentWagerFlow`
and `previousPlayIdFlow`). `GameHomeScreen` adds a fifth, and the operator
tab two more. The SDK shares one watch target, but every listener runs
`toObject()` (reflection-based) on every game-doc change. That doc changes
on every play. Worse, the collections emit independently, so `combine` can
briefly pair the **new** `currentPlayId` with the **old** play's state (for
example "Play 0007 — SETTLED"). **Fix:**
`private val gameFlow = repo.observeGame(gameId).shareIn(viewModelScope, WhileSubscribed(5_000), replay = 1)`.
Better still, use one game-scoped holder (a ViewModel scoped to the `game/{id}`
back-stack entry) shared by `GameHomeScreen` and the tabs.

### 11. The monitor rebuilds every play listener on any change
`ui/monitor/MonitorViewModel.kt:54-74`

`observeCrowdGames().flatMapLatest { … combine(perGame) }` cancels and
re-registers *all* per-game `observePlay` listeners whenever *any* crowd
game doc changes: every play advance, adMode flip or hold in any of 25
games. That is O(N) listener churn per event, and the combined list stalls
until every new listener has emitted again. **Fix:** key the per-play flows
on `(gameId, currentPlayId)`. Run `distinctUntilChanged` on that key list
before `flatMapLatest`, and `combine` the play map with the latest game list
separately.

### 12. Stake entry and wager display
`ui/player/PlayerViewModel.kt:245-272`, `ui/player/PlayerScreen.kt:280-292`

- `submitPick` sends `typeStake = resultStake = stake`, so the real
  commitment is **2 × stake**, but the UI says "Stake". Nothing checks
  `2 × stake ≤ balance`, `stake ≥ config.minStake` (or exactly 0, for busted
  players), so "Available" can go negative. The server clamps at settlement
  (DESIGN.md §4.4), but the player is never told. Validate on the client,
  disable submit with a reason, and label the total.
- The stake field maps any unparsable input to `0`, so it can't be cleared
  (`""` becomes `"0"` and the cursor jumps). It has no `KeyboardType.Number`
  and no "all-in" preset (DESIGN.md §7.1 item 4).
- DESIGN.md §7.1 item 5 (pick chip with pending → locked-in indicator) and
  the screen's own KDoc both describe it, but `PlayerScreen` never shows
  `state.currentWager`. A player can't see what they've locked in, and after
  a restart the selection resets to RUN with nothing selected.
- `StatusStrip` shows `OPEN` when `play == null`
  (`PlayerScreen.kt:90`), which is misleading between plays or on load
  errors.

### 13. Failures bypass `Obs`
CLAUDE.md requires non-fatal failures to go through `util/Obs.kt`. Bare
`Log.*` remains in:
- `OperatorViewModel.kt:87-90`: every operator action failure. The code's
  own comment says "this is the live game clock".
- `PlayerViewModel.kt:219,267,287,296,309,322`: sign-in, wager submit and
  crowd-signal failures.
- `MonitorViewModel.kt:101,105`, `JoinGameScreen.kt:95,98,117,121`,
  `AuthRepository.kt`, `OutCoachedMessagingService.kt:27,34`.

Field failures on the most important paths (SNAP, wager submit, join) are
therefore invisible.

### 14. CLAUDE.md vs. §12.8 commercial interstitials
CLAUDE.md: "Interstitials fire only on period-marker breaks via
`BreakInterstitialGate` … never mid-play. Any new ad surface must prove it
can't fire between a play's OPEN and SETTLED states." The §12.8 paths
(`GameHomeScreen.kt:84-95` crowd-forced, `PlayerScreen.kt:214-223` personal)
do fire while a play is OPEN, deliberately, with the `WagerActivityTracker`
mitigation. Either path is defensible, but the rule file and the code
disagree. Amend CLAUDE.md to describe the §12.8 exception and its
mitigation, so a future reviewer doesn't "fix" it, or block it as a
violation.

---

## Lower-severity issues

**Ads / consent / billing**
- `ConsentManager.showPrivacyOptions` (`ConsentManager.kt:79-83`) never
  re-publishes `canRequestAds` / `privacyOptionsRequired` after the form
  closes, so a revocation takes effect only on the next launch.
- `AdsController` keeps a preloaded interstitial with no load timestamp.
  AdMob interstitials expire after ~1 h, and gaps between breaks (kickoff → End Q1,
  or End Q1 → Half) can get close to that. Record the load time and reload
  after ~55 min. Also handle `onAdFailedToShowFullScreenContent` (currently
  no re-preload).
- The comment at `AdsController.kt:50-51` mentions "the premium-skipped
  Application.onCreate init". Init moved to `MainActivity`, and a user who
  was premium at launch never ran the UMP flow, so after a refund
  `canRequestAds` stays false and no ads load until the next launch.
  Run `gatherConsent` when `isPremium` flips to false.
- `AdBanner` never calls `AdView.pause()/resume()` on lifecycle events
  (AdMob recommends it), and sizes itself from screen width rather than
  container width.
- `PremiumRepository.launchPurchase` fails silently: when billing is
  disconnected or product details are missing, tapping "Remove ads" does
  nothing visible. Purchases are only re-queried on connect, so add a
  `refreshPurchases` on app resume to pick up refunds and out-of-app
  purchases.

**Player / operator UX**
- `ResultBannerCard` sits inside `AnimatedVisibility` but renders
  `state.resultBanner?.let`, which is null during the exit animation, so the
  banner disappears without animating. Remember the last non-null banner
  for the exit.
- After an UNDO and re-settlement of play N, a banner the player already
  dismissed for N stays hidden (`dismissedBannerPlayId == N`), so they never
  see the corrected result. Key the dismissal on `(playId, settledAt)`.
- Fixed-width `Row`s overflow on narrow phones: operator period markers
  (5 buttons, `OperatorScreen.kt:88-91`), `StakeRow` (text field + 3
  buttons), and crowd moments/OT+END GAME. Use `FlowRow`.
- The operator "VOID play" button is always enabled, even with no play or a
  settled one. "UNDO last" is enabled whenever a numeric predecessor ID
  exists, even if that play was voided. `previousPlayId` also assumes
  zero-padded numeric IDs.
- Each tab has its own `Scaffold` nested in `GameHomeScreen`'s `Scaffold`.
  With targetSdk 37, edge-to-edge is enforced, so system-bar insets get
  applied twice (an extra gap at the top). Pass
  `contentWindowInsets = WindowInsets(0)` to inner scaffolds, or drop them.
- `LeaderboardScreen`: the unweighted `LazyColumn` can push "Best coach"
  off-screen on a long list. Use one `LazyColumn` for the whole screen.
- Player screen in `halftime`/`final` still shows the full wager picker.
  `final` deserves a final-standings state.
- The SNAP button condition (`PlayerScreen.kt:170`) re-checks
  `status != SCHEDULED`, which the parent already guarantees. It also uses a
  fully-qualified class name.

**Join / auth / notifications**
- Join has no input validation (blank code or name, whitespace, `/` in the
  code makes an invalid document path) and no in-flight state, so a double
  tap starts two joins. `error` isn't cleared on success. Firestore writes
  `await` server acks, so offline join/submit sits on "Submitting…"
  indefinitely. Consider a timeout and an "offline" indication.
- `isMonitor()` uses `getIdToken(false)`, so a newly granted claim can take
  up to an hour to show. Offer a forced refresh, for example pull-to-refresh
  or on app start.
- `PlayerViewModel` captures `authRepository.currentUid` at construction
  (`:114,119,135`). If sign-in hasn't finished, the player, wager and banner
  flows stay `flowOf(null)` for the VM's life. Derive them from an auth-state
  flow.
- `OutCoachedMessagingService`: there's no `contentIntent`, so tapping a
  foreground notification does nothing. It uses
  `android.R.drawable.ic_dialog_info` as the small icon (add a monochrome
  app icon). FCM topics are never unsubscribed after a game goes `final`.
- `MonitorScreen.HoldCountdown` compares server `endGameHoldUntil` with the
  device clock, so clock skew shifts the countdown. That's fine for v1, but
  label it as approximate, or use the server offset.

**Build / CI**
- `release { isMinifyEnabled = false }` ships without R8 shrinking or
  obfuscation. Enabling it needs `-keep` rules for the Firestore model
  classes (`data.model.**`, deserialized via reflection).
- `versionCode = 1` is hard-coded. Derive it from CI or tags before the
  first Play upload.
- `ci.yml` grants `contents: write` to every `pull_request` run, including
  Dependabot's. Scope it to the dependency-graph step's needs, or run
  submission only on `push` to `main`.
- `dependabot.yml` only watches `gradle`. Add `github-actions` so
  `checkout`, `setup-java`, `setup-gradle` and `upload-artifact` stay
  patched.
- `gradle.properties`: enable `org.gradle.caching=true` and
  `org.gradle.configuration-cache=true` for faster local and CI builds.

---

## Test gaps
- No tests for `GameRepository` (retry policy and permanent-error handling),
  the join flow (#1 would have been caught), or `AuthRepository` linking.
- No Compose UI or instrumented tests at all. A single `PlayerScreen`
  smoke test would catch #2.
- `BreakInterstitialGateTest` never starts from `null` (#5), and nothing
  tests the gate's *wiring* or the crowd-period vocabulary (#6).
- `MonitorViewModelTest` doesn't model "settlement advances
  `currentPlayId`", which is why #3 passes.

---

## Opportunities for improvement
- **A game-scoped state holder** shared by the tabs (fixes #8 and #10, and
  makes the pick survive tab switches).
- **Resume the last game**: persist the last `gameId` and skip Join when the
  player doc exists.
- **Shared constants** for period markers and moment types, used by the
  gate, the operator screen and `CrowdMoments` (and mirrored in backend
  `types.ts`).
- **String resources**: all UI text is hard-coded in composables. Move it
  to `strings.xml` before any localization or Play listing work.
- **Commercial-session chaining** (DESIGN.md §12.8: 1–3 interstitials per
  confirmed commercial session) isn't implemented. Only one interstitial is
  shown per `adMode` flip.
- **Stake split** ("advanced" type/result stakes, DESIGN.md §4.1) and an
  **all-in** preset are specified but not built.

## What's in good shape
The CLAUDE.md non-negotiables hold on the client side. No client code writes
`balance`, `ledger`, `settlement` or leaderboard docs. Every wager, signal
and report uses `FieldValue.serverTimestamp()`. Wagers are add-only
revisions. There's no client-side pre-snap countdown. Buckets always come
from `config.buckets`. The `ads/` and `billing/` code never touches the
wagering economy. Debug builds overlay Google's test ad unit IDs, and ad
init and requests are gated on UMP consent. The pure-logic seams
(`BreakInterstitialGate`, `PurchaseEvaluator`, `CrowdMoments`,
`WagerActivityTracker`) are well factored and unit-tested, and the
empty-`currentPlayId` guard is applied consistently.
