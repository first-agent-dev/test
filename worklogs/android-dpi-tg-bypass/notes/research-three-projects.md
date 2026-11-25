# Research: three upstream projects — feature inventory for Android DPI+TG app

> **Grounding (readback).** Planner understood: one Android APK combining
> (a) ByeDPI-based DPI bypass with hostlist-driven strategies and auto-pick,
> (b) tg-ws-proxy MTProto→WebSocket bridge for Telegram, (c) zapret-discord-youtube
> hostlist/strategy/test methodology. Deliberately excluded in I01: code, UI mockups,
> final strategy bank, live DPI testing. This doc is Record (evidence), not normative.
> Normative invariants live in `invariants-and-contracts.md`.
>
> **Provenance.** Cloned shallow 2026-11-25:
> `romanvht/ByeByeDPI@ee87264` (master), `Flowseal/tg-ws-proxy@3fc8b9e` (main),
> `Flowseal/zapret-discord-youtube@cf018db` (main),
> `first-agent-dev/First-Agent-dev@arena/a8316e90-first-agent-dev` (skill + topology).
> All `file:symbol` below verified by read/grep in those clones. Submodules
> (`hufrea/byedpi`, `heiher/hev-socks5-tunnel`) were empty in shallow clone —
> ByeDPI flags inferred from `ByeDpiProxyPreferences.kt` + `proxytest_strategies.list`
> + `UISettings.kt`, flagged as LOOKUP where needed.

---

## 0. TL;DR — what we build and why two contours

> Follow-up requested after I01: Android forks, issues/PRs, architecture comparison,
> and the updated recommendation are in [`research-android-forks-and-community.md`](research-android-forks-and-community.md).
> It finds a strong reference pattern for concurrent local TG proxy + DPI VPN, and
> adds real-device/cellular/media acceptance criteria. This does not replace the
> three-upstream feature inventory below.

| Contour | Engine | Interception | Default scope | Upstream source |
|---------|--------|--------------|---------------|-----------------|
| **DPI** | ByeDPI native (SOCKS5 `127.0.0.1:1080`) + hev-socks5-tunnel (TUN→SOCKS) | `VpnService` TUN (system-wide or per-app) or pure Proxy mode | Hostlist-driven: YouTube/Discord/GoogleVideo + user lists (zapret-style) | ByeByeDPI + zapret lists/strategies/tests |
| **TG** | MTProto→WS bridge (Kotlin/native port of tg-ws-proxy) listening `127.0.0.1:1443` | Explicit MTProto proxy in Telegram (`tg://proxy` one-tap) — variant A; transparent TUN variant B deferred | Telegram DCs 1–5, 203 (+ test DCs) | tg-ws-proxy |

**Why not one contour?** DPI-desync (ByeDPI) and MTProto-WS-bridge solve different
DPI behaviours: ByeDPI mangles TLS/HTTP/UDP ClientHello to evade SNI-based DPI;
TG bridge re-encapsulates MTProto obfuscated stream into WebSocket to
`kws{dc}.web.telegram.org` (or CF) because Telegram DC IPs/ports are blocked
differently and MTProto handshake itself is fingerprinted. Zapret README itself
says: "Не работает Telegram — используйте tg-ws-proxy". So the two engines are
complementary, not redundant. They share: TUN lifecycle, hostlist/probe
infrastructure, settings/history/diagnostics UX, auto-pick philosophy.

**Why not port zapret/winws?** winws needs WinDivert (Windows kernel driver) +
raw packet interception. Android has no WinDivert, no root by default, and
`VpnService` TUN is the only user-space interception point. Zapret's portable
assets are: (1) hostlist/ipset/exclude methodology, (2) strategy bank
(`general*.bat` → winws flags), (3) test harness (`test zapret.ps1` + `targets.txt`
+ DPI checkers). All three translate to ByeDPI flags + Android probe engine.
See §3 mapping table.

---

## 1. ByeByeDPI (`romanvht/ByeByeDPI`) — Android host app for ByeDPI

**What it is.** Android app that locally runs ByeDPI (hufrea/byedpi, C) and
redirects all traffic through it via `VpnService` TUN → hev-socks5-tunnel →
SOCKS5 → ByeDPI desync. Explicitly NOT a VPN (no remote server, no encryption,
no IP hiding). Kotlin, minSdk 21, targetSdk 34, compileSdk 36, AGP 8.11, Kotlin 2.2.

### 1.1 Architecture (verified)

```
App (UI process)
  └─ NativeEngine (Messenger client, :native process)
       └─ ByeDpiVpnService / ByeDpiProxyService (:native, foreground)
            └─ NativeSession (Messenger server)
                 ├─ ByeDpiProxy (JNI: jniStartProxy/join) — ByeDPI C lib
                 └─ TProxyService (JNI) — hev-socks5-tunnel (TUN fd → SOCKS)
```

Key files:
- `core/ByeDpiProxy.kt` — `System.loadLibrary("byedpi")`, `startProxy(args)`.
- `cpp/CMakeLists.txt` — `add_library(byedpi SHARED byedpi/*.c byedpi-jni.c hev-jni.c)`,
  `-std=c99 -O2`, `-Wl,--wrap=daemon`, max-page-size 16384.
- `services/ByeDpiVpnService.kt:createTunnel()` — TUN `10.10.10.10/32`, route `0.0.0.0/0`,
  optional IPv6 `fd00::1/128`, DNS, per-app blacklist/whitelist/disable.
- `services/NativeSession.kt` — startup probe: SOCKS5 greeting `05 01 00` → expect
  `05 00` on `127.0.0.1:1080` (250ms probe, 10s start timeout), then TUN config
  YAML (`mtu: 8500`, `socks5: address/port/udp`), threads `ByeDPI`/`HEV`.
- `services/NativeEngine.kt:configuration()` — builds `Configuration(args,host,port,dns,ipv6,appListType,apps)`
  from SharedPreferences; DNS empty if Private DNS configured.
- `services/TestService.kt` — foreground=false engine for proxytest (bind-only, no TUN).
- `AndroidManifest.xml` — `:native` process for VPN/Proxy services, `BIND_VPN_SERVICE`,
  `SUPPORTS_ALWAYS_ON=true`, QuickTile, BootReceiver, foreground types
  `systemExempted` (VPN) / `dataSync` (Proxy/Test).

### 1.2 Feature inventory (F-BD#)

| ID | Feature | Source | Take / Adapt / Reject |
|----|---------|--------|----------------------|
| F-BD1 | **Two modes: VPN (TUN) and Proxy (SOCKS-only)** | `data/Mode`, `ByeDpiVpnService`, `ByeDpiProxyService` | **Take** — core of DPI contour. Proxy mode needed for probe engine + per-app SOCKS clients. |
| F-BD2 | **Native engine control in `:native` process** + Messenger protocol (HELLO/START/STOP, PID/state) | `services/EngineProtocol.kt`, `NativeSession.kt`, `NativeEngine.kt` | **Take** — isolates native crash from UI. Do not infer a second concurrent engine: inspected `NativeSession` singleton guard and shared `:native` process mean second-engine isolation needs a separate feasibility spike and device proof. |
| F-BD3 | **CMD editor + UI editor dual config** | `core/ByeDpiProxyPreferences.kt` (`ByeDpiProxyCmdPreferences` vs `ByeDpiProxyUIPreferences`), `fragments/ByeDpiCMDSettingsFragment`, `ByeDpiUISettingsFragment` | **Take** — CMD = power users + strategy bank; UI = safe defaults. `{list:Name}` substitution from DomainLists. |
| F-BD4 | **DomainLists (hostlists) with built-in sync** | `data/DomainList.kt`, `utility/DomainListUtils.kt`, `assets/proxytest_*.sites` | **Take + extend** — built-ins: youtube, googlevideo, discord, telegram, social, cloudflare, general, türkiye. Add zapret lists (list-general, list-google, list-exclude) + user lists. `isBuiltIn/isModified/isDeleted` merge logic is good. |
| F-BD5 | **ProxyTest: strategy×site matrix probe** | `services/TestService.kt`, `utility/SiteCheckUtils.kt`, `assets/proxytest_strategies.list`, `data/TestSettings.kt`, `data/TestResult.kt` | **Adapt only** — reusable matrix UX/transport concepts, but current oracle accepts any HTTP status, treats unknown/non-positive content length as success without proving body completion, and suppresses body-read `IOException`. Build an independent status/body/error classifier with fake-server tests; don't promote from current scalar result. |
| F-BD6 | **Command history (pinned, named, max 40)** | `data/Command.kt`, `utility/HistoryUtils.kt`, `utility/ShortcutUtils.kt` | **Take** — strategy history + home-screen shortcuts. |
| F-BD7 | **Per-app split tunneling** | `ByeDpiVpnService.createTunnel()` blacklist/whitelist | **Take** — needed for TG/DPI contour separation (e.g. Telegram excluded from DPI TUN when TG contour active, or vice versa). |
| F-BD8 | **Autostart / auto-connect / BootReceiver** | `receiver/BootReceiver.kt`, prefs `autostart`/`auto_connect` | **Take** — with Android 12+ `wasForceStopped` nuance noted in code. |
| F-BD9 | **QuickTile toggle** | `services/QuickTileService.kt` | **Take** — extend to two tiles or one tile + contour switcher (Q5). |
| F-BD10 | **Import/export settings (JSON)** | `data/AppSettings.kt`, `activities/FileActivity.kt`, `utility/ConfigurationUtils.kt` | **Take** — export must include both contours + hostlists + history. |
| F-BD11 | **Private DNS awareness** | `data/PrivateDnsState.kt`, `utility/PrivateDnsUtils.kt` | **Take** — if Private DNS set, don't inject `1.1.1.1` into TUN. Zapret also requires Secure DNS — same concern. |
| F-BD12 | **UISettings desync knobs** | `data/UISettings.kt` → args `-i -p -c -b -K -H -An -g -N -s/-d/-o/-q/-f -t -n -O -e -M -r -F -Y -Ku -a` | **Take** — safe subset for UI editor; full flag set via CMD. |
| F-BD13 | **Diagnostics / logging** | `utility/DiagnosticUtils.kt`, `NotificationUtils.kt` | **Adapt** — add domain censor (from tg-ws-proxy `DomainCensorFilter`) + contour health to notification. |
| F-BD14 | **Android TV / Leanback** | Manifest `leanback`, `res/layout-land` | **Take** if free; non-goal for I02, note as P# TV. |
| F-BD15 | **i18n (ru/en/tr/kk/vi)** | `res/values-*` | **Take** Russian-only V1 by user decision; keep resource structure localizable so English/other locales can be added later without code changes (Q14). |

### 1.3 ByeDPI flags observed (from UISettings + strategies.list)

Desync methods: `-s` split, `-d` disorder, `-o` OOB, `-q` disoob, `-f` fake.
Modifiers: `-At,r,s,c` (fake TLS mod), `-Mh` (HTTP mod), `-Qr` (QUIC?), `-r` TLS-record split,
`-n {sni}` fake SNI, `-t` fake TTL, `-O` fake offset, `-S`, `-e` OOB char, `-m`,
`-F` TCP Fast Open, `-Y` drop SACK, `-a` UDP fake count, `-Ku` UDP desync,
`-H` hosts + `-An` (auto-TTL?), `-K` protocols (t/h/u), `-g` default TTL, `-N` no-domain.
Strategies list (~60 lines) mixes these; SNI placeholder `{sni}` default `google.com`
(`TestService.loadSettings()`).

> LOOKUP: full ByeDPI flag semantics need `hufrea/byedpi` README (submodule empty).
> I02 must vendor submodule and pin version; do not guess flags in code.

### 1.4 What ByeByeDPI does NOT have (gaps → our G#)

- No Telegram MTProto bridge (only `proxytest_telegram.sites` for DPI-desync testing).
- No auto-switch on live failure (only manual proxytest + manual strategy pick).
- No health monitor / hysteresis / cooldown.
- No zapret-style ipset (IP/CIDR) filtering — only domain lists + per-app.
- No FakeTLS/ee-secret, no CF fallback, no WS pool (TG-specific).

---

## 2. tg-ws-proxy (`Flowseal/tg-ws-proxy`) — MTProto→WS bridge for Telegram Desktop

**What it is.** Local MTProto proxy (`127.0.0.1:1443`) for Telegram Desktop.
Telegram connects as MTProto proxy; bridge extracts DC ID from obfuscated handshake,
re-encapsulates MTProto stream into WebSocket(s) to Telegram DC via
`kws{dc}.web.telegram.org/apiws` (TLS), with CF-proxy / CF-worker / direct-TCP
fallback chain. Python asyncio, MIT, tray apps for Win/macOS/Linux + Docker headless.

### 2.1 Architecture (verified)

```
Telegram Desktop ──MTProto (obf2, secret)──▶ 127.0.0.1:1443 (asyncio server)
  _try_handshake: SHA256(prekey+secret) AES-CTR → proto_tag + dc_idx (signed: <0 = media)
  _build_crypto_ctx: client dec/enc + relay enc/dec (re-encrypt)
  do_fallback chain:
    1. cf_worker (user Worker domains, pooled WS)
    2. cf (kws{dc}.{cfproxy-domain}, balancer, TLS/no-TLS adaptive) [+ H2 media multiplex]
    3. tcp direct to DC IP:443 (with backoff)
  Primary WS path: ws_pool per (dc, is_media, is_test_dc), pool_size=4, max-age 120s
```

Key files:
- `proxy/tg_ws_proxy.py:_try_handshake`, `_generate_relay_init`, `_read_client_init`,
  `_build_crypto_ctx`, `_handle_client`, `main()` (argparse), `tg://proxy` link gen
  (`dd{secret}` / `ee{secret}{domain_hex}`).
- `proxy/bridge.py:MsgSplitter` (abridged/intermediate packet framing per WS frame),
  `do_fallback`, `bridge_ws_reencrypt`, TCP backoff (30s→3600s exp).
- `proxy/config.py:ProxyConfig` (port/host/secret/dc_redirects/buffer/pool/cfproxy/
  fake_tls/proxy_protocol/force_test_dc), `parse_dc_ip_list`, CF domain pool
  (encoded defaults + GitHub refresh hourly, min 3 valid), `coerce_domain_list`.
- `proxy/balancer.py` — per-DC CF domain stickiness + shuffle.
- `proxy/pool.py:_WsPool` — idle deque per DC, refill with exp backoff, rotation.
- `proxy/cf_websocket.py:connect_cf_domains` — TLS-first adaptive, per-host cooldown 30s,
  timeout ladder 3/3/5/5/10s.
- `proxy/cf_h2.py`, `proxy/h2_transport.py` — HTTP/2 multiplex for media via CF.
- `proxy/fake_tls.py` — ee-secret FakeTLS: HMAC ClientHello verify, ServerHello forge,
  masking-domain proxy, replay cache, AppData profiling.
- `proxy/raw_websocket.py`, `proxy/event_loop.py` — raw WS framing, socket opts, guards.
- `proxy/stats.py` — counters (ws/h2/tcp_fb/cf/front/bad/masked, pool hits, bytes).
- `proxy/utils.py` — `DC_DEFAULT_IPS`, `DC_TEST_IPS`, `ws_domains()`, `DomainCensorFilter`,
  pinned GitHub IP handler.
- `utils/default_config.py`, `ui/settings.py:validate_settings`, `utils/tray_common.py` —
  tray config JSON, secret regen, `tg://proxy` link.
- `tests/` — bridge, fake_tls, pool, cf_h2, h2_routing, tcp_fallback, config, i18n, etc.

### 2.2 Feature inventory (F-TG#)

| ID | Feature | Source | Take / Adapt / Reject |
|----|---------|--------|----------------------|
| F-TG1 | **MTProto obf2 handshake parse + DC/media extraction** | `tg_ws_proxy.py:_try_handshake` | **Take (port)** — core. Must be reimplemented in Kotlin/native (no Python on Android). AES-CTR + SHA256 only — feasible in Kotlin (Conscrypt) or C. |
| F-TG2 | **Re-encryption bridge (client↔relay crypto contexts)** | `_build_crypto_ctx`, `bridge_ws_reencrypt` | **Take (port)** — the actual data plane. |
| F-TG3 | **WS primary to `kws{dc}.web.telegram.org/apiws`** | `utils.py:ws_domains`, `pool.py` | **Take** — primary route. Note: `kws{dc}.web.telegram.org` SNI itself may be DPI-blocked → needs DPI contour or CF fallback. Interaction between contours! |
| F-TG4 | **Fallback chain: CF-worker → CF → TCP-direct** | `bridge.py:do_fallback` | **Take** — order + per-method stats. CF-worker first if configured. |
| F-TG5 | **CF-proxy domain pool + balancer + hourly GitHub refresh** | `config.py:refresh_cfproxy_domains`, `balancer.py` | **Adapt** — pool/refresh yes; encoded-domain obfuscation (`_dd`) — decide: keep (DPI evasion) or plain list (maintainability). Q6. |
| F-TG6 | **WS pool per DC + refill/backoff/rotation** | `pool.py` | **Take** — pool_size configurable (default 4). |
| F-TG7 | **H2 multiplex for media via CF** | `cf_h2.py`, `h2_transport.py` | **Adapt / include in I03 parity** — latest v1.12.0 enables it by default under CF+TLS; Android needs an equivalent native transport, config toggle and safe WS fallback (Q7). |
| F-TG8 | **FakeTLS (ee-secret) masking** | `fake_tls.py`, `--fake-tls-domain` | **Take as option** — enables `ee` links, masks proxy as TLS site. Replay protection + AppData profiling are subtle; port carefully + tests. |
| F-TG9 | **`tg://proxy` link generation (dd/ee)** | `tg_ws_proxy.py:450`, `tray_common.py:475` | **Take** — Android: `Intent(ACTION_VIEW, tg://proxy?server=127.0.0.1&port=1443&secret=dd…)` + copy-to-clipboard + QR? (Q8). |
| F-TG10 | **Secret lifecycle (random 16B hex, regen, validate 32 hex)** | `config.py`, `ui/settings.py` | **Take** — secret stored in app-private prefs, never logged. |
| F-TG11 | **DC IP redirects (`--dc-ip 2:IP`)** | `config.py:parse_dc_ip_list` | **Take** — default `2/4 → 149.154.167.220` (media fix). User-editable. |
| F-TG12 | **Stats + verbose logging + domain censor** | `stats.py`, `utils.py:DomainCensorFilter` | **Take** — censor is security requirement (INV3). Stats feed health monitor. |
| F-TG13 | **PROXY protocol v1, test-DC force, no-secure (port 80)** | `tg_ws_proxy.py` flags | **Adapt** — PROXY protocol likely non-goal on Android (no nginx). Test-DC keep for dev. No-secure keep for CF fallback parity. |
| F-TG14 | **Tray UX, autostart, update check, Docker** | `windows.py/macos.py/linux.py`, `Dockerfile` | **Reject tray/Docker** on Android; **take** autostart/update-check concepts (adapted). |
| F-TG15 | **Test suite (bridge/fake_tls/pool/h2/tcp)** | `tests/` | **Take as oracle** — port test vectors (handshake, splitter, fake_tls HMAC) to Kotlin unit tests. |

### 2.3 Android portability verdict

Python/asyncio cannot ship on Android. Options:
- **(a) Kotlin reimplementation** (Coroutines + `java.net`/`OkHttp` WS or raw sockets + Conscrypt AES):
  most maintainable, no NDK for TG bridge, testable on JVM. WS framing must be raw
  (like `raw_websocket.py`) to avoid extra deps. **Recommended for I03.**
- **(b) C/native port** (like ByeDPI): faster, harder to maintain, needs NDK + CMake.
- **(c) Embedded Python (Chaquopy/termux-python)**: rejected — size, battery, Play policy.

**Critical unknown (Q1):** Can Telegram Android connect to `127.0.0.1:1443` MTProto proxy
in another app? Desktop yes. Android sandbox: localhost TCP across UIDs — generally
allowed if server binds `127.0.0.1` and client has INTERNET, but OEM/firewall variance
exists. Must be proven on real devices in I03 spike before committing to variant A.
Fallback if A fails: variant B (TUN-transparent MTProto interception) or SOCKS5 mode
(Telegram Android supports SOCKS5 proxy — bridge would need SOCKS→WS, larger change).

---

## 3. zapret-discord-youtube (`Flowseal/zapret-discord-youtube`) — Windows zapret bundle

**What it is.** Windows bundle of `bol-van/zapret` (winws + WinDivert) with
~25 `general*.bat` strategies, hostlists/ipsets, `service.bat` manager, and
`test zapret.ps1` harness. Targets Discord/YouTube/GoogleVideo DPI. MIT (bundle).

### 3.1 Architecture (verified)

```
App ──▶ WinDivert (kernel) ──▶ winws.exe (nfqws desync)
  --wf-tcp/udp (packet filters) + --filter-tcp/udp/l7 (flow filters)
  + --hostlist/--hostlist-exclude/--ipset/--ipset-exclude (targeting)
  + --dpi-desync=* (fake/multisplit/multidisorder/fakedsplit/hostfakesplit)
  + --dpi-desync-fake-* (TLS/QUIC/Discord/STUN/unknown payloads from bin/*.bin)
  + --dpi-desync-fooling/--dpi-desync-fake-tls-mod/--dpi-desync-cutoff/--ip-id
```

Key files:
- `general.bat` (base: multisplit), `general (ALT).bat` (fake,fakedsplit),
  `general (SIMPLE FAKE).bat` (fake), `general (FAKE TLS AUTO).bat` (fake,multidisorder + rnd/dupsid/sni mod),
  `general (EXP).bat`, ALT2–ALT13, etc. — each is a full winws argv.
- `lists/list-general.txt` (59: DNS-over-HTTPS + Cloudflare/ECH domains),
  `list-google.txt` (22: YouTube/GoogleVideo), `list-exclude.txt` (129: Steam/Twitch/etc.),
  `ipset-all.txt` (placeholder `203.0.113.113/32` = none; real list fetched),
  `ipset-exclude.txt` (private/multicast ranges).
- `bin/*.bin` — fake payloads: `tls_clienthello_*.bin`, `quic_initial_*.bin`,
  `stun*.bin`, `ACTIVE_DISCORD_UDP.bin`, `ACTIVE_GAME_UDP.bin`.
- `service.bat` — Install/Remove/Status, Game Filter, IPSet Filter (none/loaded/any),
  Auto-Update, Replace fakes, Update IPSet/Hosts, Diagnostics, Run Tests.
- `utils/test zapret.ps1` — Standard tests (curl/ping vs `targets.txt`) + DPI checkers
  (hyperion-cs suite, TCP 16–20 freeze detection, HTTP/TLS1.2/TLS1.3, parallel runspaces).
- `utils/targets.txt` — Discord (4), YouTube (4), Google (2), Cloudflare (2), DNS ping (4).

### 3.2 Feature inventory (F-ZP#)

| ID | Feature | Source | Take / Adapt / Reject |
|----|---------|--------|----------------------|
| F-ZP1 | **Hostlist targeting (include/exclude, user overrides)** | `lists/*.txt`, `--hostlist*` flags | **Take** — direct analogue of ByeByeDPI DomainLists + zapret exclude lists. Merge: built-in + user + exclude. |
| F-ZP2 | **IPSet targeting (CIDR include/exclude)** | `lists/ipset-*.txt`, `--ipset*` | **Adapt** — ByeDPI has no ipset. Options: (i) TUN route-level? (ii) ByeDPI `-H` is domain-only. I02: domain-only + document ipset as non-goal, or implement IP-filter in hev-tunnel config. Q9. |
| F-ZP3 | **Strategy bank (25+ winws argv)** | `general*.bat` | **Adapt (translate)** — each winws desync → closest ByeDPI flag set. Not 1:1 (see mapping). Bank becomes `strategies/*.txt` data files. |
| F-ZP4 | **Fake payloads (`bin/*.bin`)** | `bin/` | **Adapt** — ByeDPI fake is generated (`-f` + `-n` SNI + `-t` TTL), not file-based. Payload files non-goal; SNI/TTL knobs take their role. |
| F-ZP5 | **Game Filter / IPSet Filter toggles** | `service.bat` | **Take concept** — per-app + "only listed hosts" vs "all hosts" mode. Game UDP ports (19294–19344, 50000–50100) → ByeDPI UDP desync scope. |
| F-ZP6 | **Test harness (Standard + DPI checkers)** | `utils/test zapret.ps1`, `targets.txt` | **Adapt** — `targets.txt` supplies candidate probe sites; DPI 16–20 checker illustrates freeze detection, but ByeByeDPI `SiteCheckUtils` has false-success cases (any HTTP status, unknown length, swallowed body-read errors). Rebuild status/body/error classification and fake-server tests rather than treating the current length check as a complete oracle. |
| F-ZP7 | **Service manager (install/remove/status/diagnostics)** | `service.bat` | **Adapt** — Android equivalents: foreground service lifecycle, diagnostics screen, "check status" (engine running? TUN up? probe pass?). |
| F-ZP8 | **Update mechanisms (IPSet, hosts, fakes, version)** | `service.bat` | **Take** — remote list/strategy update (signed? Q10) without APK rebuild. |
| F-ZP9 | **Secure DNS prerequisite** | README §Использование | **Take** — in-app guidance + Private DNS detection (F-BD11). Without DoH, SNI desync alone may fail. |
| F-ZP10 | **WinDivert / winws binary itself** | `bin/winws.exe`, `WinDivert*.sys` | **Reject** — not portable to Android (see §0). |

### 3.3 winws → ByeDPI translation sketch (LOOKUP, needs I02 validation)

| winws (zapret) | ByeDPI closest | Notes |
|----------------|----------------|-------|
| `--dpi-desync=fake` + `--dpi-desync-fake-tls=*.bin` | `-f<ttl> -n<sni> -At,r,s,c` | ByeDPI fake TTL/SNI vs file payload. |
| `--dpi-desync=multisplit` + `--dpi-desync-split-pos=1` + `--dpi-desync-split-seqovl-pattern` | `-s1` (+ `-r` TLS-record split) | seqovl pattern has no ByeDPI equivalent — drop. |
| `--dpi-desync=multidisorder` + `--dpi-desync-split-pos=1,midsld` | `-d1` | midsld ≈ disorder at SNI. |
| `--dpi-desync=fake,fakedsplit` + `--dpi-desync-fooling=ts` | `-f` + `-d` combo in one argv (ByeDPI allows multiple desync flags) | Fooling `ts` ≈ TTL manipulation. |
| `--dpi-desync=hostfakesplit` + `--dpi-desync-hostfakesplit-mod=host=www.google.com` | `-f` with `-n www.google.com` | Hostfake ≈ fake with SNI override. |
| `--dpi-desync-fake-quic=quic_initial_*.bin` (UDP 443) | `-Ku -a1` (UDP desync) | QUIC fake payload not file-based in ByeDPI. |
| `--dpi-desync-fake-discord/stun` (UDP 19294–19344) | `-Ku` scoped by hostlist (Discord) | ByeDPI UDP scope is protocol-wide; hostlist scoping via `-H` whitelist. |
| `--filter-l7=discord,stun` | `-K u` + hostlist | L7 filter ≈ protocol filter. |
| `--ip-id=zero` | — (no equivalent) | Drop; note as translation loss. |
| `--dpi-desync-fake-tls-mod=rnd,dupsid,sni=www.google.com` | `-At,r,s,c` + `-n` | rnd/dupsid ≈ randomize/dup session ID. |
| `--dpi-desync-cutoff=n2/n3/n4` | — (no equivalent) | Drop; cutoff is winws packet-count logic. |
| `--dpi-desync-any-protocol=1` | `-K t,h,u` (all protocols) | Direct analogue. |

> **Honest gap:** translation is lossy. Some zapret strategies will have no ByeDPI
> equivalent and vice versa (ByeDPI `-o` OOB, `-q` disoob, `-Mh`, `-S` have no winws
> counterpart). The strategy bank must be validated by probe (F-BD5/F-ZP6), not by
> flag-name matching. I02 includes a translation table + probe validation per strategy.

---

## 4. Cross-cutting: auto-pick & auto-switch (the "smart" layer)

None of the three upstreams has full auto-pick+auto-switch:
- ByeByeDPI: manual proxytest, manual pick, no live monitor.
- tg-ws-proxy: per-connection fallback (WS→CF→TCP) + pool/balancer — reactive, per-flow.
- Zapret: manual `Run Tests`, manual strategy pick, no daemon monitor.

Our G3 requires a new layer. Design inputs from all three:

| Input | From | Use in auto-pick |
|-------|------|------------------|
| Strategy bank (60 ByeDPI lines) | ByeByeDPI `proxytest_strategies.list` | Candidate set for DPI contour. |
| Probe sites per service | ByeByeDPI `proxytest_*.sites` + zapret `targets.txt` | Test matrix rows. |
| Existing SOCKS HTTP oracle (weak) | ByeByeDPI `SiteCheckUtils` | Can detect some declared-vs-actual length mismatches, but any status can pass, unknown length passes without completion, and body-read IO errors are suppressed; unsuitable for success classification until replaced and fake-server-tested. |
| DPI 16–20 checker | zapret `test zapret.ps1` | Additional oracle: POST 64KB range, check up/down bytes. |
| Per-flow fallback + stats | tg-ws-proxy `bridge.py`, `stats.py` | TG contour health signals (ws/cf/tcp ratio, pool hits). |
| CF domain balancer/cooldown | tg-ws-proxy `balancer.py`, `cf_websocket.py` | TG route health; cooldown pattern reusable for DPI strategy cooldown. |
| History (pinned/named) | ByeByeDPI `HistoryUtils` | Persist winners; pre-seed next probe order. |

**Proposed algorithm (I04, to be specified in increment):**
1. **Probe phase** (on demand + on first run + after strategy-bank update): broad first pass
   starts with upstream N=1 and 5s network timeout after engine-ready; up to 20 global HTTP
   requests, max 2 concurrent per provider bucket. DPI candidate engines remain serial; only
   finalists get repeated/interleaved observations. Jitter requests, honor Retry-After, cool
   down providers on 429/503; instrument stop/start/settle separately from network latency.
2. **Pick phase:** capability vector and fresh no-desync baseline; only required capabilities
   gate automated `USABLE`; dated user “works for me” marker remains a separate declaration
   (Q16). Without candidate: keep last-good, else no-desync TUN and show “bypass unconfirmed”
   (Q3/Q18).
3. **Monitor phase** (while contour running): initial K=3 failures / 5m cooldown; tune from
   target device/provider evidence. All switches logged + notified; apply Q22 downtime budget.
4. **TG contour monitor:** separate signals (MTProto handshake success, WS connect
   success, fallback ratio). TG auto-switch = route switch (WS→CF→TCP) already per-flow;
   higher-level switch = CF domain rotation / strategy (DPI) for `kws*.web.telegram.org`.

---

## 5. Android platform constraints (must-shape architecture)

| Constraint | Implication |
|------------|-------------|
| No root, no WinDivert, `VpnService` is only TUN | Zapret binary rejected; ByeDPI+hev is the only proven DPI path. |
| One `VpnService` TUN per device (system-wide) | Both contours share TUN. TG-transparent variant B would compete with DPI TUN. Variant A (explicit MTProto proxy) avoids TUN conflict. |
| Foreground service types (Android 14+) | VPN=`systemExempted`, Proxy/Test=`dataSync` (ByeByeDPI pattern). Must declare + justify. |
| Battery optimization / Doze | Long-lived WS pools + TUN drain battery. Pool size, probe interval, MTU are battery knobs. |
| Play policy / F-Droid | VPNService + QUERY_ALL_PACKAGES + MANAGE_EXTERNAL_STORAGE need justification. F-Droid build must be reproducible (NDK, submodules). |
| Telegram Android proxy UX | `ACTION_VIEW` `tg://proxy` is handled by official Telegram Android: `LaunchActivity.handleIntent()` calls `AndroidUtilities.handleProxyIntent()`, parses proxy settings and shows a native confirmation sheet with a Connect button that stores/enables the proxy. One-tap launch + one user confirmation is feasible; local proxy reachability and file transfer remain Q1. |
| Secure DNS | Without DoH/Private DNS, DPI may block DNS. In-app detection + guidance required. |

---

## 6. RN dispositions (research-note accept/reject)

| RN# | Claim | Disposition |
|-----|-------|-------------|
| RN1 | ByeDPI+hev is the DPI engine for Android. | **Accept** — proven, maintained, matches ByeByeDPI. |
| RN2 | tg-ws-proxy logic must be ported (not wrapped) to Kotlin. | **Accept** — Python cannot ship; Kotlin port with vector tests. |
| RN3 | Zapret/winws is not portable; only methodology is. | **Accept** — WinDivert/kernel requirement. |
| RN4 | Two contours can share one TUN. | **Defer** — true for variant A; variant B needs spike (Q1/Q2). |
| RN5 | Auto-pick can reuse proxytest + targets.txt directly. | **Rewrite** — need unified ProbeEngine + scoring + monitor (I04). |
| RN6 | CF domain obfuscation (`_dd`) is required. | **Adapt** — keep a small compatibility decoder at upstream-feed import only (Q6); the user delegated the tradeoff. Canonical app state is plain validated domains; no secrecy/security claim. |
| RN7 | H2 media multiplex is required for TG video. | **Accept for parity** — latest v1.12.0 defaults it on for CF media; implement Android-native H2 with WS fallback, omit desktop-only UI. |

---

## 7. What I01 delivers vs what remains

**Delivered (this doc + invariants + tracker):** feature inventory F-BD/F-TG/F-ZP,
translation sketch, auto-pick sketch, platform constraints, RN dispositions.

**Not delivered (explicit non-goals of I01):** code, strategy bank files, hostlist
merges, live DPI validation, Telegram-localhost spike, UI design. Those are I02–I05
and blocked on Q1–Q4.

## Addendum — current TG WS Proxy release and Android link UX (2026-11-25)

Checked GitHub latest release `Flowseal/tg-ws-proxy v1.12.0` (published 2026-11-23,
source HEAD `3fc8b9ee984fc36f52d59b2323735dc8d681864d`):

- **`_dd` encoding:** `proxy/config.py` stores default and remotely fetched CF domain entries
  in encoded form, then applies a deterministic Caesar-style alphabet shift and changes the
  suffix to `.co.uk`. Example from the code: `virkgj.com` decodes to a normal domain ending
  `.co.uk`. The function comment says it decodes CF domains; latest docs do not document a
  security property. It is not encryption/authentication: runtime DNS/TLS connections still
  expose the destination domain, and the algorithm is in the app. It may deter only casual
  source/asset scraping. Removing it does not alter transport security, but a client consuming
  the upstream encoded `cfproxy-domains.txt` must retain a decoder or use a new plain-data
  feed. Recommendation: keep a small compatibility decoder at the import boundary if using
  upstream list data; store/display validated canonical domains internally and make no secrecy
  claim. Exact app policy remains Q6.
- **HTTP/2 media multiplex:** `ProxyConfig.cfproxy_h2_media` defaults true; `h2_enabled` requires
  CF fallback, TLS enabled and not forced test-DC mode. Upstream docs describe `/api` H2 media
  channels multiplexed over a shared TCP/TLS connection per DC/domain; ordinary connections and
  test DCs stay on WS. `--no-h2` disables it. It is a runtime feature, not desktop UI, and is
  included in I03 parity scope. Python dependencies (`httpx[http2]`, `h2`, `hpack`) are not an
  Android implementation; the transport/control flow needs a Kotlin-native proof and WS fallback.
- **One-confirm Telegram UX:** official `Telegram-Android` source (HEAD
  `21f7d109da6ab3506c9e9577f98c6a38771ab335`) handles ACTION_VIEW `tg://proxy` in
  `LaunchActivity.handleIntent()` and delegates to `AndroidUtilities.handleProxyIntent()`.
  That validates `ProxySettings.fromUri()`, shows the native proxy details sheet, and adds a
  Connect button; tapping it saves/enables the proxy. Thus our Android button can launch the
  official confirmation surface; it cannot silently change Telegram's settings. Use clipboard
  fallback if Telegram is unavailable; QR is not needed for this flow.

Primary source references:

- https://github.com/Flowseal/tg-ws-proxy/releases/tag/v1.12.0
- `/tmp/research/tg-ws-proxy/proxy/config.py`, `docs/RU/CfProxy.md`, `tests/test_config.py`,
  `proxy/cf_h2.py`, `proxy/h2_transport.py`, `pyproject.toml`
- https://github.com/TelegramMessenger/Telegram-Android/blob/master/TMessagesProj/src/main/java/org/telegram/ui/LaunchActivity.java
- https://github.com/TelegramMessenger/Telegram-Android/blob/master/TMessagesProj/src/main/java/org/telegram/messenger/AndroidUtilities.java#L4682
