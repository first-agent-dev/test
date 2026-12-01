---
Plan-Format: AI-NATIVE-PLAN-V2
Increment-ID: RM-android-bypass-I04
Roadmap-ID: RM-android-bypass
status: OUTLINED
dependencies: [RM-android-bypass-I02, RM-android-bypass-I03]
---

# I04 — Telegram contour (rolling-wave outline)

## Goal

Provide a local MTProto-to-WebSocket Telegram relay compatible with the agreed tg-ws-proxy v1.12.0 runtime behaviors, Android-native lifecycle and transport, fallback, secret-safe diagnostics, and the official Telegram `tg://proxy` confirmation flow. Prove the real Telegram message and media path on Nothing Phone (3a), on both Wi-Fi and cellular.

## Scope

- Local MTProto bridge; WS/CF/TCP fallback, pool and domain rotation where applicable; CF-H2 media multiplex when supported, with explicit WS fallback; secret validation/censoring; Android `ACTION_VIEW` intent and clipboard fallback.
- TG lifecycle owner is independent of DPI teardown. The direct relay egress remains default; DPI routing is excluded unless a reproduced direct-path failure and no-loop/restart device evidence justify replanning.

## Non-goals

Desktop tray/installer/updater surfaces, PROXY protocol, Docker, root, a second VPN, and Telegram automatic configuration without the user's Connect confirmation are out of scope.

## Dependencies and current state

Depends on I02's app/build/runtime seam. Q1 product choice is settled, but its device evidence is not: I03 acceptance requires localhost handoff, messages, real upload and download over **both** networks. Record Android build/API/fingerprint rather than assuming OS version. H2 parity is required when supported; its device proof and fallback remain to be established.

This is an outline under rolling-wave planning. No implementation is admitted. Before activation, inspect the real app project/source/tests; detail slices, one-primary-INV CT contracts, exact runnable selectors, caller/EDGE kill checks and real-device run plan; create and run the acceptance closure with sensitivity witnesses before production code.

## Invariants to preserve

- INV1 explicit independent contours and one Android VPN slot.
- INV3 secrets, full URLs and sensitive domains are censored.
- INV6 TG listener, pool, relay sockets, route and real transfer survive DPI restart/recovery.
- INV7 foreground/permission/revoke/process-death behavior is truthful.

## Provisional vertical slices (not yet implementation-authorizing)

### SLICE-I03-1: Official Telegram handoff to a local relay

INTENT: From the in-app Connect action through official Telegram's `tg://proxy` confirmation into the local bridge, verify real message and file transfers on both networks.
DEPENDENCIES: I02 scaffold/runtime seam, device and official Telegram app.
PRODUCTION PRODUCER: In-app proxy link/action and local listener.
REAL CALLER / EDGE: Official Telegram Android app; no Telegram handler is the clipboard fallback edge.

### SLICE-I03-2: Protocol/runtime parity and media fallback

INTENT: Port required v1.12.0 relay semantics with Android transport; exercise WS, H2 media when supported, and fallback without stranding a transfer.
DEPENDENCIES: SLICE-I03-1; upstream parity matrix and fake transport fixtures.
PRODUCTION PRODUCER: Local relay's validated MTProto session and selected transport.
REAL CALLER / EDGE: Telegram's real upload/download and test transport endpoints; failed/unsupported H2 must take WS fallback.

### SLICE-I03-3: Continuity through DPI lifecycle events

INTENT: Keep TG active through repeated DPI candidate restart/cancel/rollback while a real file transfer is in flight.
DEPENDENCIES: I02 recovery seam and I04 candidate test runner (integration only when available).
PRODUCTION PRODUCER: Independent TG lifecycle owner and DPI recovery path.
REAL CALLER / EDGE: Official Telegram app on target device during repeated DPI stop/start and fault-recovery events.

## Readiness gate

Before I03 becomes active, add SCN/CT/TEST-ID mapping with one exact Gradle or device-run selector per TEST-ID, identify the authoritative external effect (Telegram message/file completion, not just socket accept), cover both producer removal and caller/EDGE bypass, and write explicit failure/rollback cases. Run and record tests before implementation. A missing test runner, selector mismatch, skip, timeout, collection/setup error or zero tests is ERROR, not evidence. Do not weaken Q1 to Wi-Fi-only.
