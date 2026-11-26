---
Plan-Format: AI-NATIVE-PLAN-V2
Roadmap-ID: RM-android-bypass
slug: android-dpi-tg-bypass
date: 2026-11-25
status: BLOCKED
active-increment: RM-android-bypass-I02
---

# ByeZapret — Android DPI + Telegram bypass roadmap

## Goal

Deliver one Russian-language Android APK that runs two independently controlled contours:

- **DPI:** a no-root Android `VpnService` (plus explicitly selected SOCKS-only mode), with validated hostlists and strategies, manual selection, bounded evidence-based candidate search and rollback. Engine is selected as ByeDPI at immutable commit `e2684772fbda45f2ff4fc220922a010370534216` (Q26). VPN mode uses the user-selected pinned HEV TUN-to-SOCKS adapter under Q28; its integration/build/readiness/data path remain acceptance gates.
- **Telegram:** a local MTProto-to-WebSocket relay compatible with the agreed tg-ws-proxy v1.12.0 runtime behavior, including CF/H2 media multiplex when supported and fallback to WS/TCP.

The required user outcome is reliable Telegram messages and real file upload/download while the app is backgrounded and DPI is active, plus manual playback verification in the official YouTube app. Telegram must remain continuous during serial DPI candidate restarts. The first target is Nothing Phone (3a), tested on **both Wi-Fi and cellular**.

## Out of scope

- A remote VPN/proxy service, telemetry/account backend, iOS/desktop app, full WinDivert/winws port, ML strategy picker, root backend in V1, CIDR/IPSet host matching in V1, store distribution as a release gate, or an executable remote-config/scripting system.
- Automated YouTube playback as V1 oracle; TLS/site/manifest probes alone do not prove playback.

## Constraints and settled decisions

- `minSdk 29` (Android 10+; supersedes prior API 28 decision to match HEV upstream floor); release `arm64-v8a`, `x86_64` CI/emulator only; Android 17 API 37 is the latest stable target at implementation start (`compileSdk`/`targetSdk` 37, recheck before release). API 28/Android 9 devices are out of scope. App display name is ByeZapret; selected `applicationId` is `io.github.firstagentdev.byezapret` (Q12).
- The TG relay uses direct egress by default, independent of DPI. Route through DPI only after a reproducible direct-path failure and device proof of no loop and safe restart.
- With no working strategy, retain last-good; if none exists, keep DPI TUN neutral/no-desync, show **“bypass unconfirmed”**, and continue bounded search.
- Cellular search starts at editable ceilings of 1,000 requests + 512 MiB per round and 5,000 requests + 2 GiB/day. Measure a typical candidate batch and recalibrate. Honor provider concurrency, jitter, `Retry-After`, and 429/503 cooldowns.
- Candidate window and rollback-ready target start at configurable 20s + 20s. Measure normal restart and fault rollback on target device before I04 release; a missed rollback target blocks new candidates but never aborts recovery. Telegram continuity is unconditional.
- All safe operational test/search parameters must be editable in V1 without APK rebuild. Validate/version settings; do not accept arbitrary executable remote configuration or native command strings.
- Strategy status is capability evidence plus required-profile gates. A dated user “works for me” marker may pin/select a strategy but is not automated `USABLE`. Thresholds are measurement-driven.
- GitHub HTTPS updates use version/hash/schema validation and atomic last-good rollback; no separate signature in V1. Repository/CI compromise is an accepted residual risk. First distribution is an OSS APK in the user's GitHub repository, manually installed.

## Completion criteria

Project completion requires all of the following, with evidence linked from the ledger and E2E record:

1. I02–I05 acceptance gates pass through their real production callers, with required negative/mutation and bypass-edge checks. Unit/local checks do not substitute for composition, device or host evidence.
2. On Nothing Phone (3a), official Telegram confirmation/handoff, message send/receive and real upload/download pass independently on Wi-Fi and cellular; repeated DPI candidate stop/start and fault rollback do not interrupt an active Telegram transfer.
3. Official YouTube-app playback is manually verified on the target device with both contours enabled; no TLS/site probe is reported as playback proof.
4. Settings, lifecycle, update rollback, privacy, release ABI, permissions, and agreed deployment/E2E gates pass. No skip, runner/setup error, zero-test run, or unreviewed host result counts as PASS.
5. The release artifact, version/source provenance, test runs, target-device build/network details, verdict and named reviewer are recorded. Project remains incomplete until these gates pass.

## Increment sequence and status

| Increment-ID | Goal | Status | Dependency |
|---|---|---|---|
| [RM-android-bypass-I01](increments/increment-01-research-and-invariants.md) | Research provenance, invariant registry, decisions and planning baseline | COMPLETE — historical docs deliverable; see E1–E15 | — |
| [RM-android-bypass-I02](increments/increment-02-dpi-contour-foundation.md) | First runnable DPI vertical slice, validated config, TUN/Proxy lifecycle and last-good test/restore | BLOCKED; engine and HEV adapter are selected, minSdk 29 is fixed, but Q24 importer/schema/validator, Q25 lifecycle and HEV build/readiness/data-path evidence remain open; Telegram/app VPN exclusions are decided and selectors are provisional and must be replanned | I01 |
| [RM-android-bypass-I03](increments/increment-03-tg-contour.md) | Local TG bridge, upstream runtime parity and target-device message/media path | OUTLINED; refine before activation | I02 seam and app scaffold |
| [RM-android-bypass-I04](increments/increment-04-auto-pick-and-autoswitch.md) | Capability-aware candidate evaluation, bounded search, measured rollback and monitor | OUTLINED; refine after I02/I03 evidence | I02 + I03 |
| [RM-android-bypass-I05](increments/increment-05-ux-automation-and-release.md) | V1 controls/settings, lifecycle, data updates, diagnostics, release and E2E | OUTLINED; refine after I02–I04 interfaces stabilize | I02 + I03 + I04 |

**Execution is strictly serial:** I01 is already COMPLETE; I02 is the sole active increment. I03 cannot be admitted until I02 reaches COMPLETE with its evidence gates; I04 waits for I03; I05 waits for I04. Do not start dependent increment work in parallel or mark an increment complete from a build/test artifact alone.

## Active increment: I02

I02 is the only increment receiving detailed slice planning now (rolling-wave). Restored-source run `45744948591` collected all six exact ByeDPI-specific Android selectors; three pass and three expose unimplemented preset validation/status/import behavior (E87). Producer-removal and Start Proxy caller-bypass sensitivity for the current shell path are proven (E80/E86), but these are kill checks, not acceptance passes. The user selected ByeDPI commit `e2684772fbda45f2ff4fc220922a010370534216`; the v0.17.3 build candidate recorded in E89 was removed by E91, and no engine submodule/native build is currently integrated. Q26 engine choice is closed; Q24 selected-SHA importer/schema/validator and Q25 lifecycle remain blockers; HEV is selected for VPN slice 2, with build/readiness/data-path proof still required. Do not start I03. Arena has no local JDK/Gradle/Android SDK/emulator, so Android execution uses GitHub Actions. App identity remains ByeZapret / `io.github.firstagentdev.byezapret`.

Close the Q24 implementation contract and exact I02 admission criteria before starting dependent Slice 2 work. Do not treat the green shell-level emulator run as real DPI-engine, target-device, provider, Telegram or YouTube evidence. See I02 `ADMISSION`, `acceptance/tests/README.md` and ledger E73–E76.

## Planning authority and records

- V2 working rules: `notes/agent-planning-v2.md`.
- Invariant registry: `notes/invariants-and-contracts.md`.
- Per-increment CTs and TEST-ID mappings are authoritative in each increment; test scenarios/run records live under `acceptance/` and `e2e/`.
- Decisions/questions: `notes/open-questions.md`; append-only decision/activity record: `ledger.md`.
- Research informs, but does not override, recorded product decisions or device evidence.
