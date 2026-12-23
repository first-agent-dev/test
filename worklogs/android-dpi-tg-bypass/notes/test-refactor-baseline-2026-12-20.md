# Test refactor: baseline 20261220T134701Z — findings and plan (2026-12-20)

Status: FINDINGS RECORDED — refactor preparation started. Product code changes are
allowed only where strictly necessary to make contract policy JVM-pinnable.

## 0. Decision context (product owner, 2026-12-20)

- Device acceptance runs are paused during the test refactor (not cancelled forever).
- Direction: extract from the `run_i02_hev_acceptance.sh` layer everything that can be
  tested efficiently and well in simpler layers; simplify the test system into JVM-first
  layers (pure JVM → Robolectric where useful → thin emulator system-boundary smoke).
- Driver: the test instrument became overcomplicated (witness machinery, E461–E468) and
  keeps failing; the complexity belongs in the wrong layer.

## 1. Baseline run facts (run `20261220T134701Z-9f2c33c5789d`, commit `9f2c33c`)

- Environment: ПК2 (Python 3.14), AVD `i02-api37(AVD)`, `run_i02_hev_acceptance.py`.
- `preflightTestPackageUidReachesFixtureWithoutVpn` — PASS (fixture + UID preflight OK).
- `startHevVpnWithRoutedProbeStopCascadeAndSystemRevoke` — FAIL at
  `DpiVpnAcceptanceTest.kt:483` (handoff accepted assert), `seen=[]`.
- The test asserts (CT-I06-2.13, see the test's own comment at :460-468): an explicit
  Next against the promoted watch is ADMITTED as an atomic ownership transfer
  (CANCELLED/EXPLICIT_SUPERSESSION) and renders the one-shot `next_admission_accepted`
  ("Запрос принят; проверяю цель. READY ещё не подтверждён.") on both surfaces.

## 2. Root-cause evidence (logcat of the failing run)

- At the fire window (17:46:52.665–52.706) the shared notification rendered:
  `content=VPN активен; HEV инициализирован · Другая операция выполняется; повторный
  запрос не поставлен в очередь.`
- That one-shot is `R.string.next_admission_busy`, emitted by
  `ContourShade.kt:136` for `NextBusyReason.OPERATION_IN_PROGRESS`.
- The expected `next_admission_accepted` never rendered on ANY surface (screen or
  notification) during the 3s witness window — the witness correctly saw nothing.
- The witness itself is exonerated within the same run: the earlier stale section
  (:438/:443) passed — the E468 screenWatcher captured `next_admission_stale` on both
  surfaces. Wave 9 is NOT witness starvation.

## 3. Correction of the wave-8 diagnosis (20261220T002146Z) — honesty note

- Wave 8 was diagnosed as "witness starvation: accepted-notice lives 756 ms, first screen
  sample 2.6 s late" and E468 (screenWatcher thread) was built on that reading.
- Re-checking wave 8's logcat around 04:21:34–38: the notification content was ONLY the
  base state `VPN активен; HEV инициализирован` (8 renders) — NO accepted one-shot was
  present in that window at all. The accepted feedback most likely never rendered in
  wave 8 either; the 756 ms figure misattributed a base-state visibility window.
- Consequence: E468 made the witness more robust but addressed a misdiagnosis. The
  accepted-handoff assert has never been green since its introduction (E466/E467 era):
  first red at :430 (wave 7), then :483 (waves 8 and 9).

## 4. Verdicts

1. **CT-I06-2.13 is violated on the live path** (or its precondition is unreachable in
   the test's press sequence): the explicit Next against the promoted watch was admitted
   as `OPERATION_IN_PROGRESS` (busy) instead of EXPLICIT_SUPERSESSION (accepted).
   Candidate causes: (a) product admission seam — the live `VpnModeService` state classifies
   the supersession as mid-operation; (b) test sequencing — the press at :475 fires while
   the previous Next (:446) is still in flight, so the busy answer is correct and the
   test's "promoted watch" precondition was not actually established.
2. **Layer-placement ALARM (Test-Writing Contract rule 3):** the admission/handoff/one-shot
   policy has NO JVM pins. `EngineOrchestratorTest` pins the orchestrator model, but the
   busy classification came from the live service path (`NextBusyReason` decided at
   runtime, unmapped to any JVM-pinnable class). A 150-line device witness was grown to
   capture a transient one-shot because the policy itself is not testable in the fast
   loop — the exact inversion this refactor exists to remove.
3. **Arbitration between (a) and (b) must happen on the JVM in seconds**, after the
   admission policy is extracted; not via device runs.

## 5. Adversarial review of the migration plan (self-review, `/android-adversarial-review`)

Findings against my own earlier three-bucket plan:

- **F1 (major):** the "pure JVM (~15 tests)" bucket double-counted coverage. The 45-file
  JVM suite already pins most of it: `ByedpiCliImporterTest` ↔ DpiConfig, `DomainSetStoreTest`
  ↔ DpiData, `DpiFeedbackStoreTest`/`DiagnosticsUiReducerTest`/`DiagnosticReportExporterTest`
  ↔ DpiDiagnostics, `PresetStoreTest` ↔ DpiPreset, and the telemetry six have heavy twins
  (`DpiTelemetryJournalTest`, `HevTelemetryDeltaTest`, `HevTunnelAttributionTest`,
  `NetworkSessionTrackerTest`, `TelemetryAttributionCoordinatorTest`, `RunJournalTest`,
  `EngineRunContextTest`, `EngineStopTransitionTest`, `EngineVpnSurvivalTest`,
  `VpnLifecycleTransitionTest`, `LifecycleOutcomeStoreTest`). Correct move is mostly
  DELETE-AS-DUPLICATE + thin wiring smoke, not "migrate".
- **F2 (major):** the accepted-handoff/stale witness asserts must be REMOVED, not moved:
  per Contract rule "one-shot/event feedback — never screen-sample transient text". Their
  coverage = JVM admission-matrix pins (accepted / busy / stale / rollback-watch) after
  policy extraction.
- **F3 (minor):** Robolectric's role shrinks: with twins everywhere, its value is only the
  Android-glue smoke (notification content/flags, receiver routing, service onStartCommand,
  Activity render). ~3–4 smokes, not ~8–12.
- **F4 (minor):** real-Socks proxy journeys cannot move to host JVM (engine is an Android
  native binary); their unique value is real bytes through ByeDPI — keep as thin smoke or
  replace with a scripted fake-engine loopback test (TgBridgeLoopbackTest pattern).
- **F5 (process):** every deletion must land in the same commit as the manifest/plan pin
  updates (`test_android_test_manifest`, plan-consistency selectors/counts).

## 6. Rebuilt refactor set (29 androidTest tests in 9 classes)

| Bucket | Tests | Action | ROI |
|---|---|---|---|
| DELETE as JVM duplicate | DpiConfig (1), DpiData (2), DpiDiagnostics (1), DpiTelemetry (6), DpiPreset (2 of 3: import/typed-groups, reject-ipset) | delete androidTest; verify JVM twin covers the exact contract clause in the SAME commit (add a pin if the twin is weaker) | HIGH (−12 tests, zero coverage loss) |
| Policy → JVM pins (timeline pin + coalescer extraction, strictly necessary code movement) | handoff/stale one-shot asserts inside DpiVpn (:430+,:483+) | JVM pin of the exact press timeline against the EXISTING `EngineOrchestrator.requestNextFromShade` seam (admission is already headless + pinned at EngineOrchestratorTest :1013/:1031/:1060/:1098; expected verdict: product conforms, device assert demanded a precondition its latch never established) + extract the un-pinned coalescer/urgent timing (VpnModeService.kt:70-74/:1053-1065) into `SharedShadeCoalescer` → 5–8 JVM pins | HIGHEST (kills the witness class of failures permanently) |
| Robolectric — DROPPED (decision 2026-12-20) | the 3–4 Android-glue smokes dissolve into JVM twins + remaining device smokes + thin-adapter review | revisit only on triggers: I08 behavioral UI refactor, >5–8 glue tests, screenshot testing, project without headless seams (skill Layer 1.5) | framework tax > value at 3–4 smokes |
| REMAIN device (thin system-boundary smoke) | DpiNativeLifecycle 8→2–3 (one "start→ready→stop→restart" + one "error paths never report running"), DpiVpn 4→2–3 (preflight; start/probe/stop/revoke WITHOUT transient-text asserts; native bridge revision), DpiProxy 2→1 (one real-Socks smoke), TgRelay 2→1 (FGS + loopback bind restart) | rewrite as smores; keep `run_i02_hev_acceptance.sh` as the user-run acceptance entry | REQUIRED (platform truth: JNI, TUN, FGS, SystemUI) |

Net: 29 → ~6–8 device smokes + ~3–4 Robolectric smores + ~10–15 new JVM pins; the witness
machinery (`captureProjectionWitness`, `screenWatcher`) is deleted.

## 7. Next steps (order)

1. Increment plan slice (CT-ids + traceability rows) for the refactor.
2. Pin the exact press timeline against the existing `EngineOrchestrator.requestNextFromShade`
   seam (admission is already headless + JVM-pinned) and record the arbitration verdict;
   extract the un-pinned coalescer/urgent timing (`VpnModeService.kt:70-74/:1053-1065`)
   into `SharedShadeCoalescer` — the strictly-necessary code movement.
3. Delete JVM-duplicate androidTests with twin-strengthening in the same commit.
4. Robolectric: DROPPED for this refactor (triggers recorded in the skill, Layer 1.5); revisit at I08 UI refactor or if the glue surface exceeds ~5–8 tests.
5. Shrink device classes to smokes; delete witness machinery; update manifest/plan pins.
