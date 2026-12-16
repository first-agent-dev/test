---
Plan-Format: AI-NATIVE-PLAN-V2
Roadmap-ID: RM-android-bypass
Increment-ID: RM-android-bypass-I06
slug: android-dpi-tg-bypass
status: ACTIVE
date: 2026-12-16
baseline-commit: 5eae740f986f102c7a622b8d1561d7cfbc7236ec
canonical-adr: ../notes/adr-0001-lab-strategy-search-and-telemetry.md
design-appendix: ../notes/lab-architecture-walking-skeleton-mvp.md
dependencies: [RM-android-bypass-I03, RM-android-bypass-I04, RM-android-bypass-I05]
---

# I06 — Local DPI/HEV Telemetry, Isolated Lab and Explicit Staged Apply

## 0. Authority, current state and admission

**Canonical architecture:** [ADR-0001 v1.2](../notes/adr-0001-lab-strategy-search-and-telemetry.md) (repository-effective `2026-12-16`, review pass #3 amendments included). Detailed calculations and examples: [Design appendix v1.3](../notes/lab-architecture-walking-skeleton-mvp.md). If this plan paraphrases a mechanism differently, ADR v1.2 wins; runtime configuration truth after Slice 3 is only `EnginePlanStore`, never Markdown or a diagnostic journal.

**Planning baseline:** HEAD `5eae740f986f102c7a622b8d1561d7cfbc7236ec` (`2026-12-16T08:30:06Z`). I05 is **CLOSED by product-owner decision**, frozen and not edited in I06. Its unfinished telemetry is transferred below as **NOT RUN**, not retroactively PASS. The former `increment-06-ux-automation-and-release.md` is mechanically preserved as `increment-07-ux-automation-and-release.md`; I07 is OUTLINED and is not an active source of I06 contracts.

**Evidence status at activation:** ADR/plan structural checks and host Python consistency tests may be run locally. New app JVM tests, Android instrumentation, Nothing Phone (3a) tests and R1/R2/R3 releases are **NOT RUN** until their exact commands/records appear in the ledger. Local JDK 21/no-standard-SDK output never substitutes for pinned CI JDK 17 + Android SDK or arm64 device evidence.

### Admission gates (ADR §13)

- [ ] **STEP-I06-0.1 / P0-A:** land one docs/meta baseline commit containing ADR v1.2, this plan, roadmap I05-closed/I06-active/I07-outlined, mechanical I07 reference sync, telemetry research erratum, superseding ledger entry and historical SSOT/API-35 hygiene. Exit: host planning checks + `git diff --check` PASS, production diff `0`, named reviewer recorded. **Static PASS only.**
- [ ] **STEP-I06-0.2 / P0-TEL:** reviewer confirms Slice 1 RED/mutation/device mapping for `EngineRunContext` + separate `selectedConfig`/`stableAttribution`, `DispatchTicket` + `:engine` receipt echo and fail-closed cold-start adoption, shared gap owner (including F-01 post-READY rollback reopen) + `TunnelEpoch`, shared pure vote guard with typed `SET/REPLACED/CLEARED` mutation result, BASIC_V1 telemetry-only `NetworkSessionTracker` (own-UID callback is physical/default per AOSP; never a production admission gate), real `TgRelayService` owner-hop producer, and FileProvider-backed Share egress. Only then start `STEP-I06-1.1` RED.
- [ ] **STEP-I06-0.3 / P0-LAB (after Slice 1, before `STEP-I06-2.0`):** product owner resolves ADR §13, items 7–8 (`Q3`, `Q50-M/Q50-B`, INV5 wording, HTTPS-only Diagnose, callback owner, calibration owner) and authorizes the LAB-S0 entry step of Slice 2. LAB-S0 itself is executed once as RED→GREEN inside `STEP-I06-2.0`, never “re-reddened” later. Any unproven native route = **STOP/REPLAN**, not a relaxed gate.
- [ ] **STEP-I06-0.4 / P0-R2 (before Slice 3 production RED):** product owner explicitly approves `Q50-M` explicit Apply/canary, manual official-app oracle, and local-only incident response/no remote kill-switch. `Q50-B` remains unauthorized.
- [ ] **STEP-I06-0.5 / P0-R3 (before S5 cohort):** product owner locks/versions the §9.3 cohort and utility thresholds **before** viewing final cohort results.

P0-TEL does not wait for unrelated R2/R3 decisions; conversely, green telemetry never admits Lab, Search or Apply past its own gate. A blocked gate is `BLOCKED_BY_PRODUCT_GATE`, never an implied PASS.

**P0-A Allowed Files (docs/meta only):** `README.md`; `roadmap.md`; `ledger.md`; `acceptance/tests/test_plan_consistency.py`; `increments/increment-05-auto-pick-and-autoswitch.md` is **read-only/frozen**; delete `increments/increment-06-ux-automation-and-release.md` only via rename to `increment-07-ux-automation-and-release.md`; new `increment-06-telemetry-lab-and-staged-apply.md`; `notes/adr-0001-lab-strategy-search-and-telemetry.md`, `lab-architecture-walking-skeleton-mvp.md`, `README.md` (notes index), `invariants-and-contracts.md`, `open-questions.md`, `research-nonroot-android-vpn-telemetry.md`, `ssot-strategy-2026-12-14.md`, `strategy-adaptation-telemetry-and-candidates.md`. All paths are under `worklogs/android-dpi-tg-bypass/` unless rooted at repository `README.md`. No `app/**`, Gradle or CI production configuration changes are part of P0-A.

---

## 1. Goal and observable exit outcomes

Deliver one Russian-language Views APK increment in which:

1. **Telemetry explains evidence without controlling runtime.** Local bounded journals correlate exact engine run/config, HEV tunnel epoch, continuous network epoch, clean TUN segment, typed TG attempt outcomes and explicit user votes. Engine-only switches rebase counters even without TUN recreation. Idle/rx-zero windows are labelled silence/activity classes, never proven DPI stalls and never automatic 👎/restart/switch.
2. **Diagnose is useful alone (R1).** From a visible action the user selects one enabled built-in group and runs saved `NEUTRAL + INCUMBENT` in fresh same-UID `:lab` PIDs on `127.0.0.1:1081`. Production `:engine`/`1080`, VPN plan, last-good and Telegram stay untouched. The result is a typed HTTPS diagnosis with explicit engine-layer limitations.
3. **Search + Plan v2 + Apply ship only together (R2 opt-in).** Curated paired Search produces at most an in-memory `STAGED / LAB_ELIGIBLE_HTTPS` result and typed `PlanV2`; full-plan composition preserves other groups/custom residual. A separate informed tap runs validator → incumbent stop/target start on `1080` → bounded production canary → checked durable commit, or one bounded rollback. `USER_STOP_WINS` in every phase.
4. **UI tells the truth at every layer.** Home, shade, Diagnostics and Lab screens use staged disclosure and distinguish `NOT_RUN`, stale/incomplete/local-only data, Lab HTTPS, engine-only canary, different-UID full TUN path, and manual official-app capability. Export is explicit, allowlist-projected, per-report pseudonymized and size-bounded.
5. **Rollout is enforceable offline.** R1 Diagnose, R2 Search/Apply preview and R3 default-visible Search are separate local release profiles with monotonic capability ceilings and kill-switches. R3 remains OFF until the signed S5 Wi-Fi/LTE safety + pre-broken official-app agreement/utility cohort passes.

## 2. Scope and non-goals

### In scope

- All unfinished I05 Slice 4 work and all ADR §8 telemetry: native HEV atomics/fini rebase, sampler, run/tunnel/network attribution, vote guards, typed TG correlation, rings/writers/recovery, Diagnostics UI, clipboard/file export and E2E-13/14/15 formal evidence.
- ADR LAB-S0…S5: global supervisor, immutable contexts, `NetworkSessionTracker` BASIC_V1→LAB_STRICT_V2, `dataSync` FGS, disposable `:lab` Binder worker, native route proof, raw SOCKS5h/TLS/HTTP probe, calibrated no-follow redirect catalog, Diagnose, curated Search, full-plan composition, `GroupActionRef`/`PlanV2`, `ScopedPlanComposer`, `EnginePlanStore` migration/recovery, explicit Apply/Revert, canary, agreement/utility gate and local feature policy.
- Thin telemetry/Lab UI expansion, notification/lifecycle actions, safe editable knobs inside compile-time hard envelopes, privacy preview/Clear diagnostics, health/agreement surfaces, CI exact-selector/mutation gates and Wi-Fi/LTE device evidence.

### Explicit non-goals / transferred ownership

- No `Q50-B`: no autonomous background/hourly refresh, WorkManager/Doze scheduler, wake lock, production health monitor, automatic pool admission, degradation trigger or automatic strategy switch. Every Lab run and Apply remains manual even in R3.
- No post-MVP `DpiStrategyGenerator`, mutations beyond the audited built-in pool, ML/bandits/genetic search; no QUIC/UDP/VoIP/calls fitness, global QUIC block, Accessibility/MediaSession oracle, payload inspection or synthetic video downloader.
- No custom user domains as probe destinations, arbitrary URLs/IPs/paths, arbitrary CLI/hostlist files, reusable in-process ByeDPI JNI context, parallel native trials, raised native argv caps, cloud analytics/crash upload or remote kill-switch.
- Per-app include/exclude routing UI, DNS settings, external data feeds, unrelated ByeDPI C feature patches (new engine flags/algorithms), broad MainActivity refactor and final OSS/stable release belong to **I07**. I06 preserves current full-TUN-with-hard-exclusions (`org.telegram.messenger`, own package) and uses the existing different-UID test path where needed. The explicitly planned HEV `_Atomic` counter protocol (§8.2) and the debug/test-only LAB-S0 native route hook are **in** I06 scope, not I07 C patches.
- No claim that HTTPS reachability proves YouTube/Instagram playback, Reels, QoE or every carrier/cell. Untested capabilities remain `NOT RUN / NOT CLAIMED`.

## 3. Frozen I05 transfer ledger

| I05 source | Baseline fact | I06 owner | Initial evidence state |
|---|---|---|---|
| `STEP-I05-4.1` research | Research exists; `init()` reset statement is wrong; actual reset is `hev_socks5_tunnel_fini()` | P0-A research erratum + new ledger entry superseding E392 | Docs correction; E392 history unchanged |
| `CT-I05-4.1` / `TEST-I05-4.1` | `DpiTelemetryJournal.kt` and acceptance suite absent; no GREEN/mutation record | Decomposed into `CT-I06-1.1…1.10` | **TRANSFERRED / NOT RUN**; new I06 tests must first fail RED |
| `STEP-I05-4.2` | Unchecked; sampler/journal/clipboard implementation absent | `SLICE-I06-1` | **TRANSFERRED / NOT RUN** |
| `STEP-I05-4.3` | Unchecked; no formal closeout | Slice 1 host gate + `TEL-D01…03` + E2E-13/14/15 Wi-Fi/LTE | **TRANSFERRED / NOT RUN** |
| E2E-13 / E2E-14 / E2E-15 | Existing scenarios in `e2e/parallel-contours.md`; no retroactive formal PASS inferred from informal dogfooding | Slice 1 for manual telemetry/switch/vote/export; Slice 4 adds staged Apply/rollback extensions | New APK/network/run records required |

I05 file and checkboxes remain untouched. Closing I05 is a product baseline decision, not evidence that these tests passed.

## 4. Architecture and structural invariants

Every CT names exactly one primary `INV1…INV8`; cross-cutting links below do not create a second primary INV.

1. **Process/ownership (INV1/INV6/INV7):** Slice 1 keeps the existing `EngineOrchestrator` + ownerless [LatestOnly.kt] single-flight and does **not** build `DpiRuntimeSupervisor`/`OperationGate`; the app-scoped main-thread `DpiRuntimeSupervisor` and capability-token `OperationGate` are owned by Slice 2 `CT-I06-2.1` and then serialize `Start/Next/Apply/LabRun` until cleanup is authoritative. Production uses `:engine`/`1080`; Lab uses one `WorkerTrialSpec` per fresh private same-UID `:lab` PID/`1081`; `:validator` remains parse-only. `VpnModeService` and `TgRelayService` stay in main process. Lab/TG never write each other's stores; killing the entire main PID is tested as truthful recovery, not impossible service continuity.
2. **Canonical attribution (INV7 / ADR F3 + review pass #3):** `TunnelEpoch(serviceInstanceId, tunnelGeneration)` identifies HEV lifetime; `TunnelSegmentKey(tunnelEpoch, networkEpoch, segmentId, engine)` identifies a clean measurement window. Existing `VpnModeService.startupGeneration` remains a service-local callback invalidation counter (it also advances on stop/revoke/failure) and is **not** persisted as `tunnelGeneration`; a separate native-start counter becomes `TunnelEpoch` only for matching READY. `VpnUpstreamHealthTracker.gapEpoch` is only an in-memory begin/close race token and never a persisted tunnel ID or a `consecutiveFailures` reset. `EnginePlanEnvelope.generation` and TG generation are separate domains. Callback admission validates `(serviceInstanceId, tunnelGeneration, gapEpoch, runId/operationId)` on the owner. **Selection is not attribution:** `DpiUiState.activeStrategy` is only the `selectedConfig` (next Start input/editor display); a run-bound view, vote, journal or telemetry uses `stableAttribution` built exclusively from a committed READY run whose `DispatchTicket(dispatchId, operationId, configIdentity, argsDigest)` matches the `:engine` echo. `setPreset` (pool tap, domain edit/load, preset load — `MainActivity.kt:538–545,942–949`, `EngineOrchestrator.kt:227–235`) never changes run attribution; without a verified receipt (including cold start after main-process death) attribution is `ATTRIBUTION_UNVERIFIED` fail-closed and votes/run telemetry are disabled until the next explicit Start.
3. **Typed configuration (INV4 / ADR F4):** `GroupActionRef` is closed `Passthrough(groupId) | UseAuditedPreset(groupId, presetId)`. Presets resolve only from `StrategyPool.entries` for the same engine/candidate-space revision and materialize to appendix `GroupOverride + GroupAction`; caller lines, scopes and unknown IDs are rejected. Runtime SSOT is `SessionPlan` in checked `EnginePlanEnvelope`; raw argv is deterministic output/receipt material, not plan truth.
4. **Isolation and route proof (INV5):** `parallelism=1`; no production `1080` scan fallback. Admission requires ordered callback snapshot, `INTERNET + VALIDATED`, non-VPN/non-captive underlay, continuous tracker coverage, matching route fingerprint and native post-`connect()` source match. `BIND_ABOVE_CLIENT`/undocumented `BIND_IMPORTANT` and `isolatedProcess=true` are forbidden.
5. **Bounds (INV4/INV5):** ≤10 candidates/≤2 finalists/≤30 fresh workers/≤112 HTTP attempts (enumerated ≤109)/≤3.5 MiB application reads/300 s run/8 s attempt/5 s native readiness; confirmation 3 valid paired rounds with ≤1 whole-round retry; canary ≤20 s/≤6 attempts; actionable STAGED TTL 5 min; Binder spec ≤32 KiB; native budget 128 args/4096 chars/≤8 blocks/≤16 groups. User-editable safe knobs can only tighten these ceilings and create a new policy revision. Global cellular ceilings (1000 requests + 512 MiB/round; 5000 + 2 GiB/day) still apply across runs with metered consent.
6. **Store separation (INV3/INV4/INV7):** `LifecycleOutcomeStore` keeps INV7 truth; `RunJournal` ≤100; `DpiTelemetryJournal` ≤256 events **and** ≤256 KiB **and** ≤30 days with 64+8 async queue; `LabOutcomeStore` only active Lab lifecycle; `LabJournal` ≤10 complete censored bundles **and** ≤256 KiB **and** ≤30 days; actionable STAGED is memory-only; `EnginePlanStore` ≤`2_359_296` bytes/generation and ≤2 valid finals in `noBackupFilesDir`. Diagnostic eviction/corruption never mutates plan/votes/lifecycle.
7. **Checked durability (INV7):** single main-owned plan writer on I/O executor; unique sibling tmp → checked flush + `FileDescriptor.sync()` → same-directory `Os.rename` → checked parent directory fsync → bounded byte/hash/generation read-back. Only `APPLIED` publishes memory/UI. Rename/sync/read-back ambiguity is `UNKNOWN`; highest-valid reconciliation never silently overrides a newer corrupt/conflicting generation. JVM fault matrices and Android injected/real adapter tests are both mandatory.
8. **Thin Views UI (INV7):** existing Views/Java 17/JUnit4/main-owner + bounded executors; no Compose/Hilt/Room/WorkManager/coroutines. New `DiagnosticsActivity` and `LabActivity` each ≤250 lines and contain only binding/render/intent forwarding; no timers, probes, ranking, persistence or state machines. `MainActivity` receives only entry points and immutable summary rendering; net new orchestration there is forbidden. All copy lives in `R.string`; tests reference resources/semantic state, never copied literals or geometry. Slice 1 uses the existing `EngineOrchestrator` `LatestOnly`; no global supervisor/gate is introduced before Slice 2.
9. **Privacy (INV2/INV3):** local-only `noBackupFilesDir`; `:lab` writes nothing. Manual allowlist projector, fresh 128-bit report nonce and per-report aliases; compact clipboard ≤64 KiB, valid Save/Share JSON ≤512 KiB. Never export raw argv/strategy lines/hostlists/custom domains/full URLs/raw `Location`/IPs/SSID/cell/device IDs/certs/bodies/exception text/HMAC/networkHandle/bootId/routeFingerprint/unsalted small-set hashes. Internal operational matching (orchestrator config identity, `RunJournal`, `DpiFeedbackStore`, engine log) may keep internal digests/hashes/IDs inside the app sandbox, but **diagnostic journals never store raw or unsalted hashes of custom strategy lines/domain sets**: they use opaque diagnostic-local config refs (`cfg-N`) allocated by the process and export creates fresh per-report aliases; internal boot/session IDs/routeFingerprint/networkHandle are never journaled or exported. Share file export uses `FileProvider` (`androidx.core:core` pinned stable version in `app/build.gradle.kts`, `res/xml/diagnostics_share_paths.xml`, manifest provider `${applicationId}.diagnostics`, cache-only file, transient `FLAG_GRANT_READ_URI_PERMISSION`, cleanup on Clear/next export); no unguarded world-readable file or implicit share without grant. Unknown schema/field/censor failure fails closed. Clear diagnostics never clears plans/votes/INV7 outcomes.
10. **Evidence and CI (INV8):** every new JVM/Android method is CT-owned and added in the same landed TDD change to exact `--tests Class.method` / instrumentation runner + strict `EXPECTED`. Missing/extra/duplicate/skipped/zero = FAIL. Local RED is captured before implementation; test + minimum producer/caller + CI wiring land atomically after GREEN. Every producer and real caller/EDGE has a separate mutation kill + exact restore + baseline rerun. Spike code is promoted to these CTs or deleted before slice exit.

### Required evidence-state vocabulary for reducers/UI

`NOT_RUN`, `BLOCKED_BY_PRODUCT_GATE`, `STALE_REVALIDATE`, `INCONCLUSIVE_ENVIRONMENT`, `PREEXISTING_UNVERIFIED`, `LAB_ELIGIBLE_HTTPS`, `CANARY_PASSED_ENGINE_ONLY`, `COMMITTED_AWAITING_OFFICIAL_CHECK`, `FULL_PATH_CATALOG_VERIFIED`, `OFFICIAL_CAPABILITY_CONFIRMED`, `EXPECTED_CAPABILITY_GAP`, `FULL_PATH_CONTRACT_FAILURE`, `COLLATERAL_REGRESSION`, `MEMORY_ONLY`, `INCOMPLETE_HISTORY`, `CONFIG_CORRUPT`.

`EXPECTED_CAPABILITY_GAP` is not a false synthetic PASS; `FULL_PATH_CONTRACT_FAILURE` stops R3; `COLLATERAL_REGRESSION` stops R2/R3; invalid official oracles are excluded, not blamed on a strategy.

## 5. Release-to-slice mapping

| Vertical slice | ADR stages | Releasable outcome |
|---|---|---|
| **SLICE-I06-1** | I05 Slice 4 transfer + ADR §8 + TEL-D01…03 | Local shadow telemetry + honest Diagnostics/export UI; no Lab admission and zero runtime control |
| **SLICE-I06-2** | LAB-S0 productionization + LAB-S1 + LAB-D01…05/11 + R1 | Independent signed dogfood/R1 Diagnose profile; Search/Apply compiled OFF; zero production plan writes |
| **SLICE-I06-3** | LAB-S2 + LAB-S3 + LAB-D06 | Search/typed Plan v2 integrated behind R2 code-complete flag; **not releasable without Slice 4** |
| **SLICE-I06-4** | LAB-S4 + LAB-S5 + LAB-D07…10 + E2E extensions | R2 opt-in Search/Apply preview; S5 signed cohort may admit R3 default-visible button; never auto-run/Apply |

## 6. TDD traceability and exact selectors

Package for all JVM and instrumented selectors below: `dev.firstagent.androidbypass.acceptance`. A row with suffix `-A` is headless Android instrumentation unless explicitly marked UI journey; `-D` is Nothing Phone (3a) USB/manual evidence. Device rows are evidence obligations, not reasons to claim a JVM/Android run occurred.

**Pyramid note:** the plan declares 42 primary JVM + 22 exact Android selectors (~66/34 of automated app selectors), intentionally below the skill's usual ~75/25 JVM share because this increment is dominated by JNI, process/Binder death, FGS and real filesystem/adapter risks. Eighteen Android selectors are headless; only four are genuine user-visible journeys (one per major UI surface/flow). Platform behavior is not moved into JVM fakes merely to improve a ratio; deterministic logic still stays in the 42 JVM oracles.

### SLICE-I06-1 — telemetry, attribution, Diagnostics and export

| CT | Primary INV | TEST-ID | Layer | Exact selector / evidence |
|---|---|---|---|---|
| CT-I06-1.1 | INV7 | TEST-I06-1.1 | JVM TDD | `NetworkSessionTrackerTest#publishesCallbackOrderedBasicEpochAndClosesSegmentsOnNetworkChange` |
| CT-I06-1.1 | INV7 | TEST-I06-1.1-A | Headless Android | `DpiTelemetryAcceptanceTest#ownUidDefaultCallbackTracksPhysicalUnderlayWhileOwnVpnActive` |
| CT-I06-1.2 | INV7 | TEST-I06-1.2 | JVM TDD | `HevTunnelAttributionTest#rejectsStaleGapCallbacksAcrossTunnelAndProcessGenerations` |
| CT-I06-1.2 | INV7 | TEST-I06-1.2-A | Headless Android | `DpiTelemetryAcceptanceTest#hevCallbacksRejectStaleTunnelAndGapEpoch` |
| CT-I06-1.3 | INV7 | TEST-I06-1.3 | JVM TDD | `HevTelemetryDeltaTest#rebasesEachAtomicCounterAcrossFiniResetAndEngineOnlySwitch` |
| CT-I06-1.3 | INV7 | TEST-I06-1.3-A | Headless Android | `DpiTelemetryAcceptanceTest#hevStatsAreLockFreeAndRebaseAfterFiniAndEngineOnlySwitch` |
| CT-I06-1.3 | INV7 | TEST-I06-1.3-D / TEL-D01 | Device USB | Wi-Fi + LTE, VPN on, parallel traffic + repeated engine-only switch: no cross-run bytes/votes |
| CT-I06-1.4 | INV4 | TEST-I06-1.4 | JVM TDD | `EngineRunContextTest#preservesImmutableAttributionAcrossSessionAndHostlistTransitions` |
| CT-I06-1.5 | INV7 | TEST-I06-1.5 | JVM TDD | `TelemetryAttributionCoordinatorTest#neverMixesStartingRunOldLineOrSwitchGapVotes` |
| CT-I06-1.5 | INV7 | TEST-I06-1.5-A | Headless Android | `DpiTelemetryAcceptanceTest#recreatedShadeAndActivityRejectStaleRunAndGapVotes` |
| CT-I06-1.6 | INV5 | TEST-I06-1.6 | JVM TDD | `RxZeroWindowDetectorTest#requiresThreeIntervalsAndSeparatesIdleSilenceFromTxWithoutRx` |
| CT-I06-1.6 | INV5 | TEST-I06-1.6-D / TEL-D02 | Device USB | Wi-Fi + LTE screen-off/idle/playback pause: silence classes, no stall claim/restart/auto-vote |
| CT-I06-1.7 | INV7 | TEST-I06-1.7 | JVM TDD | `DpiTelemetryJournalTest#enforcesBoundedAsyncRetentionSelfContainedSummariesAndDegradedWrites` |
| CT-I06-1.7 | INV7 | TEST-I06-1.7-A | Headless Android | `DpiTelemetryAcceptanceTest#boundedJournalRecoversCorruptionAndReportsMemoryOnlyTruthfully` |
| CT-I06-1.8 | INV3 | TEST-I06-1.8 | JVM TDD | `DiagnosticReportExporterTest#projectsOnlyAllowlistedAliasesWithinClipboardAndFileBudgets` |
| CT-I06-1.8 | INV3 | TEST-I06-1.8-D / TEL-D03 + E2E-15 | Device USB + UI | Wi-Fi + LTE planted-secret clipboard + Save/Share report; joins valid only inside one report |
| CT-I06-1.9 | INV7 | TEST-I06-1.9 | JVM TDD | `DiagnosticsUiReducerTest#rendersFreshStaleIncompleteMemoryOnlyAndEngineLayerEvidenceHonestly` |
| CT-I06-1.9 | INV7 | TEST-I06-1.9-A | UI journey | `DpiDiagnosticsAcceptanceTest#telemetryJourneyRendersEvidenceStatesAndClearsOnlyDiagnostics` |
| CT-I06-1.10 | INV5 | TEST-I06-1.10 | JVM TDD | `TgAttemptTelemetryTest#correlatesTypedAttemptsWithoutFeedbackOrRuntimeControl` |
| CT-I06-1.10 | INV5 | TEST-I06-1.10-D / E2E-13 + E2E-14 | Device USB | Formal Wi-Fi + LTE manual ladder under TG transfer (also verifies INV6) and switch rollback faults with telemetry attribution |

### SLICE-I06-2 — disposable Lab shell and independent Diagnose (R1)

| CT | Primary INV | TEST-ID | Layer | Exact selector / evidence |
|---|---|---|---|---|
| CT-I06-2.1 | INV1 | TEST-I06-2.1 | JVM TDD | `DpiRuntimeSupervisorTest#enforcesCapabilitySingleFlightUntilCleanupAndUserStopWins` |
| CT-I06-2.2 | INV4 | TEST-I06-2.2 | JVM TDD | `LabRunContextTest#freezesImmutableAdmissionSnapshotAndRejectsMidRunMutation` |
| CT-I06-2.3 | INV5 | TEST-I06-2.3 | JVM TDD | `LabNetworkAdmissionTest#requiresOrderedValidatedUnderlayAndInvalidatesOnEpochOrRouteChange` |
| CT-I06-2.3 | INV5 | TEST-I06-2.3-D / LAB-D03 + LAB-D04 | Device USB | Wi-Fi↔LTE quick/confirm; captive, blocked/unvalidated, foreign VPN, occupied 1081 |
| CT-I06-2.4 | INV7 | TEST-I06-2.4 | JVM TDD | `LabWorkerProtocolTest#admitsOneBundlePerFreshPidAndRequiresDeathAndPortCleanup` |
| CT-I06-2.4 | INV7 | TEST-I06-2.4-A | Headless Android | `LabWorkerAcceptanceTest#secondRunIsRejectedAndBinderDeathPortReleaseGateCleanup` |
| CT-I06-2.5 | INV7 | TEST-I06-2.5 | JVM TDD | `LabSessionLifecycleTest#cancelsTruthfullyOnDataSyncTimeoutBudgetAndTaskRemoval` |
| CT-I06-2.5 | INV7 | TEST-I06-2.5-A / LAB-D11 | Android + Device | `LabWorkerAcceptanceTest#dataSyncTimeoutCancelsWithoutRemoteServiceExceptionAndRestoresConfig`; plus 300-s first-hit/Cancel on USB |
| CT-I06-2.6 | INV5 | TEST-I06-2.6 | JVM TDD | `NativeRouteProofTest#acceptsOnlyCapturedNonVpnSourceAndRejectsAmbiguity` |
| CT-I06-2.6 | INV5 | TEST-I06-2.6-A | Headless Android | `LabWorkerAcceptanceTest#nativeGetsocknameMatchesCapturedUnderlayAndRejectsVpnSource` |
| CT-I06-2.6 | INV5 | TEST-I06-2.6-D / LAB-D01 + LAB-D02 | Device USB | Nothing Phone Wi-Fi + LTE, VPN off/on, native source + fixture observation + 15-min bound-idle screen-off soak |
| CT-I06-2.7 | INV5 | TEST-I06-2.7 | JVM TDD | `HttpsProbeClientTest#enforcesSocks5hVerifiedTlsDeadlineAndBoundedFraming` |
| CT-I06-2.7 | INV5 | TEST-I06-2.7-A / LAB-D05 | Android + Device | `LabProbeAcceptanceTest#wrongSanUntrustedCaTruncatedChunkedAndConflictingLengthsAreTyped`; valid TLS vs handshake-only on USB |
| CT-I06-2.8 | INV5 | TEST-I06-2.8 | JVM TDD | `ProbeCatalogTest#acceptsOnlyCalibratedFinalOrExactRedirectAndClassifiesProviderMismatch` |
| CT-I06-2.8 | INV5 | TEST-I06-2.8-A | Headless Android | `LabProbeAcceptanceTest#expectedAndUnexpectedRedirectsNeverFollowOrLeakRawLocation` |
| CT-I06-2.9 | INV5 | TEST-I06-2.9 | JVM TDD | `DiagnoseEvaluatorTest#bracketsIncumbentWithNeutralAndControlsWithoutPlanWrites` |
| CT-I06-2.10 | INV8 | TEST-I06-2.10 | JVM TDD | `LabFeaturePolicyTest#failsClosedAndBoundsLocalKillSwitchesByReleaseChannel` |
| CT-I06-2.11 | INV7 | TEST-I06-2.11 | JVM TDD | `LabUiReducerTest#rendersStagedDiagnoseDisclosureFreshnessAndCancelStates` |
| CT-I06-2.11 | INV7 | TEST-I06-2.11-A | UI journey | `LabUiAcceptanceTest#diagnoseJourneyDisclosesEngineLayerAndSurvivesRecreateCancelAndTimeout` |
| CT-I06-2.12 | INV6 | TEST-I06-2.12 | JVM TDD | `LabIsolationContractTest#forbidsProductionAndTelegramWritersFromLabPath` |
| CT-I06-2.12 | INV6 | TEST-I06-2.12-A | Headless Android | `LabWorkerAcceptanceTest#labRunAndWorkerDeathLeaveProductionEngineVpnAndTgStoresUntouched` |

### SLICE-I06-3 — curated Search, Plan v2 and checked composition

| CT | Primary INV | TEST-ID | Layer | Exact selector / evidence |
|---|---|---|---|---|
| CT-I06-3.1 | INV5 | TEST-I06-3.1 | JVM TDD | `SearchSchedulePropertyTest#interleavesMirroredPairsAndStopsAtFirstHardBudget` |
| CT-I06-3.2 | INV5 | TEST-I06-3.2 | JVM TDD | `SearchEvaluatorTest#requiresConfirmedFinalistAndAllowsOnlyPassthroughWhenNeutralHealthy` |
| CT-I06-3.3 | INV5 | TEST-I06-3.3 | JVM TDD | `FullPlanCompositionTest#blocksTargetOrCollateralRegressionAndPreservesCustomResidual` |
| CT-I06-3.4 | INV4 | TEST-I06-3.4 | JVM TDD | `GroupActionRefTest#materializesOnlyAuditedBuiltinsIntoCanonicalGroupActions` |
| CT-I06-3.5 | INV4 | TEST-I06-3.5 | JVM TDD | `ScopedPlanComposerTest#preservesLegacyByteParityAndRejectsOverlapAndNativeBudgetOverflow` |
| CT-I06-3.5 | INV4 | TEST-I06-3.5-A / LAB-D06 | G0 Android + Device | `LabComposerAcceptanceTest#rawByedpiABOutsideSameIpFixtureMatchesPinnedSemantics`; after STEP-I06-3.1, arm64 LAB-D06 also compares composer no-override bytes/validator on Wi-Fi/LTE |
| CT-I06-3.6 | INV4 | TEST-I06-3.6 | JVM TDD | `SessionPlanMigrationTest#migratesConsistentAndDivergentV1WithoutDualRuntimeSsot` |
| CT-I06-3.6 | INV4 | TEST-I06-3.6-A | Headless Android | `LabPlanStoreAcceptanceTest#v1MigrationCutsAllConsumersOverAndFailedMigrationKeepsV1Untouched` |
| CT-I06-3.7 | INV7 | TEST-I06-3.7 | JVM TDD | `EnginePlanStoreFaultMatrixTest#classifiesEveryWriteBoundaryAndReconcilesUnknownByHighestValidGeneration` |
| CT-I06-3.7 | INV7 | TEST-I06-3.7-A | Headless Android | `LabPlanStoreAcceptanceTest#androidRenameDirSyncReadBackFaultsPublishOnlyAppliedOrReconcileUnknown` |
| CT-I06-3.8 | INV3 | TEST-I06-3.8 | JVM TDD | `LabJournalTest#retainsOnlyCensoredCompleteBundlesAndNeverRestoresActionableApplyToken` |
| CT-I06-3.9 | INV7 | TEST-I06-3.9 | JVM TDD | `SearchUiReducerTest#rendersCandidateDiffsResidualLimitsRestartImpactAndEvidenceStates` |
| CT-I06-3.9 | INV7 | TEST-I06-3.9-A | UI journey | `LabUiAcceptanceTest#searchPreviewShowsStagedDisclosureAndCannotApplyAfterDeathOrStaleNetwork` |
| CT-I06-3.10 | INV8 | TEST-I06-3.10 | JVM TDD | `LabReleaseProfileTest#preventsPartialSearchOrPlanV2ReleaseWithoutApply` |

### SLICE-I06-4 — explicit Apply/Revert, full-path evidence and rollout

| CT | Primary INV | TEST-ID | Layer | Exact selector / evidence |
|---|---|---|---|---|
| CT-I06-4.1 | INV5 | TEST-I06-4.1 | JVM TDD | `ApplyAdmissionTest#requiresFreshMatchingStagedFingerprintStableReadyIncumbentAndValidatedArgv` |
| CT-I06-4.2 | INV7 | TEST-I06-4.2 | JVM TDD | `StagedApplyReducerTest#sequencesValidatorTargetReadyCanaryCommitAndSingleRollback` |
| CT-I06-4.2 | INV7 | TEST-I06-4.2-A | Headless Android | `LabApplyAcceptanceTest#realValidatorEngineCanaryCommitAndRollbackPreserveReceiptParity` |
| CT-I06-4.3 | INV5 | TEST-I06-4.3 | JVM TDD | `ProductionCanaryTest#bracketsDecisiveNegativeWithinAttemptAndTimeBudgetBeforeCommit` |
| CT-I06-4.4 | INV7 | TEST-I06-4.4 | JVM TDD | `ApplyRecoveryMatrixTest#enforcesUserStopWinsUnknownReconcileBootRecoveryAndNoBlindAdoption` |
| CT-I06-4.4 | INV7 | TEST-I06-4.4-A | Headless Android | `LabApplyAcceptanceTest#processDeathRevokeAndStorageFaultsRecoverWithoutBlindTargetAdoption` |
| CT-I06-4.4 | INV7 | TEST-I06-4.4-D / LAB-D07 + LAB-D08 | Device USB | Wi-Fi/LTE canary/storage faults, main/:engine death, CANARY/post-COMMIT reboot; physical ENOSPC/power-cut separately NOT RUN if not reproduced |
| CT-I06-4.5 | INV7 | TEST-I06-4.5 | JVM TDD | `ExecutionReceiptAttributionTest#bindsPlanHashArgsDigestRunRoleAndRejectsStaleApplyVotes` |
| CT-I06-4.5 | INV7 | TEST-I06-4.5-A | Headless Android | `DpiTelemetryAcceptanceTest#applyRollbackAndRevertRebaselineSegmentsAndVoteGuards` |
| CT-I06-4.6 | INV6 | TEST-I06-4.6 | JVM TDD | `DpiTelegramIsolationTest#preservesRelayOwnershipAcrossApplyRollbackAndEngineDeath` |
| CT-I06-4.6 | INV6 | TEST-I06-4.6-D / LAB-D09 + E2E-13/14 Apply extension | Device USB | Real TG message + upload + download on Wi-Fi/LTE during Search, Apply, canary failure and rollback |
| CT-I06-4.7 | INV5 | TEST-I06-4.7 | JVM TDD | `OfficialAgreementStoreTest#classifiesPreBrokenPairsAndExcludesInvalidOraclesFromCohort` |
| CT-I06-4.8 | INV8 | TEST-I06-4.8 | JVM TDD | `RolloutGateTest#requiresSignedUtilitySafetyCohortAndKeepsManualRunAndApplyExplicit` |
| CT-I06-4.8 | INV8 | TEST-I06-4.8-D / S5-R3 | Device + signed review | ADR §9.3: ≥12 valid pre-broken pairs/transport, ≥2 sessions, group minimums, ≥75% and ≥9/12 improved, zero blockers; named reviewer |
| CT-I06-4.9 | INV7 | TEST-I06-4.9 | JVM TDD | `EvidenceDisclosureReducerTest#separatesLabCanaryDifferentUidFullPathAndOfficialCapability` |
| CT-I06-4.9 | INV7 | TEST-I06-4.9-A | Headless Android | `LabApplyAcceptanceTest#differentUidHttpsFixtureTraversesTunHevAndByedpiWithoutPlaybackClaim` |
| CT-I06-4.9 | INV7 | TEST-I06-4.9-D / LAB-D10 | Device USB + manual oracle | Included browser exact catalog + official YouTube VOD 60–120 s/seek + Instagram feed/Reels separately (capability-scoped per INV5), pre/post Apply same session ≤10 min |
| CT-I06-4.10 | INV3 | TEST-I06-4.10 | JVM TDD | `UnifiedDiagnosticsReportTest#preventsPlantedSecretsAcrossRunTelemetryLabAndAgreementSections` |
| CT-I06-4.10 | INV3 | TEST-I06-4.10-A | UI journey | `DpiDiagnosticsAcceptanceTest#unifiedPreviewShareAndClearKeepConfigVotesAndLifecycleIntact` |

---

## 7. Vertical slices and ordered TDD steps

### Common landed-change and CI contract (applies to every step)

1. Write one listed CT-owned method and its semantic behavioral assertions first; run its exact selector and save **RED** failure. Do not push a deliberately broken CI gate: land test + minimal producer/caller + workflow/strict summarizer wiring together after local GREEN, preserving the RED transcript in step evidence/ledger.
2. JVM: add fully qualified `Class.method` to `:app:testDebugUnitTest --tests '…'` in `.github/workflows/android-ci.yml` and the exact tuple to `EXPECTED` in `.github/scripts/summarize_jvm_test_results.py`. Android: add exact `Class#method` to `FULL_TEST_SELECTORS` in `.github/scripts/run_android_acceptance.sh` and the matching strict set in `.github/scripts/summarize_android_test_results.py`; update their host harness tests in the same change.
3. No fixed sleeps, copied UI strings, dead storage keys, geometry assertions, vacuous `findViewById != null`, exact JSON/argv pins where behavior proves the contract, or shared singleton/prefs residue. Designed fault seams are `@VisibleForTesting`, restored in `finally`, and read product exported constants/SSOT only.
4. Run the producer mutation and real caller/EDGE bypass separately; each must make the named test RED. Restore exact source (`git diff` mutation hunk = zero), rerun baseline GREEN, then hosted CI. Record skipped/missing/zero as gate failure; classify product vs setup vs instrumentation before changing anything.
5. **Common Allowed Files in every implementation slice:** the four CI/runner/summarizer files above; `acceptance/tests/test_plan_consistency.py`, `test_android_acceptance_runner.py`, `test_android_test_result_summarizer.py`; this increment; `ledger.md`; `e2e/parallel-contours.md`; new `e2e/i06-telemetry-and-lab.md`. Workflow release edits also require `.github/skills/github-actions-runners/SKILL.md`.

### SLICE-I06-1 — Attributed shadow telemetry + Diagnostics/export UI

**INTENT:** close all transferred telemetry debt on the real production path before any Lab code; give users truthful local evidence and safe export without changing engine/TG decisions.

**PRODUCTION PRODUCERS:** C `_Atomic size_t` HEV counters + `fini()` reset; `HevNativeBridge`/`HevTunnelSupervisor`; `EngineRunContext` + `EngineOrchestrator.stableAttribution`; BASIC_V1 `NetworkSessionTracker`; `TelemetrySegmentCoordinator` + `RxZeroWindowDetector`; single-writer `DpiTelemetryJournal`; `DiagnosticReportExporter`; `DiagnosticsUiReducer`.

**REAL CALLERS / EDGES:** `VpnModeService` existing 5-s upstream monitor (no second timer); `EngineOrchestrator` dispatch/STARTING/READY/terminal and expected gap; `TgAttemptTelemetry` terminal events; `ContourShade`/`ShadeActionRouter` and feedback grid; `MainActivity` → `DiagnosticsActivity`; Android Clipboard/`ACTION_CREATE_DOCUMENT`/`ACTION_SEND`; process recreation/corrupt disk/queue overflow.

**CONTRACTS:**
- CT-I06-1.1 [FUNCTIONAL] INV: INV7 — BASIC_V1 tracker is telemetry-only: it uses `registerDefaultNetworkCallback(callback, mainHandler)` for its own UID, stores ordered callback arguments (`onAvailable` + initial capability/link/blocked sequence) rather than synchronous getters, exposes a process-scoped `epoch` without TG debounce/location IDs, marks initial/absent callback as `PENDING/UNKNOWN` coverage, and closes/rebases segments on loss/change. AOSP confirms own-UID default callback follows the physical/default network for a UID excluded by `addDisallowedApplication(packageName)`; BASIC_V1 never gates production Start/Next/VPN nor changes legacy `PoolProfileKey` admission semantics, and `generation=0` is never a substitute.
- CT-I06-1.2 [FUNCTIONAL] INV: INV7 — Service `startupGeneration` → separate READY-published `TunnelEpoch` → in-memory `gapEpoch` reject late native/probe callbacks across stop/revoke, gap begin/close, failed start, HEV recreate and main PID restart; raw `startupGeneration` is never journaled as tunnel identity and health streak behavior remains owned by its health window. One state-derived gap owner covers the whole switch transaction: the expected gap stays/open reopens across F-01 post-READY rollback (`RESULT_STOPPED/FAILED` after promote must reopen the gap before the rollback restart; current `promoteSwitch` clears it and `beginRollback` never reopens it) and closes only on promoted stable READY or truthful terminal/rollback-READY; `VpnModeService` mirrors exactly that owner instead of its own 12-s-only edge.
- CT-I06-1.3 [FUNCTIONAL] INV: INV7 — four HEV fields are lock-free relaxed atomics on supported 64-bit ABIs, accepted only for a READY owner, read via `elapsedRealtime()` stamps, independently rebased on decrease/`fini()`/process reset and on engine-only switch; no mixed-field atomic-snapshot or bytes/packet claim and no negative rates.
- CT-I06-1.4 [FUNCTIONAL] INV: INV4 — immutable `EngineRunContext` separates `selectedConfig` from run attribution: before dispatch the orchestrator creates a `DispatchTicket(dispatchId, operationId, role, configIdentity, argsDigest)` and freezes target config/effective scope/profile across `session→-H`, `-H(A)→-H(B)`, `-H→session`, FAILED and rollback. `:engine` echoes opaque `dispatchId`+`argsDigest` in STARTING/READY/terminal/status results (in-memory; no raw argv in journal); validator/receipt/RunJournal/telemetry/rollback read that context, never stale prefs or `activeStrategy`. Cold start (new main PID or `Application.coldStart()` after process death) may adopt a live engine only when its echo matches the commit-checked dispatch ticket (`noBackupFilesDir/engine-dispatch-ticket.json`, write atomic+commit, never config SSOT); missing/mismatched/corrupt ticket or engine store means `ATTRIBUTION_UNVERIFIED`: no stable attribution/votes/run telemetry, visible “конфигурация движка не подтверждена” + explicit Start/Stop, no blind trust of persisted `SessionState`.
- CT-I06-1.5 [PRESERVATION] INV: INV7 — pending STARTING + old line never becomes stable attribution; clean segments close at switch/network/scheduling gaps; rollback gets new run/segment; UI and shade share one pure vote guard requiring matching rendered `runId+configIdentity`, closed gap, no pending transition and stable attribution; `DpiFeedbackStore.toggle` returns a typed accepted mutation result (`SET|REPLACED|CLEARED` + persistence success, currently Boolean) and Activity/shade both stop on rejected/stale votes (`MainActivity.kt:611–629` currently ignores the result; `ShadeActionRouter.kt:28–47` checks only runId; `VpnModeService.kt:601–631`); telemetry records only an accepted mutation and shows persistence failure truthfully; a repeated committed READY for the already-open run/epochs is idempotent (READY is not a segment boundary: it never re-opens the clean segment nor drops its accumulated totals); READY before a clean network/tunnel context still commits attribution from the ticket/receipt and defers the clean-segment open to network/tunnel settle.
- CT-I06-1.6 [FUNCTIONAL] INV: INV5 — sampler ≤12 JNI reads/min on the existing 5-s monitor only in stable READY, zero in gap/down; actual `elapsedRealtime()` timestamps; valid 4–10 s starting band; rx-zero requires 3 consecutive zero-rx intervals after baseline and emits edge-only `NO_TRAFFIC | TX_WITHOUT_RX | OTHER_QUIESCENT` silence events, never proven stall/action.
- CT-I06-1.7 [FUNCTIONAL] INV: INV7 — nonblocking `TelemetrySink.offer` returns admission only (`ACCEPTED|COALESCED|REJECTED`), 64+8 bounded queue with per-event byte cap (≤2 KiB serialized), ≤2 s coalesce/no disk tick, prompt terminal/export flush, 256-event/256-KiB/30-day ring, idempotent keys `(type, dispatchId/runId/txId/segmentId, phase)` and self-contained terminal/segment summaries. When all 72 slots hold uncoalescable critical events the oldest noncritical/coalescable item is evicted or the event is rejected with `droppedCritical` + `historyComplete=false`; a reserved terminal is never promised always-delivered. `PERSISTED|MEMORY_ONLY|REJECTED` truth arrives asynchronously in the health/flush snapshot with a bounded fence/timeout (offer itself cannot await disk); corruption/overflow/write/censor failure exposes dropped/incomplete truth without affecting runtime.
- CT-I06-1.8 [FUNCTIONAL] INV: INV3 — explicit manual allowlist export uses fresh 128-bit report nonce and report-local aliases/coarse time; compact clipboard ≤64 KiB and complete valid JSON file ≤512 KiB with typed omissions; Save uses the SAF `ACTION_CREATE_DOCUMENT` URI, Share uses the `FileProvider` `content://` path with transient read grant and cache cleanup (missing provider/over-512-KiB/unknown field fails closed, never a world-readable or untrusted `file://` URI); planted secrets/unknown fields fail closed and clipboard sensitivity/warnings are truthful.
- CT-I06-1.9 [FUNCTIONAL] INV: INV7 — thin Diagnostics/home/shade UI shows last ≤30-day aggregates, freshness/coverage/TUN-wide confounding, storage degraded/history incomplete and engine-vs-full-path limits; Clear diagnostics removes only telemetry/Lab derived data after confirmation. Slice 1 does not implement `USER_CAPABILITY_VERDICT` (producer is Slice 4 CT-I06-4.9/4.10) and shows capability/oracle rows as `NOT RUN`; a minimal end-to-end tracer (real Start/READY → bounded journal → Diagnostics → Copy) is the first user-visible milestone inside this slice, then expanded to the full contract without reducing scope.
- CT-I06-1.10 [PRESERVATION] INV: INV5 — the real TG producer is `TgRelayService`'s terminal summary path on `sessionExecutor` (`TgRelayService.kt:214–246`, `TgRelaySession.onOutcome`; `TgAttemptTelemetry.kt` only supplies typed stage/route types and emits nothing): a generation/relay-instance-checked hop hands only allowlisted typed attempt/outcome fields to the diagnostic sink without raw hosts/exceptions, and there is no import/call path into feedback, ladder, evaluator or restart decisions; TG relay/transport behavior remains independent (device primary INV6 row above).

**STEPS:**
- [ ] **STEP-I06-1.1:** RED/GREEN `TEST-I06-1.1`, `1.1-A`, `1.4`, `1.5`: ports/clocks/fakes, immutable run context, DispatchTicket + engine echo, BASIC_V1 tracker (own-UID physical callback), selectedConfig/stableAttribution split, shared pure vote guard with typed toggle outcome; run session/hostlist regression matrix. Kill stale-prefs read, debounce reuse, STARTING publish, ticket-less cold-start adoption, Activity ignored-toggle result and foreign gap/vote acceptance.
- [ ] **STEP-I06-1.2:** RED/GREEN `TEST-I06-1.2`, `1.3` + Android `1.2-A`, `1.3-A`: native atomics + build ABI check, owner-stamped bridge/sampler and per-field rebase. Kill non-atomic counter, init-only/reset omission, cross-switch cumulative delta, F-01 post-READY rollback without reopened gap and stale generation acceptance; restore and rerun native instrumentation.
- [ ] **STEP-I06-1.3:** RED/GREEN `TEST-I06-1.6`, `1.10`: sampler/rx-zero reducer and real `TgRelayService` terminal-summary owner-hop sink wiring (stale relay generation is rejected). Kill 2-interval/3-sample shortcut, assumed 5000 ms, idle=stall, negative rate, cross-executor unguarded publish and telemetry→vote/switch import.
- [ ] **STEP-I06-1.4:** RED/GREEN `TEST-I06-1.7`, `1.8` + Android `1.7-A`: bounded async journal, recovery and exporter. First land the minimal tracer admitted by `offer` → bounded writer → typed health/flush status, then the full ring/coalesce/overflow schema; then exporter. Kill blocking offer, unbounded queue/read, missing byte/age event cap, false reserved-terminal promise, duplicate terminal, reflection/blacklist export, stable cross-report ID, invalid truncation and ignored write result.
- [ ] **STEP-I06-1.5:** RED/GREEN `TEST-I06-1.9` + UI journey `1.9-A`: `DiagnosticsActivity`, home summary, shade stale-vote state, Preview/Copy/Save/Share/Clear. First deliver the user-visible tracer (real Start/READY event visible in Diagnostics and Copy works), then complete aggregates/disclosure/Share/Clear. Keep Activities thin; restore stores/intents in `finally`; prove planted-secret UI/file behavior and configuration/vote survival.
- [ ] **STEP-I06-1.6:** hosted JDK 17 JVM + API 35 strict Android gates; then `TEL-D01…03` and formal E2E-13/14/15 on Nothing Phone (3a), Wi-Fi and LTE separately. Record APK SHA-256/commit/policy/device build/network, actual cadence/bytes/drops/switch latency and all NOT RUN rows.

**ALLOWED FILES (Slice 1, in addition to Common):**
- Native/build: `app/src/main/cpp/hev/src/hev-socks5-tunnel.c`, `app/src/main/cpp/hev_jni.c` (actual JNI path wired by `app/src/main/cpp/hev/CMakeLists.txt:72`), `app/build.gradle.kts` (including one pinned `androidx.core:core` FileProvider dependency).
- Existing Kotlin under `app/src/main/kotlin/io/github/firstagentdev/byezapret/`: `HevNativeBridge.kt`, `VpnUpstreamHealth.kt`, `VpnModeService.kt`, `LatestOnly.kt`, `EngineOrchestrator.kt`, `ByedpiEngineClient.kt`, `ByedpiEngineService.kt`, `RunJournal.kt`, `SessionStateStore.kt`, `StrategySnapshot.kt`, `DpiStrategyLadder.kt`, `DpiFeedbackStore.kt`, `FeedbackNotificationContent.kt`, `ContourShade.kt`, `ShadeActionRouter.kt`, `TgRelayService.kt` (owner-hop callback only, no transport rewrite), `TgAttemptTelemetry.kt`, `AppContainer.kt`, `ByeZapretApplication.kt`, `MainActivity.kt`.
- New Kotlin in the same package: `EngineRunContext.kt`, `EngineAttribution.kt`, `DispatchTicket.kt`, `NetworkSessionTracker.kt`, `TunnelEpoch.kt`, `HevTunnelSupervisor.kt`, `HevTelemetrySampler.kt`, `TelemetrySegmentCoordinator.kt`, `RxZeroWindowDetector.kt`, `TelemetryEvent.kt`, `TelemetrySink.kt`, `DpiTelemetryJournal.kt`, `DiagnosticReportExporter.kt`, `DiagnosticsUiReducer.kt`, `DiagnosticsActivity.kt`. `OperationGate.kt`/`DpiRuntimeSupervisor.kt` are Slice 2 files, not Slice 1.
- Resources/manifest: `app/src/main/AndroidManifest.xml` (FileProvider entry), `app/src/main/res/xml/diagnostics_share_paths.xml` (new), `app/src/main/res/layout/activity_main.xml`, `app/src/main/res/layout/activity_diagnostics.xml`, `app/src/main/res/layout/notification_feedback.xml`, `app/src/main/res/layout/notification_feedback_row.xml`, `app/src/main/res/values/strings.xml`.
- Tests: existing `EngineOrchestratorTest.kt`, `StrategySnapshotTest.kt`, `TgAttemptTelemetryTest.kt`; new JVM `NetworkSessionTrackerTest.kt`, `HevTunnelAttributionTest.kt`, `HevTelemetryDeltaTest.kt`, `EngineRunContextTest.kt`, `TelemetryAttributionCoordinatorTest.kt`, `RxZeroWindowDetectorTest.kt`, `DpiTelemetryJournalTest.kt`, `DiagnosticReportExporterTest.kt`, `DiagnosticsUiReducerTest.kt`; new Android `DpiTelemetryAcceptanceTest.kt`, `DpiDiagnosticsAcceptanceTest.kt` under the existing acceptance test roots.

**SLICE EXIT:** every Slice 1 selector executed and wired, producer/caller mutations killed/restored, no telemetry import in decision code, no production behavior claim from static checks, Wi-Fi/LTE records and privacy review signed. R1 Lab is still gated by STEP-I06-0.3 and entry STEP-I06-2.0 / LAB-S0.

### SLICE-I06-2 — Isolated Lab shell + Diagnose vertical (R1)

**INTENT:** deliver the smallest user-visible Lab outcome—diagnose one saved group—while proving physical underlay, process/FGS lifetime, probe/catalog correctness and zero production/TG mutation.

**PRODUCTION PRODUCERS:** `DpiRuntimeSupervisor`; `LabOrchestrator` + immutable `LabRunContext`; LAB_STRICT_V2 extension of the same `NetworkSessionTracker`; `LabSessionService`; `LabWorkerClient` + `ByedpiLabWorkerService`; debug-only native route hook; `HttpsProbeClient`; `ProbeCatalog`; `DiagnoseEvaluator`; `LabOutcomeStore`; `LabFeaturePolicy`; `LabUiReducer`.

**REAL CALLERS / EDGES:** visible group Diagnose button and notification Cancel; `ConnectivityManager` callbacks/process binding; private Messenger `linkToDeath` both directions; local raw HTTP/TLS/redirect fixtures; API 29–34 lifecycle and API 35 `dataSync` timeout/budget; activity recreation/task removal/network change/Stop Proxy; live `1080` and TG transfer.

**CONTRACTS:**
- CT-I06-2.1 [FUNCTIONAL] INV: INV1 — one capability-token gate serializes Start/Next/Apply/Lab until terminal + worker/port cleanup; foreign finish is no-op; Stop/Cancel invalidate first and `USER_STOP_WINS`; stable READY required for Search while Diagnose may clone saved plan from STOPPED without concurrent Start.
- CT-I06-2.2 [FUNCTIONAL] INV: INV4 — defensive-copied versioned `LabRunContext` and `LabPolicy` freeze group/mode/engine/plan/assignment/suite/network/production snapshot/timestamps/boot marker; no Activity/prefs provider/mid-trial mutable reads; editable knobs only tighten hard ceilings and version evidence.
- CT-I06-2.3 [FUNCTIONAL] INV: INV5 — ordered initial default-network callbacks and continuous LAB_STRICT_V2 coverage require INTERNET+VALIDATED+non-VPN+non-captive; route/DNS/transport/metered/blocked changes cancel immediately; benign signal/privacy-IPv6 churn does not penalize; LTE unobservable handover is bounded by 5-min TTL/recheck, not location APIs.
- CT-I06-2.4 [FUNCTIONAL] INV: INV7 — private same-UID non-FGS `:lab` accepts one ≤32-KiB versioned `MSG_RUN` per fresh PID with only `BIND_AUTO_CREATE`; pre-bind network check then process bind before native load; one-shot admission/self-kill/death links; result counts only after `MSG_CLOSE`+unbind+death+`1081` refusal; `CLEANUP_UNCONFIRMED` holds gate.
- CT-I06-2.5 [FUNCTIONAL] INV: INV7 — visible-action `dataSync` FGS (`START_NOT_STICKY`, non-exported, stopWithTask=false) handles task removal, start-not-allowed/6-h budget and API-35 `onTimeout` as typed cancel/INTERRUPTED with bounded stop; no wake lock; monotonic 300-s cap and suspend gap detection; device_config mutation always resets in `finally`.
- CT-I06-2.6 [FUNCTIONAL] INV: INV5 — debug/test-only post-C-`connect()` `getsockname` proves family + captured LinkProperties source and rejects TUN/VPN/ambiguous source; Java bind/shell route alone is insufficient and release adds no diagnostic hook surface.
- CT-I06-2.7 [FUNCTIONAL] INV: INV5 — every attempt is fresh TCP→domain-form SOCKS5h→default-trust verified TLS/SNI→one bounded identity HTTP/1.1 GET; no cookies/auth/pool/H2/redirect follow/permissive verifier; common 8-s deadline closes both layers; ≤16-KiB header/body and strict Content-Length/chunked/EOF framing; only typed censored results.
- CT-I06-2.8 [FUNCTIONAL] INV: INV5 — versioned built-in port-443 catalog has calibrated final/body profiles and exact relative/absolute-HTTPS `Location` allowlists without userinfo/IP/query/fragment/wildcards; `UNEXPECTED_REDIRECT`/multiple/malformed/captive/provider anomaly is environment/catalog invalid, never PASS or candidate 👎; controls cannot suffix-overlap blocked scope.
- CT-I06-2.9 [FUNCTIONAL] INV: INV5 — Diagnose runs listener-only NEUTRAL and effective INCUMBENT in separate fresh PIDs with pre/post-controls, mirrored pairing and whole-invalid-round discard; emits equivalent/keep/passthrough-diagnosis/unstable/inconclusive typed outcomes and zero production plan/last-good writes.
- CT-I06-2.10 [CONSTRAINT] INV: INV8 — compile-time channel is an upper bound for local `diagnoseEnabled/searchPreviewEnabled/searchUiEnabledByDefault/applyEnabled`; corrupt/unknown policy = all Lab OFF while manual ladder remains; kill-switch cancels and cleans active work, Apply-OFF preserves incumbent/Diagnose and never overrides explicit Stop; no remote control plane.
- CT-I06-2.11 [FUNCTIONAL] INV: INV7 — thin Lab Views + notification render sticky `LabUiState`, staged basic result → per-probe typed evidence → policy/budget/privacy details, explicit own-UID “ByeDPI checked, not app→TUN→HEV/playback” disclosure, responsive Cancel and truthful terminal/interrupted states after recreate.
- CT-I06-2.12 [PRESERVATION] INV: INV6 — Lab, cancellation, worker death and `:engine` isolation leave production `1080`/runId/plan/VPN and TG owner/listener/sockets/transfers unchanged; mechanical dependency gate forbids Lab evaluator/worker imports of production/TG writers.

**STEPS:**
- [ ] **STEP-I06-2.0 / LAB-S0 / G0 (headless entry, no user flow):** after P0-LAB, run one genuine RED→GREEN cycle for `2.3`, `2.4` + `2.4-A`, `2.6` + `2.6-A`, `2.7` + `2.7-A`, `2.8` + `2.8-A`, and raw-fixture `3.5-A`. Build only the minimal direct-test seams: strict admission snapshot/invalidation reducer, one-shot bound worker + native source hook, raw HTTPS/catalog classifier, and hand-built scoped argv A/B/outside fixture (no production `ScopedPlanComposer` yet). Run initial blocked-connectivity and VPN-off/on native-source proofs on target Wi-Fi/LTE. These selectors become permanent regression gates and are **preserved GREEN**, not artificially broken again in later steps. No Lab UI, FGS user flow, Search verdict, Plan v2 write or Apply is reachable. STOP/REPLAN if native underlay or raw grammar is unproven.
- [ ] **STEP-I06-2.1:** RED/GREEN `2.1`, `2.2`, `2.10`: token supervisor, immutable full `LabRunContext`/policy codec and local R1 feature ceiling/kill-switch now call the G0 seams through the real owner; rerun all G0 selectors as integration regression. Kill ownerless `finish`, early gate release, mutable prefs read, capability escalation and remote-policy path.
- [ ] **STEP-I06-2.2:** RED/GREEN `2.5` + Android/USB `2.5-A`: `LabSessionService`, notification/Cancel/deadline/timeout reducer and real API-35 adapter around the supervised run. Kill ignored `onTimeout`, uncancelled worker, missing foreground stop and missing `finally` device_config restore.
- [ ] **STEP-I06-2.3:** RED/GREEN `2.9`, `2.12` + `2.12-A`: complete paired Diagnose vertical and `LabOutcomeStore` using the already-GREEN G0 probe/worker primitives; prove zero production/TG writer calls behaviorally and mechanically. Kill scan-via-1080, shared JNI PID, control-failure candidate penalty and journal-driven config restore.
- [ ] **STEP-I06-2.4:** RED/GREEN `2.11` + UI journey `2.11-A`: `LabActivity`/staged disclosure/home entry/R1 visibility only; recreate/Cancel/kill-switch drills. Search/Apply must be absent, not merely hidden after admission.
- [ ] **STEP-I06-2.5:** full hosted CI, signed R1 dogfood APK and complete LAB-D01…05/11 on Wi-Fi/LTE including active TG transfer, full quick/confirm network-invalidation scenarios and 15-min soak. G0 partial device proofs do not count as completion of these full scenarios.

**ALLOWED FILES (Slice 2, in addition to Common and Slice 1 telemetry files needed for integration):**
- Existing: `AndroidManifest.xml`, `app/build.gradle.kts`, `AppContainer.kt`, `ByeZapretApplication.kt`, `EngineOrchestrator.kt`, `ByedpiEngineClient.kt`, `ByedpiEngineService.kt`, `ByedpiNativeBridge.kt`, `ByedpiValidatorClient.kt`, `ByedpiValidatorService.kt`, `MainActivity.kt`, `NetworkSessionTracker.kt`, `OperationGate.kt`, `app/src/main/cpp/byedpi_jni.c`, `app/src/main/cpp/byedpi/proxy.c`, `.github/scripts/vpn_http_fixture.py`, `.github/workflows/android-release.yml`.
- New main Kotlin in the existing package: `DpiRuntimeSupervisor.kt`, `OperationGate.kt`, `LabContracts.kt`, `LabPolicy.kt`, `LabRunContext.kt`, `LabOrchestrator.kt`, `LabEvaluator.kt`, `LabWorkerClient.kt`, `ByedpiLabWorkerService.kt`, `LabSessionService.kt`, `LabNotificationContent.kt`, `NativeRouteProof.kt`, `HttpsProbeClient.kt`, `ProbeCatalog.kt`, `LabOutcomeStore.kt`, `LabFeaturePolicy.kt`, `LabUiReducer.kt`, `LabActivity.kt`.
- New resources: `app/src/main/res/layout/activity_lab.xml`, `app/src/main/res/layout/view_lab_evidence_row.xml`, `app/src/main/res/values/strings.xml` (append); debug-only manifest/source/resources if required under `app/src/debug/` and no release route-hook export.
- New JVM tests: `DpiRuntimeSupervisorTest.kt`, `LabRunContextTest.kt`, `LabNetworkAdmissionTest.kt`, `LabWorkerProtocolTest.kt`, `LabSessionLifecycleTest.kt`, `NativeRouteProofTest.kt`, `HttpsProbeClientTest.kt`, `ProbeCatalogTest.kt`, `DiagnoseEvaluatorTest.kt`, `LabFeaturePolicyTest.kt`, `LabUiReducerTest.kt`, `LabIsolationContractTest.kt`.
- New Android tests: `LabWorkerAcceptanceTest.kt`, `LabProbeAcceptanceTest.kt`, `LabComposerAcceptanceTest.kt` (G0 hand-built raw fixture), `LabUiAcceptanceTest.kt`; existing `AcceptanceServiceCleanup.kt`, `VpnTrafficProbeActivity.java`, `DpiPresetFixtures.kt` only for shared fixture/cleanup compatibility.

**SLICE EXIT / R1:** Diagnose independently signed and installed; native underlay and non-freezing 15-min soak pass on both transports with VPN off/on; probe/TLS/redirect/FGS/network/kill-switch/privacy/TG matrices pass; production config writes proven zero. Failure of physical route proof stops the Lab track.

### SLICE-I06-3 — Curated Search + typed Plan v2 + checked composer/store

**INTENT:** turn Diagnose primitives into a bounded satisficing Search and one atomic runtime plan model; keep everything behind an unreleasable R2-integration flag until Slice 4 is complete.

**PRODUCTION PRODUCERS:** `SearchScheduler`/`LabEvaluator`; `FullPlanComposition`; `GroupActionRef`/`PlanV2`; `ScopedPlanComposer`; `SessionPlan` codec + `LegacySessionMigration`; `EnginePlanStore` + injectable filesystem/sync/receipt ports; `LabJournal`; `SearchUiReducer`; `LabReleaseProfile`.

**REAL CALLERS / EDGES:** `LabOrchestrator` quick→confirmation→two-full-plan workers; `EngineOrchestrator`/`MainActivity`/shade/Domain Set/Pool/Import/Next atomic consumers; `:validator` and `:engine` argv/digest receipt; cold start/reconcile; Search preview UI and censored run history.

**CONTRACTS:**
- CT-I06-3.1 [FUNCTIONAL] INV: INV5 — deterministic interleaved/mirrored A/B schedule deduplicates exact incumbent AST, validates quick candidates, confirms ≤2 finalists for 3 valid paired rounds with ≤1 whole-round retry and brackets decisive negatives; property/first-hit tests enforce 109 enumerated/112 hard attempts, 30 PIDs, 3.5 MiB, 300 s and global metered budgets.
- CT-I06-3.2 [FUNCTIONAL] INV: INV5 — stable failing neutral + failing incumbent + finalist 3/3 is required for bypass STAGED; healthy neutral permits only measured `PASSTHROUGH`; unstable baseline/lucky quick/budget exhaustion yields explicit inconclusive/no-winner; latency tie-break requires `max(100 ms,15%)`, else pool order; HEV aggregates/RunJournal never enter evaluator.
- CT-I06-3.3 [FUNCTIONAL] INV: INV5 — proposed winner is recomposed with all existing overrides/custom residual and compared against full incumbent in two fresh workers across ≤5 built-in groups with controls; target failure/inconclusive/collateral regression blocks STAGED, same-class failures stay `PREEXISTING_UNVERIFIED`, custom residual AST/base/scope is unchanged.
- CT-I06-3.4 [FUNCTIONAL] INV: INV4 — `PlanV2.groupActions` uses canonical ADR §7.2 `GroupActionRef`: unique enabled built-in group, absent=BASE, explicit PASSTHROUGH, exact audited `pool-NN` lookup + fresh AST parse, candidateSpace/engine/plan hash binding; unknown/duplicate/orphan/raw line/scope/stale catalog fails closed.
- CT-I06-3.5 [FUNCTIONAL] INV: INV4 — composer emits only inline `--hosts` single-group/no-trigger blocks + `--auto n` + common listener args; computes one global enabled exclude set before pairwise overlap checks/coalescing/sorted distinct domains; rejects forbidden options/orphans/overlap/budget overflow; no-override v1/v2 is byte-identical to legacy argv and raw A/B/outside fixture.
- CT-I06-3.6 [FUNCTIONAL] INV: INV4 — consistent v1 becomes `Scoped(overrides=[])`; divergent/corrupt pair becomes `LegacyFlat` + inert editor selection and explicit resave request; valid v2 always outranks legacy, failed first migration leaves v1 untouched/Lab OFF, all consumers cut over atomically with no dual-write and confirmed destructive Pool/Import/Next behavior.
- CT-I06-3.7 [FUNCTIONAL] INV: INV7 — checked writer/scan implements every ADR §10.2 create/write/flush/file-sync/rename/parent-sync/read-back/cleanup and corrupt-higher/oversize+1/duplicate-hash/unreadable/receipt branch; only APPLIED publishes memory; UNKNOWN blocks transitions and reconciles highest valid or CONFIG_CORRUPT; legacy writers fail mechanical gate.
- CT-I06-3.8 [FUNCTIONAL] INV: INV3 — `LabJournal` writes complete redacted bundles only at main-owned terminal within 10/256-KiB/30-day bounds, marks interrupted/evicted completeness, exports per-report aliases and never persists/restores actionable applyToken/target plan as runtime SSOT.
- CT-I06-3.9 [FUNCTIONAL] INV: INV7 — Search UI progressively reveals schedule/progress/cost, ranked finalist evidence and per-group typed diff/scopes, unchanged custom residual warning, pre-existing gaps, 5-min freshness, restart impact and engine-only limitation; Back/Cancel/death/stale network cannot silently Apply; safe policy edits remain within hard bounds.
- CT-I06-3.10 [CONSTRAINT] INV: INV8 — build/release policy cannot expose Search UI, migrate users to Plan v2 or enable STAGED without the complete Slice 4 Apply/canary/recovery capability set; R1 artifact has no dormant reachable Search/Apply entry point and unknown release profile fails OFF.

**STEPS:**
- [ ] **STEP-I06-3.1:** RED/GREEN JVM `3.4`, `3.5`: closed refs, canonical hashes and production composer/legacy byte parity against the **already-GREEN G0 `3.5-A`** raw fixture (rerun it as regression; do not fake a second RED). Then run full arm64 LAB-D06 no-override/composition parity on Wi-Fi/LTE. Kill caller-supplied line, stale catalog acceptance, per-bucket excludes, pre-overlap empty removal, nondeterministic order and raised budget.
- [ ] **STEP-I06-3.2:** RED/GREEN `3.6`, `3.7` + Android `3.6-A`, `3.7-A`: Plan v2 codec/migration, atomic consumer cutover, checked writer/full deterministic fault matrix and real `Os` adapter fault seams. Kill premature memory publish, `UNKNOWN=false→old`, lower-generation win, corrupt-higher fallback, dual-write and unvalidated receipt.
- [ ] **STEP-I06-3.3:** RED/GREEN `3.1`, `3.2`: schedule properties + satisficing evaluator and policy/cellular budget ledger. Kill unmirrored ordering, target-without-pre-control, missing negative post-control, partial-round reuse after invalid environment, lucky quick promotion, healthy-neutral desync win and budget overflow.
- [ ] **STEP-I06-3.4:** RED/GREEN `3.3`, `3.8`: two-worker full-plan composition and bounded censored LabJournal. Kill target-only certification, collateral ignore, custom residual rewrite, `BOTH_FAIL` improvement, journal applyToken resurrection and secret field serialization.
- [ ] **STEP-I06-3.5:** RED/GREEN `3.9`, `3.10` + Search UI journey: preview/diffs/policy editor/release-profile guard. Prove Slice 4 absence blocks R2 artifact, process death makes STAGED historical `canApply=false`, and no shade/global Next silently erases overrides. Run hosted CI + LAB-D06; leave R2 release unchecked.

**ALLOWED FILES (Slice 3, in addition to Common and prior integration files):**
- Existing main Kotlin: `ByedpiCliImporter.kt`, `ByedpiHostlist.kt`, `StrategyPool.kt`, `StrategyScope.kt`, `DomainSetStore.kt`, `UserStrategyListStore.kt`, `SessionStateStore.kt`, `RunJournal.kt`, `EngineOrchestrator.kt`, `ByedpiEngineClient.kt`, `ByedpiEngineService.kt`, `ByedpiValidatorClient.kt`, `DpiStrategyLadder.kt`, `DpiFeedbackStore.kt`, `StrategySnapshot.kt`, `ContourShade.kt`, `ShadeActionRouter.kt`, `MainActivity.kt`, `AppContainer.kt`, `LabOrchestrator.kt`, `LabEvaluator.kt`, `LabContracts.kt`, `LabFeaturePolicy.kt`, `LabUiReducer.kt`, `LabActivity.kt`.
- New main Kotlin: `SessionPlan.kt`, `GroupActionRef.kt`, `PlanV2.kt`, `ScopedPlanComposer.kt`, `NativeArgvBudget.kt`, `EnginePlanEnvelope.kt`, `EnginePlanStore.kt`, `PlanStoragePorts.kt`, `LegacySessionMigration.kt`, `SearchScheduler.kt`, `FullPlanComposition.kt`, `LabJournal.kt`, `SearchUiReducer.kt`, `LabReleaseProfile.kt`.
- Build/resources: `app/build.gradle.kts`, `app/src/main/res/layout/activity_lab.xml`, `app/src/main/res/layout/view_lab_evidence_row.xml`, `app/src/main/res/values/strings.xml`; existing importer/domain/strategy/ladder/engine JVM tests only when their real caller changes.
- New JVM tests: `SearchSchedulePropertyTest.kt`, `SearchEvaluatorTest.kt`, `FullPlanCompositionTest.kt`, `GroupActionRefTest.kt`, `ScopedPlanComposerTest.kt`, `SessionPlanMigrationTest.kt`, `EnginePlanStoreFaultMatrixTest.kt`, `LabJournalTest.kt`, `SearchUiReducerTest.kt`, `LabReleaseProfileTest.kt`.
- New Android test: `LabPlanStoreAcceptanceTest.kt`; existing Slice 2 `LabComposerAcceptanceTest.kt` as G0 regression/LAB-D06 fixture and `LabUiAcceptanceTest.kt` for the Search journey.

**SLICE EXIT (code integration only, NOT R2):** all Search/Plan v2 contracts and mutations green, atomic consumer migration and raw parity proven, no reachable partial R2 profile. Do not publish R2 until Slice 4 exit.

### SLICE-I06-4 — Explicit Apply/Revert + full-path/agreement + rollout UI

**INTENT:** make the only production mutation a separate, informed, recoverable transaction; validate the real different-UID/official-app layers; gate R2/R3 on device safety and measured utility.

**PRODUCTION PRODUCERS:** `ApplyAdmission`; `StagedApplyController`/reducer + durable `PendingTransition`; `ProductionCanary`; `RequestedExecution` receipt binder; `OfficialAgreementStore` + `RolloutGate`; `EvidenceDisclosureReducer`; `UnifiedDiagnosticsReport`; v2-aware release/kill-switch policy.

**REAL CALLERS / EDGES:** explicit Apply tap and fingerprint-guarded Revert; existing `:validator`, `EngineOrchestrator`, `VpnModeService` single TUN owner, `1080` canary; checked `EnginePlanStore`; Stop/home/shade/recreate/process death/reboot; different-UID `VpnTrafficProbeActivity` and included browser; official YouTube/Instagram manual checklist; live Telegram transfer; Diagnostics Health/Agreement/Export.

**CONTRACTS:**
- CT-I06-4.1 [FUNCTIONAL] INV: INV5 — Apply requires in-memory unexpired (≤5 min) STAGED, matching plan/group/policy/catalog/engine/candidate-space hash, continuous same network epoch+route fingerprint, `RUNNING_INCUMBENT_REQUIRED`, no pending transition and fresh `:validator` acceptance of actual `1080` argv; any change = STALE_REVALIDATE, never auto-rerun.
- CT-I06-4.2 [FUNCTIONAL] INV: INV7 — one main-owned transaction persists PREPARED/pending phases, snapshots incumbent, validates then performs bounded switch to target `1080` under one VPN owner, waits matching target READY+receipt, runs canary and only then commits target; any pre-commit failure executes at most one incumbent rollback with checked outcomes and truthful UI gap.
- CT-I06-4.3 [FUNCTIONAL] INV: INV5 — production canary uses fresh raw verified HTTPS to `1080`, ≤20 s/≤6 attempts, controls + post-control for decisive target negative and provider/captive classification; target/control ambiguity never commits or counts candidate 👎; READY alone never promotes and canary is explicitly engine-only under own-UID exclusion.
- CT-I06-4.4 [FUNCTIONAL] INV: INV7 — Stop at every phase invalidates synchronously and `USER_STOP_WINS` without incumbent restart; VPN/network/plan change cancels safely; same-boot post-Stop pending phases preserve committed incumbent without blind adoption/restart and offer explicit Start; new boot checked scan honors USER_STOP_REQUESTED/opt-in; durable committed target adopts normally; UNKNOWN/receipt/rollback storage failures remain visible.
- CT-I06-4.5 [FUNCTIONAL] INV: INV7 — `RequestedExecution(runId,planHash,role,bootId,argsDigest)` and additive RunJournal v2 bind NORMAL/MANUAL_TARGET/LAB_APPLY_TARGET/ROLLBACK to actual engine receipt; canary history is separate, rollback/same-plan Revert gets fresh run+HEV baseline, old target/notification/Activity votes are rejected and old callbacks cannot close a newer gap.
- CT-I06-4.6 [PRESERVATION] INV: INV6 — explicit Apply, canary failure, single rollback, Revert and `:engine` death preserve independent TG service/listener/route and real message/upload/download; expected gap never tears down VPN/TG; failure of restoration is surfaced, never hidden to protect a success metric.
- CT-I06-4.7 [FUNCTIONAL] INV: INV5 — local agreement records bind staged/apply tx, plan/group/suite, synthetic/canary/commit and pre/post official result in the same session started ≤10 min after commit; reducer distinguishes all seven ADR §9.3 classes, requires genuinely pre-broken utility pairs, separates healthy no-regression pairs and excludes ORACLE_INVALID from denominators.
- CT-I06-4.8 [CONSTRAINT] INV: INV8 — R3 requires signed S5 per-transport/session/group minimums and ≥75%/≥9-of-first-12 CONCORDANT_IMPROVED with zero unresolved contract/divergence/collateral/recovery/leak blocker plus recorded budgets/rollback/thermal observations; insufficient cohort=NOT MET; threshold changes need prior ADR version/new cohort; R3 changes button visibility only.
- CT-I06-4.9 [FUNCTIONAL] INV: INV7 — UI stores/displays four separate evidence layers: Lab direct engine, canary direct engine, different-UID app→TUN→HEV→ByeDPI catalog/fixture, and manual official capability; included-browser HTTPS failure classifies full-path contract failure while browser-pass/official-VOD-fail is expected capability gap; no layer implies the next.
- CT-I06-4.10 [FUNCTIONAL] INV: INV3 — unified Diagnostics Health/Agreement and preview/Copy/Save/Share project RunJournal+telemetry+Lab+Apply+agreement through one versioned allowlist with per-report joins/completeness/omissions and planted-secret tests; downgrade is blocked by versionCode and hotfix is new v2-aware APK; Clear keeps plan/votes/INV7 outcomes.

**STEPS:**
- [ ] **STEP-I06-4.1:** RED/GREEN `4.1`, `4.3`: admission/fingerprint/TTL validator and bounded canary scheduler against fake clock/network/engine ports. Kill expired/mismatched evidence admission, auto-refresh, READY-promote, missing post-control and canary→TUN/playback wording.
- [ ] **STEP-I06-4.2:** RED/GREEN `4.2`, `4.4`, `4.5` + Android `4.2-A`, `4.4-A`, `4.5-A`: complete Apply/Revert state machine, durable phases/receipts/recovery and real contours. Kill commit-before-canary, second rollback, Stop-triggered incumbent restart, blind pending adoption, receipt mismatch and cross-run vote/HEV carryover.
- [ ] **STEP-I06-4.3:** RED/GREEN `4.6` + Android different-UID path `4.9-A`: preserve TG ownership and prove the test package really traverses TUN→HEV→ByeDPI to a verified HTTPS fixture; own-UID negative control must bypass TUN. Do not label this official-app playback or carrier-DPI proof.
- [ ] **STEP-I06-4.4:** RED/GREEN `4.7`, `4.8`, `4.9`: agreement codec/reducer, R3 gate and four-layer evidence UI/manual checklist. Kill healthy-target substitution, stale/cross-network oracle inclusion, capability-gap=false-probe reclassification, unresolved divergence ignore and post-hoc threshold edit.
- [ ] **STEP-I06-4.5:** RED/GREEN `4.10` + unified UI journey `4.10-A`: Health/Agreement screen, complete report/export/clear, local incident switches and v2-aware release/hotfix profile. Kill cross-report stable aliases, cut JSON, leaked raw receipt/argv/exception and downgrade/dual-write path.
- [ ] **STEP-I06-4.6:** publish **R2 opt-in preview** only after full hosted JVM + strict API 35 matrix, LAB-D07…09 and TG continuity pass on Wi-Fi/LTE. Execute LAB-D10 + S5 under locked P0-R3; enable R3 only with signed `TEST-I06-4.8-D`. If utility/safety fails, keep R2 preview or Apply/Search OFF per ADR §11; record every NOT RUN/residual risk.

**ALLOWED FILES (Slice 4, in addition to Common and prior integration files):**
- Existing main Kotlin: `EngineOrchestrator.kt`, `EngineStopTransition.kt`, `VpnLifecycleTransition.kt`, `VpnModeService.kt`, `HevNativeBridge.kt`, `ByedpiEngineClient.kt`, `ByedpiEngineService.kt`, `ByedpiValidatorClient.kt`, `RunJournal.kt`, `EnginePlanStore.kt`, `EnginePlanEnvelope.kt`, `EngineRunContext.kt`, `EngineAttribution.kt`, `HevTunnelSupervisor.kt`, `HevTelemetrySampler.kt`, `TelemetrySegmentCoordinator.kt`, `DpiFeedbackStore.kt`, `FeedbackNotificationContent.kt`, `ContourShade.kt`, `ShadeActionRouter.kt`, `TgRelayService.kt` only if a proven caller seam requires it (no transport behavior rewrite), `LabOrchestrator.kt`, `LabContracts.kt`, `LabFeaturePolicy.kt`, `LabUiReducer.kt`, `LabActivity.kt`, `DiagnosticsActivity.kt`, `DiagnosticsUiReducer.kt`, `DiagnosticReportExporter.kt`, `MainActivity.kt`, `AppContainer.kt`.
- New main Kotlin: `ApplyAdmission.kt`, `StagedApplyController.kt`, `ApplyContracts.kt`, `ProductionCanary.kt`, `RequestedExecution.kt`, `OfficialAgreementStore.kt`, `AgreementContracts.kt`, `RolloutGate.kt`, `EvidenceDisclosureReducer.kt`, `UnifiedDiagnosticsReport.kt`.
- Build/manifest/resources/release: `app/build.gradle.kts`, `app/src/main/AndroidManifest.xml`, `app/src/main/res/layout/activity_lab.xml`, `app/src/main/res/layout/activity_diagnostics.xml`, `app/src/main/res/layout/view_agreement_row.xml`, `app/src/main/res/values/strings.xml`, `.github/workflows/android-release.yml`.
- New JVM tests: `ApplyAdmissionTest.kt`, `StagedApplyReducerTest.kt`, `ProductionCanaryTest.kt`, `ApplyRecoveryMatrixTest.kt`, `ExecutionReceiptAttributionTest.kt`, `DpiTelegramIsolationTest.kt`, `OfficialAgreementStoreTest.kt`, `RolloutGateTest.kt`, `EvidenceDisclosureReducerTest.kt`, `UnifiedDiagnosticsReportTest.kt`.
- Android tests: new `LabApplyAcceptanceTest.kt`; existing `DpiTelemetryAcceptanceTest.kt`, `DpiDiagnosticsAcceptanceTest.kt`, `VpnTrafficProbeActivity.java`, `AcceptanceServiceCleanup.kt`, `.github/scripts/vpn_http_fixture.py` only for declared fixtures/cleanup.

**SLICE EXIT:** R2 opt-in artifact has signed provenance/checksum and full safety/privacy/TG/recovery evidence; R3 remains OFF unless S5 gate passes. Post-MVP automation is not unlocked by I06 completion.

---

## 8. Producer + real-caller mutation matrix

Each row requires **two** adversarial checks where producer and caller differ: break the producer result and bypass/misuse the real caller/EDGE. Restore exact source after each RED witness and rerun the selector.

- CT-I06-1.1 | TEST-I06-1.1, 1.1-A | SITE: `NetworkSessionTracker` callback reducer → `TelemetrySegmentCoordinator.onNetworkChanged` and production Start/Next/VPN admission | KILL: synchronous getter wins over callback / debounce or missed lost event leaves old segment open / own-UID callback misclassifies own VPN transport / BASIC_V1 blocks Start or changes PoolProfileKey admission.
- CT-I06-1.2 | TEST-I06-1.2, 1.2-A | SITE: `HevTunnelSupervisor` owner stamp → `VpnModeService` sampler/health callback | KILL: omit one tuple field / accept foreign `gapEpoch` after close or recreate / leave gap closed during F-01 post-READY rollback.
- CT-I06-1.3 | TEST-I06-1.3, 1.3-A | SITE: C relaxed atomic load/store + `fini()` → `HevTelemetrySampler` per-field delta | KILL: non-atomic/locked read, reset in init only, clamp negative to zero rate, or reuse baseline across engine-only switch.
- CT-I06-1.4 | TEST-I06-1.4 | SITE: `EngineRunContext` + `DispatchTicket` → `:engine` echo/cold-start adoption/RunJournal/validator caller | KILL: read current prefs or `activeStrategy` at READY, lose effective `-H` vs session scope on transition/rollback, or adopt a live engine without matching dispatch/args digest.
- CT-I06-1.5 | TEST-I06-1.5, 1.5-A | SITE: `stableAttribution`/segment close and pure vote guard → `ShadeActionRouter`, `VpnModeService` and `MainActivity` feedback grid | KILL: publish on STARTING with old line / accept rendered-old vote after gap or rollback / Activity ignores typed toggle failure / telemetry records rejected vote.
- CT-I06-1.6 | TEST-I06-1.6 | SITE: sampler timestamps/rx detector → `VpnModeService` 5-s monitor | KILL: idealized 5-s delta, 2 intervals, idle=TX_WITHOUT_RX, or event invokes restart/vote.
- CT-I06-1.7 | TEST-I06-1.7, 1.7-A | SITE: queue/codec/file port → `TelemetrySink.offer` terminal/export/health caller | KILL: unbounded allocation/queue or missing per-event cap, promise reserved terminal delivery, hide droppedCritical/INCOMPLETE, evict totals, or report PERSISTED after failed write.
- CT-I06-1.8 | TEST-I06-1.8 | SITE: allowlist projector/alias registry + Share FileProvider/SAF caller → Clipboard/Save/Share | KILL: blacklist serialization, stable hash across reports, mid-string cut, unknown field best-effort export, missing provider/grant or world-readable cache file.
- CT-I06-1.9 | TEST-I06-1.9, 1.9-A | SITE: `DiagnosticsUiReducer` → Activity/Clear action | KILL: stale/incomplete shown healthy / Clear touches plan, votes or lifecycle store.
- CT-I06-1.10 | TEST-I06-1.10 | SITE: `TgRelayService` terminal summary/owner-hop → diagnostic sink | KILL: raw host/exception escapes / unguarded cross-executor publish from stale relay generation / failure writes 👎 or calls ladder/VPN owner.
- CT-I06-2.1 | TEST-I06-2.1 | SITE: token `OperationGate` → supervisor Start/Stop/Lab callers | KILL: ownerless finish closes newer op / gate releases before port death / Stop waits behind Lab.
- CT-I06-2.2 | TEST-I06-2.2 | SITE: defensive `LabRunContext` → worker schedule/policy editor | KILL: mid-run prefs read / mutable list alias / UI knob exceeds hard cap without policy revision.
- CT-I06-2.3 | TEST-I06-2.3 | SITE: ordered admission/route fingerprint → `LabOrchestrator` callback invalidation | KILL: missing initial capability order / stale handle ABA / signal jitter penalty / 1500-ms debounce.
- CT-I06-2.4 | TEST-I06-2.4, 2.4-A | SITE: Messenger admission/death/port oracle → `LabWorkerClient` cleanup | KILL: `BIND_ABOVE_CLIENT`, second MSG_RUN, result accepted before death+1081 close, arbitrary Bundle URL/path.
- CT-I06-2.5 | TEST-I06-2.5, 2.5-A | SITE: FGS timeout/budget callback → `LabSessionService` Cancel | KILL: ignore `onTimeout`/start rejection / no stopSelf / leave shortened device_config behind.
- CT-I06-2.6 | TEST-I06-2.6, 2.6-A | SITE: native post-connect `getsockname` → worker preflight admission | KILL: Java bind treated as native proof / RFC1918 blanket reject / VPN source accepted.
- CT-I06-2.7 | TEST-I06-2.7, 2.7-A | SITE: raw SOCKS/TLS/framing parser → `HttpsProbeClient` caller | KILL: IP-form CONNECT, permissive verifier, reused socket, remote-length allocation, ignored trailing truncated body.
- CT-I06-2.8 | TEST-I06-2.8, 2.8-A | SITE: catalog `ExpectedHttpOutcome` → probe classifier/evaluator | KILL: follow 3xx, substring/wildcard Location, unknown redirect=PASS or candidate failure, raw Location log.
- CT-I06-2.9 | TEST-I06-2.9 | SITE: paired Diagnose reducer → `LabOrchestrator` arm runner | KILL: target requested after dual-control outage / partial invalid round kept / Diagnose calls plan writer.
- CT-I06-2.10 | TEST-I06-2.10 | SITE: channel policy merge → Lab/Apply admission and kill-switch | KILL: local flag exceeds channel / corrupt config enables / Apply-OFF restarts incumbent after explicit Stop.
- CT-I06-2.11 | TEST-I06-2.11, 2.11-A | SITE: `LabUiReducer` → LabActivity/notification recreate | KILL: old callback overwrites terminal / engine-layer result labelled full-path or playback / Cancel only hides UI.
- CT-I06-2.12 | TEST-I06-2.12, 2.12-A | SITE: Lab dependency boundary → live production/TG fakes and services | KILL: Lab imports/calls `1080`, last-good, plan or TG stop / worker death cascades main contours.
- CT-I06-3.1 | TEST-I06-3.1 | SITE: schedule generator + budget ledger → Search loop | KILL: fixed arm order, duplicate incumbent trial, retry >1 invalid round, first-hit 110/113/31-worker/300-s+1 bypass.
- CT-I06-3.2 | TEST-I06-3.2 | SITE: finalist verdict/latency comparator → STAGED producer | KILL: quick pass promotes, neutral-healthy desync wins, noisy <100 ms latency wins, RunJournal/HEV enters score.
- CT-I06-3.3 | TEST-I06-3.3 | SITE: full-plan comparator → final two-worker caller | KILL: certify target alone / ignore collateral / drop custom residual / mark BOTH_FAIL improvement.
- CT-I06-3.4 | TEST-I06-3.4 | SITE: `GroupActionRef` resolver/hash → `ScopedPlanComposer` | KILL: caller line accepted, arbitrary imported ID, duplicate group last-wins, changed candidateSpace hash still applies.
- CT-I06-3.5 | TEST-I06-3.5, 3.5-A | SITE: exclude/overlap/coalesce composer → `:validator` + raw native engine | KILL: excludes per bucket, empty removed before overlap, insertion-order argv, trailing `-A` or 129-arg acceptance.
- CT-I06-3.6 | TEST-I06-3.6, 3.6-A | SITE: v1/v2 migration → all config consumers | KILL: dual-write, legacy beats valid v2, divergent owners guessed, failed migration destroys v1, shade Next clears overrides silently.
- CT-I06-3.7 | TEST-I06-3.7, 3.7-A | SITE: checked write/rename/fsync/read-back/scan → cold-start/UI/Apply caller | KILL: publish before APPLIED, UNKNOWN→old, corrupt higher ignored, duplicate generation accepted, `AtomicFile` alone.
- CT-I06-3.8 | TEST-I06-3.8 | SITE: terminal redacted bundle writer → Lab history/export reader | KILL: partial worker writes disk, evicted run looks complete, persisted STAGED restores applyToken, secret survives projection.
- CT-I06-3.9 | TEST-I06-3.9, 3.9-A | SITE: `SearchUiReducer` → preview/Apply button enablement | KILL: hidden residual/restart impact, stale/dead run Apply enabled, knob beyond ceiling, one-tap auto-Apply from Search completion.
- CT-I06-3.10 | TEST-I06-3.10 | SITE: release profile builder → manifest/UI/admission | KILL: R2 preview ships without Apply / R1 contains reachable Search / unknown profile defaults ON.
- CT-I06-4.1 | TEST-I06-4.1 | SITE: STAGED fingerprint/TTL admission → explicit Apply tap | KILL: wall-only TTL, missing route recheck, STOPPED incumbent admitted, validator checks different argv.
- CT-I06-4.2 | TEST-I06-4.2, 4.2-A | SITE: `StagedApplyController` → real EngineOrchestrator/PlanStore | KILL: commit at READY/before canary, parallel VPN owner, retry rollback twice, ignore rollback terminal/storage failure.
- CT-I06-4.3 | TEST-I06-4.3 | SITE: `ProductionCanary` → commit decision | KILL: no post-control, 7th attempt/20-s+1 accepted, provider 429 blamed on target, canary labelled TUN/official proof.
- CT-I06-4.4 | TEST-I06-4.4, 4.4-A | SITE: durable pending recovery reducer → Stop/recreate/reboot callers | KILL: Stop restarts incumbent, stale callback closes new gap, post-Stop target adopted blindly, boot ignores USER_STOP_REQUESTED.
- CT-I06-4.5 | TEST-I06-4.5, 4.5-A | SITE: `RequestedExecution` receipt → RunJournal/attribution/vote/sampler | KILL: planHash without argsDigest, rollback reuses run/segment, canary enters committed stats, stale Apply vote accepted.
- CT-I06-4.6 | TEST-I06-4.6, 4.6-D | SITE: DPI switch/cascade owner → live TG relay/transfer | KILL: Apply stops TG or changes direct route / expected gap tears down VPN/TG / rollback failure suppressed.
- CT-I06-4.7 | TEST-I06-4.7 | SITE: agreement admission/classifier → S5 cohort calculator | KILL: initially healthy target counts as pre-broken, cross-session/>10-min oracle counts, ORACLE_INVALID enters denominator, seven classes collapsed.
- CT-I06-4.8 | TEST-I06-4.8 | SITE: `RolloutGate` → R3 feature policy | KILL: <12/session/group shortage passes, 8/12 or 74% passes, unresolved divergence ignored, R3 starts background run/auto-Apply.
- CT-I06-4.9 | TEST-I06-4.9, 4.9-A, 4.9-D | SITE: evidence-layer reducer → different-UID fixture/browser/official checklist | KILL: own-UID canary called full-path, fixture called playback, browser-pass+VOD-fail called contract failure, stale official result accepted.
- CT-I06-4.10 | TEST-I06-4.10, 4.10-A | SITE: unified projector/health UI → Share/Clear/hotfix policy | KILL: any section bypasses allowlist, aliases join across reports, Clear deletes votes/plan, old APK downgrade/dual-write reintroduced.

## 9. Android, device and release evidence matrix

| Gate | Required real evidence | Explicit non-substitute / limitation |
|---|---|---|
| Hosted JVM every landed change | Exact 42 new primary JVM selectors cumulatively wired + existing suite, lint/assemble, host summarizer/plan tests on pinned JDK 17/SDK | No Binder/JNI/TUN/carrier/official-app claim |
| Hosted/local API 35 Android | Every `-A` selector actually collected in strict FULL gate; real `:lab/:engine/:validator`, JNI, files+injected faults, TLS/redirect fixtures, death/FGS/receipt/UI journeys | Emulator x86_64 ≠ Nothing OS arm64/ISP; skipped/missing = FAIL |
| TEL-D01…03 + E2E-13/14/15 | Nothing Phone (3a) Wi-Fi and LTE separately; parallel traffic, engine-only switches, idle/screen-off, votes/restart, formal manual switch faults and planted-secret exports | Informal prior dogfooding is not a formal transferred PASS |
| LAB-D01/D02 | Full Diagnose/Search as applicable + 15-min bound-idle screen-off; VPN off/on; native source match, fixture source, `1080`/runId/plan unchanged, `hasAboveClient=false`, main/worker not cached/frozen, TG download completes | `dumpsys` alone is supporting evidence, not behavioral PASS |
| LAB-D03/D04/D05/D11 | Network switches, captive/unvalidated/blocked/foreign VPN/occupied port; wrong-SAN/CA/truncation; shortened dataSync timeout + `finally` reset + 300-s first-hit/Cancel | No fallback to weaker VALIDATED/probe policy without Q/ADR |
| LAB-D06 | arm64 raw scoped A/B/outside same-IP + 5 groups/custom residual/no-override byte parity on Wi-Fi/LTE | JVM argv golden alone is not native parity |
| LAB-D07/D08 | Real adapters + injected canary/rename/dir-sync/read-back/UNKNOWN/rollback; kill `:lab` before/after result, `:engine` in canary, main in Lab/CANARY/post-COMMIT; clean reboot CANARY/post-COMMIT | Physical ENOSPC or sudden power-cut not safely reproduced = explicit NOT RUN/residual risk; clean reboot ≠ power-cut proof |
| LAB-D09 + Apply E2E | Real official Telegram message + upload + download during Search, Apply, failed canary, rollback/Revert on Wi-Fi/LTE | Main-PID kill checks truthful recovery, not continuity of services in the dead PID |
| LAB-D10 + S5/R3 | Included browser exact public catalog through TUN; pre/post official YouTube VOD 60–120 s + seek and Instagram feed/Reels separately in same session ≤10 min; locked ADR §9.3 cohort and named reviewer | Different-UID test fixture ≠ included public catalog ≠ official app QoE; QUIC/WhatsApp/calls NOT CLAIMED |

Every device record in `e2e/i06-telemetry-and-lab.md` includes APK SHA-256, source commit, release/channel and kill-switch state, plan/policy/catalog schemas and revisions, device build/ABI, network scenario, exact actions/commands, measured duration/requests/bytes/workers/rollback gap, PASS/FAIL/NOT RUN, limitations and named reviewer. No threshold is recalibrated after seeing the final cohort without a new independent cohort.

## 10. Final Definition of Done

I06 is **DONE** only when:

- [ ] P0-A/P0-TEL/P0-LAB/P0-R2 admissions and required product decisions are explicitly recorded; P0-R3 is either signed and passed for R3 or R3 remains verifiably OFF with `NOT MET/BLOCKED`, never implied enabled.
- [ ] All 42 CTs map to executed exact selectors (42 primary JVM + 22 exact Android selectors); all declared Android selectors ran in strict gates; producer **and** real-caller mutations were killed/restored with baseline GREEN; hosted CI run IDs are linked.
- [ ] All transferred I05 telemetry debt is closed in I06 with actual JVM/Android/Wi-Fi/LTE/export evidence; frozen I05 was not edited and no transferred test was backmarked PASS.
- [ ] HEV counters are atomic/per-field rebased across `fini()`, process and engine-only switches; `TunnelEpoch`, network epoch, segment and gap guard are never conflated; idle/rx-zero never triggers feedback/recovery.
- [ ] Diagnose R1 proves zero production config writes; native physical underlay/non-freezing worker/FGS/death/network/TLS/redirect/privacy gates pass independently on target Wi-Fi/LTE.
- [ ] S2+S3+S4 ship only as one R2 opt-in profile; `GroupActionRef`→`GroupAction`, scoped raw parity, atomic Plan v2 cutover, full checked FS/Apply/UNKNOWN/recovery/Stop/Revert matrices and live TG continuity pass.
- [ ] UI Activities remain thin, all evidence layers/stale/incomplete states are honest, all journals/exports meet bounds and planted-secret tests, local kill-switch/hotfix/v2 downgrade drills pass, and Clear preserves non-diagnostic state.
- [ ] Official-app utility/agreement is reported separately from synthetic evidence with named review; every unexecuted physical fault/capability remains `NOT RUN`/residual risk. No `Q50-B` automation was introduced.
