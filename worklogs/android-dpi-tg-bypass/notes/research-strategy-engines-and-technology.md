# Strategy automation, zapret2 ROI, Android stack & CI/CD

**Checked:** 2026-11-25. GitHub PRs/files/docs + current First-Agent planning branch.
This note is research and recommendation, not implementation evidence. Main product
requirement remains: Telegram local MTProto contour and YouTube/hostlist DPI contour
run concurrently. Strategy search must be possible in the background without interrupting
Telegram access.

## 1. ByeByeDPI auto-strategy PRs: useful prior art, not an accepted design

| PR | GitHub state | What it proposes / evidence | Adopt / reject / caution |
|---|---|---|---|
| [ByeByeDPI #40](https://github.com/romanvht/ByeByeDPI/pull/40) and [#39](https://github.com/romanvht/ByeByeDPI/pull/39) | Both open, unmerged, currently dirty | One-shot button in the ProxyTest UI. Runs the full existing strategy test, then applies the best only if the run completed and at least one request succeeded; interrupted/failed/zero-success run leaves config unchanged. Changes the candidate bank from roughly 60 entries to 22 proposed profiles, including TCP/TLS-oriented Zapret-style variants. It explicitly omits UDP/QUIC, ipset, hostlist and per-protocol features because ByeDPI has no equivalent. Adds result-selection/parser unit tests; PR #40 reports Kotlin compile/debug checks but skipped NDK on its environment and no live network result. | **Take**: auto-apply only after a complete run; never replace config on cancellation/failure; translate only supported TCP/TLS mechanics. **Do not treat as background live auto-switch**: TestService calls `ServiceManager.waitStop()` while trying profiles, so the running DPI engine is stopped during the batch; there is no persistent monitor/auto-recovery. In our architecture Telegram must remain independent and available throughout. |
| `bestSuccessfulStrategy` in #40 | Same as above | Chooses the largest raw `successCount / totalRequests`, then larger success count. A 1/1 strategy can beat 90/100; no min sample, critical-capability gate, baseline comparison or confidence/recency threshold is present. | Use as a compact baseline for UI/manual ranking only, not the final “usable strategy” policy. Our Q16 capability evidence model is intentionally stronger. |
| [ByeByeDPI #37](https://github.com/romanvht/ByeByeDPI/pull/37) | Open, unmerged | Uses median latency as a tie-break after completed state, success percentage and count. Measures through full response, per-site median then per-strategy median; creates a fresh `SSLContext` per check to avoid TLS-session reuse/order bias. Its author notes first-strategy cold DNS and that equal-score strategies may be measured against different site samples. | **Take carefully**: latency is useful only after comparable success/required-capability gates; keep sample sets and warm/cold DNS visible. Do not let a faster broken media route outrank a slower usable one. |
| [ByeByeDPI #35](https://github.com/romanvht/ByeByeDPI/pull/35) | Open, maintainer declined current shape | Adds “test saved strategy/all” inside command history. Maintainer agrees idea is useful but requests that history only launch the existing test screen with selected strategies; progress/results belong to one test UI, not duplicated in history. Author reports device test on Android 16, but PR is not merged. | **Take the ownership lesson**: one probe workflow/UI/state owner; history/profile list passes a selection into it, does not reimplement testing UI. |
| [ByeByeDPI #41](https://github.com/romanvht/ByeByeDPI/pull/41) | Merged | Fixes strategy-bank entries with invalid positions/order, ineffective/dangling flags and fake args; PR description says execution could vary depending on send timing. | **Take as an engineering gate**: strategy bank needs parser/semantic validation + native dry-run/known vectors. Do not ship a bank because it parses as text. |
| [ByeByeDPI #42](https://github.com/romanvht/ByeByeDPI/pull/42) | Open, unmerged | Further fixes for split-cancel, offsets/repeat syntax, TLS record values and dead flags in `proxytest_strategies.list`. | Confirms strategy-data quality is an ongoing risk; track and validate upstream data rather than assuming every upstream profile is sound. |

### Background search without interrupting Telegram

The upstream one-shot auto-pick deliberately waits for the running ByeDPI engine to
stop before running test candidates. That can interrupt DPI/YouTube, but in our accepted
architecture the TG MTProto bridge is a separate service and the selected default relay
route is independent/direct rather than through DPI TUN (Q15). Target-device route and transfer
proof remains part of Q1. Any future selective DPI routing must preserve TG availability through
DPI restarts with a proven no-loop/no-break design. Therefore
the hard requirement is:

- While the user has enabled the VPN contour, attach the bounded scan coordinator to the
  app's already-running user-visible foreground-service lifecycle; it must not start a
  second `VpnService` or acquire another VPN slot. A separate candidate ByeDPI engine may
  be needed, but its target sockets must be explicitly protected from TUN recursion and
  its CPU/socket/radio use capped. This is a feasibility gate, not assumed solved by
  starting another coroutine or native process.
- When the user disables the contour or Android still suspends/reclaims work, persist the
  run/candidate cursor and expose PAUSED/RESUMING state; do not falsely mark an incomplete
  candidate round failed or successful. Product policy for scans without an active VPN is
  a separate implementation question.

- **Telegram stays connected and continues text/file transfer while candidate scans run.**
  Add an E2E that uploads/downloads a Telegram file during an entire scan, including
  app-background and screen-off behavior.
- DPI/YouTube interruption is not yet a user-decided requirement. Better design: run a
  separate, bounded candidate test engine while current DPI remains active, but only if
  socket protection proves no TUN recursion and it does not contend excessively for CPU,
  memory, sockets or radio. If that is not feasible, a DPI-only maintenance/restart is
  tolerable only if Telegram remains independent and status is truthful. Never imply the
  auto-pick is zero-interruption until the test proves it.
- The TG relay-through-DPI idea (Q15) would couple the contours and invalidate the above
  guarantee unless we solve make-before-break routing. Keep it out of the default design.

## 2. Zapret → zapret2: ROI for this Android product

### What changes in zapret2

The [zapret2 manual](https://github.com/bol-van/zapret2/blob/master/docs/readme.md)
describes `nfqws2` as a packet engine whose DPI actions are largely expressed as Lua
functions over structured packet/protocol dissections. This is substantially more
programmable than a fixed command bank: per-payload/profile scripts can compose custom
fakes, splits, packet mutations and protocol logic. That is a genuine **research and
rooted-engine option** if ByeDPI's primitive set becomes the limiting factor.

### What PR #18202 actually is

[Flowseal/zapret-discord-youtube PR #18202](https://github.com/Flowseal/zapret-discord-youtube/pull/18202)
was checked 2026-11-25: **open, not merged**, 31 files, ~6,119 additions/~293 deletions.
It replaces Windows `winws` with `winws2`, the WinDivert DLL with the zapret2-patched
one, and migrates many `.bat` profiles into Lua/zapret2 form. The PR description says
this was not a finished solution, requires human review/coordination, some batch
translation used AI and may be wrong. The thread discusses `altorder` having no direct
replacement, loading fake payloads through `blobs.lua`, config-file/command length,
which fake payloads should be included, and a later zapret2 update changing Lua/API
behavior. A later comment points to a fix in commit `8511a718` for a service restore bug.

**Verdict on ROI:** high for the Windows zapret-discord-youtube project, because the
maintainers could replace its engine and own a Lua strategy bank. **Low for the default
no-root Android app as a direct dependency/port.** Flowseal PR #18202 is a Windows
migration, not an Android integration proposal, and remains unmerged.

### Important Android boundary

zapret2's own GitHub workflow cross-compiles Android binaries for armv7, arm64, x86 and
x86_64 using the NDK, LuaJIT and Android-patched netfilter queue libraries. That is
**compile-time Android support**, not a no-root `VpnService` engine. Its packet ingress
uses NFQUEUE/iptables or platform-specific interception; the manual calls for root/shell
and `CAP_NET_ADMIN` for NFQUEUE and notes Android build/runtime limitations (for example,
`@config_file` is unsupported in the Android version). Ordinary Android `VpnService`
provides a TUN fd, not a kernel NFQUEUE binding. A no-root integration would need a
substantial packet-ingress/egress adapter and correctness proof, or a rearchitecture;
shipping the APK's `nfqws2` executable alone would not intercept traffic.

### Recommendation

1. Keep **ByeDPI + HEV + `VpnService`** as the no-root DPI data plane for the first release.
2. Continue studying zapret2's per-payload strategy ideas and Flowseal's migration
   decisions; translate only concepts with a verified ByeDPI equivalent. A Lua strategy
   does not translate mechanically to a ByeDPI flag list.
3. Do not add zapret2 binaries, LuaJIT, NFQUEUE glue or a generic multi-engine plugin
   framework to V1. Those enlarge APK, attack surface, test matrix and maintenance without
   satisfying an unproven requirement.
4. Keep an optional **rooted backend** as a separate future product decision (Q17) only if
   the user accepts root and real-device evidence shows the no-root engine cannot meet
   required profiles. It must be its own increment and routing contract, not an invisible
   replacement for the current VPN contour.
5. Raise the “zapret2 backend” decision only when we have a concrete gap: named required
   capability, reproducible failure under a well-tested ByeDPI strategy, and evidence that
   zapret2 solves it on Android hardware. That is the ROI gate.

## 3. Stack recommendation

### Select Kotlin for the Android product layer; retain upstream C where it is the engine

| Concern | Recommendation | Why |
|---|---|---|
| Android UI, lifecycle, VpnService, notifications, storage | **Kotlin/JVM** | Android-native APIs and foreground/VPN service lifecycle; directly matches ByeByeDPI's Kotlin integration patterns and the Android fork examples. Kotlin's compiler supplies static type checking; use sealed types/value classes for contour, routes, strategy IDs and outcomes. |
| Telegram MTProto→WS bridge | **Kotlin/JVM initially** | JCA/Conscrypt crypto, sockets, TLS and coroutines are already available; can keep bridge tests/JVM logic separate from Android UI. Porting protocol logic is independently testable against upstream vectors. |
| DPI engine | **Pinned upstream C/NDK** (ByeDPI + HEV) | This avoids reimplementing packet desync/TUN tunneling. Keep JNI boundary narrow and typed at Kotlin edge. |
| Python | **Not the Android runtime** | Python is an excellent fit for the user's First-Agent automation repo, but shipping this app's core via Python/Chaquopy adds another runtime/packaging/service/debug layer and does not eliminate the native DPI engine. Use Python only for optional offline repository tools if a measured need appears. |
| Rust / all-C++ rewrite | **Not for V1** | Adds JNI/NDK and ownership/build complexity while existing C engine and Android Kotlin precedent already cover the hard boundary. Revisit only after a benchmark or concrete safety/performance gap. |
| Flutter/React Native | **Not recommended** | VpnService, foreground services, native sockets and JNI would still need substantial Kotlin/Java plugins; a cross-platform UI does not simplify this Android-only data plane. |

This is a stack proposal, not a complete module map. Avoid creating a generic engine
interface for one implementation. At the first vertical slice, keep pure policy/protocol
logic in testable Kotlin/JVM source where that reduces Android mocking; add module
boundaries only when a real use/test boundary requires them.

### Static typing and mutation tests

- **Type checking:** `compileDebugKotlin` / Gradle compilation is the mandatory Kotlin
  type-check gate. Android Lint catches Android API/manifest issues. `detekt` and
  `ktlint` are code-quality/style checks, not type checkers. Do not claim that lint is a
  type checker or that successful compilation proves runtime behavior.
- **Mutation testing:** target high-risk deterministic Kotlin logic first (MTProto
  parsing/framing, strategy scoring/capability gates, config validation, service state
  transitions). PIT is the JVM candidate. A Kotlin-specific plugin
  [dan323/pitest-kotlin-plugin](https://github.com/dan323/pitest-kotlin-plugin) was found
  on 2026-11-25; its README says PIT 1.30.2+, JVM 17+, filters compiler-generated/inlined
  mutants and adds Kotlin mutators. It is a recent tool and should be evaluated in a
  small isolated JVM proof before adopting; don't assume Android Gradle plugin classes,
  coroutines or inline-heavy code will yield a meaningful score. Record denominator,
  no-tests/no-coverage/equivalent mutants and exact target/test selection.
- **Native C:** compile with warnings, add C-level protocol/engine tests where feasible,
  fuzz parsers/binary framing, and use manual kill checks for critical JNI wiring. Do not
  claim Kotlin mutation score covers C or the packet data plane.
- **Network tests:** fake servers/test vectors are deterministic CI evidence. Real TG,
  YouTube, carrier DPI and media-transfer acceptance remain device E2E, not PR CI claims.

## 4. Proposed CI/CD path (planning only)

### Pull-request CI (fast, deterministic)

1. Validate Gradle wrapper/dependency locks and license/notice changes.
2. `./gradlew lintDebug testDebugUnitTest compileDebugKotlin` (type + Android lint + JVM
   tests); run `detekt`/`ktlint` only after decisions on exact tools/rules.
3. Build native libraries through CMake/NDK for the supported ABI set (baseline proposal:
   `arm64-v8a`; `x86_64` for emulator; confirm APK-size/compat tradeoffs in I02).
4. Build a debug APK; no signing credentials for PR builds.
5. Emulator smoke on API 28 (minSdk) + one current API: app launch, service lifecycle,
   VPN consent/revoke, mocked local proxy handshake. Emulator is not carrier/DPI proof.
6. Run focused mutation task on changed pure Kotlin/JVM policy/protocol packages when
   stable; schedule broader mutation/fuzz suites nightly if full mutation is too slow.

### Release/CD (protected)

- Release tag → full unit/static/native/emulator matrix → assemble signed APK/AAB in a
  protected environment → checksums + release notes + SBOM/license notices → publish to
  GitHub Releases; store publishing only after Q13 (Play/F-Droid/channel decision).
- Signing keys/secrets are unavailable to untrusted fork PRs. Never print secrets in
  build logs. Keep debug and release application IDs/signing separated.
- Add an explicit manual/self-hosted device-provider E2E workflow for TG text+file,
  YouTube capability checks, both contours concurrently, and background/Doze. Do not let
  routine CI depend on public sites or equate an emulator passing with bypass success.

### Vertical-slice CI first, not “build theater”

The first runnable app slice should exercise one complete observable path, for example:
Home action → foreground service → ByeDPI proxy ready on loopback → state/notification
visible → stop and clean shutdown. Then grow to permission → `VpnService` TUN → one
controlled network probe → visible result. Every slice must include its own tests and
verify command; later CI gates become required as the corresponding artifact exists.

## 5. Decisions / open gates

| ID | Recommendation | Status |
|---|---|---|
| D1 | Product runtime = Kotlin/JVM + pinned C/NDK DPI engine; no Python/Flutter/Rust V1 | Recommended; record as roadmap decision after user confirms |
| D2 | First DPI backend = ByeDPI + HEV via VpnService, no zapret2 runtime | DECIDED V1 no-root; root backend is separate future feasibility only after named capability gap (Q17) |
| D3 | Auto search may serially stop/restart DPI; Telegram service/route/active transfers must remain uninterrupted. Measure/bound DPI downtime (Q22); second-engine isolation is optional/unproven. | User explicitly permits DPI restart subject to Telegram preservation; exact device route and downtime SLO remain to prove |
| D4 | PR CI deterministic; live network acceptance separate manual/self-hosted run | Recommended |
| Q17 | Would an optional root-required advanced edition be acceptable in a future increment if ByeDPI cannot cover an evidence-backed required capability? | DECIDED: separate future backend only after a demonstrated no-root capability gap; no root in V1 |
| Q18 | For failed scan, may DPI/YouTube temporarily use neutral/no-desync baseline while search continues? Telegram must remain connected. | DECIDED: retain last-good; otherwise neutral/no-desync TUN + explicit bypass-unconfirmed state while bounded search continues |
| Q19 | Which distribution target owns release/CD: GitHub APK, F-Droid, Play, or multiple? | DECIDED: user's OSS GitHub APK first, manual installation accepted; F-Droid/Play lowest priority. Choose latest stable targetSdk at implementation/release; APK signing/CD mechanics belong to I05. |
