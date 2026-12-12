# Strategy automation, zapret2 ROI, Android stack & CI/CD

**Checked:** 2026-11-25. GitHub PRs/files/docs + current First-Agent planning branch.
This note is research and recommendation, not implementation evidence. Main product
requirement remains: Telegram local MTProto contour and YouTube/hostlist DPI contour
run concurrently. Strategy search must be possible in the background without interrupting
Telegram access.

## Current I05 policy addendum — 2026-12-05

The earlier serial-production maintenance-window fallback in §1 is superseded. Candidate
scans require an isolated ByeDPI lab process/config/listener (`127.0.0.1:1081`) while the
production worker and `127.0.0.1:1080` stay untouched. The second process and its physical-
underlay/no-TUN-loop route are a required, not-yet-proven device feasibility gate; if it cannot
be proved, stop and replan rather than silently stopping production for a scan. A separate
production recovery switch remains gated by Q50/Q3. The updated boundary is captured in D3.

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
  second `VpnService` or acquire another VPN slot. Current I05 requires a separate candidate
  ByeDPI lab process/config/listener; its target sockets must be explicitly routed to the
  intended physical underlay and protected from TUN recursion, with CPU/socket/radio use
  capped. This is a feasibility gate, not assumed solved by starting a coroutine or native
  process.
- When the user disables the contour or Android still suspends/reclaims work, persist the
  run/candidate cursor and expose PAUSED/RESUMING state; do not falsely mark an incomplete
  candidate round failed or successful. Product policy for scans without an active VPN is
  a separate implementation question.

- **Telegram stays connected and continues text/file transfer while candidate scans run.**
  Add an E2E that uploads/downloads a Telegram file during an entire scan, including
  app-background and screen-off behavior.
- **Current I05 policy (2026-12-05):** candidate scans must use the required separate,
  bounded ByeDPI lab process/config/listener while production remains active and unchanged;
  prove native-state isolation, physical-underlay routing, no TUN recursion and resource
  behavior on the target phone. This feasibility has not yet been demonstrated. If it cannot
  be proved, stop and replan; a serial production stop/restart is not an authorized scan
  fallback. A degradation-triggered production canary is a separate Q50/Q3 decision and must
  state any unavoidable connection reset honestly.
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

### Recommendation (historical; superseded by the user decision recorded in §8)

1. At the time of this earlier review, treat **ByeDPI + HEV + `VpnService`** as the leading no-root candidate, not a confirmed dependency, until Q26 closes the engine/strategy-ecosystem decision.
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
| DPI engine | **Pinned upstream C/NDK** candidate (ByeDPI + HEV; Q26 pending) | This may avoid reimplementing packet desync/TUN tunneling. Keep JNI boundary narrow and typed at Kotlin edge only after a backend-specific contract is selected. |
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
5. Emulator smoke on API 29 (minSdk) + one current API: app launch, service lifecycle,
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
| D2 | First DPI engine = ByeDPI at `e2684772fbda45f2ff4fc220922a010370534216`; no zapret2 runtime in V1 | Engine/revision DECIDED by user (Q26); HEV/TUN adapter remains open under Q28 |
| D3 | I05 candidate scans require an isolated ByeDPI lab process/config/loopback port while production remains untouched; no scan may stop or switch the live strategy. A separate production recovery switch is still gated by Q50/Q3. | **Current boundary:** separate process/port is required but unproven on-device; the earlier serial-production-restart baseline is superseded. Prove native-state isolation and physical-underlay/no-TUN-loop on Nothing Phone (3a), otherwise stop/replan; do not fall back silently. Q50 still gates automatic admission/switching. |
| D4 | PR CI deterministic; live network acceptance separate manual/self-hosted run | Recommended |
| Q17 | Would an optional root-required advanced edition be acceptable in a future increment if ByeDPI cannot cover an evidence-backed required capability? | DECIDED: separate future backend only after a demonstrated no-root capability gap; no root in V1 |
| Q18 | For failed scan, may DPI/YouTube temporarily use neutral/no-desync baseline while search continues? Telegram must remain connected. | DECIDED: retain last-good; otherwise neutral/no-desync TUN + explicit bypass-unconfirmed state while bounded search continues |
| Q19 | Which distribution target owns release/CD: GitHub APK, F-Droid, Play, or multiple? | DECIDED: user's OSS GitHub APK first, manual installation accepted; F-Droid/Play lowest priority. Choose latest stable targetSdk at implementation/release; APK signing/CD mechanics belong to I05. |

## 6. Engine/ecosystem recheck — 2026-11-25 (Q26; engine decision superseded by §8)

The earlier recommendation needs a source-state and compatibility correction before a
backend is treated as selected.

### Upstream status is not the same as release cadence

- `hufrea/byedpi` is **not abandoned**: GitHub's current `main` was updated through
  2026-11-04 (`e2684772...`), including upstream changes in October and November. But the
  latest published release/tag is still `v0.17.3` (`7efde1b...`, release dated
  2025-09-22). The exact `v0.17.3...main` comparison is 48 commits ahead; `main.c` and
  `proxy.c` have substantial changes. Therefore “the repository has not changed for a
  year” is inaccurate, while “the last tagged release is about a year old” is accurate.
  The proposed v0.17.3 gitlink was stale relative to current upstream and must not be
  silently shipped; neither should unreviewed `main` be pinned just because it is newer.
- `bol-van/zapret` v1 remains maintained for fixes, but its own README says the v1 feature
  line is EOL and directs new work to `bol-van/zapret2`. `zapret2` is actively developed
  (current release/repository state checked 2026-11-25) and is the meaningful comparison,
  not a fresh integration of zapret v1.
- `hev-socks5-tunnel` is a separate TUN-to-SOCKS transport component, not a DPI strategy
  engine. Its upstream is active and publishes Android bindings. It may still be useful
  with a SOCKS-based engine, but it does not make ByeDPI and Zapret strategies compatible.

### They are strategy ecosystems, not interchangeable config formats

- ByeDPI describes itself as a **local SOCKS proxy** and documents its own option grammar
  (`--split`, `--disorder`, `--fake`, `--tlsrec`, and related options). Its README links
  bol-van/zapret under “additional information about DPI, sources of ideas”; it does not
  state that it executes Zapret profiles or guarantees config compatibility. Android ByeDPI
  apps' public `proxytest_strategies.list` files contain command-token strategy lines in
  ByeDPI's dialect, including repeated operations, negative offsets and group/auto controls.
- Zapret v1 profiles use a different packet-engine configuration model (`--dpi-desync`,
  split-position/fooling and related flags). zapret2 replaces many fixed C strategies with
  named Lua functions over packet/payload dissections and per-profile arguments.
- Thus **a ByeDPI strategy file is not directly loadable by Zapret/zapret2, and a Zapret
  profile is not directly loadable by ByeDPI**. Some concepts (fake, split, reorder,
  TLS-record shaping) overlap, but packet-vs-stream boundaries, state, option semantics,
  sequence/TTL/IP manipulation and engine capabilities differ. A curated semantic
  translation might be possible for a subset; it must be audited and independently tested,
  not represented as file compatibility.
- Q24's app-owned typed JSON boundary remains sound, but its current proposed engine ID,
  flag map and tests are ByeDPI-specific and cover only a strict subset. They cannot be
  called “community strategy import” until tested against an actual representative file
  from the user's intended channel/source. For example, the public Android corpus includes
  negative fake positions, `-A` group transitions and `{sni}` templates outside the
  current Q24 allowlist. The safe choices are a typed, explicit supported subset with
  clear rejection, or a separately audited translator; arbitrary shell parsing remains
  out of scope.

### Android data-plane fit

- ByeDPI's SOCKS boundary naturally fits the settled no-root app path: explicit Proxy can
  consume its loopback SOCKS listener; VPN can route `VpnService` TUN through a
  TUN-to-SOCKS component such as HEV. This is an architectural fit, not proof of correct
  lifecycle or traffic behavior. The exact Android app integrations reviewed call into
  upstream native code, but their patterns do not automatically establish safe, restartable
  parser state or truthful readiness for this project.
- zapret2's documented Linux path feeds packets to `nfqws2` through iptables/nftables
  NFQUEUE (and uses platform packet interception on other supported systems). The Android
  workflow's ability to compile binaries or netfilter libraries is not equivalent to an
  ordinary app's no-root `VpnService` access to those queues. Reusing zapret2 while retaining
  this product contract would require a proven TUN packet-ingress/egress adapter or a
  rearchitecture and a replan; just compiling `nfqws2` is insufficient.

### Recommendation pending user decision

At the time of this 2026-11-25 review, **ByeDPI + HEV** was the leading no-root candidate,
not a selected engine. This recommendation was superseded by the user's 2026-11-26 decision
recorded in §8: ByeDPI exact commit is selected; HEV is not selected yet.


## 7. Community profile source audit — 2026-11-25 (Q26 follow-up)

The user's strategy examples and the requested Zapret comparison were checked against
upstream/community source files, not inferred from option names. This is source-format
research only; no Android build, runtime, or bypass efficacy was tested.

### Observed Zapret-family profiles

- `Flowseal/zapret-discord-youtube/general.bat` invokes Windows `winws.exe` and composes
  multiple `--new` rules. The checked-in rules include UDP/443 QUIC fake with six repeats
  and a QUIC payload blob; Discord UDP/STUN fake rules; TCP Discord `multisplit` with
  sequence overlap/pattern; Google-specific `multisplit`; general TCP 80/443 rules with
  hostlist includes/excludes and IP-set excludes; and UDP/TCP game traffic rules with
  separate IP sets, protocol filters, cutoff and payload blobs. Exact spellings and grouping
  are in that source file; they are not ByeDPI flags or a generic one-strategy string.
- `bol-van/zapret/config.default` (Zapret v1) sample `NFQWS_OPT` contains separate TCP
  rules for HTTP fake+multisplit and TLS fake+multidisorder, split positions and fooling
  controls, plus UDP/443 fake repeats, scoped through hostlists. Its example service settings
  enable/route traffic to `nfqws`; this is distinct from Flowseal’s Windows `winws` wrapper.
- `bol-van/zapret2/config.default` sample `NFQWS2_OPT` uses L7 filters and payload
  selectors (`http_req`, `tls_client_hello`, `quic_initial`) with Lua actions such as
  `fake` (named blobs and TCP MD5/sequence arguments), `multisplit`, `multidisorder`,
  and per-rule `--new` boundaries. This demonstrates a different Lua strategy grammar,
  not Zapret v1 config compatibility.

These are representative configuration examples only. Flowseal's `.bat` is a Windows
`winws.exe` launcher with list/blob assets and platform assumptions; the upstream Zapret
config examples use the corresponding `nfqws`/`nfqws2` packet interception model. Neither
source proves it can be passed directly into Android `VpnService`, or that its profile can be
converted to the other engine without a defined semantic subset and tests.

### User's ByeByeDPI examples and current V1 boundary

The user supplied a ByeByeDPI-style profile with a `-j:"...CIDR..."` network range list and
compound flags such as `-f2+nmh -t3 -An -o1+hm`, and a sequence
`-d1 -s1+s -r1+s -e1 -m1 -o1+s -f-1 -t2 -a1`. Preserve order, compounds and repeat
semantics if supporting that dialect; do not split/normalize flags by guesswork. In particular,
`-j` introduces IP/CIDR scope, conflicting with settled Q9 domain-only I02 and its rejection of
CIDR/IPSet. Q24's provisional ByeDPI allowlist also does not cover these full constructs.
Therefore this exact example is **not currently importable**: any V1 importer must give a
visible, reasoned unsupported result and retain last-good. Supporting `-j` would require the
user to revise Q9 and new scope/security/routing acceptance; it must not be auto-translated
into Zapret `--ipset` or silently discarded.

### Relevance to the approximately two-day first-release target

A new Zapret2-to-Android data plane is not substantiated as a two-day implementation: the
checked Linux path is NFQUEUE-based, while the product contract is no-root TUN, and a TUN
adapter, Android NDK integration, lifecycle/readiness, engine-side safe validation, profile
import, and device traffic tests are not present. A Zapret v1 port would still need an adapter
and is a poor long-term bet given its EOL feature line. ByeDPI + a proven TUN-to-SOCKS bridge
is the narrower no-root candidate, but current upstream drift, lifecycle API, exact supported
community syntax, safe validator, Android ABI build and device tests remain open; the
two-day target does not waive them. No option can honestly be called release-ready from this
source audit.

**Practical decision frame:** if the first APK in two days is the hard constraint, choose a
strictly scoped, evidence-backed no-root implementation and defer unsupported profile
constructs; ByeDPI + HEV is the leading candidate to spike, not a selected or proven engine.
If first-class Zapret/zapret2 profile fidelity is the hard requirement, keep Q26 open and
replan the data plane and release date rather than claim a quick compatible import. Do not
ship two engines in V1 to paper over the mismatch.

Telegram proxy transport is a separate settled product requirement: the Telegram contour
uses an **MTProto proxy** handoff/bridge. This requirement does not select or define the DPI
engine, Zapret/ByeDPI profile format, or DPI transport. Q1's real-device message and media
acceptance remains pending.

**Sources reviewed (2026-11-25):**
- `https://github.com/Flowseal/zapret-discord-youtube/blob/master/general.bat`
- `https://github.com/bol-van/zapret/blob/master/config.default`
- `https://github.com/bol-van/zapret2/blob/master/config.default`
- User-provided ByeByeDPI command examples in the current conversation.


## 8. User decision and follow-up research — 2026-11-26

### Engine decision

The user selected upstream ByeDPI at the fixed current-main snapshot
`e2684772fbda45f2ff4fc220922a010370534216` (the source revision used in the attached
round-two research). Treat this as an immutable pin, **not a floating `main` branch** and not
the older `v0.17.3` tag. This closes Q26's engine-family/revision choice, but it does not
close Q24's selected-SHA typed schema/validator work, Q25 lifecycle design, Android NDK/ABI
build, or actual traffic acceptance. The old v0.17.3 allowlist, sentinel-validation hypothesis
and test fixtures must be re-audited against the chosen commit before use.

### HEV is a transport choice, not an engine dependency by definition

In Proxy-only mode ByeDPI exposes its own local SOCKS service; HEV is not inherently needed.
For the product's `VpnService` mode, Android TUN IP traffic needs a bidirectional TUN-to-SOCKS
(or equivalent) adapter before it can traverse that SOCKS listener. HEV is a plausible existing
candidate, but this decision does not mandate it. At present no demonstrated defect or benefit
justifies spending scope on a broad alternative survey. The focused next action is to inspect
HEV's exact Android API, build/licensing, routing/protect behavior and lifecycle against this
app's contract; compare another adapter only if HEV fails a named requirement. Q28 tracks this
choice. Proxy-mode work can be evaluated separately from VPN-mode transport.

### Zapret strategy conversion boundary

The user is open to converting Zapret strategies into the format accepted by ByeDPI **if a
need arises**. Treat this as permission for future, evidence-triggered engineering—not
permission to import or heuristically translate `.bat`, `--dpi-desync`, Lua or shell strings
at runtime. First use ByeDPI-native, app-owned typed strategies. If a reproducible required
capability gap motivates conversion, choose a named source strategy, identify the relevant
semantics, map only what ByeDPI can represent into its audited typed schema, explicitly list
lossy/unmappable operations, validate with the pinned ByeDPI engine, and test the resulting
profile on the target network/device. Do not claim equivalence just because a conversion
parses. Q9 remains domain-only; `-j` CIDR/IPSet is still unsupported unless the user separately
reopens that decision.

### Updated zapret2 feasibility caveat

The user's attached round-two research identifies an open Shizuku + AOSP test-TAP packet-egress
PoC with a reported IPv4/TCP round-trip. This narrows the earlier statement: it is too strong
to say every rootless packet-egress avenue is impossible. However, the PoC is ADB-shell-backed,
not ordinary `VpnService` privileges; its result has not been reproduced here, and it does not
prove full zapret2 ingress/egress integration, strategy parity, checksum/TTL/UDP behavior, or
compatibility across this app's Android/OEM range. It is an optional future feasibility track,
not a reason to replace the selected ByeDPI V1 engine.

**Current gate:** Q26 engine decision is recorded. I02 remains blocked on re-auditing the exact
ByeDPI SHA under Q24, resolving the safe lifecycle contract under Q25 and, before VPN slice 2,
choosing/testing the TUN adapter under Q28. No Android build, data-plane experiment or bypass
efficacy test is claimed by this research update.


## 9. Selected ByeDPI lifecycle and HEV adapter source audit — 2026-11-26

This is a static source audit to follow the user's decisions (Q25: try an in-process patch
first; Q28: inspect HEV first). Sources were downloaded from immutable commit archives, not
built or executed. It does not close Android build or traffic acceptance.

### ByeDPI `e2684772fbda45f2ff4fc220922a010370534216`

- `main.c` defines process-global `struct params params`; `parse_args()` mutates it,
  allocates strategy groups/mempools and uses libc `getopt_long()` globals.
- `clear_params()` frees many owned allocations, but does not reset the full `params` struct
  to its initial defaults, group counter/masks or getopt state. Calling CLI `main()` repeatedly
  or relying on `clear_params()` alone is not a safe reusable parser contract. The engine's
  visible `--version` still prints `17.3`, so it cannot prove the exact pinned commit at runtime.
- `parse_args()` can perform filesystem reads for file-valued host/IP-set/fake-data options.
  Keep the V1 typed allowlist closed; support inline values only where their parser behavior is
  audited, and never let imported profile data supply paths. `parse_offset()` still needs
  stricter app-side canonical validation: values such as a recognized `+` modifier with no
  numeric prefix can be accepted as position zero; upstream parser success alone is not a
  sufficient schema oracle. Re-audit all chosen flags against this SHA before final Q24 map.
- `proxy.c` has process-global `server_fd`/result fds; `run()` installs SIGPIPE/SIGINT/SIGTERM
  (and SIGHUP) handlers and enters a blocking event loop. `on_cancel()` only shuts down the
  global listening fd. This is not an in-process lifecycle API. `conev.c`'s event loop does
  expose a break condition internally, but there is no owner-safe external wake/stop surface.
- **Q25 option A remains viable only as a small, single-owner patch with explicit proof**: use
  one lifecycle mutex/owner; canonical typed args; fresh parser state and deterministic cleanup;
  no process-wide signal ownership; a thread-safe loop wake/stop mechanism; bind/readiness
  result; join and listener release before reuse. Add validate-then-start and repeated
  validate/start/stop tests. If achieving this needs a broad global-state rewrite, pause and
  return with a scoped B-vs-C comparison instead of calling it a small patch.

### HEV candidate `867e1e59dcf30ed75c0ee840991e441539fafb92`

- The public API accepts the app-owned TUN file descriptor (`hev_socks5_tunnel_main(...,
  tun_fd)`) and routes TUN traffic through configured SOCKS5; it exposes a blocking run function
  plus `hev_socks5_tunnel_quit()`. Android NDK build files and all four common ABIs are present.
  This is a strong architectural fit for the VPN contour, not a demonstrated app integration.
- Upstream's JNI wrapper is a process singleton. `TProxyStartService()` reports success after
  creating the worker thread, before config parsing/TUN initialization/SOCKS readiness is known;
  `TProxyIsRunning()` reports the worker flag, not a successful data plane. Stop requests quit
  and joins the worker, which is useful, but truthful READY/error propagation requires an app
  wrapper or a small audited JNI patch. The native core also has global state; do not run two HEV
  instances concurrently. This product needs only a single VPN owner.
- Public C API includes a string-config entry point, but stock JNI accepts a path. Prefer the
  string API or generate a fixed app-private config so presets cannot control arbitrary paths.
- **Compatibility decision (updated 2026-11-25):** upstream `Application.mk` uses
  `APP_PLATFORM := android-29`; the prebuilt AAR manifest declares `minSdkVersion="29"`.
  User explicitly chose to raise product minSdk to 29, superseding the earlier API 28 policy.
  This removes the declared-floor mismatch but does not prove runtime compatibility or approve
  HEV; keep the API 29+ device/emulator build and data-path gate.
- Upstream CI builds with NDK r27d and produces an AAR, but that CI result is not this app's
  build. HEV's source tree has submodules for its task system, YAML and lwIP dependencies; pin
  their exact gitlinks, include MIT notices, and reproduce a native build in our own Actions job.
  No such build or AAR integration ran in this workspace.

### Decision status after audit

Q25's chosen direction (patch in-process first) is technically plausible but the lifecycle
seam is not yet implemented or proven; Q24 still needs the exact-SHA typed schema and safe
validator. Q28's HEV-first choice is supported at the API/topology level; user resolved the
manifest-floor policy by choosing minSdk 29. **HEV is not yet approved for V1** because its
readiness wrapper, our own NDK build and end-to-end data path remain unverified. Proxy-only
mode can use ByeDPI directly and need not wait for HEV.

**Primary source links:**
- ByeDPI `main.c`: https://github.com/hufrea/byedpi/blob/e2684772fbda45f2ff4fc220922a010370534216/main.c
- ByeDPI `proxy.c`: https://github.com/hufrea/byedpi/blob/e2684772fbda45f2ff4fc220922a010370534216/proxy.c
- ByeDPI `conev.c`: https://github.com/hufrea/byedpi/blob/e2684772fbda45f2ff4fc220922a010370534216/conev.c
- HEV `hev-main.c`: https://github.com/heiher/hev-socks5-tunnel/blob/867e1e59dcf30ed75c0ee840991e441539fafb92/src/hev-main.c
- HEV `hev-jni.c`: https://github.com/heiher/hev-socks5-tunnel/blob/867e1e59dcf30ed75c0ee840991e441539fafb92/src/hev-jni.c
- HEV `Application.mk` and Android CI: https://github.com/heiher/hev-socks5-tunnel/tree/867e1e59dcf30ed75c0ee840991e441539fafb92


## 10. ByeDPI CLI grammar smoke on the selected SHA — 2026-11-26

The selected source archive was host-compiled with its own Makefile (`make -C <source> -j2`;
GCC), solely to distinguish parser acceptance from listener startup. Compilation completed,
with an existing `kavl.h` `-Warray-bounds` warning reported through `mpool.c::dump_cache`;
this is not an Android build or a resolved source defect.

Using loopback bind `127.0.0.1:1` (which fails with `Permission denied` in this unprivileged
sandbox) as a sentinel after argument parsing produced these observations:

| Input | Observed result | What it establishes |
|---|---|---|
| `--split=+nmh` | Reached listener bind (`Permission denied`) | Parser accepted it; it did not reject the trailing `h` after the two modifier positions it interprets. Do not accept raw input as lossless. |
| `--split=foo` | `invalid value: -s foo` before bind | A clearly malformed value is rejected. |
| `--fake=-1` | Reached listener bind | Signed negative fake offset is syntactically accepted by this SHA. |
| `--split=2+hm` | Reached listener bind | Host-relative plus midpoint grammar is syntactically accepted. |
| `--split=2+nmh` | Reached listener bind | Same trailing-character permissiveness as above. |

The parser consumes only a small fixed modifier prefix; `+nmh` does **not** prove that all
three letters were honored. Its current interpretation uses the `n`/`m` prefix and leaves the
trailing `h` unused. In a typed model, represent the intended offset/anchor/region explicitly,
then emit a canonical string; reject the ambiguous compound until the user/source semantics are
resolved. Preserve `-1` through a signed integer field if accepting the corresponding tested
behavior; do not coerce it to positive one. Keep `--auto` group state, `--ipset`, paths, cache
files and arbitrary fake data outside V1 until separately audited.

**Evidence level:** host compile + CLI parser/startup-boundary smoke only. It does not certify
parser memory safety, Android NDK compatibility, validation side-effect freedom, correct packet
semantics or DPI bypass. The app must call a new safe library API, not this CLI main.


## 11. Low-friction ByeDPI strategy import audit — 2026-11-26

### There is a CLI dialect, not an upstream preset bank

The selected `hufrea/byedpi` source tree exposes its CLI options and parser but does not
contain `proxytest_strategies.list`. Two publicly inspectable downstream Android corpora are:

- `romanvht/ByeByeDPI` at `ee87264e3bab779d3c23e41e11c45d5f8189faec`,
  `app/src/main/assets/proxytest_strategies.list` (60 lines).
- `EwenLoy/ByeByeDPI-x-tg` at `d89df181ff86e2096fa4f21efb70980245435c4d`,
  same asset path (60 lines).

These are downstream examples, not an official hufrea strategy catalog; their app/source
licenses differ and must be reviewed before bundling data. Prefer an importer that lets users
bring a supported line or file and converts it to our typed model, rather than copying either
corpus wholesale into the APK.

### Compatibility coverage measured against pinned source

A host-built `ciadpi` at the selected ByeDPI SHA was run against all 120 lines after adding
`--ip 127.0.0.1 --port 1`. The restricted port caused every syntactically accepted line to
exit at `bind: Permission denied` before serving; all 120 lines reached this bind failure.
This is only CLI parser acceptance, not proof the operation is semantically intended, works
on Android, or bypasses DPI. Representative corpus features include:

| Construct | romanvht | EwenLoy | Import consequence |
|---|---:|---:|---|
| `-A` reactive fallback/group boundary | 23/60 | 23/60 | Include typed group boundaries and supported triggers to avoid rejecting a large fraction; keep this engine-local fallback distinct from I04 search. |
| `{sni}` after `-n` fake-SNI option | 14/60 | 17/60 | Treat only this exact token as an app-side placeholder; bind a validated target hostname during a test. Upstream core itself does not substitute `{sni}`. |
| Signed negative strategy offsets | 25/60 | 25/60 | Model signed positions explicitly; preserve `-1`, never coerce it positive. |
| Offset modifiers | 50/60 | 53/60 | Model anchor/region/repeat/step separately; do not store composite strings. |
| `-S`/`--md5sig` | 3/60 | 7/60 | Preserve as a recognized but capability-conditional feature until the Android build/kernel proves support; no silent drop. |
| `-j`/`--ipset` | 0/60 | 0/60 | Not needed by these reference corpora; continue to reject under domain-only Q9. |

The lists also contain `-a` UDP fake count, `-Q` fake-TLS mode, `-M` HTTP modifiers, `-O`
fake offset, TTL/TLS version and TLS-record operations. These have corresponding options in
the pinned parser and must be represented in the selected typed AST if they are part of the
chosen reference corpus. Unsupported global/process options, arbitrary file paths and listener
controls remain outside import scope.

### Conversion contract recommendation (accepted as the low-friction direction)

1. Accept a simple established format: one ByeDPI CLI argument line per named profile.
   Tokenize with a small deterministic grammar; never call a shell or execute substitutions.
2. Parse against an option table pinned to the selected SHA. Produce app-owned typed JSON/AST
   with canonical engine id/version/full SHA, ordered operations, group boundaries, typed
   values, source URL/revision/hash and conversion diagnostics. Keep original line as inert
   provenance only, not as the runnable representation.
3. Preserve exact upstream **effective** semantics. The pinned parser's `parse_offset()` reads
   at most two modifier characters after `+` and can ignore a trailing suffix. If importing a
   line such as `+nmh`, normalize it to the actual effective typed meaning only with a visible
   warning showing the ignored suffix; do not infer that the suffix was intended to be ignored
   if the source corpus documents otherwise. Test canonical lowering against the pinned engine.
4. Accept typed group rules for the native `-A` fallback syntax used by the source corpora, with
   only recognized triggers and no arbitrary priority. This is a profile's own ordered fallback
   behavior; it does not implement or replace I04 autonomous candidate search/monitoring.
5. Resolve only the exact `{sni}` token using a separately validated test target hostname. Reject
   unknown placeholders, malformed quoting, listener flags, filesystem inputs, IP-set/CIDR,
   unrecognized options or type/range violations atomically; retain the prior last-good profile.
6. Gate `-S` through an explicit Android capability test; if unavailable, report the profile as
   unsupported on that device rather than strip `-S` and claim compatibility.
7. Add corpus tests from both source revisions: record supported, normalized-with-warning and
   rejected entries; verify ordered AST round-trip; run each accepted AST through safe native
   validation without listener/network side effects; then prove the real caller request path.
   These are future acceptance tests, not yet implemented or run.

**Superseded 2026-12-10:** INV4 was amended to additionally admit a typed white-SNI **pool** form of fake-SNI (literal domains, engine picks one randomly per fake — `CT-I05-3.4`, renumbered 2026-12-12); rule 5's `{sni}`→target binding remains in force for the placeholder form.

This direction favors reuse of existing ByeDPI strategies with little hand-editing while keeping
the executable authority boundary typed and auditable. It does **not** promise that every
third-party list has the same dialect or license, nor that a syntactically valid line works on
every Android kernel/network.

**Sources:**
- https://github.com/hufrea/byedpi/tree/e2684772fbda45f2ff4fc220922a010370534216
- https://github.com/romanvht/ByeByeDPI/blob/ee87264e3bab779d3c23e41e11c45d5f8189faec/app/src/main/assets/proxytest_strategies.list
- https://github.com/EwenLoy/ByeByeDPI-x-tg/blob/d89df181ff86e2096fa4f21efb70980245435c4d/app/src/main/assets/proxytest_strategies.list
- https://github.com/romanvht/ByeByeDPI/blob/ee87264e3bab779d3c23e41e11c45d5f8189faec/app/src/main/java/io/github/romanvht/byedpi/services/TestService.kt
