# Automated, device-specific ByeDPI strategy search — research and design

**Checked:** 2026-11-25. Read-only review of the current ByeByeDPI upstream, relevant PRs,
active/adjacent forks and community tools. No community app was installed or run on the
user's device. All project claims below are attributed to their authors; none is our
real-network proof.

## Executive conclusion

The user's idea is feasible in a useful, bounded form, and the closest prior art is not
zapret2: it is the community [`dpifuzz`](https://github.com/CosmicIndustries/dpifuzz)
tool plus ByeByeDPI's candidate-test engine. `dpifuzz` already does a serious version of
*generate → validate → baseline → repeat-measure → rank only beyond noise → stop when
further search is uninformative*. It even documents a loop that emits mutations for the
Android app and ingests the app's results. A closed, unmerged ByeByeDPI PR #36 proposes
an on-device genetic search; an independent Android Strategy Generator makes candidates
but has no proxy/evaluation engine.

These projects validate the **shape** of the idea, not that it will find a video-working
configuration on this phone/network. Existing public solutions mostly score HTTPS/TLS
handshakes or static website checks. The user's key differentiator should be the **fitness
oracle**: test results must distinguish control-plane reachability from actual video-data
availability, and then learn a separate profile for each device/network context.

Recommended product: a persistent, resource-bounded local **search-and-learn loop**, not
an ever-growing list of hand-written configs, blind random flags, or an ML model trained on
guessed command syntax. Compare curated profiles, FlowZapret/ProxyTest-style sequential
preset sweep, dpifuzz-style legal mutations and PR #36-style evolution through one candidate
schema, validator, control set, resource budget and YouTube oracle. The baseline V1 test
runner is serial on the single DPI engine: snapshot
last-good, stop/start DPI for a candidate, measure downtime, then restore. This interruption
is permitted by the user only under a measured/bounded Q22 SLO; Telegram service, route and
real transfers remain continuously available. Keep last-good recoverable and surface restore
failure; isolated second-engine probing is an optional unproven feasibility spike.

## Community scan: what exists and what it actually proves

| Project / change | Status on 2026-11-25 | Useful contribution | Limit / implication for our design |
|---|---|---|---|
| [`dpifuzz`](https://github.com/CosmicIndustries/dpifuzz) | Public standalone Python tool; latest repo activity found 2026-07-26. Not an Android app or ByeByeDPI fork. README describes Android-app emit/ingest loop. | Stdlib async genetic search: mutate/crossover a structured strategy grammar; syntax/start validation against real ByeDPI; `doctor` measures no-proxy baseline and excludes targets that are currently unreachable; fresh engine process per observation; repeated observations/memoization; jitter/concurrency caps; noise band/tie policy and a stop verdict; network-tagged results and domain-list fingerprint. Explicitly says a flat leaderboard/no advantage is a valid result. | Fitness is **TLS handshake success**, not YouTube player/manifest/media segment or sustained playback. Local Linux/Python harness, not background Android scan. TLS-only oracle is cheap and useful for filtering the search space, but insufficient as final video capability. Static target list can age; baseline must be refreshed. This is a strong algorithm/protocol blueprint, not code to drop into APK. GPL-3.0; review license/provenance before reuse. |
| [`ByeByeDPI PR #36 — Evolution engine + UI`](https://github.com/romanvht/ByeByeDPI/pull/36) | Closed, **not merged**; no review verdict was found. | Proposes a foreground service, genetic mutation/crossover, per-network result storage, generation/time limits, and using prior best tests as parents. Demonstrates that on-device evolution has been explored directly in this app. | Fitness still uses success ratio/site coverage/command length, not actual video playback; candidate test runs a `NativeEngine` in proxy mode and the PR does not prove safe coexistence with the active tunnel or live video. Its “ML” score is a hand-coded feature heuristic mixed with empirical score, not demonstrated trained inference. Unit tests check parsing/mutation/scoring/population shape; the PR includes a prebuilt APK. No merged/device-network validation established by its status. Learn from the product idea; do not treat it as a validated implementation. |
| [`ByeByeDPI PR #40`](https://github.com/romanvht/ByeByeDPI/pull/40) and [#39](https://github.com/romanvht/ByeByeDPI/pull/39) | Open, not merged | Complete a known candidate sweep, apply only after a complete non-zero test; 22 proposed profiles, selected TCP/TLS ideas. | Ratio-based ranker; the existing test flow calls `ServiceManager.waitStop()` before candidate checks. It intentionally omits UDP/QUIC and hostlist mechanics. It is manual/one-shot candidate selection, not safe simultaneous active strategy search. |
| [`ByeByeDPI PR #37`](https://github.com/romanvht/ByeByeDPI/pull/37) | Open, not merged | Median-latency tie break and fresh TLS context to reduce session reuse/order effects. | Latency is a secondary preference among candidates that pass required capabilities, not a success substitute. |
| [`ByeByeDPI PR #41`](https://github.com/romanvht/ByeByeDPI/pull/41) | Closed/merged 2026-11-18 | Cleans broken strategy-list entries; #42 continues fixes. | Strategy banks are executable inputs with syntax/semantic failure modes; need parser/canonicalization/engine-start validation. |
| [`ByeByeDPI PR #42`](https://github.com/romanvht/ByeByeDPI/pull/42) | Open, not merged, updated 2026-11-24 | Fixes split-cancel, offsets, repeat syntax, TLS record values and dead flags. | Current upstream candidate data is not a frozen golden corpus. Validate every import and pin source/version. |
| [`ByeDPI Strategy Generator`](https://github.com/nope0183/ByeByeDPI-Strategy-Generator) | Small standalone Android app; 3 commits on 2026-11-18; its three visible Android release workflow runs reported failure. | Deterministic seeded generation and export of candidate flag strings; Android UI prototype. | README explicitly says it has no VPN and does not test strategy functionality; generation is combinatorial flag selection, not result-guided evolution. Its YouTube check is only `HEAD https://www.youtube.com`. Not evidence for strategy health. |
| [`FlowZapret`](https://github.com/stellareanna/flowzapret) | Active combined Android fork; README/source checked 2026-11-25. | Closest product-level integration: ByeByeDPI + HEV + local Telegram proxy, 22 adapted Flowseal presets, candidate test screen, signed/hash-checked component and preset updates. Its docs include a detailed zapret→ByeDPI mapping and explicitly document non-portable features. | README advertises “auto-selection”, but inspected `TestService` calls `ServiceManager.waitStop()` before sequentially testing profiles; inspected test UI shows ranked results and no autonomous genetic candidate loop. It uses ordinary site/TLS tests, not playback evidence. A component update mechanism can refresh presets, but it does not discover winners. Excellent source for mapping/update UX; not the desired search engine. |
| [`EwenLoy/ByeByeDPI-x-tg`](https://github.com/EwenLoy/ByeByeDPI-x-tg) | Active combined Telegram/DPI fork; repo pushed 2026-11-20. | Recent commits fix Telegram service restart/network changes, Cloudflare routes, proxy settings and rebuild time. Useful for studying two-contour lifecycle and diagnostics. | No strategy evolution/automated video scoring found in the inspected current repo/PR list; this is integration prior art, not a solution to the strategy-search problem. |
| [ByeByeDPI original proxy-test PR #4](https://github.com/romanvht/ByeByeDPI/pull/4) | Merged 2024 | Origin of prepared command-set testing plus GoogleVideo host tests. | Historical static domains and one-shot ranking are a seed, not sufficient current playback evidence; GoogleVideo edge names rotate. |

### dpifuzz — the strongest algorithmic prior art

The README explains three concrete sources of misleading scores: targets dead for reasons
unrelated to the candidate, configurations that fail to start but are counted as zero, and
single observations that over-rank lucky results. Its implementation addresses these with:

1. **Baseline / doctor.** Test each target without the strategy first; exclude targets that
   currently fail even without desync. This prevents DNS, remote outage or stale GoogleVideo
   hostnames from being blamed on every strategy.
2. **Legal candidates.** Parse a strategy into groups/options, mutate/crossover structure,
   normalize selected ordering constraints, and launch-check each candidate against the
   actual binary before scoring it.
3. **Fair repeated trials.** Run a fresh ByeDPI process for each observation (the README
   explains state/cache bleed as a ranking hazard), add small jitter, memoize by genome,
   and collect multiple observations.
4. **Stop honestly.** Estimate noise; report ties when score differences fit the noise band;
   stop when generations stop separating candidates. Empty config winning means “no
   measurable bypass needed,” not a reason to keep searching.
5. **Network-scoped evidence.** Do not average raw success across unlike networks; record
   ASN/medium and fingerprint the test-domain list. A shared profile is a warm start only;
   TTL and other route-dependent effects do not transfer reliably.

**What to adopt:** baseline/control doctor, validation, experiment IDs, repeated trials,
noise-aware stopping, result provenance and network-scoped history. `dpifuzz`'s fresh process
per observation is a useful experimental control, not proof that this app can host a second
native engine: inspected ByeByeDPI services share the `:native` process and `NativeSession`
has a singleton guard. **What not to copy unchanged:** Linux process orchestration, static
host list, scalar TLS fitness and unbounded desktop resource assumptions. Benchmark the
search method independently from its runtime strategy; V1 can use a serialized DPI restart
with rollback if Q22 is satisfied.

## Product strategy: discover, verify, use, learn

### A. Candidate sources and safe generator

- Import the bundled ~60 strategies as *seeds*, not a permanent closed universe. Add
  community submissions only with source/version/provenance, GPL/license review,
  canonical argument parsing and supported-engine version.
- Add small, typed primitives (e.g. allowed TCP split/disorder/fake/trigger parameters;
  separate UDP/QUIC family where the current native backend supports it). The generator
  produces candidates from an AST/grammar, not by joining arbitrary flags. Keep action
  order/group boundaries where semantics are order-sensitive; reject invalid ranges,
  duplicate/contradictory flags and unsupported feature combinations.
- Start with mutation of known candidates and a small controlled set of combinations.
  Use explore/exploit: retain last-known-good + distinct elites, explore nearby alternatives,
  then widen only when the current neighborhood stalls. Deduplicate canonically and
  launch-validate before any network probe.
- Every run records candidate ID/hash, grammar version, engine commit/version, network
  context, baseline/control, test suite version and timestamps. Community results are not
  silently mixed with current-device measurements.

### B. Device and network profile

The strategy is not “for the phone” alone. It is for a measured tuple such as:

`device/model + Android/API + engine build + active transport (Wi-Fi/cellular) + network/ISP context + time/route + YouTube capability suite`.

Use the user's own device as the primary acceptance target (per user instruction); test
Wi-Fi and cellular independently if both are in scope. Keep a local profile per distinguishable
network/transport and expire/revalidate it after network changes, an engine update or repeated
live degradation. Avoid storing plaintext SSID or logging visited domains; use an opaque local
network key or an explicitly consented coarse fingerprint. A profile trained on a different
carrier/ASN is a seed, not proof.

### C. Fitness must progress from cheap canaries to video evidence

**Stage 0 — route/control:** Verify Internet/DNS and direct/no-desync control. Record whether
failure is DNS, connect, TLS, timeout, HTTP rejection, IPv4/IPv6, or endpoint unavailable.
Do not penalize a strategy for a target that fails in the control run.

**Stage 1 — cheap candidate filter:** Parse/start validation, TCP/TLS handshake and a small
HTTP response from stable target classes (YouTube web/API and relevant GoogleVideo hosts,
not stale `rr1` names). Compare candidate and control on interleaved repeated trials.
This narrows hundreds of candidates without starting a video for each one.

**Stage 2 — media capability:** Where a stable, permitted test can obtain a fresh player
manifest and a small media segment/range, verify response status, bytes received, completion,
and timing through the candidate. Keep these as separate required capabilities. If the
provider/player API or signed URL is unstable, label the check unsupported/unknown rather
than treating homepage HTTP 200 as playback.

**Stage 3 — real YouTube playback on this device:** V1's selected minimum oracle is a
human-observed check in the official YouTube app on the physical target phone. Validate
preselected candidates in the foreground; record strategy/device/network, date, whether video
started, sustained playback/seek outcome and visible stalls, without capturing payload,
credentials or full URLs. A video that starts and then freezes must not pass. UI automation or
another harness is a later feasibility task, not a V1 assumption.

Use Stage 1 to prune; use Stage 2/3 to promote or revalidate only top candidates. An expensive
full playback test for every genetic child would consume data/battery, hit rate limits and give
temporally biased results. Randomize/interleave control and candidate checks, enforce cooldown,
cap concurrency, and include the empty/current-best strategy in every batch.

### D. What the TUN can and cannot tell us

With no TLS interception, a `VpnService` TUN can observe packet headers/flow tuples and
aggregate encrypted bytes, direction, packet sizes, timing, TCP flags/retransmission-like
patterns and UDP/443 activity. DNS/SNI mapping may help identify a GoogleVideo flow but is
not guaranteed (DNS cache, shared CDN IPs, QUIC, encrypted ClientHello and HTTP/3).

It **cannot** read the video payload or certify a complete media segment while TLS/QUIC
remains end-to-end encrypted. A sustained downlink byte rate is a useful live health signal,
not proof that YouTube decoded frames or that a segment completed correctly. Do not add a
root certificate/MITM proxy to inspect YouTube payloads. For positive playback proof, use a
controlled media probe or device-level playback outcome; for passive production monitoring,
use privacy-preserving aggregate flow telemetry and label its confidence accordingly.

Useful live hooks (all heuristic):

- count outbound request-like bytes followed by expected downstream bytes on recognized
  video endpoint flows;
- detect repeated short connections, resets, long silent intervals, retry bursts, and
  low/zero downlink after a playback-start window;
- compare the flow with the same network's baseline and recent known-good profile;
- distinguish no active playback / app paused from a degraded stream where possible.

Android does not expose YouTube's internal player state to an ordinary VPN app. V1 therefore
uses a human-observed official-app playback check as the promotion oracle; stable automation
is deferred. A future UI harness must be explicitly consented and validated against the manual
outcome. A WebView may use different networking/HTTP3 behavior from the native app. Do not
require Accessibility-service or notification-listener access as a hidden production dependency.

### E. Serial DPI maintenance window; Telegram continuity is the hard boundary

The user permits stopping/restarting the DPI engine during candidate tests. Therefore the
baseline design is not a fictitious zero-impact shadow lane: serialize candidates against the
single DPI engine, snapshot last-good config/runtime, measure the stop→ready outage, and
restore on every terminal path (success, failure, timeout, cancel, crash/process recovery).
Establish an enforceable numeric outage ceiling from target-device measurements before I04
ships (Q22); abort the round when the budget is exhausted and expose rollback failure. The
DPI/YouTube path may briefly go down during that bounded maintenance window.

The invariant that cannot be traded is Telegram: its process/service owner, listener, WS pool,
route, active relay sockets and real file transfers remain alive through repeated DPI stop/start.
Test with a real Telegram upload/download concurrent with candidate cycles. TG relay routing
through DPI TUN is unresolved (Q15); a TG-through-TUN route cannot be assumed safe during
serial restart without a proven no-break handoff.

A second native engine/process on a unique port and explicit underlying-network egress remains
an optional feasibility spike only. Upstream services run in `:native` and `NativeSession`
has a singleton guard; neither process nor socket isolation is established by a port number.
The spike must prove native-state isolation and no TUN recursion on-device before it can change
the baseline architecture.

ByeDPI and HEV do have UDP paths (`--udp-fake`/SOCKS5 UDP association and HEV's UDP relay
modes are present upstream), so YouTube may use HTTP/3/QUIC. Do not reduce fitness to TCP/443;
verify the selected build's UDP behavior and compare QUIC vs TCP fallback on the user's phone.

### F. Existing ProxyTest oracle is not trustworthy for promotion

In inspected `utility/SiteCheckUtils.kt`, `checkSiteAccess()` returns success without requiring
a 2xx status. Its body criterion is `declaredLength <= 0L || actualLength >= declaredLength`,
so unknown/non-positive content length passes without proving complete body consumption.
An `IOException` while reading the body is caught/suppressed; the response may still be
reported successful. Therefore the current ByeByeDPI ProxyTest can help locate reachable
sites, but its scalar result is not a sound evaluator for candidate promotion.

Build a transport-independent status/body/error classifier and exercise it with fake HTTP/SOCKS
servers: 2xx and redirect policy, 403/429/5xx, known complete and unknown-length bodies,
truncation, body read error, timeout and protocol failure. Record status class, redirect chain,
expected/received bytes where defined, completion state and error class. Unknown length is
not automatically a failure for every protocol, but cannot count as success without an
independent completion signal. Playback promotion still requires the official YouTube app
oracle; generic site checks remain triage only.

## What changes for zapret2

Nothing in this search strategy makes zapret2 an obvious V1 advantage. Lua programmability
could enlarge the action grammar and support packet-level actions unavailable in ByeDPI;
however it cannot improve strategy quality without an accurate oracle and isolated Android
packet path. Its Android ABI build still is not a rootless `VpnService` TUN integration.
First discover which concrete required video capability ByeDPI cannot achieve. Only if a
repeatable on-device failure maps to a missing engine primitive should we run a separate
zapret2/TUN feasibility spike. The policy learner and measurement system are valuable
regardless of engine.

## On-device experiment plan (user's device is primary)

This is a planned experiment, not a claim it has run. Run with the user's permission and
record phone model, Android/API, app build, route (Wi-Fi/cellular), coarse network identity,
DNS/IPv4/IPv6 and time. Never collect payloads/secrets.

1. **Capture controls:** direct/no-desync; current selected ByeDPI profile; a known valid
   profile if available. Check YouTube homepage/API, then actual 30–60s video playback,
   including mid-stream bytes/stalls. Repeat enough to estimate route noise.
2. **Baseline freshness:** run candidate-domain preflight without strategy and remove or
   tag failing endpoints; resolve a fresh set of video endpoints from actual session/control
   traffic rather than relying on fixed `rr1` hosts.
3. **Strategy benchmark:** compare curated/control, FlowZapret/ProxyTest-style sequential
   preset sweep, dpifuzz-style structured mutation and PR #36-style evolution on the same
   candidate grammar/schema, targets, no-desync controls,
   request/data/time budget, randomization and evaluator. Record quality, time-to-first
   qualified result, candidate invalid/start-failure rates, resource cost and rollback errors.
   Keep search-policy comparison separate from runtime/process-isolation claims. Attribute
   elapsed time to DPI stop/start/settle, queue, connect, TLS and body-read phases separately.
   Start with upstream-inspired 20 global / 2 per-provider HTTP concurrency, one broad-pass
   observation and finalist repeats; jitter requests, honor `Retry-After`, cool providers down
   on 429/503, and stop at explicit cellular byte/request caps.
4. **Serial device trial:** generate a small bounded batch (e.g. 12–24 diverse validated
   candidates as an experiment only). For each candidate, snapshot last-good, stop/start DPI,
   run cheap probes/classifier, then restore. Measure every downtime and enforce the Q22
   budget. Run an actual Telegram file transfer during repeated cycles; no isolated lane is
   presumed. Promote at an explicit trial boundary only after official YouTube app playback.
5. **Resource and repeat check:** record elapsed time, DPI outage/recovery, battery delta,
   radio estimate, CPU/memory, outbound requests/bytes, engine start/restore failures, data
   volume and TG transfer outcome. Repeat after Wi-Fi↔cellular/network change; do not reuse
   stale winner blindly.
6. **After first success:** maintain current profile and passive flow monitor. When repeated
   health signals degrade, schedule bounded low-priority revalidation/search, never rotate
   strategies per timer or in the middle of active traffic.

Initial batch sizes and durations above are experiment starting points only; tune from the
measured phone, power/data budget, and network. Do not adopt thresholds as product defaults
until the user's results establish them.

## Conclusions / gates

1. **Adopt dpifuzz principles, not necessarily its Python implementation:** no-proxy doctor,
   AST-based candidate evolution, start validation, fresh measurements, memo, repetitions,
   interleaving, noise-aware stopping and network-scoped corpus.
2. **Do not adopt the PR #36 “ML” implementation as-is:** it is closed/unmerged, uses a
   scalar site ratio and a hand-written feature score, and lacks verified live-video oracle.
3. **Candidate generator alone is not the feature.** The product moat is a trustworthy
   multi-stage YouTube capability oracle + safe, no-TG-interruption on-device runner.
4. **Run the actual target phone before choosing thresholds or engine.** The user has
   specified their device as the primary test target. General multi-device/OEM robustness
   becomes later coverage rather than a blocker for the first proof.
5. **Zapret2 remains conditional.** Decide only after an evidence-backed primitive gap and
   rootless TUN feasibility proof; an ML-sized adversary cannot be promised to be beaten by
   a static finite strategy bank.

## Sources inspected

- `CosmicIndustries/dpifuzz` README, Python source, `CONTRIBUTING.md`, sample result and
  mutation/measurement loop (clone at `/tmp/research/dpifuzz`, HEAD `fbbb2b4`).
- `romanvht/ByeByeDPI` PR #36 files and status (HEAD `11c513b`; closed, unmerged), PR #40,
  #37, #41, #42, #4 status/files.
- `nope0183/ByeByeDPI-Strategy-Generator` README/source/tests/workflow runs, HEAD from
  2026-11-18.
- `Steellwolf56/flowzapret` README, `docs/flowseal-mapping.md`, `TestService.kt`, test UI,
  component update code and strategy assets (repo alias `stellareanna/flowzapret`).
- `EwenLoy/ByeByeDPI-x-tg` recent commits/PR list (latest inspected commit `d89df18`).
- ByeDPI and HEV upstream README/source: UDP association and fake-UDP code paths; no device
  performance result implied.
