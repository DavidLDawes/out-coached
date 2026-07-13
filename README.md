# Out-Coached

A real-time "be the coach" game for football fans. While you watch on TV or
listen on the radio, you predict what happens on the next play — before it
happens — and wager play-credits against everyone else playing along.

Full design and rationale: **[DESIGN.md](DESIGN.md)**. Staffing and running
real-world game operators (redundancy, training, remote/international games):
**[OPERATIONS.md](OPERATIONS.md)**. Implementation plan for crowd-run games
(DESIGN.md §12): **[PLAN.md](PLAN.md)**.

## How a play works

1. **Pick.** Choose **run** or **pass**, then a specific outcome bucket:
   - Run: loss of yards, 0, 1, 2, 3, 4, or 5+ yards.
   - Pass: interception, sack, scramble, incompletion, loss of yards, 0,
     1–3, 4–8, 9–15, or 16+ yards.
   - (These buckets are a first pass — see DESIGN.md §3.1 — and will be
     tuned later with play-testing and stats, not guessed at again by hand.)
2. **Stake.** Put play-credits behind your pick. You can change your mind
   right up until the play starts.
3. **Lock.** A live human **operator**, listening to the lowest-delay feed
   available (usually home radio), taps a button the instant the ball is
   snapped. Because broadcast delay varies wildly — a few seconds on radio,
   up to ~50 seconds on TV during a Super Bowl — there's no way to schedule a
   countdown in advance. Instead, locking works backward: whatever your latest
   pick was at least N seconds (configurable, default 10) before the snap is
   the pick that counts. Change your mind after that and the app just keeps
   your last in-time pick — nothing is voided, you just can't get a fresh look
   at the play.
4. **Result & payout.** The operator enters what actually happened (run/pass
   and the bucket). Everyone's wagers are pooled and split pari-mutuel style:
   winners split the entire pool for that pool in proportion to their stake;
   losers lose their stake. This happens twice per play — once for the
   run-vs-pass pool, once for the specific-outcome pool — since those are two
   independent bets.

## Why an operator, not automatic detection

Nobody's parsing video or a play-by-play API in real time here — a person
following the broadcast clicks a button at the snap and types in the result
afterward. This keeps the system honest about what it actually knows (nothing,
until a human says so) and sidesteps a much harder, flakier problem (automated
play detection) that isn't needed to make the game work.

## What's tracked

- **Everyone's credit balance**, updated after every play settles.
- **Leaderboards**: top 10 by balance, plus a separate "best coach" board
  for prediction accuracy (fewest wrong run/pass calls) — shown as a simple
  perfect-record count early in a game, shifting to a top-5-with-ties view
  once the field narrows.
- A full **audit history** of every pick, change, and payout, since money
  math and lock timing both depend on being able to show your work.

## Status

**Phases 1–3 (skeleton, money, leaderboards/polish) done, plus ads &
premium.** [DESIGN.md](DESIGN.md) is the spec; [CLAUDE.md](CLAUDE.md) has the
condensed rules an implementation must not violate (server-authoritative
timestamps, append-only wagers, retroactive locking, money math only in the
backend). Kotlin + Jetpack Compose app in `app/`; the Firebase backend
(Firestore rules + Cloud Functions) lives in a separate sibling repo,
**out-coached-backend** — split because it's a different toolchain
(TypeScript/Node vs. Kotlin/Gradle) with its own deploy path. See DESIGN.md
§5 for why Firebase.

What exists: data models, Firestore repository wiring, player pick screen,
operator SNAP/result-entry/void/period-marker screen, leaderboard screen,
join-game flow, settlement/void/undo (backend), FCM game-live notifications
and result banners, a free-with-ads / one-time-premium monetization layer
(AdMob banner + break-only interstitials, Play Billing "remove ads" purchase,
UMP consent flow) — see DESIGN.md §10 — and the crowd-run client (DESIGN.md
§12): moment/snap signal buttons, type/result reporting, and a role-gated
monitor console (`ui/monitor/`) for cross-game VOID/UNDO/cancel-hold, backed
by the same-named Cloud Functions in out-coached-backend. Crashlytics is
wired for both automatic crash reporting and manual non-fatal recording (see
`util/Obs.kt` — route observability through it rather than a bare `Log.*`
call on any listener, billing, ads, or consent failure). The app runs against
the live `out-coached` Firebase project; `app/google-services.json` is
gitignored (see out-coached-backend's README for emulator-based local dev).

## Build & test

```
./gradlew lintDebug testDebugUnitTest assembleDebug
```

CI copies `app/google-services.json.ci` (a placeholder) over the real,
gitignored `app/google-services.json` before building — see
`.github/workflows/ci.yml`. The same three tasks run in CI on every PR.

**Remaining:** see DESIGN.md **§11 (Remaining work)** for the full, kept-current
list — Play Console setup gates, verifying ads/consent against the real
account rather than debug, instrumenting the live dry run as a data-collection
exercise, keystore backup, and game/operator provisioning tooling. Also:
signed-release build/CI for the Android app isn't set up yet (CI currently
only builds and tests debug), and the known scoring gap in DESIGN.md §8
("fewest wrong" rewards skipping plays) is deferred pending longer games.
