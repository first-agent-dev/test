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
- GitHub HTTPS updates use version/hash/schema validation and atomic last-good rollback; no separate signature in V1. Repository/CI compromise is an accepted residual risk. I02 must publish a signed `ByeZapret-RC-I02` APK as a GitHub Release asset for installation/testing on Nothing Phone (3a); I05 owns the later final OSS/stable release. F-Droid/Play remain deferred.

## Completion criteria

Project completion requires all of the following, with evidence linked from the ledger and E2E record:

1. I02–I05 acceptance gates pass through their real production callers, with required negative/mutation and bypass-edge checks. I02 specifically requires the signed `ByeZapret-RC-I02` GitHub Release → install that exact artifact on Nothing Phone (3a) → pass all planned I02 device tests → close I02. Unit/local checks do not substitute for composition, device or host evidence.
2. On Nothing Phone (3a), official Telegram confirmation/handoff, message send/receive and real upload/download pass independently on Wi-Fi and cellular; repeated DPI candidate stop/start and fault rollback do not interrupt an active Telegram transfer.
3. Official YouTube-app playback is manually verified on the target device with both contours enabled; no TLS/site probe is reported as playback proof.
4. Settings, lifecycle, update rollback, privacy, release ABI, permissions, and agreed deployment/E2E gates pass. No skip, runner/setup error, zero-test run, or unreviewed host result counts as PASS.
5. The release artifact, version/source provenance, test runs, target-device build/network details, verdict and named reviewer are recorded. Project remains incomplete until these gates pass.

## Increment sequence and status

| Increment-ID | Goal | Status | Dependency |
|---|---|---|---|
| [RM-android-bypass-I01](increments/increment-01-research-and-invariants.md) | Research provenance, invariant registry, decisions and planning baseline | COMPLETE — historical docs deliverable; see E1–E15 | — |
| [RM-android-bypass-I02](increments/increment-02-dpi-contour-foundation.md) | First runnable DPI vertical slice, validated config, TUN/Proxy lifecycle and last-good test/restore; publish/install/test ByeZapret-RC-I02 | BLOCKED; implementation is compile-checked, but active VPN mutation/API 37 acceptance, remaining I02 feature/device evidence and RC release→install→Nothing Phone test sequence are not closed | I01 |
| [RM-android-bypass-I03](increments/increment-03-tg-contour.md) | Local TG bridge, upstream runtime parity and target-device message/media path | OUTLINED; refine before activation | I02 seam and app scaffold |
| [RM-android-bypass-I04](increments/increment-04-auto-pick-and-autoswitch.md) | Capability-aware candidate evaluation, bounded search, measured rollback and monitor | OUTLINED; refine after I02/I03 evidence | I02 + I03 |
| [RM-android-bypass-I05](increments/increment-05-ux-automation-and-release.md) | V1 controls/settings, lifecycle, data updates, diagnostics, release and E2E | OUTLINED; refine after I02–I04 interfaces stabilize | I02 + I03 + I04 |

**Execution is strictly serial:** I01 is already COMPLETE; I02 is the sole active increment. I03 cannot be admitted until I02 reaches COMPLETE with its evidence gates; I04 waits for I03; I05 waits for I04. Do not start dependent increment work in parallel or mark an increment complete from a build/test artifact alone.

## Active increment: I02

I02 is the sole active increment; I03–I05 remain serially blocked. The selected ByeDPI implementation and pinned HEV JNI/VpnService path are present, and STEP-I02-2.0 runtime mutations were closed in E194. Commit `44ae4c4` passes the hosted JVM/lint/debug job, including all Python harness tests. Its API 37 job (`46141530664`) failed in the VPN mutation baseline with Espresso `NoActivityResumedException`: the artifact in commit `934e017` shows the emulator booted and installed the test APK, but the selector queried a view before launching `MainActivity`. That exact test-order defect was fixed locally in `f22c60a` by launching `MainActivity` first, preserving assertions, and adding a structural regression; the full host suite passes 50/50. Follow-up run `46143364427` passed JVM/lint/debug but failed at the active VPN baseline. The user-provided artifact in `bf9df14` shows the emulator booted, the activity launched, the Proxy readiness check passed, and system VPN consent was accepted; then `VpnModeService.hasReadySocksListener()` threw `NetworkOnMainThreadException` from `Socket.connect()` on the service main thread, aborting before TUN establishment. The helper's earlier `0/14` was correctly fail-closed because the mutation baseline failed. The test-order issue is fixed; the production service-threading defect is now corrected locally by moving the bounded socket handshake off-main and returning its result to the main looper with cancellation/generation guards. The acceptance selector also waits for truthful HEV-ready UI before its routed request. Focused tests pass 26/26 and the full local suite 51/51; Python AST, Bash syntax and diff checks pass, and the full code/test adversarial review is complete. No local Java/Gradle/Android SDK is installed, so Kotlin compilation and runtime behavior await the next reviewed hosted CI run. The fresh-AVD reset correction and release-only readiness audit remain host-verified only; no full-selector or target-device evidence exists. The release audit correctly keeps signing/publishing blocked until all planned I02 selectors are wired into both the full runner and strict summarizer and implementation steps are complete. No Nothing Phone (3a) test has run.

I02 closeout now explicitly requires a signed `ByeZapret-RC-I02` GitHub Release, installation of that exact checksum on Nothing Phone (3a), and evidence for every planned I02 device path before closure. The Actions debug APK is not a substitute. Do not start I03 or claim VPN readiness, DPI bypass efficacy, Telegram media behavior, or YouTube playback from build/host/emulator evidence. See I02 `ADMISSION`, `I02 RC release, installation and target-device exit gate`, Q30, E201 and the ledger.

## Planning authority and records

- V2 working rules: `notes/agent-planning-v2.md`.
- Invariant registry: `notes/invariants-and-contracts.md`.
- Per-increment CTs and TEST-ID mappings are authoritative in each increment; test scenarios/run records live under `acceptance/` and `e2e/`.
- Decisions/questions: `notes/open-questions.md`; append-only decision/activity record: `ledger.md`.
- Research informs, but does not override, recorded product decisions or device evidence.
