# Open questions & risks tracker (Q# / RK#)

> V2 rule: record uncertainty with stable ID, affected requirements, status, alternatives,
> decision, rationale and date. Blocking decisions stop only their dependent scope. Device/
> provider evidence gates are distinct from product decisions. The historical summary tables
> below retain their Q#/RK# identifiers; current blocking/evidence records are detailed in the
> V2 register following them.

## Core behavior gates (close before their owning increment; see each row)

| ID | Question | Why blocking | Default if forced | Status |
|----|----------|--------------|-------------------|--------|
| Q1 | Can Telegram Android connect to the local MTProto proxy reliably on the user's target device, including real media transfers over Wi-Fi and cellular? | Defines TG entry path (INV1) and whether reference architecture works on the primary target. User specified their own device as the first validation target; broader OEM coverage is later robustness work. Gate: I03, not DPI-only I02. | I03 is not accepted unless Nothing Phone (3a) passes localhost handoff, messages, real upload and download on both Wi-Fi and cellular; record route-specific results separately. If either route fails, test a handoff alternative and keep I03 open until fixed; never claim success from socket-connect/text-only evidence. | OPEN — both-network hard gate decided; target-device proof pending |
| Q2 | How do independent contours behave in parallel, especially TG relay sockets relative to DPI TUN? Can user switch Telegram→YouTube without touching app settings? | User requirement; Android has one VPN slot. Whole-app protect/exclude behavior changes whether TG is DPI-processed and may hide mobile carrier failures. | DECIDED product shape: run TG local MTProto service + DPI-owned VpnService concurrently; one-time Telegram link application + OS VPN consent; then both persist in background. Never require per-switch settings. Q15 policy is direct TG relay egress by default; target-device route/transfer proof remains under Q1. | DECIDED for product UX and route default; device proof pending |
| Q3 | What should happen to live DPI/YouTube traffic when no strategy passes required checks? | Defines user-visible DPI behavior while search is running. Gate: I02 ProxyTest semantics/I04 monitor. Telegram continuity is a separate invariant and is not open to disruption by this policy. | Keep last-good TUN/strategy; if none exists, keep DPI TUN with neutral/no-desync behavior, explicitly show “bypass unconfirmed,” and continue bounded background search. Do not tear down VPN or live-switch through candidates. | DECIDED — user selected last-good → no-desync TUN + explicit unconfirmed state |
| Q4 | targetSdk / ABI set? | Build + store policy; user has already selected minSdk. Gate: I02 build setup. | minSdk 28 (Android 9+); release native ABI `arm64-v8a`; `x86_64` CI/emulator only. At implementation start, latest stable is Android 17 / API 37; compileSdk/targetSdk set to 37 and recheck before release. | DECIDED — API 37 selected at implementation start; ABI policy fixed |

## Non-blocking (default applies, revisit in increment)

| ID | Question | Default | Status |
|----|----------|---------|--------|
| Q5 | One QuickTile or two (DPI/TG)? | Separate controls avoid conflating independent service lifecycles; one tile is simpler. | Two independent QuickTiles, one for DPI and one for TG; retain per-contour status/permission handling. | DECIDED — user selected two tiles |
| Q6 | Keep CF domain obfuscation (`_dd`)? | Latest tg-ws-proxy v1.12.0 deterministically decodes an encoded domain list. This is not encryption; whether to preserve only for upstream feed compatibility or replace with plain data is a maintainability/evasion tradeoff. | Agent decision by user delegation: retain `_dd` only as a compatibility decoder at the upstream-feed import boundary; canonical storage/UI/config use validated plain domains. Do not claim secrecy/security from it. | DECIDED — compatibility-only decoder |
| Q7 | H2 media multiplex in I03 or I03b? | Latest tg-ws-proxy release v1.12.0 enables H2 media multiplex by default when CF proxy/TLS are available; omitting it would diverge from user's current behavior. Android port/runtime feasibility remains an implementation spike. | Include H2 media multiplex in I03 parity scope, default enabled when supported, with setting to disable and WS fallback; omit desktop-only tray/installer UI. Implement with Android-compatible transport, not Python dependencies. | DECIDED — user requires current-release behavior parity, including H2 unless Android-specific incompatibility is demonstrated |
| Q8 | `tg://proxy` via Intent + clipboard + QR? | Current official Telegram Android source handles `ACTION_VIEW` `tg://proxy`, validates it, opens a confirmation bottom sheet with proxy details and a Connect button; tapping it stores/enables proxy. | App button launches `ACTION_VIEW` deep link; Telegram presents its own confirmation and user taps Connect. Clipboard fallback if Telegram is absent; QR deferred. This is exactly the requested one-confirm action, not silent configuration. | DECIDED — Intent-to-confirmation + clipboard fallback |
| Q9 | IPSet (CIDR) support? ByeDPI is domain-only. | CIDR adds broad-scope routing/configuration complexity beyond V1 domain hostlists. | Domain-only I02; reject/flag CIDR as unsupported and leave IPSet for a named later capability need. | DECIDED — user chose domain-only |
| Q10 | How should remote strategy/hostlist data be sourced and authenticated? | Remote data affects network behavior; bundle authenticity is separate from APK distribution. | User chooses GitHub HTTPS + version/hash + schema validation + atomic last-good rollback, no separate signature for V1. 2FA lowers account-takeover risk; accepted residual risk: HTTPS and a checksum from the same repository do not independently protect against a compromised account/repository/CI or malicious accepted change. Restrict data to validated non-executable strategy/hostlist schemas; protect branch/releases and pin CI dependencies. | DECIDED — unsigned GitHub data updates with explicit residual risk accepted |
| Q11 | Probe defaults: N=1, timeout 5s, concurrency 20? Auto-switch K=3, cooldown 5min? | Need reasonable startup speed without hammering target providers; upstream timing may include service stop/start cost, so total time alone is misleading. | Use upstream values as a measured starting point: one observation in the broad first pass, 5s network timeout after the candidate engine is ready, up to 20 global HTTP probes but at most 2 in flight per provider bucket; only finalists get repeated/interleaved trials. Native candidate engines remain serial. Honor `Retry-After`, jitter dispatch and exponentially cool down providers on 429/503. Start with K=3 consecutive monitor failures and 5m cooldown. Instrument engine stop/start/settle, queue, connect and response phases separately; tune from target-device/provider evidence. | DECIDED — provisional baseline and provider-protection policy; benchmark before release |
| Q12 | App name / package / icon? | Display branding can change; applicationId is difficult to change after first APK. | ByeZapret display name and `io.github.firstagentdev.byezapret` applicationId; icon may remain provisional. | DECIDED — identity fixed before scaffold |
| Q13 | Play vs F-Droid first? | F-Droid reproducible first (open-source, no ads). | First distribute open-source APK from user's GitHub repository; manual install is acceptable. F-Droid/Play are lowest priority and may follow later; keep release metadata/targetSdk channel-aware. | DECIDED — GitHub APK first; stores deferred |
| Q14 | Languages for V1? | Additional translations require tested strings and maintenance. | Russian-only V1; add English/other locales only when requested or translators are available. | DECIDED — Russian V1 |
| Q15 | Should TG bridge's outbound WS/CF sockets intentionally traverse DPI TUN/ByeDPI, or stay on the TG route directly? | Reference app excludes its own package from VPN to avoid loops; selectively routing TG sockets through DPI couples Telegram to DPI lifecycle and may fail during candidate restarts. | Default to an independent direct TG relay route. Consider selective DPI routing only if direct-path failure is reproduced, and only after no-loop + DPI-restart/Telegram-transfer device proof. | DECIDED — direct TG route by default; evidence-gated exception |
| Q16 | What evidence threshold makes a strategy “usable” for a profile? | User correctly notes 30/70 or 50/70 is variable and may still support some tasks; a flat ratio can hide critical failures (video segments). | Keep a capability vector; only profile-required capabilities gate automated `USABLE`, with YouTube playback requiring Q20. Calibrate confidence/recency thresholds from device measurements. A dated “works for me” marker is separate from automated evidence, scoped to device/network/profile, and may pin/select that strategy for the user without changing its automated status. | PARTIAL — manual marker behavior decided; numeric confidence/recency thresholds follow device measurements |
| Q17 | Would an optional root-required advanced edition be acceptable in a future increment if an evidence-backed required capability cannot be met by the no-root engine? | Could make NFQUEUE-based zapret2 viable, but changes installability, security and support model. | User accepts a separate optional root backend only if a named, repeatable required-capability gap remains after no-root device testing; no root in V1 and no promise that root fixes the gap. | DECIDED — conditional future feasibility only |
| Q18 | If no strategy is usable, may DPI/YouTube use a neutral/no-desync baseline while background search continues? | Determines user-visible behavior on selected non-TG traffic; Telegram must remain available independently. | Keep last-good; if none exists, keep DPI TUN in neutral/no-desync mode, disclose “bypass unconfirmed,” and continue bounded search. Never stop the TG bridge. | DECIDED — same policy as Q3 |
| Q19 | Which distribution target owns release/CD: GitHub APK, F-Droid, Play, or multiple? | Signing, targetSdk, dependency/licensing and publishing workflows differ. | First release is an open-source APK in the user's GitHub repository, installed manually; F-Droid/Play are lowest-priority later options. Signing and CI release mechanics remain I05 implementation details. | DECIDED — channel order and initial artifact owner fixed |
| Q20 | What is the minimum trustworthy automatic YouTube playback oracle? | HTTPS/TLS success and TUN byte counters do not prove decoded video or complete segments; this governs strategy promotion and auto-recovery. Gate: I04 before claiming `USABLE` for video. | V1 minimum oracle is a human-observed video playback check in the official YouTube app on the target device; TLS/site/manifest probes are triage only. Automating this oracle is a later feasibility task, not a launch assumption. Existing inspected ByeByeDPI `SiteCheckUtils.checkSiteAccess()` accepts any HTTP status, treats non-positive/unknown content length as success without proving body completion, and suppresses body-read `IOException`; it is not a trustworthy success oracle. Build independent fake-server classifier tests for status/redirect/body completion/known-vs-unknown length/truncation/read error/timeout/protocol error before integrating a replacement. | DECIDED — manual official-app playback for V1; automation deferred |
| Q21 | May background candidate search consume cellular data, and what cap/consent is needed? | Repeated probes/media checks can consume metered data and trigger provider rate limits; user explicitly says battery is not the limiting concern. | Cellular search is allowed with configurable in-app per-round/daily request and byte caps. User chooses high initial ceilings: 1,000 HTTP requests + 512 MiB per round, 5,000 requests + 2 GiB/day, with Q11's max 2 in-flight/provider, jitter and 429/503 cooldowns. Measure a representative candidate batch, then tune down/up based on observed request/byte use. Expensive media checks remain finalist-only. | PARTIAL — initial caps chosen/configurable; batch measurements required to tune |
| Q22 | What maximum DPI outage is acceptable during candidate testing, restart/recovery and auto-switch? | Serial candidate tests can interrupt non-TG traffic; production needs a measured, configurable downtime SLO and rollback budget. Telegram continuity remains unconditional. | User chooses a configurable starting budget of 20s for candidate testing + 20s for rollback (40s total target). Start rollback when the candidate window expires; if restore misses its 20s target, visibly fail, block new candidates, and continue recovery. Measure normal/fault rollback on Nothing Phone (3a), then adjust ceiling before I04 release. | PARTIAL — configurable 20s+20s starting budget chosen; target-phone validation required |
| Q23 | Which runtime test/search parameters must be configurable without APK rebuild? | User wants to test/tune parameters in-app; hardcoded limits would force code releases and impede measurement. | Expose all safe operational search/probe values from V1: timeout/repeats/concurrency, provider and cellular caps, K/cooldown, capability confidence/recency thresholds, DPI outage/rollback budgets and transport toggles. Persist/version, validate, apply next run; keep hard safety ceilings and reject arbitrary shell/native command strings. | DECIDED — all safe operational tuning parameters editable from V1 |

## V2 decision and evidence records

These records make affected requirements, alternatives, current decision, rationale and decision date explicit. “Evidence pending” is not an unresolved product choice and does not waive its owning acceptance gate.

### Q1 — Telegram local handoff and network acceptance
- **Affected:** INV1, INV6; I03; E2E Telegram handoff/message/media path.
- **Status:** Product decision DECIDED; target-device evidence BLOCKED/PENDING.
- **Options considered:** accept a socket/text smoke test; accept only Wi-Fi; require both Wi-Fi and cellular. If localhost handoff fails, test a route/handoff alternative rather than silently lowering acceptance.
- **Decision:** require official Telegram handoff, messages, real upload and download on Nothing Phone (3a) over both Wi-Fi and cellular; route-specific results recorded separately.
- **Rationale:** socket acceptance/text does not prove Telegram media or route-specific cellular behavior; user explicitly intends both-network tests.
- **Date:** 2026-11-25.

### Q11 — Probe and monitor starting defaults
- **Affected:** INV5; I04 provider safety, search duration and monitor switching.
- **Status:** DECIDED as a provisional starting policy; numeric/performance tuning evidence PENDING.
- **Options considered:** fixed conservative limits; upstream-inspired initial defaults with provider safeguards and subsequent measurements.
- **Decision:** broad pass N=1; 5s network timeout starts after engine-ready; up to 20 global HTTP probes and max 2 in flight/provider; repeat finalists; native candidates serial; K=3 failures and 5m cooldown; jitter, `Retry-After`, 429/503 cooldown. Runtime knobs are editable in-app under Q23.
- **Rationale:** upstream values provide a starting baseline, but engine stop/start, queue and network timing must be measured separately; provider protections limit retry amplification.
- **Date:** 2026-11-25.

### Q4 — Android SDK/ABI baseline
- **Affected:** I02 build, CI emulator matrix and release APK ABI.
- **Status:** DECIDED for current implementation start; recheck latest stable API before release.
- **Options considered:** follow user minSdk/ABI policy and target whichever Android API is latest stable when implementation begins; freeze an older target; update to the latest stable release.
- **Decision:** `minSdk 28`, release ABI `arm64-v8a`, CI/emulator `x86_64`; current Android stable API 37 is selected for `compileSdk` and `targetSdk`.
- **Rationale:** Q4 explicitly defers the targetSdk number until implementation; official Android 17 setup and behavior-change docs identify API 37. Reconfirm before release because the target can move.
- **Date:** 2026-11-25.

### Q12 — Branding and application identity
- **Affected:** I02 app scaffold, namespace, package/application identity and first APK.
- **Status:** DECIDED.
- **Options considered:** choose an ID derived from the GitHub owner/repository; use a different reverse-DNS namespace supplied by the app owner; defer package selection.
- **Decision:** display name ByeZapret; `applicationId` `io.github.firstagentdev.byezapret`; icon may remain provisional.
- **Rationale:** the user selected the repository-owner-derived reverse-DNS ID, fixing app identity before scaffold and avoiding later package migration.
- **Date:** 2026-11-25 (confirmed in current turn).

### Q16 — Automated status and dated user marker
- **Affected:** INV5; I04 evidence/status and user selection.
- **Status:** Behavior DECIDED; confidence/recency thresholds PENDING device measurements.
- **Options considered:** scalar success percentage; capability vector with required-profile gates; make user annotation equal automated `USABLE` or keep it separate.
- **Decision:** capability vector + profile-required gates determine automated `USABLE`; thresholds follow measurements. Dated `works for me` may pin/select for the user but does not change automated status/evidence.
- **Rationale:** aggregate percentages can hide critical capability failure; user choice is useful but is not evidence for unobserved gates.
- **Date:** 2026-11-25.

### Q20 — YouTube playback oracle
- **Affected:** INV5; I02 probe labels and I04 video capability promotion.
- **Status:** DECIDED; automation feasibility deferred.
- **Options considered:** TLS/site/manifest/flow telemetry; automated playback; manual official-app playback in V1.
- **Decision:** manual playback in the official YouTube app on target device is the V1 video oracle; all lower-level probes are triage only.
- **Rationale:** HTTP/TLS/manifest success and TUN byte counts do not prove decoded playback; Android automation is unverified.
- **Date:** 2026-11-25.

### Q21 — Cellular search data budgets
- **Affected:** INV5, Q23; I04 cellular search and settings UI.
- **Status:** Initial policy/caps DECIDED; representative-batch measurement and recalibration PENDING.
- **Options considered:** disable cellular search; conservative caps; high initial caps then tune from a measured batch.
- **Decision:** editable initial ceilings are 1,000 HTTP requests + 512 MiB/round and 5,000 requests + 2 GiB/day; expensive media checks on finalists. Preserve provider concurrency/jitter/429/503 protections.
- **Rationale:** user prefers high initial limits, while visible caps, provider backoff and batch measurement prevent unbounded use.
- **Date:** 2026-11-25.

### Q22 — DPI candidate outage and recovery budget
- **Affected:** INV5/INV6; I02 manual test recovery and I04 candidate lifecycle.
- **Status:** Configurable starting targets DECIDED; target-phone normal/fault timing and final hard ceiling PENDING.
- **Options considered:** no initial number until measurement; 15s+15s; 20s candidate + 20s rollback-ready target; 30s+30s.
- **Decision:** start with configurable 20s candidate window + 20s rollback-ready target. On missed rollback target, show failure, block new candidates and continue recovery. Measure on Nothing Phone (3a) and set release ceiling before I04 release.
- **Rationale:** provide a visible tunable baseline now without presenting it as measured or weakening Telegram continuity.
- **Date:** 2026-11-25.

### Q23 — In-app operational tuning without APK rebuild
- **Affected:** INV4/INV5; I04 execution and I05 settings UI.
- **Status:** DECIDED.
- **Options considered:** fixed build-time values; editable budgets only; all safe operational tuning; arbitrary native/shell flags.
- **Decision:** V1 in-app typed/versioned settings cover safe timeouts/repeats/concurrency, provider and cellular caps, K/cooldown, confidence/recency thresholds, transport toggles and candidate/recovery budgets. Values validate, apply next run, and remain within hard safety bounds. No arbitrary commands or executable remote config.
- **Rationale:** test/calibration needs must not require APK rebuild, but untrusted executable settings exceed the accepted authority boundary.
- **Date:** 2026-11-25.

### Q24 — I02 importable strategy schema and engine-validity contract
- **Affected:** INV4; CT-I02-S1.1/CT-I02-S1.2/CT-I02-S1.3; `TEST-I02-1.1`–`TEST-I02-1.5`; I02 admission and native engine startup.
- **Status:** DECIDED — the user selected app-owned typed/versioned JSON, pinned-engine allowlist and engine-side validation. The initial V1 allowlist and exact Android selectors are now recorded; selectors have not yet run in Actions and are expected assertion-red against the shell. Production remains BLOCKED until CI confirms test compilation/collection and the native no-listener adapter proves validate-then-start/reset safety. Existing baseline CI only verifies malformed JSON rejection; source inspection shows any syntactically valid `JSONObject`, including `{}`, clears the error without applying a supported strategy.
- **Decision:** App-owned, versioned typed JSON schema with an explicit engine identity/revision and a strict allowlist derived from the selected ByeDPI source revision. Parameter values are typed and translated to individual argv elements; do not parse or import shell/native-command strings. Reject malformed, unsupported, wrong-version and out-of-range values; preserve last-good on every failure. A user-authored ordered custom preset is in scope as a desirable capability, using the same schema and allowlist rather than importing upstream shell-like preset lines.
- **Engine-validity meaning:** The exact generated argument vector must be validated by code from the pinned engine before activation, without binding/listening, connecting to destinations, daemonizing, or reading user-selected arbitrary files. App-side schema validation alone is insufficient. Source review found a possible no-listener seam: append the engine's `--version` option after the generated options; `main()` exits from its option loop before `get_default_ttl()` and `run()`. However, `main()` mutates global `params` and getopt state, so a native adapter must restore/reset state before real start, enforce the native allowlist/canonical argument grammar, and test validate-then-start in one process. `ipv6_support()` only opens/closes an unbound socket on this path. This is a candidate integration design, not verified implementation evidence. If it cannot be made safe, stop and record a new Q#; do not silently downgrade this decision.
- **Source-audit finding (2026-11-25):** ByeDPI `v0.17.3` (`7efde1b1296eaaa187b70e951894dde17527489c`, MIT) exposes option parsing inside `main()` and then proceeds through initialization to `run(&params.laddr)`; no parse-only validation API was found. Additionally, `parse_offset()` can return success when `strtol()` consumes no numeric prefix (for example, a nonnumeric position), so upstream CLI parsing by itself is not a sufficient schema oracle. Exclude file/path/listener/daemon/transparent options from the app allowlist and require strict app validation plus a safe engine-side validator.
- **V1 typed schema and allowlist (source-derived, app-restricted):** Root fields are exactly `schemaVersion: 1`, `engine: {id: "byedpi", version: "0.17.3", revision: "7efde1b1296eaaa187b70e951894dde17527489c"}`, `preset: {id, name}`, and `parameters: []`; unknown fields reject. `preset.id` is 1–64 ASCII `[A-Za-z0-9._-]`, `preset.name` is 1–64 Unicode scalar values with no control characters. `parameters` is 1–64 ordered `{flag, value}` objects with no unknown members. Values are strict JSON types; no coercion.
- **Allowlisted flag/value map:** `--split`, `--disorder`, `--oob`, `--disoob`, `--fake`, `--tlsrec` accept `{offsetBytes: integer}` in `[1, 16384]`; repeated `--split` and `--tlsrec` entries must each be strictly ascending. Repeated operation entries are allowed and their order is preserved. `--fake-offset` accepts `{offsetBytes: integer}` in `[0, 16384]`, once and only when a `--fake` entry exists. `--ttl` accepts integer `[1,255]`, once and only with `--fake`. `--fake-tls-mod` accepts exactly `"orig"` or `"rand"`, once and only with `--fake` (upstream `msize` is deferred). `--mod-http` accepts a nonempty unique array drawn from `"headerCase"`, `"domainCase"`, `"removeSpace"`, once. `--tlsminor` accepts integer `[1,255]`, once. `--udp-fake` accepts integer `[0,8]`, once (the app caps upstream's `INT_MAX` range). Enum lowering is closed: `--fake-tls-mod` `"orig"`/`"rand"` maps to native values `o`/`r`; `--mod-http` `headerCase`/`domainCase`/`removeSpace` maps to `h`/`d`/`r`. Canonical JSON names map to individual ByeDPI flags and value argv elements; order is retained; no shell tokenizer is used.
- **Explicitly excluded in V1:** Every other v0.17.3 CLI option, explicitly: `--daemon`, `--pidfile`, `--no-domain`, `--no-ipv6`, `--no-udp`, `--http-connect`, `--help`, `--version`, `--ip`, `--port`, `--transparent`, `--conn-ip`, `--buf-size`, `--max-conn`, `--debug`, `--tfo`, `--auto`, `--auto-mode`, `--cache-ttl`, `--timeout`, `--copy`, `--cache-dump`, `--proto`, `--hosts`, `--ipset`, `--pf`, `--round`, `--md5sig`, `--fake-sni`, `--fake-data`, `--oob-data`, `--def-ttl`, `--wait-send`, `--await-int`, `--drop-sack`, `--protect-path`, and `--connect-to`. This excludes listener/connection-owner and resource changes, daemon/transparent modes, filesystem/cache/host/IP-set input, implicit group-control/backreferences, arbitrary fake data/SNI, protocol filters and kernel-dependent controls. It prevents a preset from changing the app-owned listener, touching arbitrary files, or depending on build/kernel features. ByeDPI's `parse_offset()` is permissive; the typed schema emits only canonical decimal offsets and native validation must independently reject malformed argv.
- **Custom-preset boundary:** Preserve ordered parameter entries and repeated strategy operations exactly. The active-preset UI must expose the selected name, engine revision and a concise ordered operation summary so the import acceptance test can detect dropped/reordered entries. No imported shell strings, command tokenization, upstream preset data, or implicit `{sni}` templating. This is the V1 baseline; broadening the allowlist requires a new audited contract and acceptance coverage.
- **Date:** 2026-11-25.

### Q25 — DPI contour engine backend and pinned revision (blocks I02 native work)
- **Affected:** INV1/INV4; `CT-I02-S1.1`; I02 native integration (SLICE-I02-1); typed-preset
  admission (Q24); RK8/RK14/RK15; `DpiProxyAcceptanceTest`/`DpiPresetAcceptanceTest` green path.
- **Status:** OPEN — second-round research complete (`research-dpi-engine-round-2.md`, 2026-11-25);
  awaiting maintainer decision. No engine code may be built before this closes.
- **Options (evidence-backed):**
  - **(A) ByeDPI `v0.17.3`, tag `7efde1b1296eaaa187b70e951894dde17527489c` — RECOMMENDED** for the ~2-day
    release. MIT; audited (E88 parser-seam review); Q24 schema pinned to it; preset acceptance
    already written against it; `--version` no-listener validator candidate documented; stale tag
    (2025-09-22) accepted with pinned revision + vendored source.
  - **(B) ByeDPI `main` @ `e268477` (2026-11-03)** — 48 post-tag commits; new grammar
    (`offset[:repeats:skip][+flags]`), `--auto-mode` s|o|n semantics, new options
    (`--tcp-timeout/--tls-timeout/--cache-file/--rst/--comment/--connect-to`), EMFILE and
    server-hello-timeout fixes. Requires re-derived typed schema, re-audit and fixture churn;
    defer to Q26.
  - **(C) zapret v1 `tpws --socks`** — SOCKS4/5 userspace mode + native `--dry-run` seam +
    Android-first-class target, but EOL, TCP-only, **no fake packets**; fallback only if (A) collapses.
  - **(D) zapret2 `nfqws2`** — rejected for V1: NFQUEUE/WinDivert packet interception needs
    root/`CAP_NET_ADMIN` on Android; no userspace SOCKS mode; Lua strategy model; rooted-edition
    track only (Q17).
- **Decision:** _pending maintainer_. Default if forced: **(A)** with mandatory Q26 upgrade gate
  scheduled post-release; never float the pin to `main`.
- **Date:** 2026-11-25.

### Q26 — ByeDPI revision upgrade gate (v0.17.3 → current main)
- **Affected:** Q24/Q25; RK8; acceptance fixtures (`DpiPresetFixtures.ORDERED`); engine validator.
- **Status:** OPEN — scheduled as fast-follow after first release; not a release dependency.
- **Decision (process, not yet authorized for execution):** upgrade only via a full gate:
  (1) source re-audit at the chosen main SHA (params/globals reset semantics, `parse_offset`
  grammar, option table, `--version`/validate seam re-verify); (2) re-derive the typed allowlist
  and schema revision; (3) update fixtures + acceptance expectations; (4) re-run sensitivity
  (producer-removal, caller-bypass) witnesses; (5) record E-entry with provenance. No partial
  backports; no silent bumps in CI.
- **Date:** 2026-11-25.

### Q27 — Preset corpus sourcing and translation policy (ByeByeDPI community vs zapret dialects)
- **Affected:** Q9/Q10; INV4; I04 strategy search; RK5/RK14/RK15.
- **Status:** OPEN — policy drafted, not executed.
- **Decision (recommended):** V1 seed corpus = **ByeByeDPI community presets**, re-expressed in
  typed JSON (Q24) and admitted only through schema + engine validator + on-device probe
  evidence; never imported at runtime. Zapret/winws/nfqws profiles (`--dpi-desync*`, blobs,
  `seqovl`, ipset) translate at best to a lossy subset — `seqovl` and packet-level mechanics
  have no userspace equivalent; CIDR stays out (Q9). Translation tooling (I04) may assist
  authoring but cannot upgrade an entry past engine+probe validation. zapret2/Lua profiles are
  out of scope until Q17 (rooted edition). Record corpus revision/hash in distribution (Q10).
- **Date:** 2026-11-25.

## Risks (RK#)

| ID | Risk | Mitigation | Owner |
|----|------|-----------|-------|
| RK1 | Telegram-localhost unreachable on target device or OEM-specific behavior varies | Prove Q1 on user's primary device first; expand to multiple OEMs later; keep SOCKS fallback decision evidence-driven | I03 |
| RK2 | Zapret→ByeDPI translation lossy; some strategies dead | Probe validation per strategy; bank pruning | I02/I04 |
| RK3 | Battery drain (TUN + WS pools + probes) | Pool/probe knobs; Doze-aware monitor; M7 matrix | I04 |
| RK4 | Store policy/permission burden if Play or F-Droid is added later | GitHub APK first; minimize permissions now; run channel-specific policy/reproducibility review before adding stores | I05 |
| RK5 | DPI arms race — strategies rot in weeks | Remote bank update (Q10); auto-pick; history | I04/I05 |
| RK6 | CF domains rot / GitHub refresh blocked by DPI | Bundled defaults + refresh + balancer cooldown | I03 |
| RK7 | MTProto port crypto bugs (AES-CTR, splitter) | Port tg-ws-proxy test vectors; fuzz handshake | I03 |
| RK8 | ByeDPI upstream drift (hufrea/byedpi) | Pin submodule version; vendor + changelog | I02 |
| RK9 | TG text works while upload/download is broken on mobile allowlist networks | Add real Telegram file upload/download checks on Wi-Fi + cellular; track media capability separately; test Q15 route only as needed | I03 |
| RK10 | Competing system VPN occupies Android's only VPN slot | Detect/communicate conflict; explicit replace / SOCKS-only / cancel; never silently stop existing VPN | I02/I05 |
| RK11 | Endless strategy search drains battery or creates connection storms/provider rate-limits | Bounded serial rounds, per-route and per-provider cooldown, jitter, `Retry-After` handling, per-round/daily request+byte caps, network-aware scheduling, visible SEARCHING and user stop | I04 |
| RK12 | DPI stop/restart or process death leaves TUN/native engine down or loses last-good config | Durable pre-test snapshot, single lifecycle owner, idempotent restore across cancel/crash/reboot path, Q22 outage budget, visible recovery error; exercise fault injection | I02/I04 |
| RK13 | Weak site oracle promotes a candidate on HTTP error, truncated response or swallowed body-read failure | Replace current `SiteCheckUtils` promotion path with status/body/error classifier; fake-server contract suite; require official-app playback for YouTube | I02/I04 |
| RK14 | Strategy-corpus drift: community presets go stale or invalid (upstream itself fixed invalid bank entries, ByeByeDPI PRs #41/#42) | Typed-schema admission + engine-side validation before activation; periodic corpus re-validation; last-good retained; never auto-import at runtime (Q27) | I02/I04/I05 |
| RK15 | Scope creep into rooted engines (nfqws2/Lua) under "nearest new thing" pressure | Q17 remains future-only; any zapret2 proposal arrives as its own increment with target-device evidence and a re-plan, never inside no-root V1 | I02/I05 |

## Progress log

- 2026-11-25 I01: three-project research + invariants + tracker created.
- 2026-11-25 follow-up: user asked for Android-fork/community issue/PR research, requires Telegram message + file transfer and YouTube to work concurrently while app is backgrounded without changing app settings; wants strategy search to continue until success; selected minSdk 28. See `research-android-forks-and-community.md`, CT-PAR1–3, Q1–Q4 and Q15.
- Recommendation (updated by user decisions below): parallel local TG MTProto + one DPI VPN; Q1 still awaits target-device evidence. Q3/Q18 fallback is now decided as last-good → neutral/no-desync TUN with an explicit unconfirmed state. Q15 defaults to direct TG relay egress. Q16 uses capability gates plus a separate dated user marker; confidence/recency thresholds still need measurements. Q20 V1 oracle is manual playback in the official YouTube app.
- 2026-11-25 adversarial review (superseded on candidate lifecycle): user challenged binary strategy success and asked about direct YouTube; capability states (UNTESTED/SEARCHING/PARTIAL/USABLE/DEGRADED) and direct-baseline trade-offs remain. The earlier no-TUN-teardown/isolated-probe recommendation was corrected by the user: serial DPI stop/restart is permitted; Telegram continuity is mandatory, DPI outage must be measured/bounded (Q22), and second-engine isolation is optional/unproven. See I02/I03/I04 and `research-automated-strategy-search.md`.
- 2026-11-25 strategy-search research: user specifies primary testing on their own device. `dpifuzz` is the closest algorithmic prior art (baseline doctor, AST mutation, launch validation, repeated measurements, noise-aware stopping); ByeByeDPI PR #36 proposes on-device evolution but is closed/unmerged and still uses a scalar proxy-test score. A separate Android generator only emits configs. FlowZapret has 22 mapped presets and a test sweep, but its inspected service stops the active engine; README's “auto-selection” wording does not correspond to an autonomous evolutionary runner in checked source. TUN telemetry can estimate encrypted flow health but cannot certify video decoding. See `research-automated-strategy-search.md`.
- 2026-11-25 user closed first decision block: Q3/Q18 last-good → neutral/no-desync TUN + explicit “bypass unconfirmed”; Q15 direct TG relay route default with evidence-gated DPI routing; Q20 manual official-YouTube-app playback for V1 (automation deferred); Q16 capability gates + thresholds based on device evidence + separate dated user “works for me” annotation.
- 2026-11-25 user decisions on next block: Q1 requires real TG message + upload/download on target phone (Wi-Fi/cellular where available); Q4 release ABI arm64-v8a, x86_64 CI-only, targetSdk per release channel. Agent-selected Q11 starting limits use upstream experience with provider safeguards (20 global/2 per provider, N=1 broad pass, 5s after engine-ready; repeat finalists; K=3/5m). Q21 permits cellular only under visible caps; exact budgets remain. Q22 measurement-first; numeric outage SLO follows target-device timings.
- 2026-11-25 user decisions after product-scope block: Q5 two independent QuickTiles; Q7 parity with latest tg-ws-proxy (v1.12.0) including default-on CF-H2 media route where supported; Q8 launch official Telegram `tg://proxy` confirmation via Intent, user taps Connect, clipboard fallback, no QR requirement; Q9 domain-only/no CIDR in V1. Q6 was held for an evidence review and is resolved in the follow-up below.
- 2026-11-25 follow-up decisions: Q6 (delegated) retain `_dd` only as an upstream-feed compatibility decoder; plain canonical domain data inside the app. Q13 GitHub APK in user's OSS repo first; F-Droid/Play lowest priority. Q17 conditional separate root backend only after a demonstrated no-root capability gap; no root in V1. Q10 remote data authentication remains open.
- 2026-11-25 user decisions on release/config block: Q4 latest stable targetSdk at implementation, minSdk/ABI as above; Q10 GitHub HTTPS + version/hash/schema/rollback without a separate signature (2FA acknowledged; repo/CI compromise residual risk accepted); Q12 brand deferred but applicationId is a pre-scaffold/first-APK gate; Q14 Russian-only V1. Q13/Q19 GitHub OSS APK first; stores later/lowest priority.
- 2026-11-25 final measurement/config block: user will test Q1 on both Wi-Fi and cellular; Q16 separate dated user marker confirmed. User requires runtime tuning without APK rebuild for Q11/Q16/Q21/Q22 and related safe parameters (Q23). User wants high initial cellular caps, then measure typical batch and tune; Q22 requires a configurable baseline plus measured restart/rollback timings. Initial numeric proposals are awaiting approval.
- 2026-11-25 numeric/tuning decision: Q1 both Wi-Fi and cellular must pass; Q16 dated user marker may pin/select but is distinct from automated USABLE. Q21 initial high caps accepted: 1,000 requests + 512 MiB/round; 5,000 requests + 2 GiB/day, editable and recalibrated. Q22 20s candidate + 20s rollback target, configurable; if rollback misses target, no new candidates and recovery continues. Q23 safe search/test operational knobs are editable in-app from V1, validated and versioned.
- 2026-11-25 DPI-engine second-round research: upstream pins and trees fetched (hufrea/byedpi tag v0.17.3 vs `main` @ e268477 — 48 post-tag commits changing grammar/params/options; bol-van/zapret v1 `tpws --socks` (EOL, TCP-only, no fakes) confirmed as fallback only; bol-van/zapret2 nfqws2 (v1.0.8, 2026-11-25) confirmed NFQUEUE/WinDivert-only, root required on Android, no userspace SOCKS mode; Flowseal corpus is winws profiles with seqovl/blobs/ipset — no translation for V1; ByeDPI+HEV via VpnService remains the no-root architecture (ByeByeDPI pattern, GPL-3.0 reference only). Introduced Q25 (engine backend + pinned revision, blocks I02 native work; recommendation: A = v0.17.3), Q26 (upgrade gate), Q27 (preset corpus policy), RK14/RK15. MTProto TG contour unchanged; two contours run concurrently by design. See `research-dpi-engine-round-2.md`, ledger E89.
