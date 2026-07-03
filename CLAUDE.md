# CLAUDE.md

Guidance for Claude Code (and any future contributor) working in this repo.
Full rationale lives in [DESIGN.md](DESIGN.md) — this file is the condensed set
of rules that must not be silently violated while implementing it.

## What this is

"Out-Coached" — a real-time Android app where players predict the next play of
a football game (run/pass + a specific outcome bucket) and wager play-credits
on it, while watching on TV or listening on radio. A human **operator** drives
the game by signaling snaps and entering results. Backend is Firebase
(Firestore + Cloud Functions + Auth). No code exists yet; DESIGN.md is the
spec being implemented.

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
8. **The operator cannot be a player-with-stakes in the same game.** Enforce
   in rules: a uid in `operatorUids` may not hold a player doc with nonzero
   stakes in that game.

## Data model quick reference

See DESIGN.md §6 for the full schema. Key structural point: wagers live at
`games/{gameId}/plays/{playId}/wagers/{autoId}` as an append-only collection,
*not* a single mutable document per player-per-play — that's what makes rule
#3 and rule #4 possible.

## Lock window

`lockWindowSeconds` is per-game config (default 10). It is a security/fairness
parameter, not a UX tuning knob — see DESIGN.md §2.3 before changing the
default or adding a way to override it per-play.

## Build order (see DESIGN.md §9)

1. Skeleton: schema + rules + operator play-state screen + player picks
   (no money moving yet).
2. Money: settlement Cloud Function, parimutuel math, ledger, refund/void/undo.
3. Leaderboards + polish.
4. Live dry run against a real broadcast.

Don't jump ahead to leaderboards or polish before the settlement math in step 2
has test coverage against the worked examples in DESIGN.md §4.3.

## Conventions

- Kotlin + Jetpack Compose + MVVM on Android; min SDK ~26.
- Firestore snapshot listeners for all real-time data — no polling.
- Anonymous Firebase Auth by default; operator role is a custom claim plus
  membership in `games/{gameId}.operatorUids`.
- Any change to the parimutuel formula, bucket lists, or lock-window default
  should update DESIGN.md alongside the code — it's the source of truth for
  *why*, this file is the source of truth for *the rules that must hold*.
