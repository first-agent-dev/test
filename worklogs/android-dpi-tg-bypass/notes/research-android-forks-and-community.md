# Android forks + community proposals: architecture comparison

**Checked:** 2026-11-25 through GitHub repo files, release notes, issues and PRs.
This is repository/documentation/code inspection, not an independent device lab.
Fork README claims (including screenshots) are evidence of the chosen design, not
proof that every carrier/device/media case works. No upstream code is copied here.

## Short answer

The strongest match found is **two concurrent, independent modules**: a local
Telegram MTProto→WS proxy and one DPI `VpnService` for YouTube/hostlists. The
user starts both once, applies the generated `tg://proxy` once inside Telegram,
and grants Android VPN consent once. Then Telegram and YouTube can be used in
parallel while this app is backgrounded; app/project settings do not need to be
toggled when switching between them. This matches the user's acceptance goal.

`Derigava/tg-ws-proxy-android` documents this exact combination (TG-WS + ByeByeDPI,
no root, simultaneous operation, YouTube through VPN, Telegram through the local
proxy, one-tap “Apply in Telegram”). `MushroomSquad/tg-ws-proxy-android` also
contains both a TG service and ByeDPI VPN/TUN code. These are useful architecture
references, not endorsements or device-level validation by this research.

**Important limit:** “both services run at once” does not mean that Telegram's
outbound WS/CF traffic necessarily receives the DPI contour. Derigava's documented
routing excludes the whole host app from its VPN to prevent a proxy/VPN loop. Thus
Telegram goes through TG-WS while YouTube goes through ByeDPI; mobile-network
behavior of TG still depends on TG-WS routes. Make simultaneous message, upload,
and download tests on both Wi-Fi and cellular release gates. Do not infer media
support from a successful text-message test.

## Comparison for the requested use

| Variant | Telegram path | YouTube path | Switch apps without changing app settings? | Root / Android VPN slot | Trade-offs | Verdict |
|---|---|---|---|---|---|---|
| **A. Independent local MTProto + DPI VPN** | Telegram app uses local `127.0.0.1:1443` MTProto proxy; TG core chooses WS/CF/Worker/TCP | ByeDPI/hev TUN with YouTube hostlist/strategy | **Yes after one-time setup**: run both services, apply `tg://proxy` once, then Telegram ↔ YouTube freely | No root; consumes Android's one VPN slot | Simple separation; Telegram path not automatically DPI-processed; needs explicit Telegram proxy setup and Android VPN consent | **Recommend V1**; best fit, directly seen in combined forks |
| **B. Shared TUN + both contours routed through one VPN service** | Telegram still needs explicit TG-WS proxy if preserving the MTProto bridge; optionally route bridge's outbound sockets into TUN | DPI contour in same TUN | Yes, after setup | No root; one slot | More control, but per-socket `VpnService.protect()`/route policy is required to prevent loops; full host/domain attribution in a TUN is hard; routing bridge through ByeDPI must be proven on-device | Spike only if cellular TG still fails under A |
| **C. One DPI VPN only (Telegram included like any other app)** | Direct Telegram through ByeDPI; **no TG-WS fallback chain** | ByeDPI | Yes | No root; one slot | Easiest, but drops the dedicated WS/CF MTProto route that motivated the TG contour | Not sufficient as the combined product |
| **D. SOCKS-only / per-app manual proxy** | TG explicit local proxy | Each YouTube browser/app must separately support and be configured for SOCKS | **No** for arbitrary apps; can require app-by-app setup | No root; no VPN slot | Limited app coverage; conflicts with the “just open YouTube” requirement | Keep as optional mode / use when another VPN occupies the slot |
| **E. Root packet redirect (NFQUEUE/iptables, e.g. Manka)** | TG-WS service can run as a local bridge; module applies root routing | zapret/zapret2/ByeDPI engines + service hostlists | Yes, with network profiles and root module | **Root required**, avoids Android VPN slot | Broad control/automatic service policies; higher install/security burden; Manka documents that its auto-pick temporarily turns bypass off for all other apps while testing | Do not require for V1; optional future advanced build only |
| **F. Two apps or user toggles contours** | Separate proxy app | DPI app | No (or state can be lost on switching) | Depends | Friction; does not meet the requested seamless workflow | Reject as product behavior |

### Recommended observable flow

1. First run: user enables TG + DPI; grants Android's VPN consent; presses
   “Apply in Telegram” once. Telegram may show its own confirmation; app handles
   this with a `tg://proxy` intent and fallback copy/QR UX.
2. App reports **two separate states**: TG bridge listening/route health; DPI TUN
   established/active strategy. It does not treat a started service as proof of
   internet connectivity.
3. User sends/receives text, downloads and uploads a real file in Telegram.
4. User backgrounds this app and opens YouTube. Both services stay up; no per-app
   setting, project-settings change, restart, or contour toggle is required.
5. If Android has another VPN active, show a clear conflict and offer explicit
   replace / SOCKS-only / cancel. Never silently replace another VPN.
6. Repeat with Wi-Fi and cellular; include Telegram DC/media cases and actual
   YouTube playback, plus screen-off/Doze. A passing text-only run is not enough.

## Android TG ports inspected

| Project | What repository shows | Fit / caution |
|---|---|---|
| [crim50n/tg-ws-proxy-android](https://github.com/crim50n/tg-ws-proxy-android) | Native Kotlin MTProto bridge, WS/CF/TCP; foreground service, tile, boot-resume; route controls, diagnostics, tests. README explicitly says it is **not a device-wide VPN** and applies only after Telegram is configured; quick start applies local proxy via Telegram. | Strongest TG-only native-code/service-quality reference. No DPI contour. README discloses TLS certificate verification is disabled and direct/port-80 paths add no TLS; do not copy security assumptions blindly. |
| [ihtfw/tg-ws-proxy-android](https://github.com/ihtfw/tg-ws-proxy-android) | Kotlin MTProto port with WS pool, CF Worker/CF, H2 media, TCP fallback, FakeTLS, foreground service, boot option, connectivity/log screens and tests. | Rich protocol feature inventory; require current Android/cellular/device verification. |
| [Derigava/tg-ws-proxy-android](https://github.com/Derigava/tg-ws-proxy-android) | One app combines local TG-WS bridge + ByeByeDPI VPN/SOCKS5. README documents both active at once, YouTube/Discord by DPI, Telegram via local MTProto, one-tap proxy application, strategy tester, status/diagnostics, and explicit conflict handling for an existing VPN. Source includes `app/` + `dpi-runtime/`, native ByeDPI+HEV, TG runtime, tests. | **Closest product-shape reference.** Its stated routing excludes the host package from the VPN; so simultaneous services are proven as a design pattern, but does not establish that Telegram WS traffic is DPI-tunneled or that every cellular carrier supports media. Min API 24, ARM64 plus x86_64 in current Gradle config (verify on checkout). |
| [MushroomSquad/tg-ws-proxy-android](https://github.com/MushroomSquad/tg-ws-proxy-android) | Compose TG proxy plus copied ByeDPI preference/UI and VPN service. `VpnProtector` comments specify ByeDPI native SOCKS outbound sockets bypass TUN while TG proxy sockets go through VPN. README tells user to start both and apply proxy in Telegram. | Useful alternative for the harder shared routing experiment, but the repo's own `NOTICE.md` says much was LLM-assisted; independently audit code/licences/tests. Explicit `protect()` design is a key idea, not proof that a full two-engine route is loop-free on all Android versions. |
| [Manka](https://github.com/ivalushin0/manka) | Root module combines TG WS (Go), DPI engines, service-specific strategies/hostlists, network profiles and periodic selection; no Android VPN slot. | Most advanced automation comparison, but root-only and therefore not baseline-compatible. README explicitly warns that during strategy search bypass is off and other apps temporarily lose access. This conflicts with seamless in-use switching unless redesigned. |
| [LemoLev/tg-ws-proxy-ANDROID](https://github.com/LemoLev/tg-ws-proxy-ANDROID) and [tgwsp-android-rewrite](https://github.com/LemoLev/tgwsp-android-rewrite) | Older/experimental Android ports, including Python-based and Java rewrite variants. | Useful historical implementation ideas; activity and code maturity need separate audit before relying on them. |

## Upstream community record: issues / PRs worth carrying forward

| Source | State at check | Finding | Planning consequence |
|---|---|---|---|
| [Issue #1553](https://github.com/Flowseal/tg-ws-proxy/issues/1553) | Open; maintainer thanked the author | Community Android client link to Derigava; author describes Android UI, local MTProto, release sync, CI/tests and in-app updates. | Confirms upstream community recognizes Android ports, but Android support is not maintained in desktop core. |
| [PR #1353](https://github.com/Flowseal/tg-ws-proxy/pull/1353) | Closed, not merged | Android app/build proposal on Flowseal v1.10.4; author says CI + local Python/API34 instrumentation passed, but physical ARMv7, live Telegram/CF and production signing were unverified. | CI/emulator success is not a substitute for real-device/carrier tests; no official Android merge. |
| [PR #1509](https://github.com/Flowseal/tg-ws-proxy/pull/1509), [PR #837](https://github.com/Flowseal/tg-ws-proxy/pull/837), [PR #1252](https://github.com/Flowseal/tg-ws-proxy/pull/1252) | Closed, not merged | Maintainer response: desktop-only project, Android ports should be developed in their own repositories. | Our app must own Android integration and protocol maintenance. |
| [Issue #1655](https://github.com/Flowseal/tg-ws-proxy/issues/1655) | Open proposal; includes community test report | Android fork report: Wi-Fi/ethernet loaded media via direct route + CF fallback; on a mobile carrier with allowlisting, no Telegram IP was reachable, messages used CF but media did not. | Mandatory Wi-Fi **and cellular** tests; real file upload/download criteria; mobile-only TG fallback may need more than a successful local listener. |
| [Issue #1695](https://github.com/Flowseal/tg-ws-proxy/issues/1695) | Open proposal; maintainer questioned terminology; reporter clarified | Android Java-port report observed IPv6-first CF connections stalling at TLS; IPv4-first helped (not isolated from other changes). Reporter also found ordinary DC connections/media could fail via WS CF; discussed MTProto-over-HTTPS POST transport, per-host cooldown and limiting concurrent domain attempts (up to 141 connections observed). | Probe IPv4/IPv6 separately; distinguish WS/HTTP/H2 transports correctly; cap attempts and concurrency; treat these as hypotheses until reproduced. |
| [Issue #1701](https://github.com/Flowseal/tg-ws-proxy/issues/1701) | Open bug report | Report says a 30-second CF quarantine keyed by base domain can suppress all DCs after one timeout; logs could misleadingly say no fallback. | Key health/cooldown by route/DC (or actual `kwsN` hostname), expose skipped/quarantined state, prevent one endpoint taking all routes down. |
| [Issue #1700](https://github.com/Flowseal/tg-ws-proxy/issues/1700) | Open bug report | Report says HTTP/2 `GOAWAY error=0` was treated as fatal instead of graceful drain; all H2 channels on a lane could fail. | If H2 media is used, implement graceful GOAWAY/drain/retry and regression tests. |
| [PR #1633](https://github.com/Flowseal/tg-ws-proxy/pull/1633) and [PR #1597](https://github.com/Flowseal/tg-ws-proxy/pull/1597) | #1633 merged; #1597 closed, not merged | #1633 enables cooldown for failed CF Worker domains. #1597 proposed cooldown for bad CF proxy domains and a retry budget. | Reuse the *principle*: route-local quarantine + bounded fanout + backoff, not endless tight retry loops; distinguish accepted upstream behavior from an unmerged proposal. |
| [Issue #1608](https://github.com/Flowseal/tg-ws-proxy/issues/1608) | Open proposal, mixed reports in thread | Adding a custom CF Worker helped some users, failed or stopped messages for others. | Worker is an optional user-provided route, never the only fallback or implied fix. |
| [Issue #802](https://github.com/Flowseal/tg-ws-proxy/issues/802) | Open question | Discusses whether Android fork behavior can be detected/blocked based on request patterns. | Minimize bursty route fanout; privacy/security and traffic volume need explicit review. |

## Recommendation updated for this app

**Q1 recommendation:** use the established explicit local MTProto proxy (`127.0.0.1:1443`)
with one-tap `tg://proxy` setup, rather than transparent TG interception. Community
ports demonstrate this is the normal Android adaptation; no upstream evidence
found that transparent interception is necessary. But mark Q1 *provisionally
recommended, not closed*: validate link handoff and full MTProto handshake on
real Telegram Android versions and OEMs.

**Q2 recommendation:** two foreground services/contours can be enabled together;
DPI owns the app's single `VpnService` slot, TG owns its local listener. The app
must remain active after backgrounding. The product does not ask the user to
switch project settings between Telegram and YouTube. For the first run only,
Telegram proxy application and Android VPN consent are unavoidable system/client
actions. If the user expects Telegram's outbound relay itself to go through DPI,
that is a separate route-policy spike: protect ByeDPI engine sockets but not TG
bridge sockets, verify no loop, and retain a fallback. Default V1 matches the
reference combined pattern (TG-WS route + DPI VPN for other apps) and separately
validates cellular Telegram uploads/downloads.

**Auto-pick update:** keep trying until recovery, but not in a tight unbounded
loop. Repeated rounds should use route/strategy cooldown, bounded parallelism,
progressive backoff, a last-known-good candidate and a visible SEARCHING state.
Search must not silently tear down the active contour or pretend the network is
healthy. Live strategy changes should wait for a probe-backed winner and switch
atomically; avoid interrupting file transfers. Q3's no-winner traffic policy
(fail-open/last-good/base strategy) remains to be finalized with user.

## Adversarial engineering review: is there a “working strategy”?

The user's model is **mostly right**: a strategy is not an intrinsic binary “works/doesn't
work” property. ByeByeDPI's `30 successful endpoints / 70 attempts` is useful empirical
evidence, not proof of either 30% end-user functionality or failure. The ratio is
underspecified unless we know what the endpoints represent, whether failures were
DPI-caused, whether attempts were independent/repeated, and which capabilities matter.
A 30/70 candidate can be useful if it passes all critical capabilities and the other
40 checks are optional/unavailable; it can be unusable if one failure is the video
segment path, API, or preview host. A 50/70 today and 30/70 later can reflect CDN,
route, DNS/IPv6, carrier filtering or time variance—not necessarily a changed strategy.

### Why a flat success percentage is not enough

1. **Denominator problem:** 70 host checks are not equal user outcomes. A root page,
   thumbnail, comments API, manifest and actual `googlevideo` segment have different
   importance. Several hostnames may be aliases/CDN shards for one capability; counting
   them independently overweights that group.
2. **Causality problem:** timeout can be DNS, IPv6/TLS, endpoint outage, captive portal,
   rate limit, TLS certificate, the hostlist missing the request, or DPI. A strategy
   cannot repair every cause. Compare a no-desync baseline to the candidate on the same
   network and classify errors; don't reward/penalize a strategy for unrelated outages.
3. **Sampling problem:** one sequential pass is confounded by time and network changes.
   Repeat, interleave candidate and baseline probes, keep sample size/time window, and
   report uncertainty. Avoid launching dozens of simultaneous probes against the same
   endpoint/domain.
4. **Workload problem:** YouTube's user-visible outcomes include at least the capabilities
   the user named: service/API metadata, previews/thumbnails, comments, manifest/playback,
   and actual media segments/stream continuity. A TCP/TLS connect or a homepage response
   cannot certify video playback. Endpoint inventory and exact thresholds need versioned
   test data and device verification.
5. **Protocol/app problem:** browser/API probes are not identical to the YouTube app.
   Hosts, QUIC/UDP 443 vs TCP fallback, IPv4/IPv6, CDN assignment and account/region may
   change the path. Keep app-level playback as a release acceptance test.

### Proposed result model (not a single boolean)

For each **network × contour/profile × strategy × capability × transport family**, persist
small probe evidence: attempts, successes, failures by class, latency distribution, last
observed time, and baseline outcome. Do not store account content or user payloads.

| State | Meaning | Picker behavior |
|---|---|---|
| `UNTESTED` | No evidence on this network/profile | Probe it; do not call it failed |
| `SEARCHING` | No candidate currently meets the required capability policy | Keep bounded, backoff-controlled scans running; retain current/last-good route |
| `PARTIAL` | Some capability groups pass, at least one required group is unverified/failing | Show which features are degraded; not an overall “working” badge |
| `USABLE` | Required capabilities pass the chosen confidence/recency rule; optional checks may fail | Eligible for best-candidate selection |
| `DEGRADED` | Previously usable, recent evidence worsened | Keep current route while validating alternatives; then switch under hysteresis |

Rank **eligible** candidates by weighted capability coverage, repeated success and
latency/continuity. Never rank with raw `successes/attempts` alone. Critical capability
gates must be explicit (e.g. playback segment success is required for “YouTube video
works”; a high aggregate score cannot mask its failure). Thresholds, sample counts and
weights are Q11/Q16 policy, not guessed here.

For YouTube in particular, distinguish: metadata/page, preview image, comments, playback
manifest, media-segment download and sustained playback. It is plausible that a strategy
passes a proxytest but fails a real app; therefore both the existing SOCKS probe matrix
and E2E in `e2e/parallel-contours.md` are needed. The user's example 30/70 should display
as a capability vector plus evidence age/confidence, not “30% working.”

### What is lost by trying YouTube directly?

Assuming “direct” means **no DPI desynchronization**, the normal downside is the network's
existing behavior: YouTube may load fully, load only some components, stall, or time out.
The provider sees the ordinary connection metadata/route and may block, throttle, or
interfere; this test does not add a new encryption or privacy layer. It may spend data/time
on retries and leave a partially loaded page. It does not, by itself, damage the app or
permanently change settings. It can also be the correct baseline: if direct already works,
there is no reason to apply a disruptive strategy.

Do **not** equate “direct/no-desync baseline” with tearing down `VpnService` or switching
all device traffic outside the configured path. Recommendation: keep the DPI service alive
with a validated neutral/no-desync baseline when no candidate is yet eligible; continue
searching in the background. If a last-known-good strategy exists, retain it until a
replacement is adequately validated. Show “bypass not confirmed / searching” honestly.
This minimizes self-inflicted outages and avoids untested VPN-slot churn. Whether the
neutral baseline should be a real default ByeDPI config or bypassing TUN entirely is a
Q3 decision and must be tested for loop/safety; do not silently disable VPN. User can stop
search at any time.

### Strict adversarial decision on architecture

- **Recommend Variant A for the first release target:** TG's own local MTProto bridge +
  DPI's one system `VpnService`; run concurrently, with one-time `tg://proxy` handoff.
  It isolates failure domains and is the architecture documented by the closest combined
  Android fork. The user's no-settings-on-app-switch requirement is satisfied after setup.
- **Do not claim Variant A proves mobile TG media works.** The Android community issue
  #1655 reports text working while media fails on an allowlist carrier. Treat carrier
  upload/download as release criteria, not future polish.
- **Do not route the whole app through its own TUN by default.** Same-package proxy and DPI
  sockets can loop or bypass each other depending on `protect()` and package rules. If
  testing finds TG needs DPI treatment, run a narrow socket-level spike: protect only the
  ByeDPI engine's physical sockets; leave selected TG relay sockets eligible for TUN capture;
  prove loop-free DNS, IPv4, IPv6, network switching, and clean stop. MushroomSquad source
  has a relevant `VpnProtector` comment, but that is a lead, not sufficient proof.
- **Reject a two-VPN design:** Android has one active VPN slot. Our app owns at most one;
  a pre-existing user VPN requires explicit replacement, SOCKS-only mode or cancellation.
- **Reject root as V1 prerequisite:** Manka shows richer packet interception but requires
  root and documents outages during its strategy selection. It violates the no-root baseline
  and can interrupt the exact concurrent use case.

## Provenance links

- [Flowseal/tg-ws-proxy Android issues](https://github.com/Flowseal/tg-ws-proxy/issues?q=is%3Aissue+Android)
- [Flowseal/tg-ws-proxy Android PRs](https://github.com/Flowseal/tg-ws-proxy/pulls?q=is%3Apr+Android)
- [Derigava source](https://github.com/Derigava/tg-ws-proxy-android)
- [MushroomSquad source](https://github.com/MushroomSquad/tg-ws-proxy-android)
- [crim50n source](https://github.com/crim50n/tg-ws-proxy-android)
- [ihtfw source](https://github.com/ihtfw/tg-ws-proxy-android)
- [Manka source](https://github.com/ivalushin0/manka)
