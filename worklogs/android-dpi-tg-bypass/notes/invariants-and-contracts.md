---
Plan-Format: AI-NATIVE-PLAN-V2
Roadmap-ID: RM-android-bypass
document-role: INVARIANT-REGISTRY
status: NORMATIVE
---

# Invariant registry

This file is the single invariant registry. Requirements are horizontal; vertical user/system behavior and contracts live in the corresponding increment. Every increment CT names **exactly one** primary invariant (`INV:`). One invariant may have multiple CTs. Do not create duplicate CT IDs across increments.

## Goals

| ID | Goal |
|---|---|
| G1 | One Android APK combining DPI bypass and Telegram MTProto/WS relay. |
| G2 | Two independently controlled, concurrently usable contours. |
| G3 | Bounded, capability-aware search and recovery; no false success or timer-only rotation. |
| G4 | Domain-list configuration and validated strategy data. |
| G5 | Android-native controls, lifecycle, diagnostics and import/export. |
| G6 | Privacy by default; no app-owned remote data plane. |
| G7 | Versioned operational/config data can be changed in-app without rebuilding APK, within a typed safe schema. |

## Current platform baseline

- Android minimum: API 29 / Android 10+. This supersedes the earlier API 28 choice so the product matches the upstream HEV AAR floor; API 28 devices are not supported. Compile/target SDK is **35 (Android 15)**, superseding the earlier API 37 start choice to match the settled OSS/GitHub-APK and CI emulator baseline; recheck only if store distribution policy later requires it.
- This baseline resolves only the declared minSdk mismatch. HEV is the user-selected adapter, but product acceptance remains blocked until the pinned native build, truthful readiness/lifecycle wrapper and end-to-end TUN-to-SOCKS data path pass.

## Invariants

### INV1 — Explicit independent contours

There is one Android VPN slot, owned by the DPI contour where VPN mode is enabled. ByeDPI SOCKS is the upstream of HEV in that same contour: explicit Stop Proxy shuts down dependent VPN first, waits for its terminal result, then stops the engine; explicit Stop VPN alone leaves Proxy available. Proxy-only mode does not claim a TUN. TG is a separate local MTProto↔WS contour, not a second `VpnService`. The official Telegram package (`org.telegram.messenger`) and the ByeZap app/relay package (`io.github.firstagentdev.byezapret`) remain excluded by default; Telegram uses the local MTProto proxy and its relay upstream egress is direct. I07 adds whole-app routing selection (moved out of I05 with the increment-05 v4 scope, 2026-12-10): the user may configure one Android `VpnService.Builder` include-apps mode or exclude-apps mode, never both lists simultaneously. In include mode, only selected apps use TUN and unlisted apps bypass TUN; in exclude mode, selected apps bypass TUN and the remaining routed apps use TUN. Selecting an app routes the whole package. DomainSets scope only ByeDPI processing and never TUN routes: a browser included in the VPN stays wholly in TUN even for domains ByeDPI does not process. The default routing mode remains open under Q51 (deferred to I07 with the mechanically renumbered former I06 outline); Telegram/ByeZap exclusions are hard safety rules for V1 (Q52 DECIDED 2026-12-10) and may be revisited only after a dedicated no-loop device proof; until then preserve the current full-TUN-with-exclusions behavior. Starting/stopping the DPI contour does not silently start/stop the independent TG contour or replace an existing system VPN. State and route are reported separately.

Catches: competing VPN assumptions, implicit global stop, silent replacement, mixed allow/disallow semantics, accidental browser TUN bypass from DomainSet filtering, or claims that TG necessarily traverses DPI.

### INV2 — No app-owned remote data plane

The app does not provide a remote VPN/proxy service, account backend, analytics service or default crash-upload. Runtime connections are device-to-target/DC/CF/provider endpoints as described by the selected configuration.

Catches: hidden telemetry/data relay or misleading “VPN server” claims.

### INV3 — Sensitive data stays censored

Secrets, complete URLs including query strings, sensitive domain lists and user hostlists do not appear in logs, notifications, diagnostics exports or crash artifacts. No TLS/QUIC payload inspection or decrypted-payload retention.

**Diagnostics report bounds (Q65, 2026-12-17):** full Save/Share JSON contains at most 1000 whole events and is strictly smaller than 256 KiB (262,144 UTF-8 bytes); the compact clipboard is independently capped at 64 KiB. Each variant reports exact included/omitted event counts; byte/count truncation never cuts a row or claims source-history completeness.

**AMENDMENT (product-owner decision, 2026-12-21 — WS-R walking-skeleton stage):** на начальном этапе требуются максимально полные логи: в рамках WS-R (ранжирующий скелет, `notes/ws-r-ranking-walking-skeleton.md`) **всё разрешено логировать, записывать и экспортировать** без censoring/redaction/aliasing. Приостановка INV3-цензуры действует только на WS-R-логи (lab-исследовательские журналы и отчёты скелета); для runtime-телеметрии, Diagnostics-экспорта продукта и последующих этапов (Lab UI/Apply, device-кампания, релизные рельсы) INV3 остаётся в полной силе и возвращается к WS-R-наследникам отдельным решением владельца.

Catches: secret/domain leakage, invasive payload-based video claims, unbounded report export or misleading completeness.

### INV4 — Configuration is validated structured data

Strategies, hostlists, relay settings and supported runtime knobs are typed/versioned/validated data, not shell/native scripts. For Q24, imported ByeDPI CLI lines are tokenized by a deterministic non-executing importer and converted into app-owned typed AST/JSON carrying the pinned engine identity/revision; the source line is inert provenance only and is never runnable configuration. Preserve operation order, repeats and typed ordered `-A` fallback-group boundaries. For fake-SNI, two typed forms are admitted (amended 2026-12-10): the exact `{sni}` placeholder, which must bind to an explicitly validated target hostname at test time, **and** a white-SNI pool of validated literal domains (a single-entry pool is deterministic; the pinned engine picks one entry randomly per fake), rejected when any entry matches the active blocked scope. Unknown placeholders remain rejected. `-j`/CIDR/IPSet and unknown, unsafe or unsupported syntax are rejected visibly and atomically, preserving last-good. The recognized `-S`/MD5SIG option is capability-conditional and must not be silently dropped.

**Numeric cap invariant:** Signed offset is bounded to ±16384; nonnegative step/skip is bounded to 0…16384; repeat count is 1…16. Otherwise well-formed recognized values above an upper cap are clamped to that maximum, stored/validated/run as the effective value, and visibly identified in the UI with the effective cap. Never silently clamp. Malformed values, negative step/repeat, and repeat zero are rejected, not clamped. Validate the effective post-clamp AST with the pinned engine before activation. Every rejection preserves last-good and cannot start with silent empty/default arguments. `_dd` is only an upstream-feed compatibility decoder; canonical in-app domains are plain validated domains. V1 hostlist matching is domain-only.

Catches: command injection, accidental or hidden semantic changes, invalid-data fallback, inconsistent settings and unreviewed executable remote config.

### INV5 — Search/recovery is bounded and evidence-based

Candidate search compares against a current control, classifies outcomes, respects request/byte/provider/time limits and cooldowns, and does not mark generic TLS/site success as YouTube playback. Production ByeDPI and the candidate laboratory are separate processes with distinct loopback listeners; one lifecycle owner supervises both. A laboratory run must not stop/reconfigure production, replace its active strategy, or overwrite its persisted `last-good`. Lab probes must demonstrably use the intended physical underlay rather than loop through the production TUN; if the route cannot be proven, the result is invalid and cannot qualify a candidate. Network-session changes invalidate in-flight/stale lab evidence; an unobservable LTE cell handover must still be caught by bounded health checks rather than being assumed visible from a cell identifier. Any production switch is a separate, monitor-triggered transaction: snapshot `last-good`, apply one bounded canary, and restore the snapshot (or neutral no-desync TUN with “bypass unconfirmed” if none exists) on every failed/cancelled/timed-out path. Do not rotate candidates randomly or label a failed control/network as a bad strategy. Candidate evidence is scoped to tested capabilities, target set, engine/config revision, transport, observed network session and time; it never certifies YouTube playback without the official-app oracle. The requirement for automatic detection/recovery is active; whether every lab-qualified candidate may enter the pool and be selected without per-candidate manual confirmation—and whether one degradation-triggered candidate switch may amend Q3—remains open under Q50. This invariant constrains any switch if authorized; it does not itself authorize live candidate switching.

Catches: unbounded outage, retry storm, false `USABLE`, deadlock/loop, lab scan interrupting production, candidate traffic looping through TUN, stale evidence after network change, false DPI attribution, silent restore failure or random rotation.

### INV6 — Telegram is preserved across DPI lifecycle

TG service owner, local listener, WS pool, relay sockets, route and real Telegram message/file transfers survive DPI stop/start/reconfigure, candidate cancellation, crash and rollback. Default relay egress is direct/independent from DPI. Any future DPI routing needs reproduced direct-path failure and separate no-loop/restart-safety device evidence.

Catches: DPI teardown cascading into TG, broken active transfer, hidden route coupling or restart loop.

### INV7 — Android lifecycle is honest

VPN start requires Android consent; revoke and process/lifecycle interruptions are handled truthfully; active work has the required foreground notification; boot start is opt-in. The UI cannot report healthy when the service/TUN has stopped or recovery is pending/failed.

Catches: zombie TUN, silent restart, unconsented autostart or stale health display.

**Lifecycle retention (normative):** Assign a monotonically increasing run ID when a START is accepted. Persist STARTING before launching native work; persist READY before publishing READY; persist the terminal outcome before sending its terminal callback or retiring the owner process. Retain the latest terminal STOPPED/FAILED outcome per contour until a later START is accepted. A corrupt/unreadable/oversized record or a nonterminal record with no live owner is an explicit FAILED outcome; never infer STOPPED from missing service memory. Bound reads before allocating record-sized buffers. Keep per-contour state isolated and serialize cross-process reads/writes and run-ID allocation.

**Switch owner and rollback handoff (Q67, normative; supersedes Q64/Q64-v2):** every strategy command (shade Next, in-app Next, catalog-row selection) is admitted by the same single-flight owner. While validation, stop/exit wait, persist, dispatch, promotion, or cleanup is active, competing commands return typed Busy and have no queued or selection/persistence side effect. A target is promoted only by matching READY plus durable SessionState and dispatch commit; at promotion the health-gap window closes (CT-I05-3.2) and reopens on rollback. The promoted run's incumbent rollback context is retained with the owner until a later explicit command: such a command may supersede the post-READY rollback watch **only** by atomically handing ownership to a new transaction whose incumbent/fallback is the currently verified READY run (telemetry `CANCELLED`, reason `EXPLICIT_SUPERSESSION`). A terminal result received before that handoff rolls back the current transaction exactly once. Every callback is fenced by operation/dispatch/run identity, so an old watch cannot mutate a newer transaction. Stop wins and keeps ownership through authoritative cleanup. On failure or process death, no unverified run is treated as READY; require explicit verified recovery. **No timer or implicit supersession** — the bounded guard timer covers only the health-gap window, never the rollback watch.

**Projection SSOT (Q67, normative):** catalog, selected-for-next-start, confirmed running-run, and the pending transition are distinct state entities. `EngineOrchestrator` owns execution/selection transitions and publishes one immutable render projection. MainActivity and the shade are projections of that owner state and forward commands; neither surface may persist a running selection or synthesize a run/strategy pair from independently read values. Catalog and raw edit drafts remain separately owned inputs. A stopped selection is staged in owner state without overwriting the last confirmed `SessionState`; the next explicit Start validates it and only matching READY + checked dispatch commit promotes it to the persisted running/last-good state. It is never represented as a confirmed running strategy before then. Rendered run identity is emitted only when the active run and stable attribution match (`StrategySnapshot.verifiedRunId`).

**Next request telemetry (Q66, normative):** record distinct `NEXT_REQUESTED` (only an action received at app ingress) and `NEXT_ADMISSION` (one owner decision) rows linked by an opaque process-local request ID. Use only closed source/outcome/reason values and a report-local alias; never log raw Intent/extras, target strategy/config, user text or stable cross-process identity. Existing async offer/fence durability applies; Accepted means admission only, not dispatch/durable write. A process death may leave a request unresolved; never fabricate its admission. Version/migrate the schema without discarding prior rows or incomplete health.

**Telemetry resource bounds (Q65, normative):** journal retention is conjunctive: ≤1000 events, ≤2 MiB serialized ring rows and ≤30 days; each event ≤2 KiB; persisted JSON/read cap ≤2 MiB including envelope. Full file export remains strictly <256 KiB and clipboard ≤64 KiB, with exact per-variant counts (INV3). Count/byte limits never block runtime or cut rows.

**Callback lifecycle (normative):** Every asynchronous lifecycle callback must carry the owning run ID or startup generation, plus its request/query ID where applicable. State owners must reject callbacks from an older/invalidated run and must not let same-run READY/STARTING supersede a newer STOPPING/terminal state. Serialize state transitions on the documented owner thread/lock. Propagate each status through the real caller/UI, including process recreation and Stop Proxy's VPN-terminal-before-engine cascade. Every explicit Stop caller receives a fresh acknowledgement; native stop/cleanup itself remains one-shot/idempotent.

**Persistence and error propagation (normative):** Check every persistence, command-dispatch, native-cleanup and callback outcome. Attach a bounded actionable error to the affected run and caller; log it without secrets, but do not treat logging as user-visible handling. If READY cannot be persisted, withhold READY and request cleanup. If terminal persistence fails, do not claim durable STOPPED: report FAILED and attempt to persist that failure. Nonzero native cleanup is FAILED even after Stop was requested. Preserve the previous completed outcome when a START is rejected before a new run is accepted. A timeout is not a terminal outcome until owner cleanup/termination is authoritative.

**Oracle sensitivity (normative):** For every new lifecycle transition and failure branch, assert both the accepted status and the forbidden false status, exact run/query correlation, cleanup/one-shot count, and persisted outcome across owner recreation where applicable. Include negative/mutation witnesses for stale callbacks, ignored persistence errors, false READY/STOPPED, duplicate native cleanup and missing repeated-Stop acknowledgement; kill each at its intended oracle, restore source, then prove the baseline again. Host structural checks do not substitute for injected storage/dispatch/native failures on Android.

### INV8 — CI is deterministic and release is gated

Changes are checked by the approved GitHub-hosted runner with pinned JDK/Gradle/Android SDK inputs; required JVM and emulator acceptance selectors must execute rather than skip or collect zero tests. Release jobs run only through the explicit release trigger, require a configured signing identity, publish only the signed verified artifact, and report checksums/provenance. CI does not claim carrier/device/E2E coverage it did not run.

Catches: green build-only claims, untested release artifacts, missing/skip-only test execution, or a release job silently publishing unsigned APKs.

## Traceability and evidence rules

- Increment files own all CT contracts and acceptance mapping. Each CT has one type (`FUNCTIONAL`, `CONSTRAINT`, or `PRESERVATION`) and exactly one `INV:`.
- Each TEST-ID maps to exactly one CT and one exact executable selector/nodeid, verified against the actual runner before implementation admission. Each slice's step has an EXIT-CHECK tied to TEST-ID(s).
- Before new production behavior, acceptance tests must exist and run in the actual app checkout. Expected assertion failures may be red; collection/setup/runner errors, skip, timeout or zero tests are ERROR. Use a known-bad/no-op witness to establish sensitivity.
- For each new production producer, test its removal; for each real caller/EDGE, test a bypass that must fail the corresponding acceptance. Unit-only tests do not prove real composition, device or host behavior.
- Device/E2E records include code revision, plan/test version, exact commands/actions, device/build, network/provider, outcome, limitations and reviewer. PASS/FAIL/NOT RUN are separate; unrun evidence remains NOT RUN.

## Product evidence that must not be conflated

- Telegram socket/listener acceptance is not Telegram acceptance; Q1 needs official Telegram handoff, messages, real upload and download on Wi-Fi and cellular on Nothing Phone (3a).
- HTTP/TLS/site/manifest or TUN byte counters do not establish YouTube playback. V1 video acceptance is manual playback in the official YouTube app.
- A dated “works for me” marker may select/pin a strategy for that user but never changes automated status or capability evidence.
- Unit/local tests, Android composition tests, target-device tests, integration and release/deployment are distinct evidence levels.
