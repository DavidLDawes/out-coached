# Out-Coached — Design

Play-along "be the coach" game: while watching (TV) or listening to (radio) a live
football game, players predict the next play — run or pass, and the specific
outcome — and wager play-credits on it. A human **operator**, listening to the
lowest-latency feed available (home radio network), drives the game clock by
signaling the start of each play and entering its result afterward.

Not covered here (explicitly deferred by the product owner): tuning of the outcome
buckets (play-testing and statistical analysis later), kickoff/special-teams
predictions, real-money wagering.

> **Legal note:** everything below assumes free-to-play credits with no cash-out.
> If credits ever become redeemable, this becomes regulated gambling (state-by-state
> licensing, geofencing, KYC) and both the architecture and the Firebase ToS
> position need re-evaluation. Flagged once here, ignored elsewhere.

---

## 1. Roles

**As of §12, games are crowd-run by default, with minimal human overhead —
not the live per-play operator model this section originally described.**
§2–§11 below describe the underlying mechanics (timing, settlement, data
model) in terms of "the operator" because that's the simpler frame to
introduce them in, and those mechanics don't actually care *who* or *what*
provides a signal like `snapAt` or a play's result — only that it's
server-timestamped and rule-enforced. §12 is where the real answer to "who
provides that signal" lives. Read §2–§11 for the *mechanics*, §12 for the
*actual operating model*.

| Role | Client | Responsibilities |
|---|---|---|
| Player | Android app | Pick run/pass + outcome bucket, set stake, watch balance and leaderboards — and, under §12, also supplies the crowd signals (snap, kickoff, period markers, play type, result) that a live operator used to enter |
| Scheduling admin | Same Android app or an admin tool (§12.10, §11.7) | Creates a game ahead of time, sets its config and scheduled start — no live involvement during the broadcast |
| Monitor | Same Android app or a dedicated console (§12.9) | One person on duty at a time, watching across *all* currently-live games (not one per game) — reviews flagged plays, decides on `end_game`/`start_ot` holds, holds VOID/UNDO authority |
| Backend | Firebase (audited in §5) | Timestamping, lock enforcement, settlement math, balances, leaderboards |

The historical live, per-play "operator" role (signal snap, enter results,
mark period boundaries) is superseded by §12 as the default — it's kept as a
fallback concept only insofar as small/under-quorum games degrade to voiding
plays rather than settling them (§12.6), not by reintroducing a live human.
Whoever holds monitor authority is a trusted human and should not also play
(with stakes) in a game they have override power over (§8, anti-cheat) —
this now attaches to monitor authority, not to a per-game operator role.

---

## 2. The timing problem (core design driver)

The exact start time of a play is unknowable in advance: play clocks (25/40s),
timeouts, commercial breaks, and hurry-up offenses all move it. Broadcast delays
make it worse — TV runs ~7–50 s behind live (50 s observed at a Super Bowl);
home-network radio runs ~2–7 s behind.

**Consequence: the app cannot close betting *before* the snap on a schedule. It
must close betting *retroactively*.**

### 2.1 Retroactive lock

1. Every wager write (and every *change* to a wager) gets a **server-assigned
   timestamp**. Client clocks are never trusted.
2. When the operator hears the snap, they hit **SNAP**. The backend records
   `snapAt` (again server-assigned) and the play transitions to LOCKED.
3. The cutoff is computed backward: `cutoffAt = snapAt − lockWindowSeconds`
   (configurable per game, default **10 s**; see 2.3 for the 10 vs 15 analysis).
4. At settlement, the wager that counts for each player is **the latest revision
   with timestamp ≤ cutoffAt**. A change made after the cutoff doesn't void the
   player's wager — it simply doesn't apply; the previous in-time revision stands.
   If the player's *first* wager on the play is after the cutoff, they have no
   wager on that play (stake never leaves their balance — see §4.4).

This makes lock enforcement a pure data question ("what was true 10 s before the
snap signal?") rather than a race between an in-flight write and a lock message.
There is nothing to race: late writes land, they just don't count.

### 2.2 UX consequence: the "safe" indicator

Because the cutoff is retroactive, a player never knows the deadline in advance.
The app should make the model honest and legible:

- A pick that was placed/changed less than `lockWindow` seconds ago is shown as
  **"pending"** (e.g., amber, with a small aging ring). If the snap happens now,
  this revision won't count.
- Once a revision has aged past `lockWindow` without a snap, it flips to
  **"locked in"** (green). This is client-side cosmetics driven by the same rule
  the server applies, so it's occasionally wrong by clock skew — acceptable,
  since the server ruling is what pays.
- After the SNAP signal arrives, the play shows **LOCKED** and inputs disable.

TV viewers will routinely see "Play #47 locked" while their screen still shows
play #46 — that's inherent to the delay and should be presented matter-of-factly
(play number + game clock/period as entered by the operator), not hidden.

### 2.3 Lock window: 10 s vs 15 s

Let `d` = operator's radio delay (~2–7 s) and `r` = operator reaction time
(~0.5–1.5 s). The operator clicks at `T_snap + d + r`, so the effective cutoff
relative to the **true** snap is:

```
effective cutoff = T_snap − (N − d − r)
```

| N (window) | d=3, r=1 | d=7, r=1.5 |
|---|---|---|
| 10 s | 6 s before true snap | 1.5 s before true snap |
| 15 s | 11 s before true snap | 6.5 s before true snap |

Cheat vectors and what they can see:

- **TV viewers (the audience):** 7–50 s behind. No edge; any positive effective
  cutoff defeats them entirely.
- **Another radio listener:** same feed as the operator. With N=10 and a slow
  operator, the margin shrinks toward ~1–2 s — a colluding listener can't see
  the play develop, but could react to pre-snap audio ("they're lining up
  heavy"). N=15 keeps ≥6 s of margin even in the worst case.
- **Someone at the stadium / low-latency data feed:** sees the huddle break and
  formation, which leaks run/pass information roughly 5–15 s pre-snap. N=10
  does not reliably beat a formation read; N=15 mostly does.

**Recommendation:** ship with `lockWindowSeconds` configurable per game,
default 10 for friendly groups (more time to fiddle with picks), 15 for
anything with strangers or prizes. Also configurable: which feed the operator
uses is a policy matter — the shortest-delay feed available is always correct.

A hurry-up offense can snap ~15–20 s after the previous play ends. With result
entry taking the operator ~5–10 s, players may get only a few seconds of open
window on those plays, and with N=15 some plays will be un-bettable. That is
acceptable and correct behavior — the alternative is a cheatable window.

---

## 3. Play lifecycle

One state machine per play, driven entirely by operator actions:

```
                 operator: SNAP
   ┌──────┐    (snapAt recorded,     ┌────────┐   operator enters    ┌──────────┐
   │ OPEN │ ─────────────────────▶   │ LOCKED │ ────────────────▶    │ SETTLING │
   └──────┘  cutoff = snapAt − N     └────────┘  type + bucket       └──────────┘
      ▲                                   │                               │
      │                                   │ operator: VOID                │ settlement
      │        next play auto-created     ▼ (penalty wiped play,          ▼ function done
      │        in OPEN state         ┌────────┐  refund all)         ┌─────────┐
      └───────────────────────────── │ VOIDED │ ◀─────────────────── │ SETTLED │
                                     └────────┘   operator: UNDO      └─────────┘
                                                  (reverse + re-enter)
```

- **OPEN:** wagers accepted and freely changeable. Opens automatically when the
  previous play settles (or is voided), and at game start / after period breaks.
- **LOCKED:** snap signaled. No UI input. The operator now has a backlog to
  enter: play type (run/pass) then result bucket. This takes as long as it
  takes; players just see "waiting for result."
- **SETTLING → SETTLED:** backend computes payouts (§4), updates balances and
  leaderboards, writes an immutable result onto the play. The next play opens.
- **VOID:** for plays nullified by penalty or operator misfire (hit SNAP on a
  false start, etc.). All stakes on the play are refunded in full.
- **UNDO:** the operator can reverse the *most recent* settled play (wrong
  bucket entered, etc.). Settlement is reversed via the ledger (§6) and the play
  returns to LOCKED for re-entry. Only the latest play is undoable from the UI;
  older corrections are a manual/admin operation.
- **FLAG:** a marker the operator can drop when flags fly, purely informational
  for players ("under review") until resolved as stands / VOID.

The operator also emits **period markers** — end of Q1/Q2 (half)/Q3/Q4,
overtime start/end, and **game end** (freezes the game, publishes final
leaderboards). Markers are events on the game, not play states.

### 3.1 Outcome buckets (initial, tuning deferred)

- **Run:** loss of yards · 0 yards · 1 · 2 · 3 · 4 · 5+ yards (7 buckets)
- **Pass:** four one-off outcomes — **Incomplete · Intercepted · Sack ·
  Scramble** — plus six completion-yardage bands: **<5 · 5–7 · 8–10 · 11–15
  · 16–20 · 21+** (10 buckets total)

Operator classification rules (judgment calls the operator resolves, worth
putting in an operator help sheet):

- **Sack vs. Scramble:** both cover a called pass where the QB is forced to
  keep the ball rather than throw it. **Sack** = the QB loses yards;
  **Scramble** = the QB gains yards (0/no gain counts as a scramble, not a
  sack — a sack requires an actual loss). A QB run for a loss behind the
  line of scrimmage is a sack by NFL convention regardless of whether it
  started as a designed pass play.
- Designed QB runs, RPOs kept by the QB pre-snap, and end-arounds count as
  **run**, not scramble — scramble specifically means a called pass that
  broke down.
- **Completion-yardage bands apply only to completed passes** — total gain
  including yards after the catch, official as the radio crew announces it.
  Sacks and scrambles are their own buckets regardless of exact yardage;
  they never also get sorted into a yardage band.

Buckets live in a config document, not in code, so ranges can be tuned later
without an app release (client renders whatever bucket list the game config
carries).

---

## 4. Wagering and settlement (parimutuel)

### 4.1 What a player submits per play

One pick — a type (run/pass) and one bucket within that type — plus **two
stakes**: a *type stake* and a *result stake*. The UI defaults the two stakes
equal with a single amount field and an "advanced" split, so the common path
feels like one bet. (Rationale: the spec pools types and results separately with
independent win conditions; independent stakes fall out naturally and let a
player go big on run/pass while taking a flyer on the bucket. Easy to collapse
to a single stake later if play-testing says two numbers is too fiddly.)

> **[As-built]** The player screen's stake row puts one amount on both
> pools by default, with 10/50/100 presets and **All-in** (half the balance
> on each pool). A **Split stakes** switch exposes separate run/pass and
> bucket amounts, and All-in then keeps their proportions. The client shows
> the total commitment and blocks a submit that exceeds the balance or puts
> a nonzero stake below `minStake` on either pool. The server still clamps
> at settlement (§4.4).

Stakes are deducted from balance when the play settles, not when placed
(see §4.4). A player may skip a play entirely, or stake 0 on one of the pools.

### 4.2 Pools

Per play, exactly two pools:

- **Type pool** = sum of all type stakes (run bettors + pass bettors together).
- **Result pool** = sum of all result stakes across *all 16 buckets* (run and
  pass buckets share one pool — per spec, "the winning result bet splits all
  the result bets").

### 4.3 Payout

Winners split the whole pool pro-rata; losers lose their stake:

```
payout_i = floor( TotalPool × stake_i / TotalWinningStakes )
```

Applied independently to the type pool and the result pool. Worked example,
type pool: stakes are Run: A=100, B=50; Pass: C=200, D=50. Pool=400. Play is a
run → winning stakes=150. A gets ⌊400×100/150⌋=266, B gets ⌊400×50/150⌋=133.
C and D lose 200 and 50. Note A and B's combined winnings (399) < 400: integer
**breakage** from the floor is burned (standard parimutuel practice; keeps the
math simple and never overpays the pool).

Edge cases (all decided here so settlement is deterministic):

- **No winners in a pool** (nobody picked the winning bucket): that pool is a
  push — every stake in it is refunded. (Alternative: carry the pool over to
  the next play as a jackpot. Fun, but adds cross-play state; revisit after
  play-testing.)
- **Everyone wins:** formula degenerates to everyone getting their stake back
  (pool = winning stakes). No special case needed.
- **Voided play:** full refund of both pools.
- Credits are **integers**. Minimum stake 1, maximum stake = current balance
  (no debt). New players start with a configurable grubstake (e.g., 1,000).
- **Busted players** (balance 0): can still make picks with 0 stakes so they
  stay on the accuracy leaderboard; optionally a per-half 100-credit top-up for
  busted players so nobody sits out — config flag, default on for friendly games.

### 4.4 Deduct-at-settlement, not at placement

Stakes are *reserved* client-side for display but actually moved only during
settlement, because until the retroactive cutoff is known, we don't know which
revision of the wager counts. Settlement debits the counted stake and credits
any payout in one atomic ledger entry per player per play. The app shows
"available = balance − pending stakes" so players can't visually double-spend;
the server enforces `stake ≤ balance` at settlement (clamping to balance if a
concurrent settlement reduced it — with per-play sequencing, §6, this is rare).

---

## 5. Backend: Firebase — the audit

The proposal on the table is Firebase. Verdict up front: **a good fit for this
product at this stage, with three hard conditions.** The latency tolerance
("fair amount of latency involved", "delays are fine") is exactly the profile
Firebase serves well, and the real-time fan-out (play state, balances,
leaderboards to every phone) is its core competence.

### 5.1 What Firebase gives us cheaply

- **Real-time listeners** (Firestore snapshot listeners): play state changes,
  balance updates, and leaderboard refreshes push to all clients in typically
  200–600 ms with zero connection-management code. This is the whole
  "real-time app" requirement, solved.
- **Auth**: anonymous sign-in to start playing instantly, upgradeable to
  Google sign-in to keep a persistent identity. Custom claims gate the
  operator role.
- **Offline behavior that helps us**: Firestore's offline queue holds a wager
  written in a dead spot and syncs it later — and because `serverTimestamp()`
  is assigned *at sync time*, a delayed wager is automatically and correctly
  judged late. The platform's default behavior enforces our rule.
- **FCM** for "game starting" notifications; **Crashlytics/Analytics** for the
  later play-testing phase, which the spec explicitly anticipates.
- Near-zero ops for a nights-and-weekends project; free tier covers small
  friendly games entirely.

### 5.2 The three hard conditions

1. **All money math runs in Cloud Functions.** Security rules can validate
   writes but cannot compute parimutuel splits or maintain balances. Clients
   must never write balances, payouts, pools, or play results. Settlement,
   void/refund, undo, and leaderboard computation are Functions triggered by
   the operator's state transitions. If this discipline slips, the game is
   trivially cheatable.
2. **All timestamps are server-assigned.** Wager writes must use
   `FieldValue.serverTimestamp()`, and security rules must *enforce* it
   (`request.resource.data.placedAt == request.time`) so a client can't
   backdate a pick. Same for `snapAt`. Client clocks appear nowhere in any
   ruling.
3. **Wager history is append-only.** Changing a pick writes a new revision
   document; nothing is ever updated or deleted (rules: `allow update, delete:
   if false` on revisions). This gives the retroactive-cutoff rule its data
   ("latest revision ≤ cutoff") and gives disputes an audit trail for free.

### 5.3 Known Firebase risks, and why they're acceptable here

- **Hot-document write limits** (~1 sustained write/s per doc): a naive design
  keeps a live "pool total" counter that every wager increments — that document
  melts under a betting rush. **Mitigation: don't keep live pool totals.**
  Pools are computed once, at settlement, by reading the play's wager
  revisions. If a live "pot size" display is wanted later, use an aggregation
  query or sharded counters — cosmetic, not authoritative.
- **Read costs scale with listeners × updates.** Each player listens to ~4
  documents (current play, own player doc, leaderboard doc, game doc). At 500
  players and ~130 plays/game, that's on the order of a few hundred thousand
  reads per game — single-digit dollars. Fine. At tens of thousands of
  concurrent players, revisit (RTDB for the fan-out docs, or a WebSocket tier).
- **Cloud Functions cold starts** (100 ms–2 s): only on the settlement path,
  which the product explicitly tolerates being slow. Keep the SNAP hot path
  function-free: SNAP is a plain Firestore write by the operator; `snapAt`
  truth is the rule-enforced server timestamp, and clients react to the
  document change directly. A function *may* trail behind to compute
  `cutoffAt`, but nothing latency-critical waits on it.
- **No transactions across settlement scale?** Firestore transactions cap at
  500 writes. Settlement for hundreds of players uses batched writes driven by
  an idempotent function (see §6 sequencing) rather than one giant transaction.
  Idempotency (settlement keyed by playId, ledger entries keyed by
  playId+playerId) makes retries safe.
- **Vendor lock-in / query weakness**: real, but the domain model here (games,
  plays, wagers, ledger) is plain documents; a later migration to
  Postgres + Cloud Run is mechanical. The stats analysis the spec defers is
  better done by exporting Firestore → BigQuery (one-click extension) anyway.

### 5.4 Firestore vs Realtime Database, and alternatives considered

- **Firestore over RTDB** as the primary store: better queries (needed for
  "latest revision ≤ cutoff" and settlement scans), saner security rules,
  per-document listeners. RTDB's lower latency/cost would only matter for the
  play-state fan-out at large scale — a targeted later optimization, not a
  starting choice.
- **Custom backend (Cloud Run/Fly + Postgres + WebSockets):** more control,
  real transactions, no per-read pricing — and weeks more work: connection
  management, auth, offline handling, push. Right answer if/when this becomes
  real-money or >10k concurrent; wrong first move.
- **Cloudflare Durable Objects:** genuinely elegant fit (one object per game =
  natural serialization point for settlement), worth noting as the scale-up
  path. But Firebase's Android SDK + Auth + offline story wins for time-to-
  playable.

**Audit conclusion: proceed with Firebase** (Firestore + Cloud Functions +
Auth + FCM), holding the three conditions in §5.2 as non-negotiable review
criteria on every PR.

---

## 6. Data model (Firestore)

```
games/{gameId}
  status: scheduled | live | halftime | final
  config: { lockWindowSeconds: 10, grubstake: 1000, minStake: 1,
            buckets: {run: [...], pass: [...]}, bustedTopUp: true }
  currentPlayId, period, operatorUids: [...]

games/{gameId}/plays/{playId}          // playId = zero-padded sequence number
  state: open | locked | settling | settled | voided
  openedAt, snapAt, cutoffAt           // server timestamps
  result: { type: run|pass, bucket: "4-8" }        // written by operator
  settlement: { typePool, resultPool, typeWinners, resultWinners,
                settledAt, reversedBy? }           // written by function

games/{gameId}/plays/{playId}/wagers/{autoId}      // APPEND-ONLY revisions
  playerUid, typePick, bucketPick, typeStake, resultStake
  placedAt: serverTimestamp            // rules-enforced == request.time

games/{gameId}/players/{uid}
  displayName, balance
  stats: { typeBets, typeCorrect, typeWrong, resultCorrect }

games/{gameId}/ledger/{playId_uid}     // APPEND-ONLY, idempotency key in the id
  delta, balanceAfter, reason: settlement|refund|undo|topup, createdAt

games/{gameId}/public/leaderboard      // single doc, all clients listen
  topBalance: [ {uid, name, balance} × 10 ]
  accuracy:   { mode: "perfect-count" | "top5",
                perfectCount?, entries?: [ {uid, name, wrong} × 5 ],
                tieNote?: "17 tied at 3 wrong" }
  updatedAt
```

**Security rules, in brief:** players may only *create* wager revisions on the
current OPEN play, only with their own uid, `stake ≤ 
balance`, valid picks per the config buckets, and `placedAt == request.time`;
no updates/deletes anywhere in wagers or ledger. Operators (custom claim +
listed in `operatorUids`) may write play state transitions and results, and
nothing financial. Balances, settlements, ledger, leaderboard: Cloud Functions
only (Admin SDK bypasses rules; rules deny all client writes to these).

**Settlement sequencing:** one settlement function invocation per play,
triggered by the play document reaching `locked` + `result` present. It scans
wager revisions, filters to latest-per-player ≤ `cutoffAt`, computes both
pools, writes ledger entries and balance updates in batches (idempotent via
ledger doc IDs), updates stats, recomputes the leaderboard doc, marks the play
`settled`, and opens the next play. Plays settle strictly in sequence — the
function refuses to settle play *n* if play *n−1* isn't settled/voided — which
is what makes deduct-at-settlement (§4.4) and UNDO (reverse ledger entries of
the latest play only) safe and simple.

---

## 7. Android app

Kotlin, Jetpack Compose, MVVM, Firestore SDK with snapshot listeners (no
polling anywhere). Anonymous auth on first launch. Min SDK ~26.

### 7.1 Player: main prediction screen

The screen players live on all game. Top to bottom:

1. **Status strip:** play number, period, play state (OPEN / LOCKED / waiting
   for result / result banner), balance, and available-to-stake.
2. **Type selector:** big RUN / PASS segmented toggle. Instant switch — the
   spec calls for run↔pass being easily changed, so switching types keeps the
   stake and shows that type's bucket grid immediately.
3. **Bucket grid:** 7 tiles (run) or 10 tiles (pass), one tap to select,
   tap another to change. Grid comes from game config, not code.
4. **Stake row:** single amount stepper (+ preset chips: 10/50/100/all-in),
   expandable to the type/result split (§4.1).
5. **Pick chip with safe-indicator:** current pick shown with the pending →
   locked-in aging state (§2.2).

Selection changes write a new wager revision. Writes are debounced ~500 ms so a
player riffling through buckets doesn't spray documents; the debounce is safe
because only the final revision would count anyway — but flush immediately on
app background so a pick isn't lost.

> **[As-built]** The shipped app doesn't auto-write per selection change at
> all — `selectType`/`selectBucket`/`setStake` only touch local UI state, and
> a single wager revision is written on an explicit "Lock in pick" submit
> (`PlayerViewModel.submitPick`). Simpler, and sidesteps the debounce
> entirely; revisit this paragraph if per-selection auto-save is still
> wanted.

When the play LOCKS, inputs disable in place. When the result lands, a banner
animates: outcome, right/wrong on each pool, payout, new balance — then the
next play's OPEN state resets the grid (sticky previous pick as the default is
a play-testing question; start with no default).

Other screens: **Leaderboard** (renders the leaderboard doc; both boards,
§8), **My history** (own wagers + ledger per play — the audit trail doubles as
a feature), **Join game** (code or link).

### 7.2 Operator screen (role-gated in the same app)

Optimized for one thumb and ~zero glances away from the radio:

- **SNAP** — a huge button, half the screen, active whenever the current play
  is OPEN. Debounced against double-taps (second tap within 2 s ignored).
- **FLAG** toggle — marks the current play under review.
- **Result entry backlog:** after SNAP, the same RUN/PASS toggle + bucket grid
  the players see (muscle-memory symmetry), then a confirm tap. Two to three
  taps per play.
- **Period bar:** End Q1 · Half · End Q3 · End Game · OT — with confirm dialogs
  (these are rare and consequential; SNAP and result entry are frequent and
  must not have confirm dialogs).
- **UNDO last** (reverses the most recent settlement, §3) and **VOID play**,
  both behind a confirm.

Operator mis-taps are a *when*, not an *if* — SNAP misfire is fixed by VOID,
wrong result by UNDO. Both are first-class, not admin backdoors.

---

## 8. Leaderboards & fairness

Recomputed by the settlement function each play; one public doc (§6).

- **Top 10 by balance.** Straightforward; ties share a rank.
- **Best run/pass predictor** — fewest type-pool misses:
  - Early game, many players at 0 wrong: show `"{N} players perfect through
    {P} plays"` rather than an arbitrary top 5.
  - Once the perfect set is small enough (≤ 5) or nonempty ranks emerge, show
    top 5 by fewest wrong, with a tie line: `"…and 17 tied at 3 wrong"`.
  - The doc carries a `mode` field so the client renders the right shape
    without inferring.
  - **Known gap, deferred:** "fewest wrong" favors players who skip plays
    (skipped ≠ wrong). Fine for v1 per spec; once games exceed ~100 plays, add
    a participation floor (e.g., picked ≥ 75 % of plays) or rank by most
    *correct* — a play-testing decision.

Anti-cheat summary: server timestamps + retroactive cutoff (§2), append-only
wagers, function-only money writes, operator can't hold player balance in the
game they operate (enforced in rules: `operatorUids` may not have a player doc
with nonzero stakes in the same game). Under §12, `operatorUids` only confers
scheduling authority, and the live override power this rule really guards
against belongs to the `monitor` claim instead — the same conflict-of-interest
rule applies there too (§12.9). Collusion with a fast-feed friend is
mitigated by the lock window (§2.3), not eliminated — parimutuel pools at least
mean cheaters take money from the pool, not from the house.

---

## 9. Build order

1. **Skeleton** ✅ — Firestore schema + rules; operator screen driving the play
   state machine; player screen with picks writing revisions. No money yet —
   playable as a pure prediction game in a week-ish of evenings.
2. **Money** ✅ — settlement function (pools, payouts, ledger, balances), refund/
   void/undo paths, unit tests on the parimutuel math (the worked examples in
   §4.3 become test cases), emulator-suite tests on the cutoff rule.
3. **Leaderboards + polish** ✅ — leaderboard doc + screens, result animations,
   FCM game-start pings.
4. **Live dry run** ⬜ — not yet done. Operate a real televised game with a
   handful of friends; measure operator reaction times and revision
   timestamps against the lock window — this is where 10 s vs 15 s stops
   being theory (§2.3) and the bucket-tuning dataset starts accumulating.

Added after the fact, not part of the original four steps: **monetization**
(§10) — AdMob ads, a one-time premium ad-removal purchase, and GDPR/UMP
consent — is built. See §11 for the full list of what's still outstanding
around it and around operating real games.

---

## 10. Monetization: ads & premium

Added after the original four-phase plan (§9), once the core game was
playable. Single-listing model: everyone gets the same free app with ads; a
one-time non-consumable Play Billing purchase (`premium_upgrade`) permanently
removes them, preserving identity, balance, and history across the upgrade —
there is no separate free/premium app.

**This is real-money commerce, and it is permanently decoupled from
play-credits.** The same seriousness as the legal note at the top of this
document applies here: the premium purchase buys ad-removal and nothing else.
It must never grant, buy, or be computed from play-credits, wagers, or the
ledger, and nothing in the wagering path may read purchase/ad state beyond a
single boolean ("does this player see ads").

### 10.1 Ad placements

- **Banner:** an anchored adaptive AdMob banner docked above the in-game
  bottom nav (`GameHomeScreen`) and on the join screen, paired with an inline
  "Remove ads" button in the same spot the ad occupies — the upgrade offer
  lives exactly where the ads are, and disappears the instant a purchase
  completes (the composable emits nothing for premium users).
- **Interstitials — period-marker breaks:** shown at End Q1, Half, End Q3,
  End Game. **OT is deliberately excluded** because it resumes play rather
  than ending it; an interstitial there would interrupt a live period the
  way a mid-play interstitial would. `BreakInterstitialGate` (pure,
  unit-tested, no Android/ads imports) encodes the rules: the first observed
  period value never fires (absorbs mid-break joins, process restarts,
  rotation), repeated emissions of the same value never fire (Firestore
  listeners can repeat themselves), and fires are rate-limited to once per 3
  minutes (guards against an operator fat-fingering period buttons). An
  interstitial is preloaded ahead of time and shown only if ready; a
  not-yet-loaded ad is simply skipped for that break rather than delaying
  play resumption.
- **Interstitials — commercial breaks:** period-marker breaks are, in
  practice, a *subset* of a broadcast's real commercial breaks (end of
  quarter and halftime are themselves commercial breaks) — an NFL game runs
  roughly 16–20 commercial breaks total (8–10 per half), most of which
  weren't captured by the period-marker case above at all. §12.8 defines a
  player-driven Commercial/Game mode, using the same burst-detection pattern
  as SNAP (§12.2), that captures this much larger ad inventory. This is a
  meaningfully bigger revenue surface than the period-marker case alone —
  see §12.8's estimate.

### 10.2 Entitlement (Play Billing)

`PremiumRepository` wraps `BillingClient`: `isPremium` is a `StateFlow` seeded
from a `SharedPreferences` cache at cold start (instant, offline-safe ad
gating), then refreshed authoritatively via `queryPurchasesAsync` on every
connect — this is what makes entitlement follow the Google Play account
(not the app's Firebase identity) across reinstalls and new devices, and what
lets a refund correctly revoke it. Unacknowledged purchases are acknowledged
automatically (Play auto-refunds anything left unacknowledged for 3 days).

`PurchaseEvaluator` is a pure function from a purchase list to an
`Entitlement` (`isPremium`, tokens needing acknowledgment), kept free of any
Billing SDK types so the rule is unit-tested directly: only a `PURCHASED`
(not `PENDING`) `premium_upgrade` purchase counts.

Entitlement verification is **client-side only, by design** — stakes are
cosmetic play-credits with no cash value, so server-side receipt verification
isn't worth its ops cost at this stage. If that calculus changes, add
verification as a new check; don't repurpose the wagering backend to host it.

### 10.3 Consent (GDPR / UMP)

`ConsentManager` wraps Google's User Messaging Platform SDK per Google's
reference flow: request a consent-info update on every launch, show the form
only where required, and never request an ad until `canRequestAds` is true
(true immediately for users outside a consent region, and from cache
immediately on relaunch once consent has been gathered once). Ad
initialization lives in `MainActivity` (not `Application.onCreate`) so it sits
behind this gate. **Premium users skip the consent flow entirely** — no ads
shown means nothing to gather consent for.

A "Privacy options" link on the join screen reopens the consent form to
change or revoke choices; it's shown only when
`privacyOptionsRequirementStatus == REQUIRED` (the EEA/UK case under GDPR),
per Google's Privacy & messaging program requirements.

### 10.4 Ad account hygiene

Production AdMob app ID and ad unit IDs live in `AndroidManifest.xml` and
`app/src/main/res/values/ads.xml`. Debug builds override the ad unit IDs with
Google's public test IDs via a `src/debug/res/values/ads.xml` resource
overlay (debug resources outrank main) — debug builds must never be able to
request a real ad, since self-clicks are invalid traffic that can get an
AdMob account limited. `out-coached-web` serves `app-ads.txt` at the domain
root declaring the AdMob publisher ID, per Google's authorized-sellers
requirement.

### 10.5 What's not verifiable from the code

See §11 for the full remaining-work list — items 1–3 there are Play
Console/account setup and verification steps specific to this monetization
layer that nothing in the repo can confirm or exercise.

---

## 11. Remaining work

Concrete, unfinished items as of the ads/premium build landing. Unlike §9's
build order, this section is expected to be edited in place as items close
out — check items off or delete them rather than letting this drift into a
second, stale to-do list.

### 11.1 Play Console setup (not app code — nothing in either repo can do this)

The `premium_upgrade` one-time product referenced by `PurchaseEvaluator`
(§10.2) has to actually be **created and priced in Play Console** before the
purchase flow can succeed at all — the client only references the product
ID string; no code path creates the product itself. Two more Play Console
gates sit alongside it, both separate from any in-app toggle:

- **Data safety section** must match what `privacy.html` (out-coached-web)
  now discloses about AdMob and Billing data collection — Play's review
  checks this against the actual app behavior, not against intent.
- **Ads content declaration** (the app contains ads) must be completed
  accurately — a different Play Console form from Data safety, easy to miss.

None of these three can be verified by reading this repo; they have to be
checked directly in Play Console before a production release.

### 11.2 Debug ads prove the code path, not the AdMob account

Debug builds always resolve Google's public test ad unit IDs by design
(§10.4) — real ad unit IDs are structurally unreachable from a debug build.
That means "ads look right in debug" can only tell you the integration
compiles and calls the SDK correctly; it says nothing about whether the
**real AdMob account** is approved and actually serving. Before trusting ads
in production:

- Ship an **internal testing track** release (real ad unit IDs, real
  `APPLICATION_ID`) and confirm real ads actually render and an impression
  registers in the AdMob dashboard.
- Budget calendar time for this: new AdMob accounts/apps can require a
  review/approval period before they serve at all — don't assume the first
  internal-track build will show real ads immediately.

### 11.3 The UMP/GDPR consent flow is currently untested end-to-end

Google's UMP SDK only shows the consent form for devices it detects as
EEA/UK geography (§10.3) — a US test device will simply never see it, so
"the consent code compiles and `canRequestAds` becomes true" is not the same
as having actually verified the form itself. To exercise it for real:

- Use `ConsentDebugSettings` with a debug geography override (Google's
  supported way to force the EEA/UK path on a non-EEA/UK test device), or
- Test from a device/VPN actually located in-region.

An untested consent flow is a real compliance risk the first time an
EEA/UK player joins a game, not just a cosmetic gap.

### 11.4 The live dry run is a data-collection exercise, not just a smoke test

DESIGN.md explicitly defers two decisions to real play data rather than
guessing twice (§3.1, §2.3): the **outcome bucket list** and the **10s vs.
15s lock window**. The dry run in §9 step 4 is the point at which that data
starts existing — treat it as an instrumented exercise, not a pass/fail
check that "the app works":

- Capture each play's `snapAt` alongside an independent stopwatch time on
  the *true* snap (someone watching live TV, comparing against the
  radio-triggered SNAP), broken out **per feed type** (home radio vs.
  streaming vs. TV) — this is what turns §2.3's lock-window analysis from a
  table of assumptions into a decision backed by measurement.
- Log how often actual plays would have fallen outside a 10s vs. a 15s
  window, to make the tradeoff concrete rather than theoretical.
- Note which outcome buckets got used and how unevenly, to start informing
  whether the 7 run / 10 pass buckets in §3.1 need to be re-split.

Do this for a handful of games, not every game — it's a calibration
exercise with diminishing returns, not an ongoing operational requirement.

### 11.5 Play App Signing / keystore backup

Flagged before and worth restating because it's unrecoverable if missed:
back up the release signing keystore (and its credentials) **before** the
first Play Store upload, not after. Losing it means losing the ability to
ship updates to an already-published app — there is no recovery path once
users have installed a build signed with a key nobody has anymore.

### 11.6 Crashlytics — [RESOLVED] now wired in

DESIGN.md §5.1 anticipated Crashlytics/Analytics for this exact phase.
It's now wired: the plugin/dependency are in `app/build.gradle.kts`
(automatic crash reporting), and `util/Obs.kt` routes non-fatal failures
(Firestore listener errors, billing, ad load, consent outcomes) into
`recordException`/`log` as well as logcat, rather than a bare `Log.*` call
that only the developer's own device would ever see. This closes the
silent-operator-crash gap the operator-redundancy plan (OPERATIONS.md)
depends on being catchable.

### 11.7 No tooling to create games or assign operators

Today, creating a game and populating `operatorUids` happens only via a
dev-only seed script (`functions/src/scripts/seedGame.ts`, run against the
emulator) or a manual Firestore console edit against prod — and
`firestore.rules` deliberately locks `operatorUids` against client writes
(a game doc update can't change its own operator list), which is correct
for security but means there is currently **no way for a non-developer to
create a game or add/rotate operators for an upcoming one.** This blocks
OPERATIONS.md's staffing plan past a single manually-provisioned pilot game:
before onboarding contracted operators across multiple venues, this needs
at minimum an admin-only callable Cloud Function (or small internal tool)
to create a game and set/rotate its operator roster — see OPERATIONS.md §2
for the full context.

---

## 12. Crowd-run games — the operating model

**Status: proposed, not built, but this is the target architecture, not an
optional mode for large broadcasts only.** Everything in this section is a
design decision made ahead of implementation, the same way §3.1's bucket
list is flagged as a first pass — treat the parameters here as starting
points pending real data, not final numbers. This section **supersedes**
§1–§3's live, per-play operator description as the actual operating model:
snap timing, kickoff, every period transition, play type, result, and even
a "Commercial"/"Game" ad-display toggle all come from the players
themselves (§12.2–§12.4, §12.8). The only humans involved are whoever
schedules a game in advance (§12.10) and a **single monitor**, on duty at a
time, watching across all currently-live games rather than one per game
(§12.6, §12.9) — deliberately minimal overhead, not a smaller version of the
old per-game staffing model.

### 12.1 Motivation and role split

OPERATIONS.md's original staffing model (3–4 trusted operators per game) is
expensive to scale, especially for large or high-profile broadcasts — and,
per this decision, is no longer the plan at all. This is the actual role
split going forward:

| Stays with a human | Moves to crowd consensus |
|---|---|
| Scheduling the game ahead of time (§12.10) — per-game, one-time, no live involvement | Kickoff, and every period transition (End Q1, Half, End Q3, End Game, start/end of each OT — §12.2) |
| The monitor: one person on duty at a time, watching across *all* currently-live games, not one per game (§12.6, §12.9) | Snap timing (§12.2) |
| VOID/UNDO when something's actually wrong — monitor authority, not a per-game role (§12.9) | Play type and outcome bucket (§12.3) |

**There is no live per-game operator in this model, full stop** — not for
big broadcasts, not for small friend games. A game that's too small or too
sparse to reach the quorum a given signal needs doesn't fall back to a human
entering things manually; it falls back to voiding the affected play
(§12.6). That's a deliberate, honest tradeoff: minimal human overhead means
a small game plays in a rougher, more-voided-plays mode rather than getting
a dedicated person, and §12.6 is tuned to scale its bar down for small
games rather than leave them permanently stuck below a fixed threshold.

### 12.2 Moment-signal burst detection (snap, kickoff, and period markers)

Snap timing, kickoff, and every period transition are the same *kind* of
thing: a rare, essentially unambiguous moment that a large crowd all notices
within a couple of seconds of each other, because everyone's reacting to the
same broadcast event. All of them reuse one mechanism, generalized from the
original snap-only design:

Every client gets a button for whatever moment-signal is currently valid
(state-gated — see below). Each press writes a server-timestamped signal to
`games/{gameId}/momentSignals/{autoId}` (`playerUid`, `momentType`,
`signaledAt`). A Cloud Function watches new writes and declares the crowd
moment the instant the press count within a trailing window first crosses
threshold — the same burst-detection shape as the original snap design, now
parameterized per `momentType`:

- **`snap`** — unchanged from the original design: fires only while the
  current play is OPEN, and produces `snapAt`. **The retroactive lock math
  in §2.1 is unchanged**: `cutoffAt = snapAt − lockWindowSeconds` still
  applies; only the *source* of `snapAt` changed, from one operator's tap to
  a detected burst.
- **`kickoff`** — fires only while `games/{gameId}.status == "scheduled"`
  and the join window is open (§12.10); flips status to `live`, opens the
  first play. Low stakes if it fires a little early or late: no play can
  settle until its own `snap` burst fires independently, so a premature
  kickoff signal just opens the lobby's wagering UI slightly ahead of the
  real game, not a real play.
- **`end_q1`, `end_q3`** — fire only while `period` is `"Q1"`/`"Q3"`
  respectively; advance `period`, trigger the interstitial break
  (`BreakInterstitialGate`, §10.1).
- **`half`** — fires only while `period == "Q2"`; sets `games/{gameId}.status
  = "halftime"` and advances `period`.
- **`start_ot`** — fires only while `period == "Q4"` (or the prior OT
  period, for a second/third overtime); a **separate, independently
  burst-detected signal** from `end_game` below, not a vote between two
  options — in practice only whichever one actually happened gets any taps,
  since the crowd can plainly see whether the broadcast goes to a coin toss
  or a trophy presentation.
- **`end_game`** — fires only while `period` is `"Q4"` or an OT period;
  finalizes the game. **This one gets extra protection — see §12.9.**

**Every signal type is state-gated**: a `momentType` only counts toward its
own burst while the game is in the specific preceding state that signal is
valid for. This closes off a whole class of nonsense injection for free
(nobody can manufacture an `end_game` burst during Q1) the same way `snap`
already only counts while a play is OPEN.

**Quorum differs by consequence, not by mechanism.** `snap`, kickoff, and the
routine period markers (`end_q1`, `end_q3`, `half`) can use a *lower*
quorum/threshold than type/result voting (§12.6) — a slightly early or late
period marker costs almost nothing, unlike a wrong settlement. `start_ot` and
especially `end_game` are the exception (§12.9). If even a lenient quorum
never crosses threshold (a real transition the crowd is too sparse or slow to
signal), the fallback is the on-duty monitor manually confirming it — there
is no live operator to fall back to in this model.

### 12.3 Type and result consensus

After `snapAt`, a second reporting surface opens on every eligible client
(§12.6 defines eligibility) — visually distinct from the now-locked wager
picker, so a player can't confuse "my bet" with "what I'm watching happen."
Reports are corrigible (a player can flip run→pass and back), same
append-only pattern as wagers. Votes are tallied only when needed to check a
finalize condition — **not via a live incrementing counter document**, which
would recreate the hot-document write problem §5.3 already flagged for pool
totals. Instead, each new report triggers a function that re-scans the
latest-per-player reports for that phase and checks:

- **Type vote** finalizes on whichever comes first: a stable supermajority
  (config: `typeVoteStableShare`, e.g. 80%, held with no new reports shifting
  it for a few seconds) or a timeout (config: `typeVoteTimeoutSeconds`,
  e.g. 20s post-snap). The majority at that point becomes the official type.
- **Result vote** finalizes the same way, over the finer bucket list, with a
  longer timeout (config: `resultVoteTimeoutSeconds`, e.g. 30–45s — yardage
  takes longer to read off a broadcast than run/pass does).

Because these checks need to fire even if no *new* report ever arrives to
trigger them (a vote can stall), a scheduled function (Cloud Scheduler,
running every ~10s) sweeps currently-open type/result votes across active
games and finalizes any that have timed out — the per-write trigger alone
isn't sufficient.

### 12.4 Reporting-accuracy ledger

Runs twice per play — once against the type vote, once against the result
vote — comparing each eligible reporter's latest report to the official
outcome **and** to their own wager on that pool.

**Type vote (run/pass):** agreement earns a small credit reward (config
`reportingBonusCredits`, e.g. 3). Disagreement is penalized (lose that same
amount) only if the reporter's own wager matches their bad report — an
honest miss with no stake riding on it costs nothing.

**Result vote** has the same agree/reward, disagree-only-if-self-serving
shape, but is distance-aware: a report can be "close" to the official result
without being a real miss, and closeness is never penalized even when it
happens to match the reporter's wager.

| Distance from the official result | Outcome |
|---|---|
| Exact match | reward (`reportingBonusCredits`) |
| ≤2 positions apart on an ordinal ladder | no penalty, regardless of wager — normal misperception |
| >2 positions apart on an ordinal ladder, **and matches the reporter's wager** | penalty |
| >2 positions apart on an ordinal ladder, wager doesn't match | no penalty — honest wide miss |
| Sack ↔ Scramble (the one forgiven categorical pair) | no penalty, regardless of wager |
| Any other categorical mismatch | treated as "far" — same rule as >2 positions apart |

"Ordinal ladder" means run's 7 bands (loss/0/1/2/3/4/5+) or pass's 6
completion-yardage bands (<5/5–7/8–10/11–15/16–20/21+) — run buckets have no
categorical one-offs, so only the first three rows ever apply there. Pass
buckets add the two categorical rows: **Sack ↔ Scramble is the sole
adjacency explicitly exempted** from penalty on a wager-matching
disagreement (both are "QB forced to keep the ball," easily confused live,
per §3.1). Every other pairing among {Incomplete, Intercepted, Sack,
Scramble} — and any of those four against a completion-yardage band — is
"far," following the same rule as a >2-position ordinal miss: penalized only
if it matches the reporter's wager.

This is encoded as `games/{gameId}.config.passBucketAdjacency`, a list of
adjacent pairs (e.g. `[["sack", "scramble"]]`) — everything not listed is
"far." This resolves what an earlier draft of this section left as an open
task (a full distance table wasn't needed; the pass list turns out to have
exactly one forgiven pair, not a graded scale).

Settlement writes these as new ledger entries (`reason: "reporting_bonus" |
"reporting_penalty"`), alongside the existing `settlement` entries, once the
official type and result are both known.

### 12.5 Data model additions

```
games/{gameId}/momentSignals/{autoId}            // APPEND-ONLY — §12.2
  playerUid, momentType: kickoff | end_q1 | half | end_q3
                        | start_ot | end_ot | end_game | commercial_enter
                        | commercial_exit
  signaledAt: serverTimestamp          // rules-enforced == request.time

games/{gameId}/plays/{playId}/reports/{autoId}   // APPEND-ONLY, like wagers
  playerUid, phase: snap | type | result, value
  reportedAt: serverTimestamp          // rules-enforced == request.time

games/{gameId}/plays/{playId}
  + typeOfficial, resultOfficial       // set by the finalize functions
  + reportingFlag?: { reason, marginAtFinalize, ... }   // §12.6 audit trail

games/{gameId}
  + scheduledStartAt                   // §12.10, set at game creation
  + endGameHoldUntil?, endGameFlag?     // §12.9 grace-period state
  + adMode: game | commercial           // §12.8

games/{gameId}.config
  + snapBurstWindowSeconds, snapBurstMinReports
  + momentBurstMinReports               // §12.2 — lower bar than snap/type/result
  + endGameGraceSeconds                 // §12.9, starting guess 120s
  + joinWindowSeconds                   // §12.10, starting guess 300s (5 min)
  + typeVoteStableShare, typeVoteTimeoutSeconds, resultVoteTimeoutSeconds
  + reportQuorumMin, reportQuorumShare   // §12.6 — lesser-of, small-game scaling
  + reportMarginAutoTrust, reportMarginSuspicious
  + reportingBonusCredits
  + passBucketAdjacency                // e.g. [["sack","scramble"]] — §12.4
  + stakeConcentrationCapFraction
```

**Monitor authority is a global Firebase Auth custom claim (`monitor:
true`), not a per-game Firestore list.** `operatorUids` still exists and
still gates per-game actions, but under §12 its only remaining meaning is
*scheduling/config authority for that specific game* (§12.10) — it is no
longer who can SNAP, VOID, or enter a result. VOID, UNDO, and cancelling an
`endGameHoldUntil` (§12.9) check the `monitor` claim instead, checked
against every game the monitor might act on, not a list scoped to one.
This is the structural reason the two roles in §12.1's table need different
mechanisms: scheduling is naturally per-game, monitoring is naturally
cross-game.

New Cloud Functions: a report-write trigger (dispatches on `phase`), a
scheduled timeout sweep (§12.3), and a reporting-accuracy settlement step
that runs alongside the existing `settlePlayHandler`.

### 12.6 Sybil resistance: quorum gate, VOID on shortfall (decided)

Anonymous Firebase Auth plus a free grubstake makes a "voter" free to create
— any Sybil-resistance built on raw account count is weak by construction.
Rather than treat this as solvable outright, the design leans on raising the
cost of a fake voter, requiring a comfortable margin instead of a bare
majority before trusting the crowd unsupervised, and catching what slips
through with detection plus a monitor escalation path.

**Eligibility to report on a pool** — all three required:
1. An active stake > 0 on *that specific pool*, *that specific play* (ties
   voting rights to skin in the game — the same principle the reward/penalty
   asymmetry in §12.4 already relies on).
2. A Google-linked account, not anonymous.
3. The account was linked before the game's scheduled start (blocks
   same-day mass signup targeted at one game).

**Auto-trust the crowd result when:**
- the eligible-reporter count meets quorum, **and**
- the majority share is ≥ `reportMarginAutoTrust` (starting point: 65% — not
  a bare majority; a thin win is exactly what an adversary can most easily
  manufacture, and exactly the case where §12.4's ledger backfires, since
  colluders who *are* the majority reward each other and penalize honest
  dissenters).

**Quorum scales down for small games — this stopped being optional the
moment crowd-run became the default rather than a large-broadcast opt-in.**
A flat `reportQuorumMin` (starting point: 15) protects a huge crowd from a
small committed clique, but would leave a 20-person friend game
permanently below quorum no matter how honestly everyone reports. Quorum is
instead **the lesser of** `reportQuorumMin` **and** a fraction of that pool's
currently-eligible active players (config `reportQuorumShare`, starting
point: 60%) — large games are protected by the absolute floor, small games
get an achievable bar sized to how many people are actually there.

**Below quorum or margin: VOID and refund the play (existing mechanism) —
the only fallback, not a branch.** There is no live operator to hand this
to. A game that can't reach its (possibly small-game-scaled) quorum plays in
a degraded mode — occasional voided plays instead of settled ones — rather
than requiring a standing human to exist for it at all. This is the direct,
accepted cost of minimal operator overhead, not a gap to close later.

**Non-blocking fraud detection above quorum.** Settlement doesn't wait on
this, but flags a play for after-the-fact review (`reportingFlag` on the
play doc, feeding the monitor's queue) when: margin lands in the
`reportMarginSuspicious` band (65–75% — technically cleared but thin), the
winning side's stake is unusually concentrated in a few large wagers, or a
disproportionate share of the decisive margin came from recently-linked
accounts. The on-duty monitor (§12.9) reviews flagged plays and can reverse
via the existing UNDO path. The existing anti-cheat rule that an operator
can't hold player stakes in a game they oversee (§8) now attaches to monitor
authority — whoever is on duty shouldn't be reviewing (or overriding) a game
they have stakes in.

**Independent guardrail:** cap any single wager at `stakeConcentrationCapFraction`
of its pool's opposing stakes (starting point: 25%), bounding the maximum
payoff of a successful manipulation regardless of how the vote was won.

**What this buys, operationally:** every game runs with the same minimal
overhead — a scheduler ahead of time, one monitor on duty across everything
currently live. Large, well-attended broadcasts get a comfortable margin
above quorum almost automatically; small games get a scaled-down bar
appropriate to their size, and pay for the difference in occasional voided
plays rather than needing a dedicated person the way OPERATIONS.md's
original model required.

### 12.7 Open questions / what needs real data before shipping

- All numeric parameters in §12.6/§12.3 (quorum size, margins, burst/vote
  timeouts, stake cap) are starting guesses — treat the eventual live dry
  run (§11.4) as needing to calibrate *these* too, alongside the lock window
  and bucket list it already exists to inform.
- ~~The pass-bucket distance table (§12.4) isn't defined yet.~~ Resolved:
  Sack↔Scramble is the sole adjacency; everything else is "far" (§12.4).
- ~~Whether "exactly 2 bands off" should be penalized.~~ Resolved: ≤2 is
  never penalized, >2 is penalized only if it matches the reporter's wager
  (§12.4).
- This is a materially sized build (new subcollection, several new Cloud
  Functions, new player-facing reporting UI) — scope it as its own phase in
  §9, not a small patch, if and when it's greenlit for implementation.
- `momentBurstMinReports` (§12.2), `endGameGraceSeconds` (§12.9), and
  `joinWindowSeconds` (§12.10) are all new starting guesses, same caveat as
  above — the live dry run needs to inform these too, and specifically
  needs to observe how sparse/slow the crowd's marking of *rare* events
  (kickoff, half, end of game) is relative to the much more frequent `snap`
  signal, since a threshold tuned against snap behavior won't automatically
  be right for something that happens four or five times a game.
- ~~Whether a fully crowd-run game needs its own minimum-quorum floor to
  even be offered as a mode.~~ Resolved by making it the only mode: §12.6's
  `reportQuorumShare` scales quorum down for small games instead, so there's
  no separate "is this game eligible for crowd-run" gate to design.
- `reportQuorumShare` (§12.6) is a new starting guess (60%) with no data
  behind it at all — unlike the other tunables, there's no larger-scale
  precedent to lean on here since it only exists because crowd-run became
  the default; the dry run needs to specifically include some small-group
  test games to calibrate it, not just one large one.
- **Single-monitor capacity (new):** how many concurrent live games can one
  person realistically watch before flagged plays and grace-period holds
  start getting missed by default rather than by design? NFL Sundays cluster
  into a handful of concurrent windows (early/late/primetime), which bounds
  this somewhat, but the real number needs Phase C-style data, not a guess —
  see OPERATIONS.md.
- Whether the monitor role needs to be a rotating single seat (one person
  "on duty" per shift, handing off explicitly) or could ever be more than
  one person watching the same dashboard without becoming the old
  per-game-team model again — a staffing/process question, not an
  architecture one; see OPERATIONS.md.

### 12.8 Commercial/Game ad mode (extends §10.1)

**Status: proposed, not built.** A Commercial/Game button pair, reusing
SNAP's burst-detection pattern (§12.2) rather than the type/result
majority-vote pattern (§12.3), to capture commercial-break ad inventory that
period-marker interstitials alone miss (§10.1).

**Mechanism — hybrid personal + crowd, unlike SNAP:**
- Tapping **Commercial** shows *that player's own* preloaded interstitial
  immediately, client-side (the existing `AdsController.showInterstitialIfReady`
  plumbing — this feature mostly needs a new trigger, not new ad-serving
  code). Tapping **Game** dismisses back to the live game view immediately,
  for that player alone, unconditionally.
- Once enough distinct taps of one kind cross a threshold within a rolling
  window (`commercial_enter`/`commercial_exit` in the same
  `games/{gameId}/momentSignals` collection §12.2 uses for kickoff and
  period markers — this is the same mechanism, not a separate one), a
  function flips `games/{gameId}.adMode: "game" | "commercial"`. Every
  client already listens to the game doc, so this needs no new listener,
  just a reaction to the field flip.
- Within one confirmed commercial-mode session, the app can chain a small,
  capped number of additional preloaded interstitials (product judgment
  call — start with 1, consider up to 2–3) rather than reusing the
  period-marker case's 3-minute rate limit, which exists to space out
  *separate* breaks, not ads within one already-confirmed break.

  > **[As-built]** `CommercialBreakSession` (client): one opening
  > interstitial on the flip to commercial, plus at most **1** chained
  > interstitial, and only if the opener was actually shown and dismissed,
  > the game is still in commercial mode, a preloaded ad is ready, and the
  > player hasn't touched the wager UI within `lockWindowSeconds`. A break
  > whose opener didn't show never chains (no "late first ad"). Raise
  > `maxChained` toward 2–3 only with data.

**Lower trust bar than SNAP/type/result, deliberately.** Nothing here
affects settlement, wagers, or the ledger, so none of §12.6's quorum/Sybil
machinery is needed — worst-case abuse is an annoying extra ad, not an
exploitable financial one.

**The one real risk, and its mitigation.** Unlike SNAP (which only ever
*ends* betting), a false or malicious crowd-triggered switch to commercial
mode could hide the live game screen from a player mid-play, right as they'd
otherwise see or adjust a wager before cutoff — a fairness problem specific
to this feature. Mitigation: the **crowd-forced** switch should skip any
player who's interacted with the wager UI within roughly the last
`lockWindowSeconds` (they're plausibly watching a live play, not missing a
real break); the **personal** Commercial/Game buttons stay available to
everyone unconditionally regardless, so nobody is ever trapped in an ad
against their will.

**Illustrative revenue estimate (not a forecast).** Modeling a 3-hour game,
1,000 joined players, a placeholder 5% premium (ad-free) conversion, and
list-price AdMob ranges:

| Scenario | Commercial breaks/game | Interstitials/break | Impressions (950 eligible players) | Interstitial revenue @ $4–10 eCPM |
|---|---|---|---|---|
| Low | 16 | 1 | ~12,900 | $52–$129 |
| Mid | 18 | 1.5 | ~21,850 | $87–$219 |
| High | 20 | 2 | ~32,300 | $129–$323 |

Add the continuous banner (~$51–$205/game at this player count, unchanged
by this feature) for a combined **~$100–$530 per 1,000 players per game**,
midpoint roughly $250–$300 — against period-marker-only interstitials alone,
this addition roughly doubles total estimated ad revenue and makes
interstitials a co-equal revenue driver alongside the banner rather than a
minor add-on. Real eCPM depends heavily on geography, AdMob fill-rate ramp
for a new app, seasonal sports/holiday ad demand, and whether AdMob's
content classification treats wagering-adjacent mechanics as
gambling-adjacent (which can restrict eligible advertiser demand even though
this is legally credits-only, not real-money gambling — CLAUDE.md's own
distinction). Treat these figures as planning inputs, not a commitment.

### 12.9 The monitor: grace period, VOID/UNDO authority, and console

**One person, on duty at a time, watching across every currently-live game**
— not a per-game role, not a team reviewing the same thing together. This
is the entire live human presence in the operating model (§12.1).

**`end_game` and `start_ot` get a grace period, not instant finalization.**
They're different from the routine period markers in one important way:
finalizing a game publishes the leaderboard and freezes it (§3, §8), which
is much harder to walk back than a slightly-early `end_q1`. `end_game` (and
`start_ot`) enter a short **grace/hold period** (config `endGameGraceSeconds`,
starting guess: 120s) during which:

- The monitor's console surfaces the pending hold prominently (with a
  countdown, since this is the one place in the model where a short response
  window actually matters) and can cancel it the same way UNDO already
  reverses a bad settlement.
- The transition becomes permanent automatically once the grace period
  elapses without a cancellation. **This fails safe, not stuck**: if the
  monitor is looking at a different game when a hold comes up, the crowd's
  call simply stands — nobody is blocked waiting on a human who may not be
  watching this particular game at this particular moment. That's what makes
  a single monitor (rather than a per-game one) workable at all.

**VOID/UNDO authority belongs to the monitor claim, not `operatorUids`.**
The scheduling admin (§12.10) has no live presence in this model at all, so
VOID, UNDO, and cancelling a grace-period hold all check the global
`monitor` custom claim (§12.5) instead. The anti-cheat rule in §8 (can't
hold player stakes in a game you have override power over) attaches to
monitor authority accordingly — whoever is on duty shouldn't have stakes in
any game they might act on while on shift.

**The monitor console** (a new admin surface, not yet designed in detail)
needs, at minimum:
- A list of currently-live games with a basic health signal per game —
  distinguishing "no snap burst in a while because of a real stoppage
  (injury, replay review)" from "no snap burst because the crowd's
  disengaged or something's broken" is mostly a matter of showing recency
  of `momentSignals` activity next to the game's own pacing, not a solved
  problem worth over-engineering up front.
- The flagged-play queue from §12.6, reviewable at whatever pace, with
  VOID/UNDO actions available inline.
- Pending `end_game`/`start_ot` holds, prominently, with the countdown to
  auto-finalization and a one-tap cancel.

**One real limitation this plan is honest about, not solving here:** UNDO
only reverses the *most recently settled* play (§3, CLAUDE.md rule #5). A
flagged play the monitor gets to during a slower review pass, after several
more plays have since settled on top of it, isn't cleanly reversible through
that mechanism — this needs either a much tighter review cadence than
"whenever," or a broader manual/admin correction path than exists today. Not
resolved by this section; see OPERATIONS.md.

### 12.10 Scheduled games and the join window

**The scheduling admin's entire job is administrative, and happens well
before the broadcast**: create the game, set its config (buckets, lock
window, grubstake — §6, plus §12.6's `reportQuorumMin`/`reportQuorumShare`
if this game's expected size warrants tuning them), and set
`scheduledStartAt`. Nothing about this role is live — there is no reason for
whoever schedules a game to be present, let alone watching, once it starts.
Players can join starting `scheduledStartAt − joinWindowSeconds` (config,
starting guess: 5 minutes) — creating a player doc, getting their grubstake,
seeing who else has joined — but nothing wagerable exists yet.

**The scheduled time is a join-window gate, not the actual kickoff.** Real
broadcasts don't start exactly on schedule (pre-game ceremonies, weather,
network overruns), so `kickoff` stays crowd-detected (§12.2) rather than
firing automatically at `scheduledStartAt` — consistent with this whole
design's underlying principle (§2) of trusting what's actually observed to
happen over what was scheduled to happen.

This is what makes §11.7's previously-flagged gap load-bearing rather than
just an inconvenience: **a game literally cannot exist for players to join
under this model without the game-creation/scheduling tool that gap
describes.** Closing §11.7 is a prerequisite for this whole section, not an
optional nicety — there is no manual fallback once live operators are gone
entirely.
