---
Plan-Format: AI-NATIVE-PLAN-V2
Increment-ID: RM-android-bypass-I05
Roadmap-ID: RM-android-bypass
status: ACTIVE
dependencies: [RM-android-bypass-I03, RM-android-bypass-I04]
---

# I05 — Composable Domain Lists, Strategy Pool, Quick Feedback & Shadow Telemetry

## Goal

Build the V1 anti-DPI foundation on top of the working ByeDPI → HEV → VPN contour (I03) while keeping Telegram (I04) 100% independent (`INV6`):
1. **Composable Domain Lists («Что нужно разблокировать?»):** Built-in domain groups with checkboxes (YouTube, Instagram, Discord, Cloudflare, General + user custom domains) compiled into a single normalized ByeDPI `--hosts` file with deterministic `activeDomainSetHash`.
2. **Pre-seeded Strategy Pool («Стратегии обхода») + Manual Ladder:** 8–12 audited, `INV4`-validated community ByeDPI presets so first-run works immediately; 1-tap **«Следующая стратегия»** with safe `:engine` restart on `127.0.0.1:1080` (fixing the `VpnUpstreamHealthTracker` restart race) and `last-good` rollback.
3. **Structured Per-Domain-Group Feedback + Two-Level Notification (user design 2026-12-12):** ONE feedback module with exactly two entry points — an in-app Feedback screen showing the **active** strategy as a grid of its selected domain groups with **👍 / 👎** toggles (no vote = «Не проверял»), and a two-level foreground notification: the **compact** level carries only **«Следующая стратегия»** plus the hint «откройте уведомление для оценки работы стратегии», the **expanded** level lists the selected domain groups each with its own small **👍 / 👎** buttons. Votes from either entrance write the same store, bound to the active `sessionRunId`/strategy.
4. **Shadow-Mode Non-Root Telemetry + 1-Tap Clipboard Export:** Bounded, `INV3`-censored local session journal correlating each strategy run (`sessionRunId`) with HEV/VPN/engine telemetry and per-domain-group user votes, plus a 1-tap **«Скопировать лог»** (`Copied to clipboard`) button for external testers. Automated ladder switching is deferred until real telemetry vs 👍/👎 correlation is analyzed.

## Exit Criteria

1. All `CT-I05-*` contracts have GREEN Layer 1 JVM TDD tests (`:app:testDebugUnitTest`) with verified mutation kills, plus clean `:app:lintDebug` and `:app:assembleDebug`.
2. On Nothing Phone (3a) (Wi-Fi and LTE separately):
   - User checks/unchecks domain groups in «Что нужно разблокировать?» and adds a custom domain; compiled `--hosts` updates cleanly.
   - User steps through built-in presets via **«Следующая стратегия»** (both in-app and from the notification shade) without `VpnUpstreamHealthTracker` falsely tearing down the VPN TUN and without interrupting an active Telegram transfer (`INV6`).
   - User submits per-domain-group 👍 / 👎 feedback — from the in-app grid or the expanded notification, a group without a vote counts as «Не проверял» — and copies a censored, correlated session log to clipboard in 1 tap.
3. Evidence recorded in `ledger.md` and `e2e/parallel-contours.md`.

## Scope & Non-goals

**In scope (I05):**
- `DomainSetStore.kt` (pure Kotlin): built-in domain groups (YouTube, Instagram, Discord, Cloudflare, General), checkbox composition into one compiled RuntimeScope hostlist, custom domain add/import with diff preview, hidden `ProbeSet` metadata for future evaluator.
- **TCP-only desync boundary (user decision 2026-12-10):** no V1 seeded preset carries `-a` (udp-fake). DomainSet scopes TCP only — ByeDPI's UDP hook selects groups by L3/L4 with no host scoping — so no QUIC bypass is promised; browsers fall back to TCP where QUIC is blocked. The limitation is documented in the UI copy.
- `StrategyPoolStore.kt` & `DpiStrategyLadder.kt` (pure Kotlin): 8–12 audited ByeDPI presets validated via `ByedpiCliImporter` (`INV4`), profile-keyed (`networkType`, `activeDomainSetHash`, `engineRevision`) pool & `last-good` tracking, manual «Следующая стратегия» stepping, and `SWITCHING_STRATEGY` generation-gated guard in `VpnUpstreamHealthTracker`.
- `DpiFeedbackStore.kt` (pure Kotlin): per-domain-group `CONFIRMED (👍) | REJECTED (👎)` votes linked to `sessionRunId` — absence of a vote IS `UNTESTED` («Не проверял»), there is no third button — plus the single feedback module behind the Feedback screen and the two-level notification (compact/expanded) with their intent wiring.
- `DpiTelemetryJournal.kt` (pure Kotlin): Shadow-Mode non-root telemetry (HEV `nativeStats()` tx/rx deltas, stall windows, engine switch latency/exit codes, networkType/generation, time-to-vote, per-group votes) + `INV3`-censored clipboard export formatter.

**Deferred to I06 (explicitly out of I05):**
- Isolated `:lab` ByeDPI worker (`127.0.0.1:1081`), `DpiStrategyGenerator` (Q55), and periodic hourly background pool refresh.
- **QUIC-block option** (drop `UDP/443` so browsers fall back to TCP — the cheap lever against QUIC throttling; same global-scope caveat as any UDP policy, cf. DPIMech) — pinned here per the UDP decision 2026-12-10.
- Automated telemetry-driven ladder switching (gated until I05 Shadow-Mode logs + 👍/👎 correlation are analyzed).
- Per-app TUN routing (`Q51`–`Q53`); I05 retains hard-exclusion of `org.telegram.messenger` and `io.github.firstagentdev.byezapret`.

## Architectural & Product Invariants

- **INV3 (Privacy):** Clipboard-exported and stored logs never leak secrets, full URLs with query params, SSID, IMEI/IMSI, or cell IDs; only group IDs, hashes, timestamps, byte/packet deltas, status codes, and votes.
- **INV4 (Validated Structured Data):** Every `DomainGroup`, compiled `DomainSet`, and built-in `StrategyPreset` carries `schemaVersion`, `engineRevision` (`e2684772...`), SHA-256 hash, and passes strict validation (`ByedpiCliImporter` numeric caps; domain-only, no CIDR/IPSet in V1).
- **INV5 (Safe Switching & Shadow Telemetry):** Passive telemetry in V1 is strictly Shadow Mode (never triggers restarts). Strategy switching (`SWITCHING_STRATEGY` phase) is generation-gated, suppresses false `VpnUpstreamHealthTracker` teardown during the bounded restart window, and rolls back to `last-good` on failure.
- **INV6 (Telegram Continuity):** Domain list changes, strategy switching («Следующая стратегия»), and feedback actions never stop, reconfigure, or route through TUN the independent `TgRelayService`.
- **Thin UI Rule:** All stores, ladder state machines, telemetry aggregation, and export formatting live in pure-Kotlin headless classes testable on JVM; `MainActivity` and notification receivers only render state and forward intents.

## TDD Traceability Table

| Contract | Primary INV | TEST-ID | Layer | Selector |
|---|---|---|---|---|
| `CT-I05-1.1` | `INV4` | `TEST-I05-1.1` | JVM TDD | `DomainSetStoreTest` |
| `CT-I05-1.2` | `INV4` | `TEST-I05-1.2` | JVM TDD | `DomainSetStoreTest` |
| `CT-I05-2.1` | `INV4` | `TEST-I05-2.1` | JVM TDD | `StrategyPoolStoreTest` |
| `CT-I05-2.2` | `INV5` | `TEST-I05-2.2` | JVM TDD | `DpiStrategyLadderTest` |
| `CT-I05-2.3` | `INV5` | `TEST-I05-2.3` | JVM TDD | `DpiFeedbackStoreTest` |
| `CT-I05-2.4` | `INV4` | `TEST-I05-2.4` | JVM TDD | `ByedpiCliImporterTest` |
| `CT-I05-3.1` | `INV3` | `TEST-I05-3.1` | JVM TDD | `DpiTelemetryJournalTest` |
| `CT-I05-E2E` | `INV6` | `E2E-13/14/15` | Device USB | Nothing Phone (3a) Wi-Fi + LTE |

---

## Vertical Slices

### SLICE-I05-1: Composable Domain Lists (`DomainSetStore`) & «Что нужно разблокировать?» UI

**INTENT:** Let users pick what to unblock via simple checkboxes (YouTube, Instagram, Discord, Cloudflare, General + custom domains) and compile the checked groups into one validated ByeDPI `--hosts` file with a deterministic `activeDomainSetHash`.

**PRODUCTION PRODUCER:** New `DomainSetStore.kt` (pure Kotlin); wired into `ByedpiHostlist.kt` / `DpiController.kt`; UI entry button **«Что нужно разблокировать?»** in `MainActivity.kt`.

**REAL CALLER / EDGE:** User toggles built-in domain groups or pastes custom domains; invalid entries (CIDR, URLs, wildcards) are rejected with a clear diff preview before saving; compiled hostlist equals the deduplicated union of enabled groups minus `excludeDomains`. Input normalization follows the user's UX rule (2026-12-10): the system understands what was entered — lowercase, trim, strip trailing dots, dedupe — and best-coverage suffix semantics apply automatically (adding `example.com` covers its subdomains). An **empty compiled selection** (all groups unchecked, no custom domains) is legal: it compiles to no `--hosts`, the engine then desyncs **all** TCP traffic (pinned by `emptyHostlistPreservesStrategyArgvAndCanonicalEmptyList`), and whenever DPI runs with an empty set the UI must show an explicit warning («Обрабатывается весь трафик»).

**CONTRACTS:**
- **`CT-I05-1.1` [FUNCTIONAL] INV: INV4** — `DomainGroup` and `DomainSetSelection` store `id`, `name`, `enabled`, `includeDomains`, `excludeDomains`, hidden `probeTargets`/`controlDomains`, `schemaVersion`, and deterministic `activeDomainSetHash`. Normalization lowercases, trims, strips trailing dots, deduplicates, and rejects IP/CIDR/URL/invalid hostnames with typed errors. An `excludeDomains` entry that is suffix-covered by an enabled include (e.g. `shop.example.com` under `example.com` — impossible for the engine's suffix match plus parent collapse) is **rejected with a typed error in the diff preview that explains why**; it is never silently dropped and never silently honored (user decision 2026-12-10). The preview states the effective coverage (parent includes its subdomains automatically).
- **`CT-I05-1.2` [FUNCTIONAL] INV: INV4** — `DomainSetStore` ships built-in default groups (**YouTube, Instagram, Discord, Cloudflare, General**, curated from `v2fly/domain-list-community` and `opencck` baselines), persists/reloads versioned JSON atomically, computes import diffs (`added`, `removed`, `invalid`), and compiles enabled groups into a single `RuntimeScope` hostlist without leaking `ProbeSet` targets into `--hosts`. **Capacity is consistent by construction:** any input accepted by normalization (≤ `MAX_ENTRIES` 256, ≤ `MAX_INPUT_CHARS` 16384) must compose within the native-argument caps — raise `MAX_NATIVE_ARGUMENT_CHARS` to at least 16384 + strategy headroom (e.g. 24576) and `MAX_NATIVE_ARGUMENTS` to ≥320 — covered by a boundary test; compose fails with a typed error preserving last-good, never a raw `require`/`IllegalArgumentException`, for user-built data.

**STEPS:**
- [x] **STEP-I05-1.1:** Write RED JVM tests (`DomainSetStoreTest`), implement `DomainSetStore.kt`, verify GREEN + mutation kills (remove exclude subtraction; accept CIDR; break composite hash on toggle). DONE 2026-12-11:10 exact selectors green (run `48798625641`), all3 named mutations killed in one red run `48799664514` (4 oracles), restore green `48800326998`; caps raised320/24576 per CT-I05-1.2; ledger E316.
- [x] **STEP-I05-1.2:** Wire compiled `RuntimeScope` into `ByedpiHostlist` / `DpiController` and add **«Что нужно разблокировать?»** UI (checkboxes + custom domains + diff preview, including the empty-set all-traffic warning). Align `ByedpiHostlist.canonicalDomain` with `CT-I05-1.1` normalization (strip trailing dots instead of rejecting them — currently `ByedpiHostlist.kt` rejects `endsWith('.')`). Verify `:app:testDebugUnitTest :app:lintDebug :app:assembleDebug`. DONE 2026-12-11: green run `48819247396` (24 selectors + lint + assemble), mutation `345eca7` → red run `48820544101` (trailing-dot oracle), restore green `48821447878`; wiring seam = `hostlist_input` + `activeArguments` + validated-only last-good (provenance re-parsed to `ByeDpiPreset`); ledger E317. SLICE-I05-1 complete (both steps); device E2E joins the I05 batch.
- [x] **STEP-I05-1.3:** Remove the «Проверить кандидата» test window and the whole candidate-recovery machinery (user decision `full_now`, ask_user 2026-12-12): MainActivity candidate block/journal/recovery/timing/controls, layout+strings, `CandidateEngineResult`/`CandidateJournal`, `DpiRecoveryAcceptanceTest`, candidate mutation lanes, process-death handoff and every gate/selector/test in one pin-sweep (CI would fail on `--tests` for deleted classes if split). Strict Android gate 27→21 selectors, JVM exact selectors 29→24; increment-02 retires TEST-I02-3.3–3.6, TEST-I02-CI.9/.11/.15 and CT-I02-S3.2 with an amendment note. Feedback UI 👍/👎/«Не проверял» is NOT built here — it stays in STEP-I05-2.2. DONE 2026-12-12: host harness 142/142, GREEN run `48880218638` (first attempt red on transient maven-resolution flake, rerun green); ledger E320.

---

### SLICE-I05-2: Seeded Strategy Pool, Manual Ladder («Следующая стратегия»), Restart-Race Fix & 👍/👎 Feedback

**INTENT:** Eliminate cold-start by shipping 8–12 validated ByeDPI presets, let users step through them in 1 tap (in-app and from the notification shade), fix the `VpnUpstreamHealthTracker` restart race on `127.0.0.1:1080`, and capture structured per-domain-group 👍/👎 feedback (absence of a vote = «Не проверял»).

**PRODUCTION PRODUCER:** New `StrategyPoolStore.kt`, `DpiStrategyLadder.kt`, `DpiFeedbackStore.kt` (pure Kotlin); updated `VpnUpstreamHealth.kt` / `VpnModeService.kt` (`SWITCHING_STRATEGY` guard); ONE feedback module with two entry points — UI entry button **«Стратегии обхода»** + active-strategy Feedback grid screen, and the two-level foreground notification (compact/expanded).

**REAL CALLER / EDGE:** User starts DPI, opens YouTube/Instagram, swipes down the notification shade, expands it and taps 👍/👎 per domain group, or taps **«Следующая»** on the compact level — «Следующая» **permanently promotes** the next pool candidate as the active persisted strategy (the previous one becomes `last-good`) until the next step or a `last-good` rollback on failure; `:engine` restarts on `1080` without `VpnUpstreamHealthTracker` killing the TUN and without interrupting Telegram (`INV6`). Optimistic restart ≈200–400 ms; worst case (stop timeout + readiness) ≈10 s — the guard, not a timing assumption, is what protects TUN; restart duration is measured on device.

**CONTRACTS:**
- **`CT-I05-2.1` [FUNCTIONAL] INV: INV4** — `StrategyPoolStore` ships **8–12 audited community ByeDPI presets** (count per the Goal; exact seed list recorded at implementation), every single one validated by `ByedpiCliImporter` under `INV4` numeric caps, keyed by `(networkType, activeDomainSetHash, engineRevision)`, persisting `last-good` and pool ordering atomically. **Every V1 preset is a single desync group with no `-A` trigger groups and no `-u`/`-y`/`-L` engine-native auto-failover** — the manual ladder is the only switcher; engine-internal failover would silently break `sessionRunId↔strategyId` telemetry attribution (policy 2026-12-10).
- **`CT-I05-2.2` [FUNCTIONAL] INV: INV5** — `DpiStrategyLadder` steps deterministically to the next unrejected candidate on «Следующая стратегия» / 👎 and coordinates a bounded `:engine` restart on `127.0.0.1:1080` under these rules:
  - **Stepping semantics (user design 2026-12-12):** «Следующая стратегия» moves to the next candidate in pool order (wrapping); per-group 👍/👎 votes are feedback and do NOT alter the order or trigger switches — the only switch trigger is an explicit «Следующая стратегия» tap (in-app «Стратегии обхода» screen or the compact notification action).
  - **Narrow monitor guard (not a monitor-wide pause):** before stop/start the ladder publishes an expected listener-gap window bound to an operation ID + generation; `VpnUpstreamHealthTracker` resets its miss counter and discards probe results started before the transition, suppressing only misses inside that window. The window ends at `RESULT_READY` of the target engine run — which already implies listener bound + SOCKS5 greeting accepted (`ByedpiEngineService.awaitSocks5Readiness`, so **no duplicate readiness probe**) — or at a terminal error / switch failure (the ladder rolls back to `last-good`); a fresh probe runs after the window closes. Outside a window two real misses still stop TUN; the window is time-bounded and cleared on cancel, timeout, process death and rollback; VPN revoke and other real lifecycle events are never suppressed. The guard only prevents false TUN teardown — it does **not** make the restart seamless: while the listener is absent, tunnel traffic may not pass.
  - **No timing promises:** `STOP_TIMEOUT_MS` (2 s) + `READY_TIMEOUT_MS` (8 s) worst case can reach ~10 s and cross two `UPSTREAM_MONITOR_INTERVAL_MS` (5 s) monitor intervals, so even a normal switch can look like upstream loss; actual restart time is measured on device and recorded in `ledger.md`, never claimed as a fixed 200–400 ms, and SWAP is not atomic (stop/start gap, errors, new engine run ID, dropped connections).
  - **Restore, don't resume:** if the engine process dies mid-transition, restore the `last-good` runtime and start a fresh switch operation; no persisted switch phase is ever resumed — the ladder deliberately keeps only pool order + `last-good` (the candidate journal was removed with the test window, E320).
  - **Terminal handling (review finding F-01):** `FAILED`/`STOPPED` arriving after `READY` while the switch operation is `ACTIVE` is terminal — fail the operation immediately, persist the outcome, hide switch controls and roll back to `last-good` without waiting for the window timer.
  - **Flow-agnostic op ID, no new service:** the guard is an operation ID + narrow signal inside the strategy-switch flow (`MainActivity` state machine) and `VpnModeService`; no universal coordinator or new Android service for this fix; `DpiController` keeps no candidate stubs (removed with the test window, E320); any future flow must go through the LatestOnly helper instead. Rollback to `last-good` on failure; never touch `TgRelayService` (`INV6`).
- **`CT-I05-2.3` [FUNCTIONAL] INV: INV5** — `DpiFeedbackStore` records per-domain-group votes (`CONFIRMED 👍 | REJECTED 👎`) bound to `(sessionRunId, timestamp, strategyId, strategyHash, networkType, activeDomainSetHash, engineRevision)`; **absence of a vote IS `UNTESTED` («Не проверял»)** — the UI offers only 👍/👎 toggles (user decision 2026-12-12). **One module, two entry points:** the in-app Feedback screen (active strategy × selected groups grid) and the two-level notification are the same feedback module with exactly two entrances; notification content is derived by a pure function of `(activeStrategy, selectedGroups, votes)` — JVM-testable — and only the thin RemoteViews/intent wiring is Android-specific. **Compact level:** only **«Следующая стратегия»** plus the hint «откройте уведомление для оценки работы стратегии». **Expanded level:** the selected domain groups, each with its own small 👍/👎 toggle. Votes and the «Следующая» action forward safely to the active `sessionRunId` and ignore stale intents; ladder switching happens only through an explicit «Следующая стратегия», never from a vote.
- **`CT-I05-2.4` [FUNCTIONAL] INV: INV4** — **Typed fake-SNI, two admitted forms (user decision 2026-12-10):** **(a)** the exact `{sni}` placeholder keeps binding to the explicitly validated target hostname at test time — audited `{sni}` seed presets import unchanged; **(b)** a **white-SNI pool** of validated literal domains (default `google.com`, one or many) emitted as repeated `--fake-sni <host>` flags — the pinned engine picks one entry per fake via `rand() % count` (`desync.c:132-133`), so a single-entry pool is deterministic. `ByedpiCliImporter` admits both typed forms (literal domains only for form (b)) and rejects everything else atomically. Validation normalizes entries (lowercase/strip/dedupe) and rejects any white-SNI domain matching the active blocked `RuntimeScope` (a blocked domain like `youtube.com` can never be injected as a white fake-SNI). The ladder's 8–12 presets may include both forms (different evasion mechanics = better coverage across networks). INV4 carries the matching amendment (2026-12-10).

**STEPS:**
- [ ] **STEP-I05-2.1:** Write RED JVM tests (`StrategyPoolStoreTest`, `DpiStrategyLadderTest`, `DpiFeedbackStoreTest`), implement all 3 pure-Kotlin classes + the narrow `SWITCHING_STRATEGY` guard of `CT-I05-2.2` + the shared **LatestOnly validation helper** (single-flight generation + lifecycle guard, headless Kotlin — every new async validation/switch flow of this slice must go through it instead of ad-hoc counters; architecture review 2026-12-11, skill rule #4 made concrete), verify GREEN + mutation kills. Guard test matrix: (1) listener-gap longer than two monitor intervals → no false VPN stop; (2) probe started before a transition is ignored after the new `RESULT_READY`; (3) outside a window two real misses still stop VPN; (4) fresh probe runs after the window closes; (5) cancel/timeout/process death/rollback clears the guard and leaves monitor state consistent; (6) `FAILED`/`STOPPED` after `READY` fails the switch and rolls back to `last-good` immediately (F-01); (7) engine restart duration measured on device and recorded in `ledger.md`.
- [ ] **STEP-I05-2.2:** Wire **«Стратегии обхода»** UI (incl. «Следующая стратегия»), the active-strategy Feedback grid screen, and the two-level foreground notification — compact («Следующая стратегия» + expand hint) and expanded (per-group 👍/👎 toggles) — all through the single feedback module with its two entry points. Verify host gate + Nothing Phone (3a) USB dogfooding.

---

### SLICE-I05-3: Shadow-Mode Non-Root Telemetry & 1-Tap Clipboard Export

**INTENT:** Correlate real non-root Android proxy+VPN telemetry with each strategy test session (`sessionRunId`) and user 👍/👎 votes so we can discover reliable degradation signals from real tester logs before enabling automated ladder switching.

**PRODUCTION PRODUCER:** Research note `notes/research-nonroot-android-vpn-telemetry.md`; new `DpiTelemetryJournal.kt` (pure Kotlin); HEV `nativeStats()` sampler in `VpnModeService.kt`; 1-tap **«Скопировать лог»** (`Copied to clipboard`) button in UI.

**REAL CALLER / EDGE:** Tester tries 3 strategies on Wi-Fi/LTE, marks YouTube 👍 and Discord 👎, taps «Скопировать лог» — gets a compact, `INV3`-censored JSON/text report in clipboard ready to paste into chat.

**CONTRACTS:**
- **`CT-I05-3.1` [FUNCTIONAL] INV: INV3** — `DpiTelemetryJournal` records bounded local session entries linking `sessionRunId`, `timestamp`, `strategyId`/`hash`, `networkType`/`generation`, `activeDomainSetHash` + enabled group IDs, `engineRevision`, HEV `tx/rx` byte & packet deltas, `rx==0` stall windows, engine switch latency/exit code, time-to-vote, and per-domain-group user votes. Runs strictly in **Shadow Mode** (never triggers restarts). Clipboard export is strictly censored (no URLs, payloads, credentials, SSID, IMEI, or cell IDs).

**STEPS:**
- [ ] **STEP-I05-3.1:** Produce short research note `notes/research-nonroot-android-vpn-telemetry.md` auditing exact non-root signals available from HEV JNI, `VpnService`, `ConnectivityManager`, and ByeDPI.
- [ ] **STEP-I05-3.2:** Write RED JVM tests (`DpiTelemetryJournalTest` including `INV3` censorship & bounded ring-buffer eviction), implement `DpiTelemetryJournal.kt`, wire HEV `nativeStats()` sampling + 1-tap «Скопировать лог» button. **Before enabling sampling, fix the snapshot protocol (review finding F-07):** HEV counters are plain unsynchronized `static size_t` copied without a lock (`hev-socks5-tunnel.c:67-70`, `:924-940`) — define atomic/ownership ordering tied to the native lifecycle (read only while the tunnel is up, treat torn reads as approximate deltas, never block the tunnel thread) and document it in the research note.
- [ ] **STEP-I05-3.3:** Full host gate + Nothing Phone (3a) E2E verification (`E2E-13/14/15` on Wi-Fi + LTE) + `ledger.md` closeout.
