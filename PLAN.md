# Crowd-Sourced Operation — Implementation Plan

Build plan for DESIGN.md §12 (crowd-run games): the work items, their order,
which repo each lands in, and how each gets tested before anything is
trusted with real settlement. DESIGN.md §12 is the *what/why*; this is the
*in what order, and how we know it works*. OPERATIONS.md covers the human
side (monitor staffing, rollout phases); this plan's stages CR-0 through
CR-5 are the engineering track that OPERATIONS.md's phases run on.

**Ground rules inherited from CLAUDE.md, restated because every stage below
touches them:** all money math stays in Cloud Functions; all timestamps are
server-assigned and rule-enforced; signals and reports are append-only;
settlement stays idempotent and strictly sequential. Nothing in this plan
relaxes any of those — the crowd replaces *who supplies inputs*, never *who
computes outcomes*.

---

## Rollout mechanism: `crowdMode` per game

Everything ships behind a per-game config field, not an app-release toggle:

```
games/{gameId}.config.crowdMode: "off" | "shadow" | "live"
```

- **`off`** — today's behavior, unchanged. Operator screen drives the game.
  Existing games and tests keep working through the entire build.
- **`shadow`** — players see and use the full crowd UI (signal buttons,
  reporting surface); every signal and report is recorded; burst detection
  and consensus run and write their *would-be* decisions to a shadow field —
  but the operator screen remains authoritative and nothing crowd-derived
  drives state or settlement. This is how thresholds get calibrated against
  reality before they're trusted (OPERATIONS.md Phase A).
- **`live`** — crowd signals drive everything per §12; the operator screen's
  live controls are inert for that game.

The old operator screen is **kept, not deleted**, until `live` has run real
games cleanly: it's the shadow-mode reference, the emulator-test driver, and
the only way to run `off`-mode games during transition. Removing it is the
last item in this plan, not a side effect of the first.

---

## Stage CR-0 — Foundations (backend + tooling, no client changes)

Prerequisites everything else sits on. All in **out-coached-backend** except
where noted.

1. **Schema + security rules** for the two new append-only collections:
   - `games/{gameId}/momentSignals/{autoId}` — create-only, own uid,
     `signaledAt == request.time`, `momentType` from the allowed enum, and
     **state-gated per §12.2** (a signal only accepted while the game/play is
     in that signal's valid preceding state — rules can read the game doc for
     this the same way wager rules already do).
   - `games/{gameId}/plays/{playId}/wagers`-style rules for
     `plays/{playId}/reports/{autoId}` — create-only, own uid,
     `reportedAt == request.time`, plus the §12.6 eligibility checks that are
     enforceable in rules (stake > 0 on that pool via the player's latest
     wager is *not* cheaply checkable in rules — enforce eligibility at
     tally time in the function instead, and keep the rule to
     authenticated + Google-linked + own-uid + timestamp).
   - `update, delete: if false` on both, same as wagers/ledger.
2. **Config fields** added to the game-config type and seed script
   (`types.ts`, `seedGame.ts`): everything in §12.5's config block, with the
   §12 starting values as defaults, plus `crowdMode: "off"` as the default.
3. **Game scheduling callable** — closes DESIGN.md §11.7, which §12.10 makes
   load-bearing: an admin-only callable Cloud Function `scheduleGame`
   (create game doc + config + `scheduledStartAt`; joinable from
   `scheduledStartAt − joinWindowSeconds`). Admin = existing operator custom
   claim for now; no new UI — invoke via a small script the way `seedGame`
   works today. A friendlier surface can come later; the function is the
   load-bearing part.
4. **`monitor` custom claim + grant script** (§12.5, §12.9) — a
   set-custom-claim admin script (same shape as the existing operator-claim
   setup), and rules/handler checks that VOID, UNDO, and hold-cancel accept
   the `monitor` claim. `operatorUids` keeps working for these during
   transition (`off`/`shadow` games still need it); the §12.5 narrowing of
   `operatorUids` to scheduling-only happens at CR-5, not here.
5. **Crashlytics wired into the Android app** (out-coached; DESIGN.md
   §11.6). Unsupervised crowd-run games without crash visibility can't be
   debugged — OPERATIONS.md already calls this blocking, and shadow mode
   (CR-5) is pointless if client-side signal failures are invisible.

**Tests:** rules covered by emulator tests (signals rejected in wrong state,
mutation rejected, wrong-uid rejected); `scheduleGame` covered by an
emulator test creating a joinable game end to end.

**Exit criteria:** a game can be scheduled by script, joined during its join
window, and accept state-valid signals/reports that nothing consumes yet.

---

## Stage CR-1 — Pure decision logic (backend, no Firebase imports)

Per out-coached-backend's convention (CLAUDE.md there: pure math in modules
with no Firebase imports, mirroring `settlement.ts`), every decision §12
makes becomes a pure, unit-tested function *before* any trigger wiring:

1. **`burst.ts`** — burst detection over a list of `(uid, timestamp)`
   signals: rolling-window threshold crossing, parameterized per
   `momentType` (§12.2). Also the Commercial/Game variant (§12.8) — same
   math, different signal types and threshold.
2. **`quorum.ts`** — eligibility filtering (stake > 0 on the pool,
   Google-linked, linked-before-start) and the quorum computation:
   lesser-of `reportQuorumMin` and `reportQuorumShare × eligibleActive`
   (§12.6), plus the margin evaluation (`reportMarginAutoTrust`,
   `reportMarginSuspicious` band) and the flag-reason outputs (thin margin,
   stake concentration, new-account share).
3. **`consensus.ts`** — type/result vote tallying from latest-per-player
   reports, stable-supermajority-or-timeout finalize rule (§12.3).
4. **`reportingLedger.ts`** — the §12.4 reward/penalty table: exact match,
   ordinal distance ≤2 forgiven, >2 penalized only if wager-matching,
   `passBucketAdjacency` (Sack↔Scramble) forgiven, other categorical
   mismatches "far". Every row of §12.4's table becomes a named test case,
   the same way §4.3's worked examples became `settlement.test.ts`.

**Tests:** Vitest, exhaustive on the tables and edge cases (burst exactly at
threshold, quorum of 1, 50/50 vote at timeout, reporter with no wager,
premium/ineligible reporters excluded). This stage is where §12's rules stop
being prose — any ambiguity found here gets resolved by updating DESIGN.md
alongside, per the repo convention.

**Exit criteria:** every §12.2/§12.3/§12.4/§12.6 decision is a pure function
with tests; no Firestore anywhere.

---

## Stage CR-2 — Cloud Functions wiring (backend)

Connect CR-1's logic to Firestore, following the existing thin-wrapper
pattern (`index.ts` triggers → `handlers.ts` logic):

1. **Signal trigger** — `onDocumentCreated` on `momentSignals`: load the
   trailing window, run `burst.ts`, and on threshold apply the transition
   for that `momentType` (set `snapAt`, flip `status`/`period`, set
   `adMode`, or open an `end_game`/`start_ot` hold per §12.9). In `shadow`
   mode, write the would-be decision to a `shadowDecision` field instead of
   applying it.
2. **Report trigger** — `onDocumentCreated` on `reports`: re-scan
   latest-per-player, run `consensus.ts` + `quorum.ts`, finalize
   `typeOfficial`/`resultOfficial` when the finalize condition holds
   (auto-trust) — or VOID the play on quorum/margin shortfall at timeout.
   Feeds the existing settlement path: in `live` mode the finalized
   type/result is what `settlePlayHandler` settles against.
3. **Scheduled sweep** (Cloud Scheduler, ~10s): times out stalled votes,
   expires grace-period holds into permanence (§12.9's fail-safe), and
   closes the join-window/kickoff edge cases — §12.3 is explicit that the
   per-write trigger alone can't finalize a stalled vote.
4. **Reporting-accuracy ledger step** — runs inside settlement (same
   idempotency scheme: ledger doc IDs keyed so retries can't double-pay;
   `reason: reporting_bonus | reporting_penalty`), per §12.4.
5. **Hold-cancel callable** — monitor-claim-gated cancel of a pending
   `end_game`/`start_ot` hold (§12.9), alongside the existing
   `undoLastSettlement` pattern.

**Hot-document discipline (§5.3, §12.3):** no live counters anywhere —
bursts and tallies are computed by scanning the relevant window/reports at
trigger time. If trigger-frequency cost becomes a problem at scale, batch
within the trigger; never introduce an incrementing counter doc.

**Tests:** emulator suite with synthetic crowds — a burst of N signal writes
from distinct uids, full play lifecycle driven entirely by synthetic
signals/reports (kickoff → snap → type/result votes → settlement including
reporting bonuses), quorum-shortfall → VOID, grace-period hold → expiry and
→ cancel, and a shadow-mode test proving nothing state-changing happens.

**Exit criteria:** a complete game can run in the emulator with zero
operator writes — every transition and settlement driven by synthetic
crowd input — and the same game in `shadow` mode leaves state untouched
while recording every would-be decision.

---

## Stage CR-3 — Player client (out-coached, Android)

1. **Moment-signal buttons** — one contextual button surface that renders
   whatever signal is currently valid (SNAP during an open play; KICKOFF
   while scheduled; END Q1/HALF/END Q3/END GAME/OT per period state). The
   state-gating mirrors the rules-side gating, so a stale client's tap is
   rejected server-side rather than corrupting anything.
2. **Type/result reporting surface** — appears after `snapAt`, visually
   distinct from the (now locked) wager picker per §12.3; corrigible until
   the vote finalizes; renders from config buckets (never hardcoded, rule
   #7).
3. **Commercial/Game buttons** (§12.8) — immediate personal interstitial
   show/dismiss via the existing `AdsController` plumbing, plus reaction to
   the `adMode` flip on the game doc listener, with the
   recent-wager-interaction skip (§12.8's fairness mitigation).
4. **Join-window lobby** — joinable from `scheduledStartAt −
   joinWindowSeconds`, shows who's joined, nothing wagerable until kickoff
   (§12.10).
5. **Reporting-bonus visibility** — the existing result banner extends to
   show reporting bonus/penalty ledger lines, since §12.4's incentive only
   works if players can see it happening.

All of it renders only when `crowdMode != "off"`, so existing games are
untouched. ViewModel logic (button state-gating, reporting-surface state
machine) gets the same MockK/Turbine unit-test treatment as the existing
ViewModels.

**Exit criteria:** against the emulator, a phone (or a few) can drive a
scheduled game end to end with no operator screen involvement.

---

## Stage CR-4 — Monitor console (out-coached, Android; role-gated screen)

V1 is a role-gated screen in the existing app (the same pattern as the
operator screen), not a separate web app — cheapest path, reuses auth and
listeners; a web console is a later upgrade if monitoring from a desk
demands it. Gated on the `monitor` custom claim. Per §12.9:

1. **Live-games list** with a per-game health line: recency of
   `momentSignals` activity vs. the game's own pacing (surfacing "quiet
   because stoppage" vs. "quiet because broken" is a display of recency
   data, not an inference engine — deliberately not over-built).
2. **Flagged-play queue** (§12.6's `reportingFlag`s across all live games)
   with inline VOID/UNDO.
3. **Pending holds** — `end_game`/`start_ot` grace periods, prominent, with
   countdown and one-tap cancel (the one time-critical monitor action).
4. **FCM ping to the monitor** on new hold/flag — monitors shouldn't have to
   stare at the screen to catch a 120-second window (reuses the existing
   notifications plumbing).

**Known limitation carried, not solved (per §12.9/OPERATIONS.md):** UNDO
only reverses the most recently settled play. The console surfaces older
flagged plays as review items but can't mechanically reverse them; a deeper
correction path is explicitly out of scope for this plan and stays on
OPERATIONS.md's open-questions list.

**Exit criteria:** one person, one device, can watch several concurrent
emulator games, get pinged on a hold, and cancel it in time.

---

## Stage CR-5 — Shadow calibration → live pilot → cleanup

The OPERATIONS.md Phase A/C handshake, in engineering terms:

1. **Shadow runs** — real broadcasts, `crowdMode: "shadow"`, a developer
   driving the operator screen as reference. Collect: crowd `snapAt` vs.
   operator `snapAt` per play; would-be type/result decisions vs. operator
   entries; burst threshold near-misses; rare-event (kickoff/half/end)
   signal sparseness vs. `snap` (§12.7 flags this explicitly — rare-event
   thresholds can't be assumed from snap behavior). Include at least one
   small-group game specifically to calibrate `reportQuorumShare` (§12.7).
2. **Threshold calibration** — adjust the §12.5 config starting guesses from
   shadow data; record the reasoning in DESIGN.md §12.7 (checking off its
   open items) the same way lock-window analysis lives in §2.3.
3. **Live pilot** — first `crowdMode: "live"` games with a monitor on duty
   and shadow-quality logging still on. Small grubstake/low-stakes config
   until VOID rates and flag rates look like the shadow data said they
   would.
4. **Cleanup** — narrow `operatorUids` to scheduling-only in rules (§12.5's
   end state), retire the operator screen's live controls (keep VOID/UNDO
   behind the monitor claim), update DESIGN.md §1/§7.2 and OPERATIONS.md to
   drop transition-era caveats, and check §11.7 off in DESIGN.md §11.

**Exit criteria:** a real broadcast game settled entirely from crowd input,
with a monitor as the only human, and post-game review showing no
uncaught wrong settlements.

---

## Order of work and what can parallelize

```
CR-0 (foundations)
 ├─ CR-1 (pure logic)          ← parallelizable with CR-0 items 3–5
 │   └─ CR-2 (functions)
 │        └─ CR-3 (player UI)  ← CR-4 can start once CR-2's flags/holds exist
 │             └─ CR-4 (monitor console)
 │                  └─ CR-5 (shadow → live → cleanup)
```

CR-1 has no Firebase dependencies at all and can start immediately. CR-3
and CR-4 are both client work against CR-2's contracts and can proceed in
parallel once those contracts exist in the emulator.

Each stage lands as one or more PRs per the branch+PR workflow; every PR
touching §12 behavior updates DESIGN.md alongside if it resolves or changes
a design decision (repo convention).

## Explicitly out of scope for this plan

- Server-side receipt verification, real-money anything (CLAUDE.md).
- A web-based monitor console (v1 is the Android role-gated screen).
- The deeper-than-UNDO correction path for old flagged plays
  (OPERATIONS.md open question).
- Play Store release work (DESIGN.md §11.1–§11.5) — proceeds on its own
  track; nothing here depends on it, and only CR-5's live pilot benefits
  from a wide install base.
