---
Plan-Format: AI-NATIVE-PLAN-V2
Increment-ID: RM-android-bypass-I05
Roadmap-ID: RM-android-bypass
status: ACTIVE
dependencies: [RM-android-bypass-I03, RM-android-bypass-I04]
---

# I05 — Domain Sets, Capability-Aware Strategy Search, Pool & Auto-Switch

## Goal

Turn the working manual ByeDPI → HEV → VPN contour (I03) into a reliable, user-friendly anti-DPI system without ever interrupting the independent Telegram contour (I04):
1. Manage normalized, versioned **Domain Sets** with clear separation between **RuntimeScope** (what ByeDPI `--hosts` desyncs) and **ProbeSet** (what the evaluator probes, including control "do-not-break" domains).
2. Evaluate strategies honestly through a single **DpiProbeEvaluator** with classified failure modes (`DNS`, `TCP_TIMEOUT`, `TCP_RESET`, `TLS_HANDSHAKE`, `HTTP_STATUS`, `BODY_TRUNCATED`, `OK`) and truthful capability statuses (`UNTESTED`, `SEARCHING`, `PARTIAL`, `USABLE`, `DEGRADED`).
3. Run **safe, serialized, cancellable** manual candidate tests and bounded/resumable strategy search with automatic `last-good` rollback on failure, cancel, timeout, or crash — while keeping Telegram (`127.0.0.1:1443`) continuous (`INV6`).
4. Maintain a **profile-scoped Candidate Pool** (`(networkType, domainSetHash, engineRevision)`) and a hysteresis-guarded **DpiHealthMonitor** (`K=3` failures, `5 min` cooldown) that switches safely without flapping.

## Exit Criteria

1. All `CT-I05-*` contracts have GREEN Layer 1 JVM TDD tests (`:app:testDebugUnitTest`) with verified mutation kills, plus clean `:app:lintDebug` and `:app:assembleDebug`.
2. On Nothing Phone (3a) (Wi-Fi and LTE separately):
   - User can manage/select a DomainSet, run a manual candidate test or bounded search with visible progress and cancel, and observe truthful status + automatic `last-good` rollback on failure.
   - An active Telegram file download/upload survives serial DPI candidate stop/start and rollback uninterrupted (`INV6`).
   - Official YouTube playback is manually verified and recorded (never promoted to video `USABLE` by HTTP probes alone).
3. Evidence recorded in `ledger.md` and `e2e/parallel-contours.md`.

## Scope & Non-goals

**In scope:**
- Pure-Kotlin headless models/stores/controllers: `DomainSetStore`, `DpiProbeEvaluator`, `DpiCandidateRunner`, `DpiStrategySearcher`, `CandidatePoolStore`, `DpiHealthMonitor`.
- Domain matching rules explicitly defined and tested (host/subdomain normalization, `include`/`exclude` sets; no CIDR/IPSet in V1).
- Thin Android UI wiring in `MainActivity` (domain list selector/editor with diff preview, "Test strategy" / "Auto-pick" controls with progress & cancel, truthful status badges, manual "Works for me (YouTube)" pin).

**Non-goals (explicitly excluded from I05):**
- Switching DPI engine to Zapret2 / `nfqws2` / Shizuku Test-TAP / root backend (deferred unless ByeDPI shows a proven, repeatable capability gap).
- CIDR/IPSet hostlists, executable remote scripts/configs, ML ranking, hidden timer-only background rotation, MITM payload inspection, or automated YouTube playback certification.

## Architectural & Product Invariants

- **INV3 (Privacy):** Logs and evidence records never leak secrets, full URLs with query params, or user payloads; only domain IDs/hashes, status classes, and timing/byte counters.
- **INV4 (Validated Structured Data):** Every `DomainSet`, `StrategyCandidate`, and `CandidatePool` entry carries `schemaVersion`, `engineRevision` (`e2684772...`), content SHA-256 hash, and passes strict validation before persistence or engine launch.
- **INV5 (Bounded Evidence-Based Recovery):** Single serialized DPI engine owner; snapshot `last-good` before every candidate test; restore `last-good` (or neutral no-desync TUN with "bypass unconfirmed") on every terminal path; strict cellular caps (`1,000 req / 512 MiB` per round, `5,000 req / 2 GiB` per day, max 2 concurrent probes per bucket, `Retry-After` / 429 / 503 backoff).
- **INV6 (Telegram Continuity):** Candidate testing and DPI stop/start/rollback never stop, reconfigure, or route through TUN the independent `TgRelayService`.
- **Thin UI Rule:** All orchestration, timers, cursors, budgets, and state machines live in pure-Kotlin headless classes testable on JVM; `MainActivity` only renders state and forwards user intents.

## TDD Traceability Table

| Contract | Primary INV | TEST-ID | Layer | Selector |
|---|---|---|---|---|
| `CT-I05-1.1` | `INV4` | `TEST-I05-1.1` | JVM TDD | `DomainSetStoreTest` |
| `CT-I05-1.2` | `INV4` | `TEST-I05-1.2` | JVM TDD | `DomainSetStoreTest` |
| `CT-I05-2.1` | `INV5` | `TEST-I05-2.1` | JVM TDD | `DpiProbeEvaluatorTest` |
| `CT-I05-2.2` | `INV5` | `TEST-I05-2.2` | JVM TDD | `DpiCandidateRunnerTest` |
| `CT-I05-2.3` | `INV5` | `TEST-I05-2.3` | JVM TDD | `DpiFeedbackStoreTest` |
| `CT-I05-3.1` | `INV5` | `TEST-I05-3.1` | JVM TDD | `DpiStrategySearcherTest` |
| `CT-I05-3.2` | `INV4` | `TEST-I05-3.2` | JVM TDD | `DpiStrategyGeneratorTest` |
| `CT-I05-4.1` | `INV5` | `TEST-I05-4.1` | JVM TDD | `CandidatePoolStoreTest` |
| `CT-I05-4.2` | `INV5` | `TEST-I05-4.2` | JVM TDD | `DpiHealthMonitorTest` |
| `CT-I05-E2E` | `INV6` | `E2E-13/14/15` | Device USB | Nothing Phone (3a) Wi-Fi + LTE |

---

## Vertical Slices

### SLICE-I05-1: Domain Sets (`DomainSetStore`) & `ProbeSet` vs `RuntimeScope`

**INTENT:** Give users and the evaluator clean, validated, versioned domain lists with explicit separation between what ByeDPI desyncs (`RuntimeScope` → `--hosts`) and what the evaluator tests (`ProbeSet` = target domains + "do-not-break" control domains).

**PRODUCTION PRODUCER:** New `DomainSetStore.kt` (pure Kotlin, zero Android imports); updated `ByedpiHostlist.kt` / `PresetStore.kt` integration; thin UI domain-set selector/editor in `MainActivity.kt`.

**REAL CALLER / EDGE:** User imports/edits a domain list or selects a built-in preset (e.g. YouTube/Google, Discord, General) before running DPI or strategy search; invalid entries (CIDR, schemes, wildcards, duplicates) are rejected or normalized with a clear preview diff before saving.

**CONTRACTS:**
- **`CT-I05-1.1` [FUNCTIONAL] INV: INV4** — `DomainSet` stores `id`, `name`, `schemaVersion`, `includeDomains`, `excludeDomains`, `probeTargets`, `controlDomains`, and deterministic `contentSha256`. Normalization lowercases, trims, deduplicates, strips trailing dots, and rejects IP/CIDR/URL/invalid hostnames with typed validation errors. Effective runtime hosts equal `includeDomains - excludeDomains`.
- **`CT-I05-1.2` [FUNCTIONAL] INV: INV4** — `DomainSetStore` persists and reloads versioned JSON atomically, provides built-in default sets (YouTube, Discord, General + control domains), computes import diffs (`added`, `removed`, `invalid`), and separates `RuntimeScope` from `ProbeSet` so adding a probe target never silently mutates ByeDPI `--hosts`.

**STEPS:**
- [ ] **STEP-I05-1.1:** Write RED JVM tests (`DomainSetStoreTest`), implement `DomainSetStore.kt` (models, normalizer, SHA-256 hash, include/exclude resolution, diff preview, built-in presets, JSON codec), verify GREEN + mutation kills (remove exclude subtraction; accept CIDR).
- [ ] **STEP-I05-1.2:** Wire active `DomainSet` `RuntimeScope` into `ByedpiHostlist` / `DpiController` and add clean domain-set selector & import preview UI in `MainActivity.kt`. Verify `:app:testDebugUnitTest :app:lintDebug :app:assembleDebug`.

---

### SLICE-I05-2: Unified `DpiProbeEvaluator` & Serialized Manual Candidate Runner

**INTENT:** Build an honest, classified probe oracle through the local ByeDPI SOCKS5 proxy (`127.0.0.1:1080`) and a serialized `DpiCandidateRunner` (`snapshot last-good → start candidate → evaluate → rollback or apply`) that never touches Telegram.

**PRODUCTION PRODUCER:** New `DpiProbeEvaluator.kt` and `DpiCandidateRunner.kt` (pure Kotlin); wired into `DpiController.kt` and a "Проверить стратегию" action in `MainActivity.kt`.

**REAL CALLER / EDGE:** Running DPI contour on Nothing Phone (3a) while Telegram is active; user tests a candidate strategy, cancels mid-test, or tests a broken strategy — `last-good` is restored deterministically.

**CONTRACTS:**
- **`CT-I05-2.1` [FUNCTIONAL] INV: INV5** — `DpiProbeEvaluator` classifies every probe into `OK | DNS_ERROR | TCP_TIMEOUT | TCP_RESET | TLS_ERROR | HTTP_ERROR | BODY_TRUNCATED | RATE_LIMITED | CANCELLED`. Baseline failure on a target does NOT exclude the target (it confirms DPI blocking); failure on a `controlDomain` ("do-not-break") disqualifies the candidate from `USABLE`. Statuses are strictly `UNTESTED | SEARCHING | PARTIAL | USABLE | DEGRADED`; HTTP/TLS probes never claim manual YouTube playback certification.
- **`CT-I05-2.2` [FUNCTIONAL] INV: INV5** — `DpiCandidateRunner` serializes candidate runs (single owner, generation-gated), snapshots `last-good` before starting, enforces configurable candidate window + rollback budget (initial `20s + 20s`), and restores `last-good` (or neutral no-desync mode if none exists) on failure, cancel, timeout, or exception without touching `TgController`/`TgRelayService`.
- **`CT-I05-2.3` [FUNCTIONAL] INV: INV5** — **User Strategy Feedback (👍 / 👎):**
  - *Scenario (👍):* User confirms the currently active strategy works (e.g., YouTube video played and seeked cleanly). System records a dated `UserFeedback.CONFIRMED` bound to `(strategyId, domainSetHash, networkType, engineRevision)` and pins it as preferred `last-good` for that profile, **without** mutating or falsifying automated `DpiProbeEvaluator` metrics.
  - *Scenario (👎):* User rejects the currently active strategy. System records `UserFeedback.REJECTED` for `(strategyId, domainSetHash, networkType)`, demotes its status to `DEGRADED` for that profile, and deterministically triggers either rollback to the previous `last-good` or selection of the next unrejected pool candidate (or neutral no-desync if none exists), never leaving the rejected strategy silently active and never touching Telegram (`INV6`).
  - *Edge cases:* Feedback on an inactive/stale `strategyId` or during an active candidate run is rejected safely; repeated 👍/👎 is idempotent and overwrites the previous vote for the same profile key.

**STEPS:**
- [ ] **STEP-I05-2.1:** Write RED JVM tests (`DpiProbeEvaluatorTest` with loopback fake SOCKS5/HTTP/TLS fixtures), implement `DpiProbeEvaluator.kt`, verify GREEN + mutation kills.
- [ ] **STEP-I05-2.2:** Write RED JVM tests (`DpiCandidateRunnerTest`), implement `DpiCandidateRunner.kt`, wire into `DpiController` + UI "Проверить стратегию" button with progress & cancel, plus **👍 / 👎 (thumbs up/down) feedback buttons** next to the active strategy (👍 records dated user confirmation / YouTube manual playback pin without overriding automated probe evidence; 👎 marks strategy `DEGRADED`/rejected for the current profile and triggers rollback or next-candidate switch).

---

### SLICE-I05-3: Bounded, Visible & Resumable Strategy Search (`DpiStrategySearcher`)

**INTENT:** Automate finding working ByeDPI strategies over curated presets and safe AST mutations with visible progress, cancel/pause/resume, and strict cellular request/byte caps.

**PRODUCTION PRODUCER:** New `DpiStrategyGenerator.kt` (curated ByeDPI presets + bounded typed AST mutations respecting `INV4` numeric caps — never raw shell strings) and `DpiStrategySearcher.kt` (pure Kotlin, headless state machine with persisted cursor and budget counters).

**REAL CALLER / EDGE:** User taps "Автоподбор" inside the active foreground service; search runs a cheap broad pass, re-tests finalists with randomized order, pauses cleanly (`PAUSED`/`RESUMING`) on network change instead of marking failures, and stops cleanly on cap exhaustion or cancel.

**CONTRACTS:**
- **`CT-I05-3.1` [FUNCTIONAL] INV: INV5** — `DpiStrategySearcher` enforces editable round/day caps (initial cellular `1,000 req / 512 MiB` round, `5,000 req / 2 GiB` day), max 2 concurrent probes per provider bucket, jitter + `Retry-After` / 429 / 503 cooldown, cursor persistence for pause/resume on network change, and finalist re-verification before promoting a winner.
- **`CT-I05-3.2` [FUNCTIONAL] INV: INV4** — **Autonomous Strategy Generation (`DpiStrategyGenerator`):**
  - *Scenario:* User starts auto-pick without manually writing ByeDPI flags. `DpiStrategyGenerator` produces a deterministic, bounded stream of typed `StrategyCandidate` objects from (a) curated built-in ByeDPI presets (split/disorder/fake/oob/tlsrec) and (b) bounded AST mutations (offset/step/TTL/operation-order variations).
  - *Invariants & Safeguards:* Every generated candidate MUST be constructed as a typed AST (never raw shell strings), pass `ByedpiCliImporter` / `INV4` numeric-cap validation (`offset ∈ ±16384`, `step ∈ 0..16384`, `repeat ∈ 1..16`), carry `engineRevision` + deterministic `candidateHash` for deduplication, and exclude any candidate already marked `UserFeedback.REJECTED` for the active profile. Generator output is strictly bounded (`maxCandidatesPerRound`) so search can never loop infinitely.

**STEPS:**
- [ ] **STEP-I05-3.1:** Write RED JVM tests (`DpiStrategySearcherTest`), implement `DpiStrategySearcher.kt`, wire "Автоподбор" progress/pause/cancel UI.

---

### SLICE-I05-4: Profile-Scoped Candidate Pool & Hysteresis Health Monitor

**INTENT:** Keep multiple proven strategies per network profile and switch safely on sustained degradation without flapping.

**PRODUCTION PRODUCER:** New `CandidatePoolStore.kt` and `DpiHealthMonitor.kt` (pure Kotlin).

**REAL CALLER / EDGE:** User switches Wi-Fi ↔ LTE or ISP changes DPI rules; monitor waits for `K=3` consecutive failures + `5 min` cooldown before switching to the next verified pool candidate (or rolling back to `last-good` / neutral TUN).

**CONTRACTS:**
- **`CT-I05-4.1` [FUNCTIONAL] INV: INV5** — `CandidatePoolStore` keys entries by `(networkType, domainSetHash, engineRevision)`, stores `last-good` + bounded diverse alternatives with evidence timestamps, and never promotes a Wi-Fi winner as already-proven on cellular without cellular evidence.
- **`CT-I05-4.2` [FUNCTIONAL] INV: INV5** — `DpiHealthMonitor` requires `K` sustained failures (default `3`) and respects cooldown (default `5 min`) before triggering a switch; a single transient failure never flaps; failed switch restores `last-good` and logs a truthful `DEGRADED` state.

**STEPS:**
- [ ] **STEP-I05-4.1:** Write RED JVM tests (`CandidatePoolStoreTest`, `DpiHealthMonitorTest`), implement both classes, wire into `DpiController`.
- [ ] **STEP-I05-4.2:** Full host gate + Nothing Phone (3a) E2E verification (`E2E-13/14/15` + manual YouTube playback on Wi-Fi and LTE) + `ledger.md` closeout.
