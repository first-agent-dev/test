---
Plan-Format: AI-NATIVE-PLAN-V2
Roadmap-ID: RM-android-bypass
slug: android-dpi-tg-bypass
date: 2026-11-25
status: PLANNING
active-increment: RM-android-bypass-I02
---

# Android DPI + Telegram bypass — project roadmap

## Goal

Deliver one Russian-language Android APK that runs two independently controlled contours:

- **DPI:** a ByeDPI/HEV-backed Android `VpnService` (plus explicitly selected SOCKS-only mode), with validated hostlists and strategies, manual selection, bounded evidence-based candidate search and rollback.
- **Telegram:** a local MTProto-to-WebSocket relay compatible with the agreed tg-ws-proxy v1.12.0 runtime behavior, including CF/H2 media multiplex when supported and fallback to WS/TCP.

The required user outcome is reliable Telegram messages and real file upload/download while the app is backgrounded and DPI is active, plus manual playback verification in the official YouTube app. Telegram must remain continuous during serial DPI candidate restarts. The first target is Nothing Phone (3a), tested on **both Wi-Fi and cellular**.

## Out of scope

- A remote VPN/proxy service, telemetry/account backend, iOS/desktop app, full WinDivert/winws port, ML strategy picker, root backend in V1, CIDR/IPSet host matching in V1, store distribution as a release gate, or an executable remote-config/scripting system.
- Automated YouTube playback as V1 oracle; TLS/site/manifest probes alone do not prove playback.

## Constraints and settled decisions

- `minSdk 28`; release `arm64-v8a`, `x86_64` CI/emulator only; choose latest stable `targetSdk` at implementation/release. Fix unique `applicationId` before scaffold/first APK.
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
| [RM-android-bypass-I02](increments/increment-02-dpi-contour-foundation.md) | First runnable DPI vertical slice, validated config, TUN/Proxy lifecycle and last-good test/restore | PLANNED; admission BLOCKED pending application checkout and acceptance closure | I01 |
| [RM-android-bypass-I03](increments/increment-03-tg-contour.md) | Local TG bridge, upstream runtime parity and target-device message/media path | OUTLINED; refine before activation | I02 seam and app scaffold |
| [RM-android-bypass-I04](increments/increment-04-auto-pick-and-autoswitch.md) | Capability-aware candidate evaluation, bounded search, measured rollback and monitor | OUTLINED; refine after I02/I03 evidence | I02 + I03 |
| [RM-android-bypass-I05](increments/increment-05-ux-automation-and-release.md) | V1 controls/settings, lifecycle, data updates, diagnostics, release and E2E | OUTLINED; refine after I02–I04 interfaces stabilize | I02 + I03 + I04 |

## Active increment: I02

I02 is the only increment receiving detailed slice planning now (rolling-wave). It is **not admitted to implementation**: this repository currently contains planning documents only—no Android Gradle project, `:app` module, source, test runner, manifest, or device harness. Existing test paths in legacy drafts were proposals, not evidence of files or executable tests. Q12 also requires the final `applicationId` before scaffold.

Before production code starts, bring the actual Android project/source and intended test infrastructure into scope; fix `applicationId`/namespace; create the planned acceptance tests first; run the accepted closure and establish sensitivity with known-bad/no-op witnesses. Distinguish expected assertion failures from collection/setup/runner errors. If acceptance tests cannot be made executable against the actual project, stop and replan rather than claiming readiness. See I02 `ADMISSION` and `acceptance/tests/README.md`.

## Planning authority and records

- V2 working rules: `notes/agent-planning-v2.md`.
- Invariant registry: `notes/invariants-and-contracts.md`.
- Per-increment CTs and TEST-ID mappings are authoritative in each increment; test scenarios/run records live under `acceptance/` and `e2e/`.
- Decisions/questions: `notes/open-questions.md`; append-only decision/activity record: `ledger.md`.
- Research informs, but does not override, recorded product decisions or device evidence.
