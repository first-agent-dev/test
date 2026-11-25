---
Plan-Format: AI-NATIVE-PLAN-V2
Increment-ID: RM-android-bypass-I04
Roadmap-ID: RM-android-bypass
status: OUTLINED
dependencies: [RM-android-bypass-I02, RM-android-bypass-I03]
---

# I04 — Capability-aware strategy search and auto-switch (rolling-wave outline)

## Goal

Search and compare DPI strategies against a current no-desync/control baseline, classify evidence by capability and transport, preserve user-selected/last-good behavior, and optionally switch only under measured gates and hysteresis. If no candidate qualifies, preserve last-good; if none exists, use neutral/no-desync TUN and show “bypass unconfirmed” while bounded search continues.

## Scope

- One evaluator interface for curated baselines, sequential preset sweep, dpifuzz-inspired mutation/evaluation and the referenced ByeByeDPI PR #36 approach. These are candidate-generation/evaluation sources, not assumed existing modules.
- Control health, candidate validation, randomized/repeated finalist measurements, capability vector and configured confidence/recency gates; K=3 failures / 5-minute cooldown initial monitor settings.
- Candidate testing serializes the single DPI engine; snapshot/restore on every terminal path. Telegram service/route/real media must remain continuous. No second engine/process isolation assumption, TLS/QUIC payload inspection or generic HTTP-to-video promotion.
- Initial cellular caps: 1,000 requests + 512 MiB/round, 5,000 requests + 2 GiB/day; editable and tuned after a representative batch. At most two in-flight probes per provider bucket; use jitter, `Retry-After`, and 429/503 cooldowns.
- Candidate window + rollback-ready target begin at configurable 20s + 20s. Measure ordinary restart and fault rollback on Nothing Phone (3a); set the I04 release ceiling from evidence. Exceeding rollback target blocks further candidates but recovery continues.
- YouTube V1 oracle remains manual playback in the official app. A dated user “works for me” marker may pin/select only; it does not alter automated status.

## Non-goals

ML ranking, unbounded/autonomous search without user-visible limits, hidden timer-only rotation, TG-through-DPI by default, a second DPI engine/process assumption, payload inspection, or automatic YouTube playback certification.

## Dependencies and current state

Requires I02 DPI data/lifecycle seams and I03 TG continuity seam, plus real acceptance infrastructure. Q11 defaults are provisional; Q16 thresholds need measurements. No code/test runner exists in this planning checkout and no selector/execution closure has been established. This increment is OUTLINED, not admitted.

## Invariants to preserve

INV4 validated structured strategy data; INV5 bounded evidence-based recovery; INV6 Telegram continuity; INV3 privacy. Every future CT must select exactly one primary invariant.

## Provisional vertical slices (not yet implementation-authorizing)

### SLICE-I04-1: User starts a bounded candidate search

INTENT: User action starts a visible, cancellable round using a fresh control, validated candidates, resource caps and classified probes; state/progress and stop reason are observable.
DEPENDENCIES: I02 strategy/probe and rollback seams; I05 settings interface contract before user-editable tuning is claimed.
PRODUCTION PRODUCER: User's Search action and current typed search settings.
REAL CALLER / EDGE: Actual DPI engine/probe egress and configured provider endpoints; dead control, malformed candidate, cap exhaustion and 429/503 are negative edges.

### SLICE-I04-2: Evidence qualifies a candidate and preserves truthful status

INTENT: Capability evidence/history distinguishes `UNTESTED`, `SEARCHING`, `PARTIAL`, `USABLE`, and `DEGRADED`; required gates cannot be hidden by generic probes or manual annotation.
DEPENDENCIES: SLICE-I04-1, Q16 measurement plan, manual official-app playback and result-entry path for video.
PRODUCTION PRODUCER: Classifier/evidence store and user playback confirmation.
REAL CALLER / EDGE: App strategy/status UI; a TLS-success/playback-failure or critical capability failure must not report video `USABLE`.

### SLICE-I04-3: Monitor switches safely with rollback

INTENT: Sustained configured failures trigger at most a controlled switch; a single failure does not flap; failed switch restores last-good and leaves Telegram alive.
DEPENDENCIES: SLICE-I04-1/2, measured Q22 limit, I03 real TG continuity.
PRODUCTION PRODUCER: Health monitor and serialized DPI lifecycle authority.
REAL CALLER / EDGE: Running DPI traffic plus official Telegram transfer during candidate stop/start, cancel, crash and rollback.

## Readiness gate

Before activation, turn each slice into SCN + CT + TEST-ID + exact runnable selector, assign each CT exactly one INV, and prove test sensitivity with producer-removal and caller-bypass witnesses. Include fake-server negative cases, device timing and real Telegram transfer. Run accepted tests before production code; classify expected red separately from collection/setup/runner errors. Device E2E/manual playback must be recorded with network, build and reviewer; unit/HTTP probes cannot substitute.
