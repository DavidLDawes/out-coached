# Out-Coached — Operations Plan (preliminary)

How to staff, train, and run the humans behind a game — at scale, across
multiple local markets, with redundancy. This is a first draft for
discussion, not a committed plan; it will need revision once preseason
trials produce real data.

**As of DESIGN.md §12 (proposed, not built), there are two humans-in-the-loop
models, not one**, and this plan now needs to cover both:

- **Live-operator games** (§1–§5 below) — the original model. A small,
  per-game team of trusted humans runs the whole game live: SNAP, result
  entry, period markers. This stays the default for any game too small to
  meet §12.6's quorum.
- **Crowd-run games** (§1a, §5a below) — DESIGN.md §12's proposed model for
  games large enough to trust the crowd. No live per-game staff at all: just
  someone who scheduled the game ahead of time (§12.10), and a small, shared
  **moderation pool** who review flagged or stalled events across *many*
  concurrent games asynchronously, not one game each.

Most of the domestic-market staffing plan (§3, §4, §5) is still written
around live operators, since that's the only mode that exists today and the
one the near-term dry run (§11.4) will actually exercise. The crowd-run
model changes the *shape* of the staffing problem enough that it gets its
own sections rather than a footnote.

---

## 1. Why redundancy is required, and what it costs to support (live-operator games)

One operator per game is a single point of failure: a dropped connection, a
dead phone, or someone getting sick stops the game for every player mid-play.
**Target: 3–4 operators assigned per game**, not all active at once — one
primary, one or two hot backups, optionally an in-stadium spotter.

The good news: the schema already supports this without new engineering.
`games/{gameId}.operatorUids` is a list, not a single uid (DESIGN.md §6), and
the play state machine makes concurrent operators safe **by construction**:
SNAP transitions a play OPEN → LOCKED, and Firestore rules only allow that
transition once per play. If two operators both listen to the same broadcast
and both reach for SNAP, whichever write lands first wins; the second is
simply rejected by the state check — there is no double-snap, no race to
resolve by hand. Same logic covers result entry and period markers.

**One real UI gap this surfaces:** right now a "too late, already snapped"
rejection likely looks like a silent no-op to the operator who didn't win the
race. Before running with multiple *simultaneously watching* operators (as
opposed to backups who only take over when the primary is confirmed down),
add a visible "Snapped by another operator" state so a backup doesn't think
their own app is broken.

### Suggested per-game roles

| Role | Count | Job |
|---|---|---|
| Primary operator | 1 | Runs the whole game: SNAP, result entry, period markers |
| Hot backup | 1–2 | Watching/listening live, phone in hand, silent unless primary drops out |
| In-stadium spotter (optional) | 0–1 | Attends the game in person; can at minimum hit SNAP and mark period boundaries if all remote operators lose feed simultaneously — doesn't need to enter results if a remote backup can do that from replay/stats |

Backups should use a **different feed where possible** (e.g., primary on
home radio, backup on a separate radio or a streaming app) so a single
point of failure (one station's stream, one person's home internet) doesn't
take out the whole redundancy plan at once.

---

## 1a. The moderation pool (crowd-run games)

Under DESIGN.md §12, a crowd-run game needs no live per-game staff at all —
kickoff, every period transition, snap timing, and play/result reporting all
come from the players themselves. What replaces the live-operator team isn't
a smaller version of the same job; it's a **different job**, shared across
many games at once:

- **Fast tier — `end_game`/`start_ot` grace-period holds (§12.9).** These
  are rare (once or twice per game) and, importantly, **fail safe**: if
  nobody reviews a hold within `endGameGraceSeconds` (~120s starting guess),
  it just finalizes and the crowd's call stands — there's no game left
  stuck waiting on a human. This means the moderation pool doesn't need
  guaranteed 100% live coverage of every game's ending; it needs enough
  people spot-checking a dashboard that a genuinely bad hold has a
  reasonable chance of getting caught, not a certainty. A small rotation
  (think low single digits, not one person per game) can plausibly cover a
  busy Sunday's worth of concurrent endings this way.
- **Slow tier — flagged-play review (§12.6).** Plays with a thin
  auto-trust margin, unusual stake concentration, or a suspicious
  concentration of recently-linked accounts get queued for after-the-fact
  review, with no clock running — this is genuinely async, reviewable in a
  daily or weekly batch, using VOID/UNDO if something real turns up.
  **Caveat inherited from CLAUDE.md/DESIGN.md §3: UNDO only reverses the
  *most recently settled* play** — a flagged play discovered days later,
  after several more plays have settled on top of it, isn't cleanly
  reversible through the existing UI mechanism. Batch review needs either a
  tighter review cadence (daily, not weekly) or a broader manual/admin
  correction path than UNDO currently provides — flagging this as a real
  gap, not solved by this plan.

**This is the actual staffing win DESIGN.md §12 is for.** A handful of
moderation-pool people, reviewing dashboards rather than listening to
broadcasts, can plausibly cover far more simultaneous games than the
3–4-operators-per-game model ever could — that ratio is the whole point of
building the crowd-run mode, not just an incidental cost saving.

**Trust bar is at least as high as operators, arguably higher.** Moderators
retain VOID/UNDO authority and the power to cancel an `end_game`/`start_ot`
hold (DESIGN.md §12.9) — the anti-cheat conflict-of-interest rule (§8: can't
hold stakes in a game you have override power over) now attaches to
whichever games a given moderator reviews, not to `operatorUids`. Vet
accordingly.

**Different skill profile than a live operator.** A live operator needs to
know football and tolerate the tedium of a full broadcast. A moderator is
reading margin percentages and stake-concentration numbers off a dashboard —
football knowledge helps but isn't required the way it is for a live
operator. **Recommendation: start by cross-training a subset of your most
experienced, already-vetted live operators onto the moderation pool**, since
they already understand the rules and are already trusted, rather than
standing up an entirely separate hiring pipeline before the crowd-run model
has any real usage to justify it. Broaden recruiting for the pool
independently, later, once it's proven out.

---

## 2. Engineering gaps to close before this scales past one-off manual setup

These aren't in the current build order (DESIGN.md §9) because nobody needed
them yet with a single self-operated game. They become blocking once you're
provisioning games and rosters across multiple venues on a recurring basis —
and, per DESIGN.md §12.10, some of them stop being optional the moment any
game is meant to run crowd-only:

1. **No game/operator provisioning tool exists.** Today, creating a game and
   populating `operatorUids` happens only via a dev-only seed script
   (`functions/src/scripts/seedGame.ts`) run by hand against the emulator, or
   a manual Firestore console edit against prod. Rules also lock
   `operatorUids` against client writes (`firestore.rules` — a game doc
   update can't change its own `operatorUids`), which is correct for
   security but means there is currently **no way for a non-developer to
   add or rotate operators for an upcoming game.** DESIGN.md §12.10 makes
   this **load-bearing, not just inconvenient**: a crowd-run game literally
   cannot exist for players to join without a tool to schedule it
   (`scheduledStartAt`, config, join window) ahead of time.
2. **No crash/error visibility.** DESIGN.md §5.1 anticipated Crashlytics for
   the play-testing phase; it isn't wired in yet. With operators spread
   across cities, "the app crashed" and "nobody snapped because the play
   never happened" look identical from the player side. This needs to exist
   before trusting redundancy to catch real failures rather than just
   theoretical ones.
3. **No backup-handoff protocol or signal** (live-operator games). The app
   doesn't know who the "active" operator is among the 3–4 assigned — that's
   a human coordination problem today (see §5). At minimum, worth a
   lightweight in-app indicator of which assigned operators are currently
   viewing the operator screen, so a backup can tell at a glance whether the
   primary is still there.
4. **No moderation-pool tooling** (crowd-run games, new). DESIGN.md §12.6's
   flagged-play queue and §12.9's grace-period holds both assume someone
   gets notified and has somewhere to review them — neither the
   notification path nor a review dashboard exists yet. This is the crowd-run
   equivalent of gap #3 above, and blocks §1a the same way #1 blocks live
   staffing at scale.
5. **Operator help sheet doesn't exist yet as a document**, only as a note
   in DESIGN.md §3.1 (scramble/sack/run-vs-pass judgment calls). This is a
   training deliverable, not code — see §6. A parallel **moderator
   quick-reference** (how to read the §12.6 flags, when to cancel a §12.9
   hold, how VOID/UNDO's "most recent play only" limit constrains batch
   review) is a second, related deliverable.

None of these are large, but they're real gaps, not staffing/process
questions — flagging them separately so they don't get lost inside the
staffing plan below.

---

## 3. Staffing approach (live-operator games)

**Model: part-time local contractors, not employees.** Per-game or
per-season agreements, likely 1099/independent-contractor in the US. Exact
structure needs legal input before any money changes hands — this plan
assumes that review happens before contracts are signed, not after.

**Sourcing, per local market (e.g., Denver for Broncos home games):**
- Sports-radio call-in communities and local sports bars/fan groups — people
  who already listen to every home game on radio are the ideal candidate
  pool; the job is close to what engaged fans already do for free.
- Local college sports-broadcasting or journalism programs, if a student
  labor pool is wanted (schedules may conflict with games, but rates would
  be lower).
- Retiree/flexible-schedule fans as a second pool — home-game radio timing
  is predictable and recurring, which suits a standing part-time role well.

**Trust and vetting.** The operator role is explicitly trusted in the design
(DESIGN.md §1: "a trusted human"; §8 anti-cheat: an operator can't hold a
player position with stakes in the same game). Recommend:
- Light vetting: identity verification, references, a short paid trial run
  on a non-live/practice game before being scheduled solo.
- Enforce the existing anti-cheat rule operationally, not just in rules code:
  contracted operators should be contractually barred from playing (with
  stakes) in any game they could operate, not just the one they're assigned
  to that day.

**Pay structure (starting point, needs real numbers):** a flat per-game rate
for the primary, a lower standby rate for backups (paid for availability,
not just active work — the whole point is they may do nothing), and a
reliability bonus/retention incentive for a full season of no-shows. Backups
who never have to step in are not wasted spend; they're the redundancy
being paid for.

**The moderation pool (§1a) is staffed differently — see §1a directly** for
sourcing (cross-train existing operators first), vetting (same bar or
higher), and why it isn't priced the same way (shared across many games,
not per-game).

---

## 4. Training plan

1. **Operator help sheet** (a real deliverable to write, not just a design
   note): run/pass classification edge cases from DESIGN.md §3.1 (scramble
   vs. sack, designed QB runs/RPOs/end-arounds count as run, yardage per the
   radio call), plus a quick-reference for SNAP / FLAG / VOID / UNDO / period
   markers and when each is appropriate.
2. **Shadow/practice sessions before going live:** have a trainee run the
   operator screen against a *recorded* past game (radio broadcast audio,
   played back) before ever running a live one. This is low-cost, repeatable,
   and doesn't need a real broadcast window.
3. **Certification checklist** before someone is scheduled solo on a real
   game: completed a practice run, understands VOID vs. UNDO, knows the
   escalation path if their connection drops (who they text, how a backup
   is alerted — see §5).
4. Feed backups into the same practice loop as new hires so the training
   pipeline is continuous, not a one-time preseason event.
5. **Moderator training (crowd-run games, new):** how to read DESIGN.md
   §12.6's flag reasons (thin margin, stake concentration, new-account
   concentration) without needing to have watched the broadcast; when to
   cancel a §12.9 `end_game`/`start_ot` hold versus letting it finalize;
   the practical limits of UNDO (§1a) and when a flagged play needs
   escalation beyond what the moderator tooling can do alone. Since this
   role doesn't require football expertise, its practice sessions can be
   built around *synthetic* flagged scenarios (a fabricated thin-margin
   case, a fabricated stake-concentration case) rather than needing a real
   recorded broadcast the way operator training does.

---

## 5. Phased rollout

**Phase A — Preseason (recruit + trial):**
- Pilot in one local market first (Denver, per the home-game plan) before
  expanding. Recruit a small pool (aim for the full 3–4 per game so the
  redundancy model itself gets tested, not just the app).
- Run preseason games as **the live dry run** DESIGN.md §9 step 4 already
  calls for — this phase does double duty: it trains staff *and* produces
  the first real data on operator reaction time, feed delay, and how often
  VOID/UNDO get used (a rough proxy for how well training is working).
- Explicitly capture per-play `snapAt` vs. an independent stopwatch on the
  true snap (someone watching live TV with a stopwatch, comparing against
  the radio-triggered SNAP) to start building the dataset DESIGN.md §2.3
  needs to move the 10s vs. 15s lock-window decision from theory to
  evidence. Do this for a handful of games, not every game — it's a
  calibration exercise, not an ongoing requirement.
- Treat these as low-stakes or test games (config flag / small grubstake) —
  the goal is operational confidence, not real leaderboard integrity yet.
- Close the engineering gaps in §2 during this phase — they're needed
  before Phase B's roster count makes manual provisioning painful.
- **Run the crowd-run signals in shadow mode alongside the live operator,
  if the trial audience is large enough** (DESIGN.md §12.2's moment-signal
  burst threshold is deliberately lower than a full quorum — a few dozen
  engaged testers may be enough to exercise kickoff/period-marker
  detection, even if too few to trust type/result consensus). Record what
  the crowd *would* have decided without letting it settle anything yet;
  compare against what the live operator actually entered. This is the
  cheapest possible way to start validating §12 before ever trusting it
  with real settlement.

**Phase B — Regular season (solidify per-venue rosters):**
- Convert the trial pool into a standing roster per venue/team, with
  confirmed backups and a tested handoff process.
- Expand market-by-market (next home venue, then the next) rather than all
  at once — each new market repeats a scaled-down version of Phase A
  (recruit, light training, one or two supervised trial games) before being
  trusted solo.
- Monitor via whatever crash/error visibility got built in Phase A;
  reliability data (no-shows, VOID/UNDO frequency, connection drops) should
  drive both roster adjustments and further training material.

**Phase C — Crowd-run pilot (new, gated on Phase A/B data and DESIGN.md §12
being greenlit for implementation):**
- Once shadow-mode data from Phase A shows the crowd's kickoff/period-marker
  calls reliably match what a live operator would have entered, promote a
  handful of genuinely large games (where quorum is realistically met) to
  live crowd-run status, with a live operator or the moderation pool
  watching as a safety net rather than driving the game directly.
- Stand up the moderation pool (§1a) with cross-trained operators first;
  measure how many concurrent crowd-run games a small pool can actually
  cover before deciding whether — and how much — to grow it separately.

---

## 6. Hyper-remote / international games

Games played far from any local operator pool (long-haul road games,
international broadcasts) are a distinct category with worse latency
characteristics than the domestic home-radio case DESIGN.md was designed
around. The calculus here is now split by whether the game is a live-operator
game or a candidate for crowd-run (§1a):

**For a live-operator game, three options, in order of recommended
preference:**

**Option 1 — Skip.** Don't run these games at all in early phases. Simplest,
zero incremental cost, but breaks continuity for engaged players who expect
every game to be playable. Reasonable default until Phases A/B above are
proven domestically.

**Option 2 — Operate remotely on the international broadcast feed itself**
(a domestic operator listening to whatever stream/satellite feed is
available for that game). This needs **no new engineering** — `lockWindowSeconds`
is already per-game config (DESIGN.md §2.3) specifically so it can be widened
for exactly this case. Expect materially worse delay than domestic radio's
2–7s — international streaming/satellite delay can run into the tens of
seconds — so this option means a wider lock window (meaning a smaller
"safe" betting margin) and correspondingly higher collusion/formation-read
risk (§2.3's stadium-spotter risk applies in reverse here: nobody local has
an advantage, but everyone playing has *less* margin). Lower cost (no
travel), acceptable for lower-stakes/friendly play; the honest tradeoff is a
worse game, not a broken one.

**Option 3 — Contract a local operator in-market.** Best latency and
fairness (same as a domestic home game), but real added cost and complexity:
travel/logistics if flying someone in, sourcing and vetting a contractor in
an unfamiliar market and possibly a different country (international
contractor payment, tax treatment, and time-zone coordination all need
separate handling from the domestic 1099 model in §3), and it likely only
makes sense for a handful of highest-value games rather than as a standing
solution.

**Option 4 — Crowd-run, if the game clears quorum (new).** International and
marquee neutral-site games often draw *larger*, not smaller, audiences than
an ordinary domestic game — which is exactly the condition DESIGN.md §12.6
needs to trust the crowd. Under this option, there's no "local operator"
question at all: every player reports from whatever feed *they* personally
have, and the burst-detection mechanism doesn't assume a single shared feed
the way a lone operator does. The realistic cost is a **wider lock window**
than a domestic game, similar in spirit to Option 2 — a global audience's
feeds vary in delay more than one operator's single feed does, so the crowd
burst is naturally messier and needs more margin. This sidesteps the
travel/sourcing cost of Option 3 entirely and gives better fairness than
Option 2's single-remote-operator compromise, **provided the audience is
actually large enough** — for a small-audience remote game, none of this
applies and Options 1–3 are the real choice.

**Recommendation:** default to Option 1 (skip) for small-audience remote
games until domestic operations are solid. For large-audience international
games, once Phase C (§5) has validated crowd-run games domestically, Option 4
is likely the better fit than Option 2 or 3 — it turns the "who do we send"
problem into a lock-window tuning problem instead. Reserve Option 3 (in-market
contractor) for a specific high-profile, smaller-audience game where the cost
is justified and neither crowd-run nor a widened remote lock window is
acceptable.

---

## 7. Open questions for you to decide

- Which venue/market is the actual Phase A pilot — confirmed Denver, or also
  considering others in parallel?
- Contractor structure and pay rates — needs real numbers and (per §3) legal
  review before anyone is engaged, for both live operators and the
  moderation pool.
- How VOID/UNDO frequency and no-show data get reviewed and by whom — this
  plan assumes someone owns that feedback loop, but doesn't name who.
- Priority of the §2 engineering gaps relative to the Play Store launch work
  already in flight (README.md's Status section) — provisioning tooling and
  crash visibility arguably need to land *before* Phase A, not after, and
  moderation-pool tooling needs to land before Phase C.
- **Moderation pool sizing (new):** how many concurrent crowd-run games can
  a small pool realistically cover, and at what point does spot-checking
  coverage become too thin to be worth calling oversight at all? This can
  only really be answered with Phase C data, not guessed at here.
- **UNDO's "most recent play only" limit (new, §1a):** batch review of
  older flagged plays needs either a much tighter review cadence than
  "weekly," or a broader manual/admin correction path that doesn't exist
  yet — worth deciding which before Phase C, not during it.
