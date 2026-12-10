---
Plan-Format: AI-NATIVE-PLAN-V2
Increment-ID: RM-android-bypass-I05
Roadmap-ID: RM-android-bypass
status: ACTIVE
dependencies: [RM-android-bypass-I03, RM-android-bypass-I04]
---

# I05 — Per-App Routing, Isolated Candidate Lab, Strategy Search & Auto-Recovery

## Goal

Turn the working ByeDPI → HEV → VPN contour (I03) into a reliable, user-friendly anti-DPI system without interrupting Telegram (I04):
1. Make **per-app routing a core I05 feature**: let the user choose whole apps to include in the TUN or exclude from it using Android's mutually exclusive include/exclude list modes. If a browser is included, all its traffic stays in TUN; DomainSet limits only what ByeDPI processes, never TUN routing. The default mode remains OPEN (Q51), as does whether Telegram/ByeZap are hard-excluded or user-overridable (Q52).
2. Manage normalized, versioned **Domain Sets** with separate **RuntimeScope** (what ByeDPI `--hosts` processes) and **ProbeSet** (targets plus independent control domains); do not conflate these with TUN routes.
3. Evaluate strategies through an honest, classified oracle that distinguishes candidate-specific failure from DNS, provider, server, or general-network failure. HTTP/TLS evidence never certifies YouTube playback.
4. Run bounded, cancellable candidate tests/search in a separate ByeDPI laboratory process and loopback listener (`127.0.0.1:1081`) while the production-facing SOCKS endpoint (`127.0.0.1:1080`) and active production worker remain untouched. Lab runs never snapshot/replace/restore production because they do not mutate it; only a separate, monitor-triggered production switch uses transactional `last-good` rollback.
5. Detect network-session changes and sustained production degradation. Treat old evidence as historical/prior evidence and revalidate on the currently observed underlay. Apply Q3's current last-good/neutral recovery unless Q50 explicitly approves the proposed single, bounded candidate failover. **Whether lab-qualified candidates are admitted/selected without a manual confirmation for each remains OPEN (Q50); the recommendation is recorded there.**
6. Maintain a profile-scoped Candidate Pool and a hysteresis-guarded **DpiHealthMonitor** (`K=3` consecutive failures as a provisional default; cooldown bounds repeated scans/switches but must not delay the first recovery attempt after confirmed degradation). Evidence is scoped to transport, target set, engine/config revision, observed network session and time—not a promise for every LTE cell.

## Exit Criteria

1. All `CT-I05-*` contracts have GREEN Layer 1 JVM TDD tests (`:app:testDebugUnitTest`) with verified mutation kills, plus clean `:app:lintDebug` and `:app:assembleDebug`.
2. On Nothing Phone (3a), Wi-Fi and LTE are validated separately:
   - After Q51–Q53 close, verify the selected include/exclude mode and apply timing against real test UIDs: included apps route as a whole through TUN; excluded apps bypass TUN as a whole; Chrome/browser traffic outside the active DomainSet still remains in TUN and receives no ByeDPI processing. Verify Telegram/ByeZap package treatment matches Q52.
   - User can manage/select a DomainSet and run bounded search with visible progress/cancel. During each lab run, production stays on its original process, port, active strategy and persisted `last-good`; prove the lab's external sockets use the intended physical underlay and do not loop through production TUN. Bind lab evidence to the selected `appRoutePolicyHash` and exclude route-incompatible pool evidence from auto-selection. Lab startup failure, cancellation, process death, collision, or invalid route must leave production unchanged.
   - A network-generation change during a lab trial cancels/invalidates its result rather than marking the candidate bad. A switch between Wi-Fi and LTE is device-tested. A cellular tower handover that Android does not expose as a distinct network event is not claimed as detected; the production health oracle must still detect any resulting degradation.
   - Close Q50 and Q54 before implementing production health probes/automatic recovery; close Q51–Q53 before implementing per-app routing. Implement candidate generation using the accepted Q55 staged method; derive its typed operation/compatibility grammar from the pinned source and profiles. If the recommended automatic policy is approved, demonstrate bounded control-vs-target classification, automatic pool eligibility, degradation-triggered current-network revalidation, one controlled production canary and rollback on failure. No lab scan by itself may trigger a production switch.
   - An active Telegram file transfer survives any production canary/switch and rollback (`INV6`).
   - Official YouTube playback is manually verified and recorded; HTTP/TLS probes and automatic selection never claim playback certification.
3. Evidence and limits are recorded in `ledger.md` and `e2e/parallel-contours.md`; unobserved tower handovers or unavailable network paths are explicitly `NOT RUN`/unproven, not PASS.

## Scope & Non-goals

**In scope:**
- Whole-app routing policy/store and UI in I05: mutually exclusive Android include-apps or exclude-apps mode, picker/list persistence, safe `VpnService.Builder` integration and route-state display. Default mode and special-package override policy remain open under Q51/Q52; change-apply timing remains open under Q53.
- Pure-Kotlin headless models/stores/controllers for `DomainSetStore`, `DpiProbeEvaluator`, isolated `DpiLabRunner`, `DpiStrategySearcher`, `CandidatePoolStore`, network-generation tracking and `DpiHealthMonitor`, plus the Android/native process supervisor needed to launch the pinned ByeDPI lab worker independently from production.
- Explicit host/subdomain matching and DomainSet import preview/diff; no CIDR/IPSet matching and no DomainSet-to-IP TUN routing. Keep domain rules/import on a separate screen from app routing.
- Thin Android UI wiring for domain lists and search progress/cancel/status. Candidate feedback is optional supplemental evidence, not a per-candidate lab approval step under the proposed policy; official-app YouTube feedback remains distinct from automated probe results.
- Bounded, local-only diagnostic journal for network generations, probe classifications, candidate hashes, switches and rollback outcomes; export occurs only on an explicit user action.

**Non-goals (explicitly excluded from I05):**
- Switching to Zapret2 / `nfqws2` / Shizuku Test-TAP / root backend absent a proven repeatable ByeDPI capability gap.
- Hostlist-to-IP TUN routes, service-wide domain/subdomain discovery backend, CIDR/IPSet hostlists, executable remote scripts/configs, ML ranking, unbounded/hidden timer-only scanning, MITM payload inspection, or automated YouTube playback certification.
- Telegram WS proxy UI; it remains a separate contour/card and is not mixed with per-app routing or DomainSet processing.

## Architectural & Product Invariants

- **INV3 (Privacy):** Logs and evidence records never leak secrets, full URLs with query params, or user payloads; only domain IDs/hashes, status classes, and timing/byte counters.
- **INV4 (Validated Structured Data):** Every `DomainSet`, `StrategyCandidate`, and `CandidatePool` entry carries `schemaVersion`, `engineRevision` (`e2684772...`), content SHA-256 hash, and passes strict validation before persistence or engine launch.
- **INV5 (Bounded Evidence-Based Recovery):** One DPI lifecycle owner supervises two isolated ByeDPI workers: the production worker behind the production-facing SOCKS endpoint (`127.0.0.1:1080`) and a serialized lab worker on a distinct loopback-only endpoint (`127.0.0.1:1081`). If a dispatcher is used, `1080` remains the stable endpoint and only its worker target changes during an authorized switch. Lab work never stops/reconfigures production or mutates persisted `last-good`; lab sockets must be proven to use the selected physical underlay and not loop through TUN. A detected network-session change makes in-flight results stale/`NETWORK_CHANGED`, not candidate failure. Snapshot `last-good` only for a monitor-triggered production switch/canary and restore it (or neutral no-desync TUN with "bypass unconfirmed") on every failure/cancel/timeout. Keep the cellular caps (`1,000 req / 512 MiB` per round, `5,000 req / 2 GiB` per day, max 2 concurrent probes per bucket, `Retry-After` / 429 / 503 backoff); cooldown must bound repeated work without delaying the first recovery attempt.
- **INV6 (Telegram Continuity):** Candidate lab work and DPI production switch/rollback never stop, reconfigure, or route through TUN the independent `TgRelayService`.
- **Thin UI Rule:** All orchestration, timers, cursors, budgets, and state machines live in headless testable classes; `MainActivity` only renders state and forwards user intents. Diagnostic records remain local and are exported only on explicit user action.

## TDD Traceability Table

| Contract | Primary INV | TEST-ID | Layer | Selector |
|---|---|---|---|---|
| `CT-I05-1.1` | `INV4` | `TEST-I05-1.1` | JVM TDD | `DomainSetStoreTest` |
| `CT-I05-1.2` | `INV4` | `TEST-I05-1.2` | JVM TDD | `DomainSetStoreTest` |
| `CT-I05-2.1` | `INV5` | `TEST-I05-2.1` | JVM TDD | `DpiProbeEvaluatorTest` |
| `CT-I05-2.2` | `INV5` | `TEST-I05-2.2` | JVM TDD | `DpiLabRunnerTest` |
| `CT-I05-2.3` | `INV5` | `TEST-I05-2.3` | JVM TDD | `DpiFeedbackStoreTest` |
| `CT-I05-2.4` | `INV5` | `TEST-I05-2.4` | JVM TDD | `DpiLabRunnerTest` |
| `CT-I05-4.3` | `INV5` | `TEST-I05-4.3` | JVM TDD | `DpiHealthMonitorTest` |
| `CT-I05-3.1` | `INV5` | `TEST-I05-3.1` | JVM TDD | `DpiStrategySearcherTest` |
| `CT-I05-3.2` | `INV4` | `TEST-I05-3.2` | JVM TDD | `DpiStrategyGeneratorTest` |
| `CT-I05-4.1` | `INV5` | `TEST-I05-4.1` | JVM TDD | `CandidatePoolStoreTest` |
| `CT-I05-4.2` | `INV5` | `TEST-I05-4.2` | JVM TDD | `DpiHealthMonitorTest` |
| `CT-I05-5.1` | `INV1` | `TEST-I05-5.1` | JVM TDD | `AppRouteSelectionStoreTest` |
| `CT-I05-5.2` | `INV1` | `TEST-I05-5.2` | Device USB | `DpiVpnAcceptanceTest.startHevVpnPerAppIncludeExcludeAndDomainBoundary` |
| `CT-I05-E2E` | `INV6` | `E2E-13/14/15` | Device USB | Nothing Phone (3a) Wi-Fi + LTE |

---

## Vertical Slices

**Implementation priority:** Per-app routing (`SLICE-I05-5`) is the first I05 user-facing slice because the user identified it as a core feature; it is not deferred to I06. Existing slice/CT IDs are retained for traceability. Candidate generation follows the accepted Q55 method; automatic production recovery remains gated by Q50/Q54.

### SLICE-I05-1: Domain Sets (`DomainSetStore`) & `ProbeSet` vs `RuntimeScope`

**INTENT:** Give users and the evaluator clean, validated, versioned domain lists with explicit separation between what ByeDPI processes (`RuntimeScope` → `--hosts`) and what the evaluator tests (`ProbeSet` = target domains + "do-not-break" control domains). `DomainSet` is not a TUN route: Android routes IP prefixes, and hostlist-to-IP mapping remains deferred.

**PRODUCTION PRODUCER:** New `DomainSetStore.kt` (pure Kotlin, zero Android imports); updated `ByedpiHostlist.kt` / `PresetStore.kt` integration; thin UI domain-set selector/editor in `MainActivity.kt`.

**REAL CALLER / EDGE:** User imports/edits a domain list or selects a built-in preset (e.g. YouTube/Google, Discord, General) before running DPI or strategy search; invalid entries (CIDR, schemes, wildcards, duplicates) are rejected or normalized with a clear preview diff before saving.

**CONTRACTS:**
- **`CT-I05-1.1` [FUNCTIONAL] INV: INV4** — `DomainSet` stores `id`, `name`, `schemaVersion`, `includeDomains`, `excludeDomains`, `probeTargets`, `controlDomains`, and deterministic `contentSha256`. Normalization lowercases, trims, deduplicates, strips trailing dots, and rejects IP/CIDR/URL/invalid hostnames with typed validation errors. Effective runtime hosts equal `includeDomains - excludeDomains`.
- **`CT-I05-1.2` [FUNCTIONAL] INV: INV4** — `DomainSetStore` persists and reloads versioned JSON atomically, provides built-in default sets (YouTube, Discord, General + control domains), computes import diffs (`added`, `removed`, `invalid`), and separates `RuntimeScope` from `ProbeSet` so adding a probe target never silently mutates ByeDPI `--hosts`.

**STEPS:**
- [ ] **STEP-I05-1.1:** Write RED JVM tests (`DomainSetStoreTest`), implement `DomainSetStore.kt` (models, normalizer, SHA-256 hash, include/exclude resolution, diff preview, built-in presets, JSON codec), verify GREEN + mutation kills (remove exclude subtraction; accept CIDR).
- [ ] **STEP-I05-1.2:** Wire active `DomainSet` `RuntimeScope` into `ByedpiHostlist` / `DpiController` and add clean domain-set selector & import preview UI in `MainActivity.kt`. Verify `:app:testDebugUnitTest :app:lintDebug :app:assembleDebug`.

---

### SLICE-I05-2: Honest `DpiProbeEvaluator` & Isolated Candidate Lab

**INTENT:** Compare bounded candidate probes through a dedicated ByeDPI lab worker on loopback port `127.0.0.1:1081`, while the production-facing SOCKS endpoint stays at `127.0.0.1:1080` and its current strategy remains active. A lab trial never executes by replacing production, and it never needs production `last-good` rollback.

**PRODUCTION PRODUCER:** `DpiProbeEvaluator.kt` plus a serialized `DpiLabRunner.kt`/process supervisor that launches the pinned ByeDPI candidate in a separate process with its own config and loopback-only SOCKS listener. Keep the production lifecycle owner and listener independent; fail closed on port collision, failed startup, or unproven outbound route.

**REAL CALLER / EDGE:** DPI and Telegram are active on Nothing Phone (3a); a bounded search tests a candidate while production traffic continues. Cancel, native crash, timeout, process death, port collision, DNS error, provider limit, or network-generation change must not stop/reconfigure production or mark an inconclusive candidate as bad.

**CONTRACTS:**
- **`CT-I05-2.1` [FUNCTIONAL] INV: INV5** — `DpiProbeEvaluator` classifies `OK | DNS_ERROR | NETWORK_UNAVAILABLE | TCP_TIMEOUT | TCP_RESET | TLS_ERROR | HTTP_ERROR | BODY_TRUNCATED | RATE_LIMITED | NETWORK_CHANGED | CANCELLED | INCONCLUSIVE`. Compare candidate with a lab-cloned control configuration (the currently active production strategy, or an explicitly defined neutral baseline) through the isolated lab path, using the same bounded target/control set and observed network session; never send the comparison through the production listener. A target failure alone does **not** prove DPI blocking; if target and control both fail, DNS/resolver, provider, or general-network failure cannot be attributed to the strategy and the result is `INCONCLUSIVE`. A control-domain failure disqualifies candidate promotion. HTTP/TLS evidence never claims YouTube playback. `LAB_ELIGIBLE` is a pool-admission label scoped to tested capabilities, DomainSet hash, engine/config hash, transport, observed network session and timestamp; it is not a global `USABLE` claim or playback certification. Preserve distinct `INCONCLUSIVE` / `NETWORK_CHANGED` outcomes rather than demoting a candidate on unrelated failures.
- **`CT-I05-2.2` [FUNCTIONAL] INV: INV5** — `DpiLabRunner` serializes lab candidate runs and starts each in its own ByeDPI process/config/listener at `127.0.0.1:1081`, distinct from production `127.0.0.1:1080`. The lab listener is loopback-only; the candidate worker's outbound sockets are explicitly routed to the selected physical underlay (e.g. `VpnService.protect()` or a verified underlying `Network`) and are proven not to loop through the production TUN. If that path cannot be proven on-device, the lab result is invalid and no candidate may be admitted. Lab cancellation/crash/timeout cleans up only the lab worker; it never snapshots, stops, reconfigures, or restores production and never mutates persisted production `last-good` or Telegram.
- **`CT-I05-2.3` [FUNCTIONAL] INV: INV5** — Optional 👍 / 👎 feedback records a dated user report about the currently active production strategy and remains distinct from automatic metrics. It may add profile-scoped preference/rejection evidence but cannot falsify probe evidence or certify YouTube playback. Under the Q50 recommendation, lab candidates need no per-candidate manual confirmation; this promotion policy remains open and is not implementation-authorizing until Q50 closes.
- **`CT-I05-2.4` [CONSTRAINT] INV: INV5** — Lab trials carry a run ID and captured network-generation token. A changed/lost/unvalidated underlay cancels the trial as `NETWORK_CHANGED`, discards its candidate verdict, and schedules a fresh bounded check only after a validated network is available; it never counts as a candidate failure.

**STEPS:**
- [ ] **STEP-I05-2.1:** Write RED evaluator tests with loopback fake DNS/SOCKS5/HTTP/TLS fixtures, including target-vs-control classification, generic outage, rate limit, truncation and no false YouTube success; implement `DpiProbeEvaluator.kt`, verify GREEN + mutation kills.
- [ ] **STEP-I05-2.2:** Write RED `DpiLabRunnerTest` tests for isolated process/config/port ownership, candidate cancellation/crash/timeout, stale network-generation rejection and unchanged production/last-good; implement `DpiLabRunner.kt` + process supervision and bounded progress/cancel UI. On Nothing Phone (3a), separately prove the actual lab sockets bypass the tested TUN and use the intended physical network before accepting any candidate evidence.
- [ ] **STEP-I05-2.3:** Keep optional 👍 / 👎 controls for the active strategy only; verify manual feedback cannot mutate automated probe metrics, bypass Q50, or falsely label YouTube playback.

---

### SLICE-I05-3: Bounded, Visible & Resumable Strategy Search (`DpiStrategySearcher`)

**INTENT:** Automate finding working ByeDPI strategies over curated presets and safe AST mutations with visible progress, cancel/pause/resume, and strict cellular request/byte caps.

**PRODUCTION PRODUCER:** New `DpiStrategyGenerator.kt` (curated ByeDPI seed profiles plus bounded typed mutations and small compatibility-constrained assemblies from the pinned, source-supported operation set; respect `INV4` caps and never emit raw shell strings), `DpiStrategySearcher.kt` (headless state machine with persisted cursor/budgets), and a `DpiNetworkGenerationTracker` fed by Android network callbacks and the active VPN's observed underlying network.

**REAL CALLER / EDGE:** User starts bounded auto-pick while production remains active. A Wi-Fi↔LTE switch, lost/unvalidated underlay, or observable link/DNS/underlying-network change invalidates in-flight trials and pauses/resumes search on a new generation; it must not mark a candidate bad. An LTE cell handover may not be exposed as a distinct Android `Network` event, so production health checks must independently detect any resulting degradation; no cell/IMEI/precise-location identifier is needed or stored.

**CONTRACTS:**
- **`CT-I05-3.1` [FUNCTIONAL] INV: INV5** — `DpiStrategySearcher` enforces editable round/day caps (initial cellular `1,000 req / 512 MiB` round, `5,000 req / 2 GiB` day), max 2 concurrent probes per provider bucket, jitter + `Retry-After` / 429 / 503 cooldown, and cursor persistence for pause/resume. `DpiNetworkGenerationTracker` increments an opaque local generation for observable underlay/network changes; trials from an older generation become `NETWORK_CHANGED`/stale, never failed-candidate evidence. Resume only when the intended physical underlay is validated. Use a cheap bounded broad pass, then randomized/interleaved baseline-vs-candidate finalist trials on the same generation; only measured capability/confidence thresholds may mark a candidate `LAB_ELIGIBLE`. Retain timestamped prior generations only as historical/ranking evidence and do not claim they prove current-network success.
- **`CT-I05-3.2` [FUNCTIONAL] INV: INV4** — **Autonomous Strategy Generation (`DpiStrategyGenerator`):**
  - *Scenario:* User starts auto-pick without manually writing ByeDPI flags. `DpiStrategyGenerator` produces a deterministic, bounded stream of typed `StrategyCandidate` objects from (a) curated profiles as seed templates, (b) small parameter/method mutations, and (c) limited compositions of source-supported ByeDPI operations where compatibility is established. A strategy is an ordered operation/group structure with parameters—not a bag of independent flag booleans.
  - *Invariants & Safeguards:* Every generated candidate MUST be constructed as a typed AST (never raw shell strings), pass `ByedpiCliImporter` / `INV4` numeric-cap validation (`offset ∈ ±16384`, `step ∈ 0..16384`, `repeat ∈ 1..16`), carry `engineRevision` + deterministic `candidateHash` for deduplication, and exclude any candidate already marked `UserFeedback.REJECTED` for the active profile. Start with one controlled change per seed; combine operations only where pinned-source semantics and corpus/tests support the combination. Do not brute-force the Cartesian product of flags. Generator output is strictly bounded (`maxCandidatesPerRound`) so search can never loop infinitely.

**STEPS:**
- [ ] **STEP-I05-3.1:** Write RED JVM tests (`DpiStrategySearcherTest` plus `DpiHealthMonitorTest` generation cases), implement the bounded search and generation-token seams, then wire "Автоподбор" progress/pause/cancel UI. Android callback/underlay mapping is separately verified in the device E2E; a missing callback is not a substitute for health-based degradation detection.

---

### SLICE-I05-4: Network-Scoped Candidate Pool & Degradation-Triggered Recovery

**INTENT:** Keep bounded candidate history and restore service when the current production strategy degrades after a network change, without random rotation, false DPI attribution or flapping.

**PRODUCTION PRODUCER:** `CandidatePoolStore.kt`, `DpiHealthMonitor.kt`, the stable production-facing SOCKS endpoint/worker switcher (if proven feasible), and transactional production-switch/rollback wiring.

**REAL CALLER / EDGE:** The user moves between Wi-Fi/LTE or LTE radio conditions change while the DPI contour is active. A network event is a hint, not proof of a tower change; the monitor keeps the current production strategy while it is healthy, then detects sustained target failures with healthy controls, revalidates a candidate in the isolated lab on the current underlay, and attempts one bounded production canary. If controls also fail, classify the event as generic connectivity/DNS/provider trouble and do not blame or rotate strategies.

**CONTRACTS:**
- **`CT-I05-4.1` [FUNCTIONAL] INV: INV5** — `CandidatePoolStore` groups candidates coarsely by `(networkType, domainSetHash, engineRevision, appRoutePolicyHash)` and records per-evidence `candidateHash`, observed network-generation token, tested capability vector, control/target outcome, and timestamp. Prior results can rank candidates but are not proof for a new generation; the best candidate must be revalidated in the isolated lab on the current observed underlay before production application. Do not store cell IDs, IMEI/IMSI, precise location, SSID, or a claim of per-tower proof.
- **`CT-I05-4.2` [FUNCTIONAL] INV: INV5** — **Q54 gate:** the proposed `DpiHealthMonitor` uses bounded low-rate target/control observations through the current production path while that contour is active, with passive TUN signals treated only as suspicion. Do not implement background production probes until Q54 closes. Default `K=3` consecutive target failures is provisional; controls must still pass before a strategy-specific degradation is inferred. A network-generation change triggers revalidation but never forces a switch while production is healthy. The `5 min` cooldown bounds repeat scans/switches and must not block the first recovery attempt after confirmed degradation; a single transient failure never flaps.
- **`CT-I05-4.3` [FUNCTIONAL] INV: INV5** — On confirmed degradation, revalidate the best historical candidate (or a fresh finalist) using the lab process/current generation. **Q50 gate:** if automatic admission is approved, a lab-qualified candidate may enter the eligible pool without a per-candidate tap; only production degradation—not the scan result alone—can trigger application. Snapshot production `last-good` immediately before one bounded canary (Q22's `20s + 20s` are provisional starting targets only; calibrate on device). Prefer a stable SOCKS-facing dispatcher at `127.0.0.1:1080` that routes new sessions to a candidate worker while old sessions drain; the lab stays isolated at `127.0.0.1:1081`. If the dispatcher/worker seam cannot be proven, do not pretend a live switch is seamless: perform at most one explicit, bounded production restart after degradation and report possible connection resets. A failed canary restores `last-good` (or neutral/no-desync with "bypass unconfirmed" if none) and records a truthful `DEGRADED` state. If no candidate qualifies, keep the existing last-good/neutral policy and continue bounded search; never randomly rotate.

**STEPS:**
- [ ] **STEP-I05-4.1:** Write RED JVM tests (`CandidatePoolStoreTest`, `DpiHealthMonitorTest`) for evidence scoping, target/control classification, new-generation invalidation, first recovery despite cooldown, no switch while healthy, and deterministic rollback; implement both stores/controllers and wire the real production monitor.
- [ ] **STEP-I05-4.2:** After Q50 closes, run the full host gate and Nothing Phone (3a) Wi-Fi/LTE E2E (`E2E-13/14/15`) including lab-route isolation, network-generation transition, production degradation/revalidation/canary/rollback, active Telegram transfer continuity, and manual YouTube playback. Record any LTE tower handover not surfaced by Android as an unproven detection limit; append evidence/limits to `ledger.md`.

---

### SLICE-I05-5: Whole-App TUN Routing Selection (Core I05 Feature)

**INTENT:** Let the user control which complete Android applications use the DPI TUN, independently of domain rules and ByeDPI's hostname scope.

**PRODUCTION PRODUCER:** A versioned `AppRouteSelectionStore`/typed policy, a dedicated app-picker/settings surface, and `VpnModeService` translation to exactly one `VpnService.Builder` application list before `establish()`. Keep this separate from the DomainSet import/rules screen and the Telegram WS proxy card. A route-mode change must use the safe apply/reconfigure policy selected under Q53 and preserve truthful lifecycle/rollback state.

**REAL CALLER / EDGE:** User selects Chrome (or another browser) for VPN routing: every browser connection goes through TUN, including out-of-DomainSet hostnames; ByeDPI processes only matching DomainSet hosts. If the browser is excluded, the whole app bypasses TUN. Package-list errors, an empty selection, VPN revoke, or failed reconfiguration must not silently switch modes, report a healthy TUN, or alter the Telegram contour.

**CONTRACTS:**
- **`CT-I05-5.1` [FUNCTIONAL] INV: INV1** — Store one explicit app-routing mode (`INCLUDE_SELECTED` or `EXCLUDE_SELECTED`) plus a validated/deduplicated package set. The Android allowlist and denylist cannot be combined. In include mode, only selected packages route through TUN and apps not selected bypass TUN; in exclude mode, selected packages bypass TUN and the remaining applicable packages route through TUN. Empty-list behavior and default mode must be explicit (Q51); Telegram/ByeZap package restrictions follow Q52.
- **`CT-I05-5.2` [PRESERVATION] INV: INV1** — Build the selected application list before `VpnService.Builder.establish()` and verify the real data path on device. Inclusion/exclusion applies to the whole app, never a hostname subset. DomainSet matching may prevent ByeDPI desync but must not change whether an included app is inside TUN; browser traffic outside the DomainSet remains in TUN. An excluded app bypasses TUN as a whole. Preserve the separate Telegram WS proxy contour and its agreed default route.

**STEPS:**
- [ ] **STEP-I05-5.1:** Write RED JVM tests (`AppRouteSelectionStoreTest`) for mode validation, package normalization/deduplication, invalid/empty selections, persistence, and rejection of mixed allow/disallow lists; implement the typed store and tests.
- [ ] **STEP-I05-5.2:** Wire the dedicated app picker to `VpnModeService` and the Q53 apply flow; add a device acceptance method `DpiVpnAcceptanceTest.startHevVpnPerAppIncludeExcludeAndDomainBoundary` proving real included/excluded UID paths and that an out-of-DomainSet browser request stays on TUN without ByeDPI processing. Verify Telegram/ByeZap package behavior against Q52 and preserve last-good route on all failures.
