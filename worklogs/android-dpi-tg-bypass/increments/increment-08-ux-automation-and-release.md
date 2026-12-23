---
Plan-Format: AI-NATIVE-PLAN-V2
Increment-ID: RM-android-bypass-I08
Roadmap-ID: RM-android-bypass
status: OUTLINED
dependencies: [RM-android-bypass-I03, RM-android-bypass-I04, RM-android-bypass-I05, RM-android-bypass-I06, RM-android-bypass-I07]
---

> **Mechanical rename notice (2026-12-16):** this file is the former I06 outline with identifier/path tokens mechanically changed `I06 → I08`; its feature text was not reworked. Active [I06](increment-06-telemetry-lab-and-staged-apply.md) and [ADR-0001 v1.1](../notes/adr-0001-lab-strategy-search-and-telemetry.md) now own all telemetry, Lab, curated Search, Plan v2 and explicit Apply. Any overlapping statement below is preserved outline history, not authorization to implement a second Lab; deduplicate scope when activating I08.

**2026-12-23:** номер изменён с 07 на 08, содержание не пересматривалось. Новый I07 — релей, журнал и проверка стратегий.

# I08 — UX, lifecycle, settings, updates and release (rolling-wave outline)

## Goal

Make the two contours independently understandable and controllable; expose safe operational parameters in V1 without APK rebuild; handle Android lifecycle and update rollback honestly; then verify and publish the final non-RC OSS APK with required device/E2E evidence. I02 owns and gates the `ByeZapret-RC-I02` test release used for its Nothing Phone (3a) acceptance.

## Scope boundaries

- **Deferred from I05 (pinned 2026-12-10, increment-05 v4):** per-app TUN routing (`Q51`–`Q53`, whole-app include/exclude modes per INV1), the isolated `:lab` ByeDPI worker on `127.0.0.1:1081` (production stays on `127.0.0.1:1080`), `DpiStrategyGenerator` (Q55 audited seeds → bounded typed mutations), periodic background pool refresh, and automated telemetry-driven ladder switching (gated on analyzed I05 shadow logs + 👍/👎 correlation and on the Q50 boundary closing). These are I08 deliverables, not optional research. The lab evaluator must open a **fresh TCP connection per probe attempt** — the engine's `-R` default applies desync only to the first request per connection (`desync.c`), so reused connections would silently measure the wrong thing.
- Russian-only V1; independent DPI and TG controls and two independent QuickTiles; VPN conflicts are never silently replaced. Telegram WS proxy remains its own contour/card, not mixed into ordinary DPI/domain-rule UI.
- Typed, versioned, validated in-app settings for safe test/search knobs: probe timeout/repeats/concurrency, provider and cellular caps, K/cooldown, capability confidence/recency thresholds, transport toggles and candidate/recovery budgets. Settings apply to the next run and retain hard safety bounds. No arbitrary remote scripts, shell strings or native flags.
- Opt-in boot start only, foreground notification, revoke/process-death behavior, diagnostics redaction, and a local diagnostic journal exported only after an explicit user action; structured GitHub HTTPS update checks use version/hash/schema validation and atomic last-good rollback.
- Release target/ABI/permission checks, manual installation of OSS APK from user's GitHub repo. F-Droid/Play are deferred/low priority.
- **Architecture/UI modernization (potential scope, decided 2026-12-11):** rework the UI layer — thin MainActivity per skill rule #3 (renders state and forwards actions only; orchestration/timers/state machines in headless JVM-testable classes), ViewBinding/structural split of the god class — **and migrate the text-pin test corpus to behavioral tests as an obligatory part of that rework** (the pins are the current refactoring tax). The rework must add an **enforceable consistency gate** for the thin-UI rule, which today is advisory only and was violated. **Entry condition:** mandatory V1 features closed + device verification done (user decision 2026-12-11; roadmap backlog row "I08/I08+").

## Non-goals

Cloud account/telemetry, remote executable configuration, silent VPN replacement, mandatory store submission, rebrand before the `applicationId` gate, or claiming project completion from a build/unit test alone.

## Dependencies and current state

Requires I02–I06 real seams and stable configuration schema. `applicationId` is fixed as `io.github.firstagentdev.byezapret`. Q23 settings boundary is decided; UI/test selectors and hard bounds must be refined before implementation. Initial GitHub Actions CI/tag-release workflows were bootstrapped in I02; I02 owns the signed `ByeZapret-RC-I02` prerelease, its installation and target-device acceptance. I06 is the active increment and I05 is a frozen closed baseline; before I08 activation it must close the Q50 boundary (no automatic admission/probe/switch code) and land the v4-scope artifacts its deferred work builds on (shadow telemetry, pool/ladder contracts). Q51/Q53 (per-app routing) are themselves I08 questions, Q52 is DECIDED (hard-exclude both packages in V1, 2026-12-10), Q54 is DECIDED FOR V1 as shadow telemetry, and Q55's staged generator approach is accepted with its exact grammar becoming I08 implementation research. I08 owns the final non-RC OSS release, V1 operational settings, broader device matrix, deployment gates, and the deferred I05 scope listed above.

## Invariants to preserve

INV1 contour independence; INV2 no remote data plane; INV3 censoring; INV4 validated data; INV7 lifecycle honesty. Every future CT must have one primary INV.

## Provisional vertical slices (not yet implementation-authorizing)

### SLICE-I08-1: User controls and editable operational settings

INTENT: User can see/control both contours separately and change supported test/search settings; invalid or out-of-bound values are rejected; values persist/version and take effect next run without APK rebuild.
DEPENDENCIES: I02–I04 settings schema and defaults.
PRODUCTION PRODUCER: App settings editor and persisted typed settings.
REAL CALLER / EDGE: The next real search/probe cycle consumes the changed values; malformed, stale-version and out-of-bound settings must not reach runtime.

### SLICE-I08-2: Platform lifecycle and diagnostics

INTENT: VPN consent/revoke, foreground state, opt-in boot, independent QuickTiles and diagnostics communicate actual contour state without leaking secrets.
DEPENDENCIES: I02/I03 lifecycle ownership and stable state model.
PRODUCTION PRODUCER: App controls, platform receivers/services and diagnostics export.
REAL CALLER / EDGE: Android system permission/revoke/boot/notification paths and a local diagnostic artifact exported only after an explicit user action; permission absence, redaction and no-background-export are negative cases.
NOTE (E500, 2026-12-24): Android «Always-on VPN» with «Block connections without VPN» would guarantee that YouTube never sends an open request past us. Not usable yet: `VpnModeService` rejects the start command the system sends (`android.net.VpnService`), and Telegram is excluded from the VPN, so the block would cut it off.

### SLICE-I08-3: Data update and release E2E

INTENT: Accept only valid versioned data updates and atomically preserve last-good on failure; run the final agreed device/provider matrix and prepare the final non-RC OSS APK (the `ByeZapret-RC-I02` release/installation/device gate is owned by I02).
DEPENDENCIES: I02–I04 acceptance closure, update schema, Q10 policy and target device.
PRODUCTION PRODUCER: Update action and release pipeline/artifact.
REAL CALLER / EDGE: GitHub HTTPS source and installed release APK; wrong hash/schema/unsupported version preserves previous data; E2E uses Telegram and official YouTube apps.

## Readiness gate

Before activation, detail CTs and exact tests/selectors for settings persistence/validation, next-run consumption, QuickTiles, lifecycle, redaction, update rollback and release. Prove both producer removal and real caller/EDGE bypass fail. Run acceptance before code, then build/device/provider/deployment checks after. Record artifact hash, source revision, device/network, test version, reviewer and separate PASS/FAIL/NOT RUN; no host/device result without a named reviewer or evidence is a PASS.
