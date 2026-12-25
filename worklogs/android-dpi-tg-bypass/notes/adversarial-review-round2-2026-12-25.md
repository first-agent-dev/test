# Adversarial review, round 2 — related modules (2026-12-25)

Scope (owner request, second pass): modules round 1 only touched by diff — `LabEngine.through/fetch`
record plumbing, `RelayTcpLink` failover and socket watch, `Relay.lookup` DNS coalescing, `EnginePorts`
lock order, `ConnectionJournal.selected` queueing, `LabService` lifecycle (`onBind`/`onStartCommand`/
`begin`/`leave`), `DiagnosticsActivity` threading (`startOrStopCheck`/`refreshCheck`/`onPause`),
`CheckTargets` recent-host filter, `TcpState.parse`, `RelayBench.refuse`, clock bases
(`Relay.now` monotonic vs `RelayTcpLink.time` wall), plus full reads this round: `EngineRelay`,
`RelayUdpLink`, `StrategyChecks`, `LabService.probe`, diagnostics layout/strings for the B14 fields.

Method: trace each suspicion to a status/exit before calling it a defect (skill `android-adversarial-review`).

## Result

No new **Confirmed** defects. Round-1 findings F1/F2 are fixed in SLICE-I07-14 (same commit series);
everything below is traced-and-rejected or deferred-hardening.

## Deferred (Probable, not fixed: no witness)

- **Late `LabEngine.through()` record.** The poll loop matches records by host+strategy only, so a record
  written after its request timed out could in principle be credited to the next request for the same pair.
  `RECORD_MS=2000` vs `ANSWER_MS=1900` leaves a narrow window; no device or JVM witness reproduces a
  record arriving that late. Per workflow, no fix without a witness. Revisit if field logs show verdicts
  credited to answers that never came (would need a per-request token in the record).
- **H1/H2 from round 1** (probe total budget; attribution freeze in B-full) unchanged.

## Traced and rejected (not defects)

- Production `engineCode` chain: `LabEngine` reads `record.attempts.last()` — intact end to end.
- `RelayTcpLink` failover: `addressIndex`/`canTryNextAddress`/`watchSockets` with `NEXT_ADDRESS_MS=2560`
  behave as designed; patience from `LabSettings`.
- `Relay.lookup`: coalescing map+tasks, one DNS per host at a time — correct.
- `EnginePorts`: single lock order (`synchronized(this)` → `synchronized(startGate)`) — no inversion.
- `ConnectionJournal.selected`: offer into the queue, writer thread owns the file — no caller blocking.
- `LabService`: `leave()` off the main thread (CT-I07-12.1b); manifest `:lab`/`:engine` separation holds;
  `probe()` two-strike Google silence is the B7 design, single gstatic attempt per probe point.
- `EngineRelay.switchTo`: `accept()` has the last word; a refused new copy is dropped via `engineEnded`.
- `RelayUdpLink`: QUIC-to-selected-service short-circuit, idle sweep 60 s, retry suppression 5 s — as designed.
  A malformed engine reply in stage 2 leaves the flow to the idle sweep (≤60 s), not a hang of the link.
- `StrategyChecks`: unknown `state` → null status with results kept; unknown `verdict` in a row drops the
  whole read — reachable only from a newer app's file, same-version writes cannot produce it (accepted).
- Clocks: durations use `relay.now()` consistently where compared; wall `time` is journaling only.

F1 [P3 · Confirmed] → fixed SLICE-I07-14 (CT-I07-14.1, INV13.11). F2 [P4 · Probable] → confirmed fixed
SLICE-I07-14 (CT-I07-14.2, INV13.12): the red test reproduced the universal-strategy line under NO_CONTROL.
