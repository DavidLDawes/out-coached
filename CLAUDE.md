# CLAUDE.md

Guidance for Claude Code (and any future contributor) working in this repo.
Full rationale lives in [DESIGN.md](DESIGN.md) — this file is the condensed set
of rules that must not be silently violated while implementing it.

## What this is

"Out-Coached" — a real-time Android app where players predict the next play of
a football game (run/pass + a specific outcome bucket) and wager play-credits
on it, while watching on TV or listening on radio. A human **operator** drives
the game by signaling snaps and entering results — or, for a crowd-run game
(DESIGN.md §12), the crowd itself does via moment/snap signals and type/result
reporting, with a role-gated **monitor** console (`ui/monitor/`) providing
cross-game oversight (VOID/UNDO/cancel-hold). Backend is Firebase (Firestore +
Cloud Functions + Auth). Phases 1–3 of DESIGN.md §9 are built and deployed
(skeleton, settlement/money, leaderboards/FCM polish), plus the crowd-run
client and a free-with-ads/one-time-premium monetization layer (DESIGN.md
§10), neither in the original build order. Remaining work is tracked in
README.md's Status section (a live dry run, signed-release CI, and a couple
of manual Play Console/Data-safety checks).

**Not real-money gambling.** Credits only, no cash-out. If that ever changes,
stop and re-read DESIGN.md's legal note before touching the wagering code.

## Non-negotiable architectural rules

These exist because the game is trivially cheatable or exploitable if any one
of them slips. Any PR/diff touching wagers, settlement, or timing must be
checked against this list.

1. **All money math lives in Cloud Functions.** Clients (player or operator)
   never write `balance`, `settlement`, `ledger`, or `leaderboard` documents.
   Security rules must deny client writes to those paths outright.
2. **All timestamps are server-assigned and rule-enforced.** Every wager
   revision and every `snapAt` uses `FieldValue.serverTimestamp()`, and
   Firestore rules must check `request.resource.data.placedAt == request.time`
   (or equivalent). Client-supplied timestamps are never trusted for any
   ruling.
3. **Wagers are append-only.** A pick change writes a new revision document;
   nothing is ever updated or deleted. Rules: `allow update, delete: if
   false`. The retroactive lock rule (below) depends on this history existing.
4. **Betting locks retroactively, not on a schedule.** There is no
   "countdown timer that closes betting." The operator's SNAP action records
   `snapAt`; `cutoffAt = snapAt − lockWindowSeconds` is computed *after the
   fact*, and settlement uses each player's latest wager revision with
   `placedAt <= cutoffAt`. Do not build any pre-snap countdown/lockout logic
   client-side — it can't work because the snap time isn't known in advance.
5. **Settlement is idempotent and strictly sequential.** One settlement
   function invocation per play, keyed by `playId`; ledger doc IDs are
   `{playId}_{uid}` so retries can't double-pay. A play cannot settle before
   the previous one has settled or been voided.
6. **Stakes deduct at settlement, not at placement.** Balances only change via
   ledger-writing Cloud Functions (settlement, refund/void, undo, top-up).
   The client shows `available = balance − pending stakes` as a display-only
   computation.
7. **Outcome buckets come from game config, not code.** The 7 run buckets and
   10 pass buckets in DESIGN.md §3.1 are a first guess pending play-testing.
   The client renders whatever bucket list is in `games/{gameId}.config.buckets`
   — never hardcode the bucket list in a screen or in settlement logic.
8. **The operator cannot be a player in the same game.** Enforced in
   out-coached-backend's `firestore.rules`: a uid in `operatorUids` may not
   create a `players` doc in that game at all (so it can't wager), regardless
   of when `operatorUids` was last edited.

## Data model quick reference

See DESIGN.md §6 for the full schema. Key structural point: wagers live at
`games/{gameId}/plays/{playId}/wagers/{autoId}` as an append-only collection,
*not* a single mutable document per player-per-play — that's what makes rule
#3 and rule #4 possible.

## Lock window

`lockWindowSeconds` is per-game config (default 10). It is a security/fairness
parameter, not a UX tuning knob — see DESIGN.md §2.3 before changing the
default or adding a way to override it per-play.

## Monetization is a separate system from the wagering economy

AdMob ads and the one-time "premium" (remove-ads) purchase are real-money
commerce that must stay permanently decoupled from play-credits. This is the
same category of rule as "not real-money gambling" in the legal note above —
if the boundary ever blurs, stop and re-read DESIGN.md §10.

- Nothing in `ads/` or `billing/` may read or write `balance`, `ledger`,
  `settlement`, or wager documents. Nothing in the wagering path may compute
  anything from `isPremium` beyond "does this player see ads."
- `PurchaseEvaluator` (billing entitlement) is deliberately pure and
  client-only — no server-side receipt verification exists. If that's ever
  added, it's additive; don't repurpose it to gate settlement.
- Interstitials fire on period-marker breaks via `BreakInterstitialGate`
  (End Q1/Half/End Q3/End Game; OT excluded because it resumes play). For
  crowd-run games, `BreakInterstitialGate.breakMarkerFor` maps the crowd
  period vocabulary ("Q1".."Q4") onto those markers. Those never fire
  mid-play.
- **The one deliberate exception is DESIGN.md §12.8's commercial mode**,
  which can fire while a play is OPEN, because real commercial breaks happen
  between plays. It's allowed only in two forms: (a) the player's own
  COMMERCIAL button, which is user-initiated, and (b) a crowd-confirmed
  `adMode` flip, which must skip anyone who touched the wager UI within
  `lockWindowSeconds` (`WagerActivityTracker`). Within one crowd-confirmed
  break, `CommercialBreakSession` allows at most `maxChained` (1) follow-up
  ads under the same conditions. Don't "fix" those paths
  into the period gate, and don't add a third. Any other new ad surface must
  still prove it can't fire between a play's OPEN and SETTLED states.
- Debug builds must always resolve Google's public test ad unit IDs
  (`app/src/debug/res/values/ads.xml` overlays `app/src/main/res/values/ads.xml`)
  — never let a debug build request real ads; self-clicks risk the AdMob
  account.
- Ad requests are gated on `ConsentManager.canRequestAds` (UMP/GDPR flow);
  don't call `AdsController.initialize` or load an ad ahead of that.

## Crowd-run games and the monitor console (DESIGN.md §12)

`crowd/` holds pure decision logic shared with the client's own gating
(`CrowdMoments`) — the actual burst detection, vote tallying, and quorum
math all live in out-coached-backend; this app only ever sends signals/
reports and renders whatever state the backend has already decided.

- `ui/monitor/` is a role-gated cross-game console (the `monitor` custom
  claim), not a per-game screen — `MonitorViewModel` fans out one Firestore
  play listener per live crowd game via `observeCrowdGames()`. Guard any new
  per-game listener there against an empty `currentPlayId` (a scheduled
  crowd game has no play yet, until the kickoff burst) the same way
  Player/OperatorViewModel already do — this crashed the whole console once.
- Monitor actions (VOID/UNDO/cancel-hold) hold no authority of their own;
  they're thin wrappers around monitor-claim-gated Cloud Functions, same
  spirit as rule #1 above.

## Build order (see DESIGN.md §9)

1. ✅ Skeleton: schema + rules + operator play-state screen + player picks
   (no money moving yet).
2. ✅ Money: settlement Cloud Function, parimutuel math, ledger, refund/void/undo.
3. ✅ Leaderboards + polish (leaderboard doc/screen, result banners, FCM).
4. ⬜ Live dry run against a real broadcast — not yet done.

Plus, not in the original order: monetization (AdMob ads + premium IAP + UMP
consent, DESIGN.md §10) is built; signed-release CI for the Android app is
still outstanding.

Don't jump ahead to leaderboards or polish before the settlement math in step 2
has test coverage against the worked examples in DESIGN.md §4.3.

## Conventions

- Kotlin + Jetpack Compose + MVVM on Android; min SDK ~26.
- Firestore snapshot listeners for all real-time data — no polling. Every
  `GameRepository.observe*` flow is wrapped in `withListenerRetry` (capped
  exponential backoff), so a transient Firestore error doesn't permanently
  freeze a screen the way a bare `close(error)` used to.
- Anonymous Firebase Auth by default; operator role is a custom claim plus
  membership in `games/{gameId}.operatorUids`.
- **Observability:** route non-fatal failures through `util/Obs.kt`
  (`Obs.warn` / `Obs.info`) instead of a bare `Log.*` call — it logs *and*
  records to Crashlytics, so a failure on a device in the field is actually
  visible, not just in that device's own logcat. Applies especially to
  listener errors, billing, ad loads, and consent outcomes.
- **Lifecycle-aware collection:** collect StateFlows in Compose with
  `collectAsStateWithLifecycle()`, not plain `collectAsState()` — otherwise
  Firestore listeners keep running (and billing/consent/ads keep reacting)
  while the app is backgrounded.
- In-game screens share **one** game-doc listener: `GameSessionViewModel`
  (scoped to the `game/{gameId}` entry) owns it, and tab ViewModels take
  it as `gameSource` rather than calling `observeGame` themselves. Inside a
  ViewModel, `shareIn` any flow that feeds more than one chain, and tag
  per-play flows with their playId, so a new `currentPlayId` is never paired
  with the previous play's state.
- Screens with a `verticalScroll` parent must not contain lazy layouts
  (`LazyColumn`/`LazyVerticalGrid`). That crashed the player screen once;
  `BucketGrid` is deliberately non-lazy. Robolectric Compose smoke tests
  (`*ScreenTest`, plain `testDebugUnitTest`) cover the player and operator
  screens. Extend them when you change a screen's layout.
- `remember(key) { repository.observeX(key) }` a Flow before collecting it,
  never call `observe*()` directly inline in a composable — `collectAsState`/
  `collectAsStateWithLifecycle` key on the Flow *instance*, so a bare call
  rebuilds (and re-subscribes) it on every recomposition.
- Any change to the parimutuel formula, bucket lists, or lock-window default
  should update DESIGN.md alongside the code — it's the source of truth for
  *why*, this file is the source of truth for *the rules that must hold*.
