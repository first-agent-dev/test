# I06 Slice 1 — Adversarial Code Review (2026-12-16)

- **Mode:** review-only (no production changes made by this review).
- **Review unit:** `5eae740..3ebadc4`, code subset = 51 files, +4275/−103
  (commits `4532d60` I06 slice1, `4d7686c` lost fix (acceptance test parceling),
  `3ebadc4` prune + notes; log-bundle commits excluded).
- **Branch:** `arena/b475b162-test` @ `3ebadc4`, tree clean.
- **Contracts consulted:** `increments/increment-06-telemetry-lab-and-staged-apply.md`
  (CT-I06-1.1…1.10, §4 vocabulary), ADR-0001 v1.2 §8 (in repo),
  `invariants-and-contracts.md`, roadmap active I06.
- **Reviewer stance:** senior Android SWE + QA; each change treated as an attempt to
  break its intended contract in production.

## Verification evidence

| Layer | Result | Evidence |
|---|---|---|
| CI jvm-and-debug on `3ebadc4` (HEAD) | **PASS** | run `49867597022` completed/success |
| CI on `4532d60` (slice1) | **PASS** | run `49856091595` completed/success |
| CI on `4d7686c` | cancelled (superseded by next push) | run `49867270927` |
| JVM unit (local sandbox) | **NOT RUN** — no JDK in sandbox | CI selectors cover; local cmd below |
| Instrumentation 26-selector full gate | **NOT RUN** | user's next step (device) |
| Mutation checks | **NOT RUN** — no local JDK; review-only (no broken pushes) | — |
| Full-lane on HEAD | **NOT RUN** | dispatch `-f lane=full` when needed |

Gate integrity check: diff only **adds** selectors (android 20→26, JVM +10) and keeps
`run_android_acceptance.sh` / `summarize_android_test_results.py` /
`summarize_jvm_test_results.py` / `android-ci.yml --tests` lists consistent.
No selector, summarizer, timeout or assertion was weakened.

## Confirmed defects

### F1 — P2 · Confirmed · High — Status-query READY re-opens a segment without closing it
- **Where:** `EngineOrchestrator.kt` RESULT_READY adoption block (runs for
  `queryId != null` too) → `DpiTelemetry.onEngineReady` →
  `TelemetrySegmentCoordinator.onRunReady` (overwrites `currentKey` and
  `currentTotals` without `closeCurrent()`).
- **Reachability:** every `MainActivity.onResume` → `requestStatusQuery()` →
  `ByedpiEngineService` answers `RESULT_READY` (state READY branch) with the
  `dispatchId/argsDigest` echo → adoption block matches (`pendingDispatchTicket`
  still live) → `telemetryRuntime?.onEngineReady(...)` fires again while a clean
  segment is already open.
- **Impact:** previous segment's HEV totals are dropped (never moved to
  `closedTotals`), no `TUNNEL_SEGMENT_CLOSED` row is emitted for it, `segmentSeq`
  churns; journal-level dup READY row is coalesced (idempotency holds) but the
  coordinator side effect is not idempotent. Telemetry-only — zero runtime control.
- **Evidence:** source trace above; no test exercises a repeated READY
  (coordinator test calls `onRunReady` directly, never the production entry).
- **Fix direction:** close the current segment before opening a new one in
  `onRunReady`, or make `DpiTelemetry.onEngineReady` idempotent per
  (dispatchId, runId) while VERIFIED.
- **Regression test:** JVM: READY→READY-with-echo ⇒ first segment closed with its
  totals + `TUNNEL_SEGMENT_CLOSED` semantics; coordinator entry via
  `DpiTelemetry.onEngineReady` (real caller), not `onRunReady` directly.

### F2 — P2 · Confirmed · High — READY during incomplete network strands attribution in PENDING
- **Where:** `DpiTelemetry.onEngineReady` guard
  (`network.isComplete && hasPhysicalUnderlay && tunnel != null`) skips
  `segments.onRunReady`; coordinator stays `PENDING`, `stableAttribution = null`,
  `pendingTransition = true`; `onNetworkSettled` early-returns on
  `pendingTransition == true` (and null stable).
- **Reachability:** engine READY within the `onAvailable → capabilities → link`
  window after a network change (switch + flap scenario), or READY before tunnel
  epoch is published. Recovery only when another `RESULT_READY` with echo arrives
  (next resume status query).
- **Impact:** for that run no clean segment opens ⇒ no HEV deltas (5-s monitor
  requires `currentSegmentId != null`) and no segment rows — silent telemetry gap;
  also the divergence source for F3 (coordinator PENDING vs uiState VERIFIED).
- **Fix direction:** record READY/VERIFIED in the coordinator regardless of network
  state and defer only the segment open to settle (or clear `pendingTransition`
  and let `onNetworkSettled` open it).
- **Regression test:** READY while coverage=PENDING → later ACTIVE settle ⇒
  segment opens with correct epoch; deltas start recording.

## Contract / design clarifications (owner decision needed)

### F3 — P3 · Needs clarification — two vote-guard input builders
- `TelemetrySegmentCoordinator.voteInput` KDoc claims Activity/shade/telemetry
  share one derived input, but production builds `VoteGuardInput` from `DpiUiState`
  (`VpnModeService.handleShadeVote`, `MainActivity.toggleFeedback`); `voteInput`
  has **only test callers** (grep-verified). `VoteGuard.decide` itself is shared ✓,
  yet tests validate an input source production never consults — under F1/F2 the
  two sources diverge (PENDING vs VERIFIED).
- **Decision:** derive production input from one place, or correct the KDoc and add
  a parity test uiState ↔ coordinator.

### F4 — P3 · Needs clarification — "≤2 s coalesce/no disk tick" vs per-offer persist
- CT-I06-1.7 (plan:233) requires `≤2 s coalesce/no disk tick`. Implementation:
  every accepted `offer` schedules `drain()+persistSnapshot()` immediately
  (SharedPreferences.commit = fsync); no ≤2 s batching exists; bursts cause
  redundant full-snapshot commits. Either the phrase means something else or the
  debounce is missing (disk churn only, no data loss).

### F5 — P3 · Confirmed (contract-design) — TELEMETRY_HEALTH rows coalesce forever
- `TelemetryEvent.idempotencyKey` for health rows = `(type, "", phase)`; the first
  `NETWORK_ACTIVE` row coalesces every later one (`DpiTelemetry.onNetworkResult`
  re-offers on each completed callback) — journal/export keeps the stale first row.
- The key shape is mandated by CT-I06-1.7, so this is a contract consequence, not
  an implementation slip: health rows may need a time/sequence identity (or be
  explicitly non-coalescing) to mean "latest coverage".

### F6 — P4 · Needs clarification — dangling RX_ZERO_WINDOW_STARTED
- `RxZeroWindowDetector.onGap` and the rebased-branch of `onSample` close an open
  window without emitting `ENDED` ⇒ journal/export can contain STARTED with no
  ENDED (gap/rebase mid-window). CT-I06-1.6 doesn't state pairing-on-gap; confirm
  dangling STARTED is acceptable or emit ENDED with a `gapVoided` class.

## Hardening / quality (no production failure demonstrated)

- **F7 · P4** `EvidenceState.ENGINE_LAYER_ONLY` is unreachable (fresh engine-only
  is overridden to FRESH; stale engine-only hits STALE first). The override comment
  cites "the test oracle" as the reason for production behavior — enum or comment
  should go; disclosure today happens via `engineLayerOnly` + summary line ✓.
- **F8 · P4** `TelemetrySegmentCoordinator.onRunStarting(attribution)` ignores its
  parameter; `onSchedulingGap` has no production caller in Slice 1 (test-only).
- **F9 · P4** Journal write amplification: one executor task per offer, each
  re-encodes and re-commits the full snapshot even when `pending` is already
  drained; executor queue is unbounded (tasks cheap after first). Consider a dirty
  flag / single scheduled flush.
- **F10 · P4** `health.memoryOnly > 0` is sticky until Clear ⇒ DiagnosticsUiReducer
  shows `MEMORY_ONLY` forever after one historic failed write even though later
  snapshots persisted — confirm cumulative-vs-current semantics is intended.
- **F11 · P4** `DiagnosticsUiReducer` maps `memoryOnly>0` and `droppedCritical>0`
  into one `storageDegraded` flag — fine for Slice 1; typed omissions exist in the
  exporter for detail.

## Verified-OK (adversarially checked, no defect found)

- Native F-07: `<stdatomic.h>` present; relaxed loads/stores; reset only after task
  join; comment matches code (`hev-socks5-tunnel.c`).
- Ticket lifecycle fail-closed both sides: `ByedpiEngineClient.start` writes
  commit-checked ticket before `startForegroundService` and throws on failure;
  `ByedpiEngineService.onStartCommand` re-validates dispatchId+argsDigest against
  the file **and** recomputes `argsDigestOf(arguments)`; partial-echo rejected.
- Stale-callback direction is fail-closed: mismatching echo → UNVERIFIED + cleared
  stable (votes rejected, never mis-accepted).
- `sendResult` echoes `currentDispatchId/currentArgsDigest` on all results
  (incl. status queries) ⇒ cold-start adoption contract holds.
- Journal: bounded queue 64+8, critical-eviction honesty (`droppedCritical`,
  `historyComplete=false`), clear-generation fence vs in-flight writer (tested),
  fail-closed corruption recovery + `JOURNAL_RECOVERED` offer on first sink.
- Vote guard order pending → gap → attribution → run → config, shared pure
  `VoteGuard.decide`; shade PendingIntents now carry `EXTRA_RENDERED_CONFIG_TOKEN`.
- Share egress: custom provider `exported=false` + `grantUriPermissions`,
  `report-[0-9a-f]{32}\.json` regex + canonical parent check + read-only mode;
  SAF for save; transient `FLAG_GRANT_READ_URI_PERMISSION` via clipData.
- Exporter: typed allowlist with fail-closed drops, per-report aliases, coarse
  time, 64 KiB/512 KiB budget trimming with typed omissions.
- Vote persistence honesty: `toggleTyped` → telemetry only on `persisted`,
  explicit user-visible failure otherwise (notification/Toast).
- Manifest: `DiagnosticsActivity exported=false`; no new permissions/intents.
- Acceptance fix `4d7686c`: parceling through `ResultReceiver.CREATOR` is the
  correct way to cross the androidTest→app process boundary (test-only change).

## Open gates / next actions

1. **Device acceptance (user's stated next step):** full 26-selector gate incl.
   5 `DpiTelemetryAcceptanceTest` + `DpiDiagnosticsAcceptanceTest` — NOT RUN.
   Windows command: `.\gradlew.bat :app:testDebugUnitTest` then the documented
   device run per `WINDOWS_ANDROID_TEST_ENVIRONMENT.md` §6 (emulator
   `emulator-5554`, fixture `10.0.2.2:18080`).
2. Owner decisions: F3 (single vote-input source), F4 (2 s batching wording),
   F5 (health-row identity), F6 (dangling STARTED), F10 (sticky memoryOnly).
3. F1/F2 fixes = production changes → separate review+fix pass with RED tests
   first (per standing: контракт до кода).
