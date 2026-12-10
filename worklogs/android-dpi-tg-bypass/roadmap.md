---
Plan-Format: AI-NATIVE-PLAN-V2
Roadmap-ID: RM-android-bypass
slug: android-dpi-tg-bypass
date: 2026-12-05
status: IN_PROGRESS
active-increment: RM-android-bypass-I05
---

# ByeZapret — Android DPI + Telegram bypass roadmap

## Goal

Deliver one Russian-language Android APK that runs two independently controlled contours:

- **DPI:** a no-root Android `VpnService` (plus explicitly selected SOCKS-only mode), with validated hostlists and strategies, manual selection, bounded evidence-based candidate search and rollback. The operational chain is ByeDPI SOCKS → pinned HEV → Android VPN slot; the VPN is a dependent component of this DPI contour, not a separate user contour. Explicit Stop Proxy shuts down VPN first, waits for completion, then stops ByeDPI; explicit Stop VPN leaves Proxy available. The future primary DPI toggle owns the full chain and must be idempotent. Engine is selected as ByeDPI at immutable commit `e2684772fbda45f2ff4fc220922a010370534216` (Q26). VPN mode uses the user-selected pinned HEV TUN-to-SOCKS adapter under Q28; its integration/build/readiness/data path remain acceptance gates.
- **Telegram:** a local MTProto-to-WebSocket relay compatible with the agreed tg-ws-proxy v1.12.0 runtime behavior, including CF/H2 media multiplex when supported and fallback to WS/TCP.

The required user outcome is reliable Telegram messages and real file upload/download while the app is backgrounded and DPI is active, plus manual playback verification in the official YouTube app. Lab scans must leave production and Telegram untouched; Telegram must also remain continuous through any explicitly authorized production switch and rollback. The first target is Nothing Phone (3a), tested on **both Wi-Fi and cellular**.

## Out of scope

- A remote VPN/proxy service, telemetry/account backend, iOS/desktop app, full WinDivert/winws port, ML strategy picker, root backend in V1, CIDR/IPSet host matching in V1, store distribution as a release gate, or an executable remote-config/scripting system.
- Automated YouTube playback as V1 oracle; TLS/site/manifest probes alone do not prove playback.

## Constraints and settled decisions

- Supported Android platform floor is API 29 (Android 10+) with no upper runtime-API limit; this supersedes the prior API 28 decision to match the HEV upstream floor. Keep `minSdk 29`. `compileSdk`/`targetSdk` = **35** (Android 15 — stable OSS/GitHub-APK baseline, superseding API 37 to eliminate emulator flakiness; recheck only if Play Store distribution is later added). Release ABI is `arm64-v8a`; `x86_64` is CI/emulator only. API 28/Android 9 devices are out of scope. App display name is ByeZapret; selected `applicationId` is `io.github.firstagentdev.byezapret` (Q12).
- Deferred compatibility cleanup for a later increment: replace deprecated `ConnectivityManager.allNetworks` usage only with an approach that still detects any active VPN network (not merely `activeNetwork`), and replace `Intent.getParcelableExtra(String)` with the API 33+ typed overload plus a compatible API 29–32 fallback. These warnings do not lower the API 29 support floor or justify weakening VPN-network detection.
- I05 owns V1 per-app routing controls using Android `VpnService.Builder`: an explicit include-apps mode or exclude-apps mode (not overlapping allow/disallow lists). Inclusion routes the **entire app** through TUN; exclusion makes that app bypass TUN. A browser included in VPN sends all its traffic through TUN. A selected `DomainSet` limits only which hostnames ByeDPI processes; browser traffic outside that set stays in TUN and is not a VPN bypass. Domain rules/import live on a separate screen; Telegram WS proxy remains a separate contour/card.
- The TG relay uses direct egress by default, independent of DPI. Route through DPI only after a reproducible direct-path failure and device proof of no loop and safe restart.
- With no working strategy, retain last-good; if none exists, keep DPI TUN neutral/no-desync, show **“bypass unconfirmed”**, and continue bounded search.
- Cellular search starts at editable ceilings of 1,000 requests + 512 MiB per round and 5,000 requests + 2 GiB/day. Measure a typical candidate batch and recalibrate. Honor provider concurrency, jitter, `Retry-After`, and 429/503 cooldowns.
- Q22's manual candidate/recovery targets remain configurable starting values of 20s + 20s, not measured guarantees. Isolated lab trials use their own bounded probe timeouts and do not consume production rollback time. If Q50 authorizes a production canary, 20s + 20s is only a provisional starting budget; measure switch and rollback on the target device before I05 release. A missed rollback target blocks further candidate switches but never aborts recovery. Telegram continuity is unconditional.
- All safe operational test/search parameters must be editable in V1 without APK rebuild. Validate/version settings; do not accept arbitrary executable remote configuration or native command strings.
- Strategy status is capability evidence plus required-profile gates. A dated user “works for me” marker may pin/select a strategy but is not automated `USABLE`. Thresholds are measurement-driven.
- GitHub HTTPS updates use version/hash/schema validation and atomic last-good rollback; no separate signature in V1. Repository/CI compromise is an accepted residual risk. I02 must publish a signed `ByeZapret-RC-I02` APK as a GitHub Release asset for installation/testing on Nothing Phone (3a); I05 owns the later final OSS/stable release. F-Droid/Play remain deferred.

## Completion criteria

Project completion requires all of the following, with evidence linked from the ledger and E2E record:

1. I02–I05 acceptance gates pass through their real production callers, with required negative/mutation and bypass-edge checks. I02 specifically requires the signed `ByeZapret-RC-I02` GitHub Release → install that exact artifact on Nothing Phone (3a) → pass all planned I02 device tests → close I02. Unit/local checks do not substitute for composition, device or host evidence.
2. On Nothing Phone (3a), official Telegram confirmation/handoff, message send/receive and real upload/download pass independently on Wi-Fi and cellular; isolated DPI lab scans leave production untouched, and any explicitly authorized production switch/rollback does not interrupt an active Telegram transfer.
3. Official YouTube-app playback is manually verified on the target device with both contours enabled; no TLS/site probe is reported as playback proof.
4. Settings, per-app include/exclude routing (including the whole-browser-through-TUN / DomainSet-only-ByeDPI boundary), lifecycle, update rollback, privacy, release ABI, permissions, and agreed deployment/E2E gates pass. No skip, runner/setup error, zero-test run, or unreviewed host result counts as PASS.
5. The release artifact, version/source provenance, test runs, target-device build/network details, verdict and named reviewer are recorded. Project remains incomplete until these gates pass.

## Increment sequence and status

| Increment-ID | Goal | Status | Dependency |
|---|---|---|---|
| [RM-android-bypass-I01](increments/increment-01-research-and-invariants.md) | Research provenance, invariant registry, decisions and planning baseline | COMPLETE — historical docs deliverable; see E1–E15 | — |
| [RM-android-bypass-I02](increments/increment-02-dpi-contour-foundation.md) | First runnable DPI vertical slice, validated config, TUN/Proxy lifecycle and last-good test/restore | IMPLEMENTED (device gate & refactor folded into I03) | I01 |
| [RM-android-bypass-I03](increments/increment-03-pipeline-and-architecture-refactor.md) | SDK 35 + Hybrid testing pipeline (R1), architecture refactor via JVM TDD (R2), Nothing Phone (3a) USB dogfooding & DPI closeout (R3) | COMPLETE (see E291–E292) | I02 |
| [RM-android-bypass-I04](increments/increment-04-tg-contour.md) | Local TG bridge (MTProto→WS/H2), upstream runtime parity and target-device message/media path | COMPLETE (see E307–E308; Nothing Phone (3a) Wi-Fi + LTE + parallel DPI/TG verified) | I02 + I03 |
| [RM-android-bypass-I05](increments/increment-05-auto-pick-and-autoswitch.md) | **Active:** Per-app TUN routing, capability-aware candidate lab/search, monitor and recovery | IN_PROGRESS (refine before coding; Q50–Q54 open; Q55 approach accepted) | I03 + I04 |
| [RM-android-bypass-I06](increments/increment-06-ux-automation-and-release.md) | V1 operational settings, lifecycle, data updates, diagnostics, release and E2E | OUTLINED; refine after I05 interfaces stabilize | I03 + I04 + I05 |

**Execution is strictly serial:** I01–I04 are COMPLETE. **I05 (Auto-pick & Autoswitch)** is the sole active increment.

## Active increment: I05

I05 owns the core per-app TUN selection/exclusion feature plus capability-aware candidate evaluation, bounded search, measured rollback and network-health monitoring on top of I03/I04. Candidate scans must use a separate ByeDPI laboratory process and loopback port (`127.0.0.1:1081`, distinct from production `127.0.0.1:1080`); they must not stop, reconfigure, or replace the production strategy. The recommendation to auto-mark lab-qualified candidates eligible and switch only after production degradation is recorded in Q50 and remains **open for user confirmation**; its single recovery switch would be a narrow amendment to Q3's no-live-switch boundary. Q51–Q53 cover per-app routing mode/default, special package exclusions and safe apply timing; Q54 covers the production-health signal; Q55's staged candidate-generation approach is accepted, with exact operation compatibility to be derived from the pinned ByeDPI source and profiles. I05 must close the relevant Q50–Q54 gates before dependent slices. Evidence is scoped to the tested target set, capabilities, engine/config revision, transport, observed network session and time; it is not a claim that a strategy works on every LTE cell or that YouTube playback was verified.

See [increment-05-auto-pick-and-autoswitch.md](increments/increment-05-auto-pick-and-autoswitch.md), [Q50](notes/open-questions.md), and `.github/skills/android-increment-workflow/SKILL.md`.

## Planning authority and records

- V2 working rules: `notes/agent-planning-v2.md`.
- Invariant registry: `notes/invariants-and-contracts.md`.
- Per-increment CTs and TEST-ID mappings are authoritative in each increment; test scenarios/run records live under `acceptance/` and `e2e/`.
- Decisions/questions: `notes/open-questions.md`; append-only decision/activity record: `ledger.md`.
- Research informs, but does not override, recorded product decisions or device evidence.

## Deferred Items (post-I04 backlog)

This backlog combines deferred ideas from the I04 transport adversarial review (`notes/adversary-review-tg-transport-ideas-2026-12-01.md`) with separately scoped future product capabilities. Items below are intentionally outside current V1/I05 scope; explicitly rejected ideas such as `check_hostname=False` SNI fronting and 24/7 desktop-style WS pools are omitted:

| Item | Target | Estimated ROI | Rationale / Entry Condition |
|---|---|---|---|
| **H2 Replay Engine + framer parity (`P2.10`, `P2.8` quick-bit, `P2.9` 24-byte minimum length)** | I05+ | **High** (unstable cellular / packet loss) | Ports upstream `cf_h2.py` `_recover()` / `REPLAY_*` to resend stalled unframed MTProto requests without dropping the channel. Large diff; revisit after I04 timeouts, validation, and `TgStats` prove residual stall rate on device. **`Q39` depends on this row:** without the replay engine a mid-transfer `H2_MEDIA` failure cannot be recovered inside the live session, so `SLICE-I04-4` implements per-session recovery only (no throwaway `CF_WS` probe). |
| **Manual CF-Domain List Refresh (GitHub feed)** | I06 | **Medium–High** (long-term survival without APK rebuilds) | Manual button only (never background hourly polling — avoids IP/battery/rate-limit exposure). Requires resolving supply-chain & INV2/INV4 guardrails in `open-questions.md`. |
| **Lazy Single-DC Warmup (1 domain × target DC)** | I05+ | **Low–Medium** | Only after `NET_CAPABILITY_VALIDATED`, with per-call timeout and without mutating TLS preference. Revisit only if `TgStats` shows unacceptable first-media latency after I04 hardening. |
| **Domain-masking granularity (`P1.4`)** | I05+ | **Medium** | `TgLogCensor` masks configured domains all-or-nothing, so diagnostics lose the DC/sub-domain shape needed to debug routing. The INV3 leak itself is closed inside I04 by `P1.5` (STEP-I04-4.1d), so this is a debuggability upgrade, not a safety fix. Entry condition: revise CT-I04-1.2 explicitly and land a RED test first. |
| **H2 reply-queue overflow policy (`P2.4`)** | I05+ | **Medium** | Today a full `MAX_QUEUE_REPLIES=64` queue kills the channel (`TgH2MediaTransport.kt:101-104`), which can abort a large download. STEP-I04-4.1g makes it observable (`h2_reply_queue_overflows`) without changing behaviour; pick drop-oldest vs upstream-style lane switch (`cf_h2.py` `_ReplyBufferFull`) only after device counters show the real rate. |
| **WS keep-alive and dead-peer detection (`P2.11`, `P2.12`)** | I04 close-out | **Medium–High** | `pingInterval(25s)` was **removed** by `fb5a5df` for upstream parity (`proxy/raw_websocket.py` never sends an unsolicited `OP_PING`), which also retires the 24/7 radio cost. The removal is accepted; the causal claim behind it (Telegram kws cutting the flow *because of* our PING at +25 s) is unproven — the device log had no session start time and no exception class. The price is real and was quantified before the change: WS streams read with `soTimeout=0`, so a silently dropped socket used to be caught by a missing pong within ~2 intervals (~50 s, `RealWebSocket.kt:551-573`); now it is caught only when Telegram closes its side, and the session is then likely reported as `CLIENT_EOF` instead of `UPSTREAM_ERROR`. Diagnostics landed with the review (`describeWsFailure()` names the exception class; the session log line carries `dur=<ms>`). Decide the replacement mechanism — stall watchdog, pings for `CF_WS` only, or nothing — via **`Q43`**. |
| **Cancellable "Check domains" UI action (idea №7 button)** | I05 | **Medium** | Depends on the `P1.8` status semantics landed by STEP-I04-4.2 (429 vs unreachable must be distinguishable) and on the `P0.8` store split, since a probe must never cool the base domain shared by all DCs. Removed from SLICE-I04-4 because an "optional" item inside a closeout step has no binary DoD. |
| **Typed external data config (CF domains & DC IP overrides)** | I06 | **Medium** | Externalize volatile routing data (built-in CF-domain list, DC IP overrides) into a versioned, validated JSON config (INV4) while keeping protocol invariants and internal safety limits as compile-time constants in `companion object`. |
| **Background connection prober / warm pool (second half of the transport backoff idea)** | I05+ | **Medium–High** (unstable cellular / handover) | **Deferred idea — explicitly NOT to be implemented in I04.** The first half (connect-failure cooldown / reason-aware backoff with periodic re-probe) only makes stalls *rarer*: when a route is in cooldown the next session still pays the full connect budget on the critical path, which is what produces the observed 5–13 s `setupMs` tails. The second half is the piece that removes the cost: a bounded background prober keeps at least one **ready** upstream connection per active DC (or warms the cooldown state ahead of time), so a session takes an already-established connection instead of dialling. Upstream v1.12.0 does exactly this for its WS pool (`pool.py` `_schedule_refill` → `asyncio.create_task`, `REFILL_BACKOFF_INITIAL = 1.0` → `REFILL_BACKOFF_MAX = 3600.0`), which is why its backoff is cheap. Entry conditions, all required before any code: (1) stage timing (`elapsedMs` + TCP/TLS/upgrade stage) and `attempts` are in the session log and prove the stall really sits in connect/handshake rather than in media flow; (2) cooldown/backoff is in place and device counters show the cooldown still costs user-visible latency; (3) an explicit radio/battery budget and a strict pool bound are agreed (a 24/7 pool was already rejected in the 2026-12-01 review — this row is a *bounded, per-active-DC* prober, not a desktop-style pool); (4) INV3 holds for any probe log line, and probes must never mutate the global scheme preference or cool the base domain shared by all DCs. Revisit in I05 after the category-2 measurements. |
| **DomainSet-to-IP TUN route mapping (hostlist → IPv4/IPv6 prefixes)** | Post-V1 research | **Unconfirmed** | Deferred. Android TUN routes are IP-prefix based, not hostname based; DNS/CDN sharing, changing answers, TTLs and IPv4/IPv6 make this an imperfect approximation, not a domain-precise route. Revisit only if per-app routing plus ByeDPI's domain-scoped processing shows a repeatable gap and a device experiment can bound collateral routing. |
| **Full service-domain discovery (input root domain, e.g. `arena.ai` → domains/subdomains JSON)** | Post-V1 research | **Unconfirmed** | Deferred; ROI is not established. Would require separate scanning infrastructure and a validated, reviewable JSON result; discovery cannot promise an exhaustive or permanently correct domain set. No scan backend or automatic domain crawl is in V1. |
| **ByeDPI C-patch: `-J` / `--jitter <0..255>` (per-connection split jitter)** | I06 | **High** (anti-signature DPI resilience) | Source: [`romanvht/ByeByeDPI#45`](https://github.com/romanvht/ByeByeDPI/pull/45) commit `65b2102` (~30 lines in `desync.c`). Deterministic per-connection/per-request split-offset jitter `[-J..+J]` bytes; cannot be done from Kotlin. Our repo already has `byedpi 17.3+`, so port cleanly in I06 + add `-J` to `ByedpiCliImporter` (`INV4` cap `0..255`). |
| **ByeDPI C-patch: `-Q msize=n:m` + `randomize_fake_tail()`** | I06 | **Medium–High** (fake-packet entropy) | Source: [`romanvht/ByeByeDPI#45`](https://github.com/romanvht/ByeByeDPI/pull/45) commit `240a9bf`. Enhances our existing `-f` / `-Q` fake-packet feature (random fake size range `n:m`, TLS padding/tail randomization, stronger `change_tls_sni` truncation). **Must fix upstream bug on port:** add explicit `has_fake_tls_size_max` flag so single negative `msize=-100` does not accidentally randomize `[-100..0]`. |
| **DNS / Private DNS (DoT) settings & diagnostics** | I06 | **High** (eliminates false DPI failures from ISP DNS hijacking) | Source: `byebyedpi.xyz/docs/dns/`. Replace hardcoded `HevVpnConfig.IPV4_DNS` (`VpnModeService.kt:256`) with configurable system-DNS vs custom IPv4 DNS option, plus in-app Private DNS (DoT) guidance and DNS troubleshooting checklist. |
