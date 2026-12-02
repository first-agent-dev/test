---
Plan-Format: AI-NATIVE-PLAN-V2
Increment-ID: RM-android-bypass-I04
Roadmap-ID: RM-android-bypass
status: IN_PROGRESS
dependencies: [RM-android-bypass-I02, RM-android-bypass-I03]
---

# I04 — Telegram Contour (Local MTProto → WebSocket / CF-H2 Relay)

## Goal and completion conditions

Deliver the second independent contour of ByeZapret: an Android-native, Kotlin-implemented local MTProto→WebSocket relay (`127.0.0.1:1443`) compatible with `Flowseal/tg-ws-proxy` v1.12.0 runtime behavior, controlled independently from the DPI contour, with one-tap `tg://proxy` handoff to the official Telegram Android app (`org.telegram.messenger`).

I04 is complete when all binary exit criteria pass:
1. **JVM TDD & Mutation Gate (Layer 1):** All pure-Kotlin protocol, crypto, config, link-builder, censoring, and transport-fallback contracts pass `:app:testDebugUnitTest`, `:app:lintDebug`, and `:app:assembleDebug` (with JVM mutation kills on core crypto/censor/fallback logic).
2. **Independent Lifecycle & Handoff (Layer 1 + Layer 3):** `TgRelayService` starts/stops independently of ByeDPI/HEV (`stopWithTask="false"`), never touches the Android VPN slot, censors secrets/domains in logs, and launches official Telegram's `ACTION_VIEW` `tg://proxy` confirmation sheet (with clipboard fallback when Telegram is absent).
3. **Real-Device Proof on Nothing Phone (3a) (Q1 + INV6 hard gate):** On **both Wi-Fi and cellular** separately, using official Telegram connected to `127.0.0.1:1443`:
   - Text messages send and receive cleanly;
   - Real file upload and download complete cleanly (CF-H2 media multiplex when supported, or explicit WS fallback without stranding);
   - Active Telegram transfer survives repeated DPI Proxy/VPN stop, start, and Recents swipe without dropping.
   - Evidence recorded in `ledger.md` and `e2e/parallel-contours.md`.

## Scope

- Independent foreground `TgRelayService` listening on `127.0.0.1:1443` (configurable port, direct egress independent of DPI VPN).
- Typed, versioned `TgRelayConfig` & secret lifecycle (random 16-byte hex, 32-hex validation, `dd{secret}` and optional `ee{secret}{domain_hex}` link generation, `_dd` compatibility decoder at upstream-feed import boundary only — canonical storage uses plain validated domains per Q6).
- Log/diagnostics censoring (`TgLogCensor`): redacts proxy secrets, query strings, and sensitive CF/user domains (INV3).
- Official Telegram `ACTION_VIEW` `tg://proxy?...` Intent launch + clipboard fallback (Q8).
- Kotlin/JVM port of MTProto `obf2` handshake (`SHA-256(prekey + secret)` + `AES-CTR`, `proto_tag` + signed `dc_idx` extraction where `< 0` indicates media DC) and bidirectional stream framing.
- Per-connection transport chain: direct WS → CF-proxy WS (domain pool + balancer + cooldown) → CF-H2 media multiplex (default on when supported, toggleable in settings, explicit WS fallback per Q7) → TCP fallback.
- Separate TG status/controls in `MainActivity` (thin UI delegating to headless `TgController` / `TgRelayService`).

## Non-goals

- Desktop tray/installer/updater UI, Python runtime on Android, PROXY protocol, Docker, root, QR code generation (deferred per Q8), or a second `VpnService`.
- Routing TG relay egress through the DPI TUN (forbidden by default per Q15; requires separate reproduced direct-path failure + no-loop proof).
- Autonomous DPI strategy search (owned by I05).

## Architectural & product invariants

- **INV1 (Independent Contours):** TG is an explicit local MTProto listener (`127.0.0.1:1443`), never a `VpnService`. Starting/stopping TG never starts, stops, or reconfigures ByeDPI/HEV, and vice versa. Both `org.telegram.messenger` and `io.github.firstagentdev.byezapret` remain excluded from the DPI VPN so TG relay egress is direct.
- **INV3 (Secret & Domain Censorship):** Proxy secrets (`dd`/`ee` tokens), full URLs with query strings, and sensitive CF/relay domains must never appear unredacted in logs, notifications, or diagnostics.
- **INV6 (Continuity Across DPI Lifecycle):** TG service owner, local listener, active WS/H2 pools, and in-flight Telegram message/file transfers survive DPI stop/start/reconfigure, candidate cancellation, and rollback.
- **INV7 (Honest Android Lifecycle):** `TgRelayService` uses `android:stopWithTask="false"` and does not stop on `onTaskRemoved()`, reports truthful `STOPPED`/`STARTING`/`RUNNING`/`FAILED` state, and releases the listener port cleanly on explicit Stop.
- **ARCH-TG-1 (Pure-Kotlin JVM-Testable Core):** All crypto (`MtprotoObf2`), secret/link/config logic (`TgRelayConfig`, `TgLinkBuilder`), censoring (`TgLogCensor`), balancer/cooldown, and transport fallback decisions live in pure Kotlin classes with zero Android framework imports so they are 100% testable via fast JVM TDD.
- **ARCH-TG-2 (Thin UI):** `MainActivity` only renders TG state from a headless controller and forwards Start/Stop/Connect-Telegram clicks. No sockets, crypto, or relay loops in `Activity`.
- **ARCH-TG-3 (Standard Transport Dependency — No DIY HTTP/2):** Pin `com.squareup.okhttp3:okhttp:4.12.0` in `app/build.gradle.kts` (`minSdk 29` compatible) for RFC 6455 WebSocket + HTTP/2 ALPN multiplexing instead of hand-rolling HTTP/2 framing.
- **ARCH-TG-4 (Android 15 FGS & Package Visibility):** `TgRelayService` declares `android:foregroundServiceType="specialUse"` + `PROPERTY_SPECIAL_USE_FGS_SUBTYPE`, `android:stopWithTask="false"`, `android:exported="false"`. `AndroidManifest.xml` `<queries>` declares `<intent><action android:name="android.intent.action.VIEW" /><data android:scheme="tg" /></intent>` so `tg://proxy` resolution works on Android 11+. `VpnModeService` excludes both `org.telegram.messenger` and `org.telegram.messenger.web` (direct APK).

## Traceability and TDD contracts

| TEST-ID | CT-ID | Layer | Planned selector / command |
|---|---|---|---|
| TEST-I04-1.1 | CT-I04-1.1 | JVM TDD | `gradle :app:testDebugUnitTest --tests 'dev.firstagent.androidbypass.acceptance.TgConfigAndLinkTest.*'` |
| TEST-I04-1.2 | CT-I04-1.2 | JVM TDD | `gradle :app:testDebugUnitTest --tests 'dev.firstagent.androidbypass.acceptance.TgLogCensorTest.*'` |
| TEST-I04-1.3 | CT-I04-1.3 | JVM TDD | `gradle :app:testDebugUnitTest --tests 'dev.firstagent.androidbypass.acceptance.TgControllerTest.*'` |
| TEST-I04-2.1 | CT-I04-2.1 | JVM TDD | `gradle :app:testDebugUnitTest --tests 'dev.firstagent.androidbypass.acceptance.MtprotoObf2Test.*'` |
| TEST-I04-2.2 | CT-I04-2.2 | JVM TDD | `gradle :app:testDebugUnitTest --tests 'dev.firstagent.androidbypass.acceptance.TgTransportFallbackTest.*'` |
| TEST-I04-2.3 | CT-I04-2.3 | JVM TDD | `gradle :app:testDebugUnitTest --tests 'dev.firstagent.androidbypass.acceptance.TgBridgeLoopbackTest.*'` |
| TEST-I04-3.1 | CT-I04-3.1 | Device USB | Nothing Phone (3a) real Telegram handoff + messages + upload/download on **Wi-Fi** and **cellular** + DPI restart continuity (`e2e/parallel-contours.md`) |

## Slices

### SLICE-I04-1: Walking Skeleton — Config, Censor, Independent `TgRelayService` & `tg://proxy` Handoff

INTENT: Establish the independent TG contour seam, secret/link management, log censoring, foreground service lifecycle, and one-tap Telegram handoff before porting full WS/H2 protocol complexity.
PRODUCTION PRODUCER: `TgRelayConfig.kt`, `TgLogCensor.kt`, `TgController.kt`, `TgRelayService.kt`, `AndroidManifest.xml`, minimal TG controls in `MainActivity.kt`.
REAL CALLER / EDGE: User taps Start TG → taps Connect Telegram (`ACTION_VIEW` `tg://proxy?...`); missing Telegram app falls back to clipboard copy with visible confirmation.

CONTRACTS:
- **CT-I04-1.1 [CONSTRAINT] INV: INV4** — `TgRelayConfig` validates port (`1024..65535`, default `1443`), 32-char lowercase hex secret (auto-generated via `SecureRandom` if absent), and builds canonical `tg://proxy?server=127.0.0.1&port=<port>&secret=dd<secret>` (or `ee<secret><domainHex>`). Invalid secrets/ports reject cleanly without overwriting last-good. `_dd` compatibility decoder decodes upstream feeds into plain validated domains only.
- **CT-I04-1.2 [CONSTRAINT] INV: INV3** — `TgLogCensor` redacts any configured secret (`raw`, `dd...`, `ee...`), URL query strings, and configured sensitive domains from log/diagnostic strings before emission.
- **CT-I04-1.3 [PRESERVATION] INV: INV1 / INV7** — `TgController` + `TgRelayService` (`stopWithTask="false"`, no stop in `onTaskRemoved`) manage TG lifecycle independently of DPI; starting/stopping TG never alters DPI state, and stopping DPI never alters TG state.

STEPS:
- [ ] **STEP-I04-1.1:** Write RED JVM tests (`TgConfigAndLinkTest`, `TgLogCensorTest`), implement `TgRelayConfig.kt` and `TgLogCensor.kt`, verify GREEN + JVM mutation kill.
- [ ] **STEP-I04-1.2:** Write RED JVM tests (`TgControllerTest`: independent state, stale callback rejection, manifest `stopWithTask="false"` + `specialUse` FGS + `tg` `<queries>` intent), implement `TgController.kt`, `TgRelayService.kt` (TCP listener scaffold + truthful READY/STOPPED/FAILED), update `AndroidManifest.xml` and `VpnModeService.kt` (also exclude `org.telegram.messenger.web`), and wire TG Start/Stop/Connect buttons into `MainActivity.kt` + `activity_main.xml`. Verify `:app:lintDebug :app:assembleDebug :app:testDebugUnitTest`.

### SLICE-I04-2: MTProto `obf2` Crypto, WS/CF/TCP Fallback & CF-H2 Media Multiplex

INTENT: Implement the real `tg-ws-proxy v1.12.0` data plane in pure Kotlin/JVM-testable modules and connect it to `TgRelayService`.
PRODUCTION PRODUCER: `MtprotoObf2.kt`, `TgDomainBalancer.kt`, `TgWsTransport.kt`, `TgH2MediaTransport.kt`, `TgRelaySession.kt`.
REAL CALLER / EDGE: Real MTProto client connections on `127.0.0.1:1443`; upstream WS/CF/H2 failures trigger deterministic fallback without hanging or leaking sockets.

CONTRACTS:
- **CT-I04-2.1 [FUNCTIONAL] INV: INV1** — `MtprotoObf2` parses the 64-byte obfuscated MTProto header (`init[0..63]`): derives `decryptKey = SHA-256(init[8..40] + secret)`, `decryptIv = init[40..56]`, `rev = init[8..56].reversedArray()`, `encryptKey = SHA-256(rev[0..32] + secret)`, `encryptIv = rev[32..48]`, decrypts `init` with `AES-256-CTR`, validates `proto_tag` at `decrypted[56..60]` (`0xeeeeeeee` / `0xdddddddd` / `0xefefefef`), extracts signed little-endian `dc_idx` at `decrypted[60..62]` (`< 0` = media DC, `> 0` = main DC), and returns paired stream ciphers. Invalid handshakes close cleanly without crashing the listener.
- **CT-I04-2.2 [FUNCTIONAL] INV: INV6** — Add `com.squareup.okhttp3:okhttp:4.12.0` to `app/build.gradle.kts`. Per-connection transport chain attempts WS → CF-proxy (with domain balancer + failure cooldown) → TCP fallback; for media DCs (`dc_idx < 0`) with H2 enabled, attempts CF-H2 multiplex and explicitly falls back to WS on H2 error/unsupported without stranding the transfer.
- **CT-I04-2.3 [FUNCTIONAL] INV: INV1** — End-to-end JVM loopback bridge test (`TgBridgeLoopbackTest`) connects a fake MTProto client to `127.0.0.1:<ephemeral>` through `TgRelaySession` to a local fake WS/TCP backend, verifying bidirectional byte-exact relay and clean teardown.

STEPS:
- [ ] **STEP-I04-2.1:** Write RED JVM tests (`MtprotoObf2Test` with known crypto/handshake vectors + malformed-frame negative tests), implement `MtprotoObf2.kt`, verify GREEN + JVM mutation kill.
- [ ] **STEP-I04-2.2:** Write RED JVM tests (`TgTransportFallbackTest`: WS→CF→TCP fallback, balancer cooldown, H2-media→WS fallback), implement `TgDomainBalancer.kt`, `TgWsTransport.kt`, `TgH2MediaTransport.kt`, verify GREEN + JVM mutation kill.
- [ ] **STEP-I04-2.3:** Write RED JVM test (`TgBridgeLoopbackTest`), wire `TgRelaySession.kt` into `TgRelayService.kt`, verify GREEN + `:app:lintDebug :app:assembleDebug :app:testDebugUnitTest`.

### SLICE-I04-3: Nothing Phone (3a) Real Telegram Proof & DPI Continuity (Q1 + INV6)

INTENT: Prove the core product value — Telegram messages + file upload/download running smoothly alongside active/restarting ByeDPI VPN — on Nothing Phone (3a) over both Wi-Fi and cellular.
REAL CALLER / EDGE: Official Telegram Android app (`org.telegram.messenger`) on Nothing Phone (3a) on Wi-Fi and cellular networks.

CONTRACTS:
- **CT-I04-3.1 [FUNCTIONAL] INV: INV1 / INV6** — On Nothing Phone (3a), separately on **Wi-Fi** and **cellular**:
  1. Tap Connect Telegram → confirm in official Telegram → status shows Connected (`127.0.0.1:1443`).
  2. Send/receive text messages and upload/download a real file (≥ 5 MB) while ByeZapret is backgrounded/swiped from Recents.
  3. While a file transfer is in progress, stop and restart ByeDPI Proxy/VPN — Telegram transfer completes without interruption.
  4. Verify logs contain zero unredacted secrets or sensitive domains (INV3).

STEPS:
- [x] **STEP-I04-3.1:** Install `app-debug.apk` via `run_usb_dogfood.ps1` on Nothing Phone (3a) and execute CT-I04-3.1 on Wi-Fi and cellular separately.
- [x] **STEP-I04-3.2:** Fix device/carrier-discovered issues (IPv4-first DNS, OkHttp `POST /api` H2 media transport, `0xdd`/`0xee` protocol tag swap — verified multi-MB downloads on Wi-Fi and cellular).

### SLICE-I04-4: Transport Hardening, Observability & Network-Change Resilience (Adversarial Audit Polishing)

INTENT: Close all confirmed P0/P1/high-ROI P2 transport defects from the cross-agent adversarial review (`notes/adversary-review-tg-transport-ideas-2026-12-01.md`) before closing I04, while preserving the proven `http://` fallback required on Wi-Fi networks blocking port 443 to Cloudflare.
PRODUCTION PRODUCER: `TgWsTransport.kt`, `TgH2MediaTransport.kt`, `TgUpstreamTransport.kt`, `TgDomainBalancer.kt`, `TgRelaySession.kt`, `TgRelayService.kt`, `TgStats.kt`.

CONTRACTS:
- **CT-I04-4.1 [FUNCTIONAL] INV: INV3 / INV6** — Every TG session (stream and H2) reports accurate `AtomicLong` byte counts, non-null error cause on failure, unified log format, and `TgStats` counters; all log/error emissions censor `effectiveDomains` (INV3).
- **CT-I04-4.2 [FUNCTIONAL] INV: INV6** — HTTP/H2 media uses a dedicated derived OkHttp client with bounded `readTimeout`/`callTimeout`, `followRedirects(false)` / `followSslRedirects(false)`, `tryAcquire(timeout)` (zero thread/socket leaks), `text/html` + 4-byte error validation (**preserving `http://` fallback**), bounded `CF_WS` fanout (≤ 5 attempts), client-EOF dial cancellation, and TCP-backoff.
- **CT-I04-4.3 [FUNCTIONAL] INV: INV6** — Route health is isolated by transport/DC (`H2_MEDIA` `(dc, domain)` 30s; `CF_WS` `(domain, tls)` 30s timeout-only; `markSuccess` never erases another transport's cooldown; per-domain TLS preference). Non-VPN `NetworkCallback` (`NET_CAPABILITY_VALIDATED`, `TRANSPORT_VPN` ignored) resets app-level caches on Wi-Fi↔cellular switches without interrupting active transfers during DPI VPN stop/start.

STEPS:
- [ ] **STEP-I04-4.1 (Observability & Censor Consistency):** Implement `TgStats`, outcome listener, stream `error` propagation (`P1.1`/`P2.12`), `AtomicLong` `down` counter (`P1.2`), unified session log line (`P1.3`/`P1.6`), `effectiveDomains` censoring (`P1.5`), and safe `EOF_MARKER` queue teardown (`P2.5`). Verify via JVM TDD.
- [ ] **STEP-I04-4.2 (HTTP/H2 Timeouts, Redirects & Response Validation):** Add derived HTTP/H2 client (`readTimeout`/`callTimeout`, `followRedirects(false)`), `tryAcquire(timeout)`, raised `maxRequestsPerHost`/`maxRequests`, `text/html` & 4-byte error validation (keeping `http://` fallback), and `429`/`5xx`/`3xx` status handling (`P0.1`, `P0.2`, `P0.5`, `P1.8`, `P2.6`, `P2.7`). Verify via JVM TDD.
- [ ] **STEP-I04-4.3 (Dial Budget, Client-EOF Cancel & Parity):** Add client-EOF cancellation during `connect()`, cap `CF_WS` fanout to ≤ 5 attempts, add TCP-backoff with deduplication, add second direct media host `kws{dc}`, and align DC IP table + DC 203 (`P0.3`, `P0.4`, `P0.6`, `P2.1`, `P2.3`). Verify via JVM TDD.
- [ ] **STEP-I04-4.4 (Isolated Route Health & Per-Domain TLS):** Split H2/WS cooldown stores, prevent `markSuccess` cross-erasure, add per-domain TLS preference and last-known-good DC stickiness (`P0.7`, `P0.8`, `P2.2`). Update CT-I04-2.2 tests (RED→GREEN).
- [ ] **STEP-I04-4.5 (Safe NetworkCallback, Optional Domain Check & I04 Closeout):** Add non-VPN `NetworkCallback` cache reset (`TRANSPORT_VPN` filtered, `VALIDATED` + debounce), optionally add cancellable "Check domains" action, re-verify CT-I04-3.1 on Nothing Phone (3a) (Wi-Fi + cellular + DPI restart), record final evidence in `ledger.md` and `e2e/parallel-contours.md`, mark I04 COMPLETE, and activate I05.
