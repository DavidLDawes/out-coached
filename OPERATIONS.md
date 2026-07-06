# Out-Coached — Operations Plan (preliminary)

How to staff, train, and run **operators** — the trusted humans who drive
each game by signaling snaps and entering results (DESIGN.md §1, §7.2) — at
scale, across multiple local markets, with redundancy. This is a first draft
for discussion, not a committed plan; it will need revision once preseason
trials produce real data.

---

## 1. Why redundancy is required, and what it costs to support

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

## 2. Engineering gaps to close before this scales past one-off manual setup

These aren't in the current build order (DESIGN.md §9) because nobody needed
them yet with a single self-operated game. They become blocking once you're
provisioning games and rosters across multiple venues on a recurring basis:

1. **No game/operator provisioning tool exists.** Today, creating a game and
   populating `operatorUids` happens only via a dev-only seed script
   (`functions/src/scripts/seedGame.ts`) run by hand against the emulator, or
   a manual Firestore console edit against prod. Rules also lock
   `operatorUids` against client writes (`firestore.rules` — a game doc
   update can't change its own `operatorUids`), which is correct for
   security but means there is currently **no way for a non-developer to
   add or rotate operators for an upcoming game.** Before onboarding
   contracted staff, this needs at minimum an admin-only callable Cloud
   Function (or a small internal tool) to create a game and set/rotate its
   operator roster.
2. **No crash/error visibility.** DESIGN.md §5.1 anticipated Crashlytics for
   the play-testing phase; it isn't wired in yet. With operators spread
   across cities, "the app crashed" and "nobody snapped because the play
   never happened" look identical from the player side. This needs to exist
   before trusting redundancy to catch real failures rather than just
   theoretical ones.
3. **No backup-handoff protocol or signal.** The app doesn't know who the
   "active" operator is among the 3–4 assigned — that's a human
   coordination problem today (see §5). At minimum, worth a lightweight
   in-app indicator of which assigned operators are currently viewing the
   operator screen, so a backup can tell at a glance whether the primary is
   still there.
4. **Operator help sheet doesn't exist yet as a document**, only as a note
   in DESIGN.md §3.1 (scramble/sack/run-vs-pass judgment calls). This is a
   training deliverable, not code — see §6.

None of these are large, but they're real gaps, not staffing/process
questions — flagging them separately so they don't get lost inside the
staffing plan below.

---

## 3. Staffing approach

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

---

## 6. Hyper-remote / international games

Games played far from any local operator pool (long-haul road games,
international broadcasts) are a distinct category with worse latency
characteristics than the domestic home-radio case DESIGN.md was designed
around. Three options, in order of recommended preference:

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

**Recommendation:** default to Option 1 (skip) until domestic operations are
solid, then experiment with Option 2 for a couple of games using a
deliberately widened lock window before ever spending on Option 3. Reserve
Option 3 for a specific high-profile game where the cost is justified, not as
a general policy.

---

## 7. Open questions for you to decide

- Which venue/market is the actual Phase A pilot — confirmed Denver, or also
  considering others in parallel?
- Contractor structure and pay rates — needs real numbers and (per §3) legal
  review before anyone is engaged.
- How VOID/UNDO frequency and no-show data get reviewed and by whom — this
  plan assumes someone owns that feedback loop, but doesn't name who.
- Priority of the §2 engineering gaps relative to the Play Store launch work
  already in flight (README.md's Status section) — provisioning tooling and
  crash visibility arguably need to land *before* Phase A, not after.
