---
Ledger-for: RM-android-bypass
type: EVIDENCE
append-only: true
---

# EVIDENCE ledger — android-dpi-tg-bypass

Append-only. Never rewrite; supersede with new entry carrying `supersedes:`.
Types: FACT · DERIVED · LOOKUP · GUESS · FAILED · GAP · PRESERVE · DECIDED.
Format: `E<n>  <TYPE>  <statement>  [<provenance>]`

## I01 — Research session (2026-11-25)

E1  FACT  ByeByeDPI is Kotlin, minSdk 21/target 34, ByeDPI C lib + hev-socks5-tunnel
    via CMake, `:native` process, Messenger protocol NativeEngine↔NativeSession.
    [verified: ByeByeDPI@ee87264 app/build.gradle.kts, cpp/CMakeLists.txt,
    services/NativeSession.kt, services/NativeEngine.kt]
E2  FACT  ByeByeDPI has VPN+TUN and Proxy-only modes, per-app split, QuickTile,
    BootReceiver autostart, CMD+UI editors, DomainLists with built-in sync,
    command history (40, pinned), import/export, proxytest matrix probe.
    [verified: services/ByeDpiVpnService.kt, ByeDpiProxyService.kt,
    utility/DomainListUtils.kt, utility/HistoryUtils.kt, services/TestService.kt]
E3  FACT  ByeByeDPI proxytest uses SOCKS5 HTTP check with declared-vs-actual length
    oracle, semaphore concurrency 20, defaults N=1/timeout 5s, strategies from
    assets/proxytest_strategies.list (~60 lines), sites from proxytest_*.sites.
    [verified: utility/SiteCheckUtils.kt, services/TestService.kt:loadSettings]
E4  FACT  tg-ws-proxy is Python asyncio MTProto proxy 127.0.0.1:1443, handshake
    SHA256(prekey+secret) AES-CTR, DC/media from dc_idx, WS to
    kws{dc}.web.telegram.org/apiws, fallback CF-worker→CF→TCP, pool per DC,
    balancer + hourly CF domain refresh, FakeTLS ee-secret, tg://proxy dd/ee links.
    [verified: tg-ws-proxy@3fc8b9e proxy/tg_ws_proxy.py, bridge.py, config.py,
    balancer.py, pool.py, cf_websocket.py, fake_tls.py, utils.py]
E5  FACT  zapret-discord-youtube is Windows winws+WinDivert bundle, ~25 general*.bat
    strategies, lists/list-general.txt (59) + list-google.txt (22) + list-exclude.txt (129),
    ipset files, bin/*.bin fake payloads, service.bat manager, test zapret.ps1 +
    targets.txt + hyperion DPI checkers (TCP 16-20).
    [verified: zapret@cf018db general.bat, general (ALT).bat,
    general (SIMPLE FAKE).bat, general (FAKE TLS AUTO).bat, lists/, service.bat,
    utils/test zapret.ps1, utils/targets.txt]
E6  FACT  Planning topology + feature-planning skill source is
    first-agent-dev/First-Agent-dev@arena/a8316e90-first-agent-dev
    worklogs/planning-topology-and-executable-contracts-loop + knowledge/skills/feature-planning.
    [verified: clone 2026-11-25, notes/artifact-schema-and-grammar.md,
    knowledge/skills/feature-planning/SKILL.md]
E7  DERIVED  Zapret/winws not portable to Android (WinDivert/kernel); only
    hostlist/strategy/test methodology ports, translated to ByeDPI flags.
    [from E5 + Android VpnService constraint]
E8  DERIVED  TG bridge must be Kotlin port (no Python on Android); test vectors
    from tg-ws-proxy/tests are the oracle. [from E4]
E9  DERIVED  Auto-pick/auto-switch is new layer; inputs are proxytest matrix (E3),
    targets.txt/DPI checkers (E5), fallback stats/balancer (E4). [from E3+E4+E5]
E10 LOOKUP  Full ByeDPI flag semantics need hufrea/byedpi README (submodule empty
    in shallow clone). Flags inferred from ByeDpiProxyPreferences.kt + UISettings.kt.
    [I02 must vendor submodule]
E11 GUESS  Telegram Android can reach 127.0.0.1 MTProto proxy in another app
    (variant A). Unproven — Q1 blocking spike. [assumed, needs device test]
E12 DECIDED  Two contours (TG + DPI) independent; DPI engine = ByeDPI+hev;
    TG starts as explicit MTProto proxy + tg://proxy (variant A). [roadmap, INV1/INV6]
E13 DECIDED  Invariants INV1–INV7 + CT-cards drafted in notes/invariants-and-contracts.md;
    Q1–Q14 + RK1–RK8 tracked in notes/open-questions.md. [I01]
E14 GAP  No code yet (I01 is research-only). I02 detailed SLICE plan blocked on Q1–Q4.
    [→ I02]
E15 PRESERVE  Upstream clones in /tmp/research are evidence only, not vendored.
    Do not copy upstream code without licence check (MIT) + attribution. [I01]
E16  FACT  I01 artifact set is complete: research, invariants/contracts, Q/RK tracker,
    ledger, increment plans I01–I05, README index. I02 active; no app code written.
    [workspace audit 2026-11-25]
E17  LOOKUP  Android port survey: crim50n/tg-ws-proxy-android@a59980d is native Kotlin TG-only;
    ihtfw/tg-ws-proxy-android@9603b85 is Kotlin TG port; Derigava/tg-ws-proxy-android@d1f577e
    documents TG local proxy + ByeByeDPI VPN simultaneously; MushroomSquad/tg-ws-proxy-android@0b9f1b2
    contains TG + ByeDPI VPN and selective native socket-protect comments; Manka@a58bd96
    is root-only with service-specific engines and warns selection temporarily disables bypass.
    [repo README/source inspection, 2026-11-25; detailed comparison in notes/research-android-forks-and-community.md]
E18  LOOKUP  Flowseal Android history: PR #1353 (Android build) closed unmerged; #1509/#837/#1252
    also not merged, maintainers say desktop-only; issue #1553 links Derigava; #1655 reports
    Android Wi-Fi media working but cellular allowlist case messages-only/media failure;
    #1695 reports Android IPv6-first CF TLS timeouts, ordinary/media route gaps, unbounded
    fanout; #1700 H2 GOAWAY handling issue; #1701 shared-domain quarantine issue.
    [GitHub issue/PR API and comments checked 2026-11-25; research doc carries direct URLs]
E19  LOOKUP  Community proposal status: PR #1633 merged (CF Worker cooldown); PR #1597 closed
    without merge (bad-domain cooldown/retry budget proposal). Keep statuses distinct.
    [GitHub API checked 2026-11-25]
E20  DECIDED  User acceptance: Telegram text + send/upload/download file and YouTube must work
    concurrently after one-time Telegram proxy application + Android VPN consent; switching
    apps/backgrounding must not require changing this project's settings or toggling/restarting
    contours. User explicitly wants strategy selection to continue until a successful strategy.
    [user response 2026-11-25; CT-PAR1–3, INV5]
E21  DECIDED  User selected minimum Android API 28 (Android 9+). [user response 2026-11-25; Q4]
E22  DERIVED  Best researched V1 shape is independent local MTProto bridge + one DPI-owned
    VpnService; recommend one-tap tg://proxy once, then simultaneous background operation.
    Whether TG relay sockets also traverse DPI TUN stays Q15; reference combined apps do not
    prove cellular/media success. [E17+E18+E20; provisional Q1/Q2 recommendation]
E23  DECIDED  Auto-search does not stop after one unsuccessful round; use bounded concurrency,
    cooldown/progressive backoff, retain last-good/current route and visible SEARCHING state.
    No tight retry storm or mid-transfer strategy replacement. No-known-good traffic behavior
    remains OPEN in Q3. [E19+user response E20; INV5]
E24  GAP  Q1 remains unproven at device level (Telegram app handoff, background lifetime,
    actual message/media transfer on Wi-Fi+cellular); Q15 relay-to-TUN policy also unproven.
    [community issues are reports, not our test evidence]
E25  FACT  User challenges binary “working strategy”: ByeByeDPI ranks a strategy bundle
    using successes/attempts over many hosts; 30/70 may still support a real task and
    observed 50/70→30/70 variation is possible. User asks what direct/no-bypass loses.
    [user response 2026-11-25; Q3/Q16]
E26  DERIVED  Strategy usability is capability-, network-, transport- and time-dependent;
    a flat ratio can hide critical YouTube failures (metadata/preview/comments/manifest/
    media segments/playback) or overcount redundant optional hosts. Compare repeated,
    interleaved candidate probes against no-desync baseline; classify non-DPI errors;
    represent UNTESTED/SEARCHING/PARTIAL/USABLE/DEGRADED with configurable gates.
    [E25 + ByeByeDPI proxytest behavior; notes/research-android-forks-and-community.md]
E27  DERIVED  Direct/no-desync baseline does not add a new privacy/encryption layer:
    service may load, partially load, stall, or be blocked/throttled; it may expose ordinary
    connection metadata and waste time/data on retries, but should not itself damage app
    state. Recommended while searching: keep VPN/service alive on neutral/last-good route,
    continue bounded probes; do not disable TUN or switch live traffic through every candidate.
    [E25+E26; recommendation, Q3 pending user decision]
E28  DECIDED  Auto-search continues after a failed round but uses cooldown, bounded parallelism,
    progressive backoff and SEARCHING state; evidence model is capability-based, not a single
    binary/percentage. Numeric required gates remain Q16 OPEN. [user response E20+E25; INV5]
E29 DECIDED User constraint: strategy search runs in background without interrupting Telegram;
    TG bridge and text/file transfer must remain available throughout a complete scan, including
    app background. This does not yet mean continuous execution during Doze is guaranteed;
    Android may defer work, so progress/state must persist and honestly report pause/resume.
    DPI/YouTube fallback behavior remains Q3/Q18. [user response 2026-11-25; CT-PAR4/CT-AUTO7]
E30 LOOKUP ByeByeDPI #40/#39 are open/unmerged and implement a one-shot “best completed
    proxytest” selection by raw success ratio/count, applying only after a complete run;
    tests stop the current ByeDPI service before candidate tests. #37 is open/unmerged and
    proposes median latency tie-break + fresh SSLContext; #41 merged strategy-bank cleanup,
    #42 open/unmerged further syntax/semantic fixes. Useful workflow patterns, not our
    product evidence or a background-safe design. [GitHub API/files checked 2026-11-25;
    notes/research-strategy-engines-and-technology.md]
E31 LOOKUP Flowseal zapret-discord-youtube PR #18202 is an open/unmerged Windows migration
    (winws→winws2, WinDivert/Lua/script changes), author says it is not finished; no upstream
    approval or Android proof. zapret2 upstream includes Android NDK ABI builds, but nfqws2
    depends on NFQUEUE/netfilter ingress, not Android VpnService TUN; rootless adapter remains
    unproven. [GitHub PR/API, bol-van/zapret2 docs/Makefile/workflow checked 2026-11-25;
    research-strategy-engines-and-technology.md]
E32 DERIVED Recommended V1 stack: Kotlin/JVM Android control/UI/bridge + pinned ByeDPI/HEV
    C/NDK data plane; zapret2 remains research/future rooted-engine candidate pending named
    capability gap and device feasibility. PIT Kotlin plugin is a candidate only; pilot before
    gate. CI recommendation distinguishes deterministic PR checks from real network/device
    acceptance. These are proposals, not user-approved implementation choices. [E30-E31 +
    Android architecture; research-strategy-engines-and-technology.md]
E33 DECIDED User specifies primary testing on their own physical device. Q1 real-device spike
    should target that phone; multi-OEM coverage is later robustness, not initial acceptance.
    [user response 2026-11-25; Q1/Q20]
E34 LOOKUP `CosmicIndustries/dpifuzz` (HEAD fbbb2b4, last push found 2026-07-26) is the
    closest strategy-search prior art: structured mutation/crossover of ByeDPI args, baseline
    doctor, candidate startup validation, fresh process per observation, repeated memoized
    TLS-handshake scores, noise-aware ranking/stopping, per-network/domain fingerprints, and
    documented Android app emit/ingest loop. It does not itself execute on Android and its
    fitness is TLS handshake, not video media/playback. Python stdlib; GPL-3.0.
    [clone/read README, dpifuzz.py, CONTRIBUTING.md 2026-11-25; research-automated-strategy-search.md]
E35 LOOKUP ByeByeDPI PR #36 (head 11c513b) is closed, unmerged, no review verdict found;
    proposes foreground genetic search, mutation/crossover, network profile persistence.
    Fitness is success ratio/site coverage/command length; its claimed “ML” includes a
    hand-coded command-feature heuristic. Candidate evaluation starts NativeEngine in Proxy
    mode; no proof of coexistence with live TUN or playback-grade validation. PR includes an
    APK binary; unit tests cover generator/scoring shapes. [GitHub API/files/head source checked
    2026-11-25; research-automated-strategy-search.md]
E36 LOOKUP `nope0183/ByeByeDPI-Strategy-Generator` (3 commits 2026-11-18) emits deterministic
    ByeDPI config candidates but README says it does not run the proxy or test strategies;
    YouTube check is HTTP HEAD only. Its visible release workflow runs failed. `EwenLoy/
    ByeByeDPI-x-tg` recent commits address combined-app Telegram lifecycle but no evolution
    logic was found in inspected current PR list. [GitHub clone/API checked 2026-11-25]
E37 FACT ByeDPI upstream has SOCKS5 UDP association and `--udp-fake`; HEV SOCKS5 TUN has
    UDP relay modes. Thus the TUN/video measurement plan must include HTTP/3/QUIC path, not
    only TCP TLS. TUN telemetry can observe flow metadata/byte counts but not certify encrypted
    video segment completion or decoded frames. [hufrea/byedpi README/main.c/proxy.c; HEV
    README/source; notes/research-automated-strategy-search.md]
E38 DERIVED Strategy search should follow a multi-stage oracle: baseline/control and launch
    validation, cheap TLS/HTTP canaries, then media and physical-device playback checks for
    promotion. Passive TUN byte flow is only a heuristic; no payload decryption/MITM.
    [E34+E37; Q20 recommendation, research-automated-strategy-search.md]
E39 LOOKUP `Steellwolf56/flowzapret` combined app (README/source checked 2026-11-25) has
    22 mapped Flowseal presets, signed/hash-verified component updates and a test screen.
    Its README says “auto-selection”; inspected TestService still stops current service with
    ServiceManager.waitStop() then runs the profiles sequentially; inspected UI presents test
    results, with no genetic search loop. Useful mapping/preset-update prior art, not safe
    shadow search or playback-grade validation. [clone README, docs/flowseal-mapping.md,
    app/src/main/java/com/flowzapret/services/TestService.kt and test UI]
E40 DERIVED ByeByeDPI explicitly excludes its own app package in VPN blacklist/disable
    configuration; whitelist mode routes only selected apps. The DPI native service uses a
    dedicated `:native` process. This makes a second candidate engine/process on a unique port
    a plausible way to probe without TUN recursion or stopping the live engine, but the
    current `NativeEngine`/native globals and actual target-device routing need an isolation
    spike. [ByeByeDPI AndroidManifest.xml, ByeDpiVpnService.kt, NativeEngine.kt; source checked
    2026-11-25; Q20/I04 feasibility, research-automated-strategy-search.md]
E41  DECIDED  User correction: candidate tests may stop/restart DPI; mandatory preservation
    boundary is Telegram service/route/active relay sockets and real file transfers. V1 plan
    uses serial DPI candidate tests with snapshot/rollback, measured downtime and a numeric
    Q22 release SLO. A second process/engine isolation is optional and unproven; supersedes
    E40's implication that this is a plausible default. [user response 2026-11-25; I02/I03/I04,
    INV5/INV6, Q22]
E42  FACT  Inspected `SiteCheckUtils.checkSiteAccess()` can succeed for any HTTP status;
    accepts `declaredLength <= 0` without proving body completion; suppresses IOException
    while reading body. Existing ProxyTest result is therefore not a promotion oracle. Replace
    with explicit status/body/error classifier and fake-server tests. [source read via local
    clone `/tmp/research/byedpi/app/src/main/java/io/github/romanvht/byedpi/utility/SiteCheckUtils.kt`;
    I02 CT8/CT10, I04 CT-AUTO10, Q20]
E43  DERIVED  Compare curated baselines, dpifuzz-style mutation/evaluation and ByeByeDPI PR #36
    evolution as strategy approaches over common candidate schema, validator, targets/control,
    equal budgets and shared playback-grade evaluator; PR status is not an inclusion criterion.
    [user request; I04 and research-automated-strategy-search.md]
E44  DECIDED  First open-question block: Q3/Q18 keep last-good; if absent, retain DPI TUN in
    neutral/no-desync mode, label bypass unconfirmed, continue bounded search. Q15 TG relay
    egress is direct/independent by default; selective DPI routing only after reproduced need
    and no-loop/restart-safety proof. Q20 V1 promotion oracle is human-observed playback in
    official YouTube app; automation deferred. Q16 uses capability gates, measured confidence/
    recency thresholds, and a separate dated user “works for me” marker not conflated with
    automated `USABLE`. [user response to Q3/Q18/Q15/Q20/Q16, 2026-11-25; open-questions.md]
E45  DECIDED  Second open-question block: Q1 TG messages + real upload/download on target phone
    is a hard I03 gate, Wi-Fi/cellular where available; Q4 release ABI is arm64-v8a, x86_64
    CI-only, targetSdk chosen per release channel. Agent-selected Q11 initial benchmark uses
    upstream-inspired N=1 broad pass, 5s timeout after engine-ready, max 20 global HTTP probes
    / 2 per provider bucket, repeat finalists only, serial DPI candidates, K=3/5m; jitter,
    per-provider caps, Retry-After and 429/503 cooldowns protect providers. Q21 cellular is
    permitted only under explicit visible byte/request caps; exact budgets remain open. Q22
    measurement-first; numeric downtime SLO waits for target-phone data. [user response +
    agent recommendation; open-questions.md, I04, invariants-and-contracts.md]
E46  DECIDED  Third product-scope block: Q5 two independent QuickTiles; Q7 copy tg-ws-proxy
    v1.12.0 runtime behavior including default-on CF H2 media multiplex where Android supports
    it, while omitting desktop-only UI; Q8 `ACTION_VIEW` `tg://proxy` opens Telegram's own
    confirmation sheet and user presses Connect (clipboard fallback; no QR requirement); Q9
    domain-only V1, no CIDR/IPSet. Q6 remains pending evidence-based choice. [user responses;
    open-questions.md, increment-03-tg-contour.md]
E47  FACT  tg-ws-proxy latest GitHub release at review was v1.12.0 (2026-11-23, source
    `3fc8b9ee984fc36f52d59b2323735dc8d681864d`). `_dd` in `proxy/config.py` is a deterministic
    letter-shift/suffix transform for default and fetched CF domains, not cryptographic
    protection; source/docs give no security guarantee. H2 media multiplex is enabled by
    default when CF/TLS constraints permit. Official Telegram Android source `LaunchActivity`
    dispatches ACTION_VIEW proxy links to `AndroidUtilities.handleProxyIntent()`, which
    presents proxy details and a Connect button that persists/enables the proxy. [source
    `/tmp/research/tg-ws-proxy`, GitHub release API; Telegram-Android HEAD
    `21f7d109da6ab3506c9e9577f98c6a38771ab335`]
E48  DECIDED  Fourth open-question block: by user delegation, Q6 keeps `_dd` only as a
    compatibility decoder at upstream-feed import; app's canonical state uses plain validated
    domains. Q13 user-owned GitHub OSS repo/APK first, manual sideload accepted; F-Droid/Play
    lowest priority. Q17 future separate root backend only after demonstrated no-root capability
    gap; no root V1. Q10 remote-data signing/source remains open (APK hosting is not the same
    policy as runtime data updates). [user response; Q6/Q13/Q17, open-questions.md]
E50  DECIDED  Release/config block: Q4 choose latest stable targetSdk at implementation, minSdk 28,
    release arm64-v8a / x86_64 CI-only; Q10 user selects GitHub HTTPS + version/hash/schema
    validation and rollback with no detached signature in V1, accepting residual repo/CI
    compromise risk (2FA acknowledged). Q12 defer app brand but lock applicationId before
    scaffold/first APK. Q14 Russian-only V1. [user response 2026-11-25; open-questions.md,
    I05, roadmap.md]
E51  DECIDED  User clarifies GitHub 2FA is configured and accepts the Q10 residual-risk model:
    no separate signature in V1; protect GitHub/CI with available access controls, validate
    version/hash/schema, retain rollback, and treat same-repository hash as corruption detection
    rather than independent authenticity proof. This does not imply 2FA is weak; it does not
    cover every CI, dependency or malicious-change scenario. [user response 2026-11-25; Q10]
E52  DECIDED  User will run Q1 TG acceptance on both Wi-Fi and cellular; Q16's dated user marker
    remains separate from automated evidence. User requires operational search/probe parameters
    (including Q11/Q16/Q21/Q22) editable in-app from V1 without APK rebuild, with validation/safe
    bounds. User wants high provisional cellular caps followed by measured per-round/daily
    budgets; Q22 needs editable starting values plus separate measured restart/fault-rollback
    timings. Numeric Q21/Q22 baselines await user approval. [user response 2026-11-25; Q1/Q16/Q21/
    Q22, Q23, increment-05, e2e/parallel-contours.md]
E49  FACT  Current GitHub latest tg-ws-proxy v1.12.0 at review uses `_dd` to decode an encoded
    default + remote CF-domain list; no security rationale is documented in checked code/docs.
    H2 media multiplex is default-enabled under CF+TLS conditions. Official Telegram Android
    `ACTION_VIEW tg://proxy` parses valid proxy settings and displays Connect confirmation;
    Connect writes/enables proxy settings. [config.py, docs/RU/CfProxy.md, AndroidUtilities.java
    lines 4682+ and LaunchActivity.java from listed source HEADs; research-three-projects.md]
E53  DECIDED  Final measurement/settings choices: require TG file-transfer success on both Wi-Fi
    and cellular; dated user “works for me” marker may pin/select but is distinct from automated
    USABLE. Initial cellular caps: 1,000 HTTP requests + 512 MiB/round, 5,000 requests + 2 GiB/day,
    editable and recalibrated after representative-batch measurement. DPI budget baseline:
    20s candidate window + 20s rollback-ready target, configurable; missed rollback target blocks
    new candidates but recovery continues. All safe operational search/probe parameters are
    in-app configurable from V1 without APK rebuild. [user response; Q1/Q16/Q21/Q22/Q23]
E54  DECIDED  Replanned the project documents under AI-NATIVE-PLAN-V2. Roadmap now has explicit
    goal/non-goals/completion gates, ordered increments and I02 as the only detailed active plan.
    I02 is PLANNED but admission BLOCKED because this checkout contains no Android project,
    Gradle runner, app source or device harness; proposed selectors are not executable evidence.
    I03-I05 remain rolling-wave outlines. Added invariant registry, acceptance index and
    future-session memo. Preserved Q1 both-network gate, Q16 manual pin/status distinction,
    Q21 high configurable caps, Q22 20s+20s tunable baseline, and Q23 safe in-app settings.
    E53 is the current numeric decision record; it supersedes E52's earlier pending-number
    wording. [user request 2026-11-25; roadmap.md, increments/, notes/agent-planning-v2.md,
    notes/invariants-and-contracts.md, notes/open-questions.md]
E55  FACT  Documentation-plan checks executed from repository root: three exact selectors in
    acceptance/tests/test_plan_consistency.py passed (historical artifact presence, roadmap/
    increment metadata and links, I02 CT↔TEST traceability). A temporary-copy mutation removing
    TEST-I02-1.1 mapping caused the traceability test to fail as expected. `git diff --check`
    and trailing-whitespace scan passed for 19 Markdown files. These checks validate planning
    artifacts only; Android product acceptance, build, integration, device and deployment are
    NOT RUN because their project/runner is absent. [commands in session 2026-11-25]
E56  FACT  Implementation environment inspected after user requested ByeZapret app work: repository
    contains only planning docs and acceptance-plan checks; host has no Java/Javac, Gradle or
    wrapper, Android SDK/adb/sdkmanager, CMake/NDK, emulator, or Docker; no cached Gradle/SDK
    installation was found. Repository is private `first-agent-dev/test`; `gh repo view` reports
    admin permission, but `gh workflow list` returned HTTP 403 “Resource not accessible by
    integration”, so workflow status/Actions API cannot currently be inspected through this
    connection. No Android production code or CI workflow created before resolving acceptance,
    toolchain and identity blockers. [functions.bash environment and gh inspection]
E57  DECIDED  User selected ByeZapret as app display name and requested serial increment closure.
    I01 remains complete as a docs-only historical increment; I02 is sole active increment;
    I03 admission must wait for I02 completion, then I04 waits for I03 and I05 for I04. Q12
    applicationId value is still unselected and remains a pre-scaffold blocker. [user response;
    roadmap.md, notes/open-questions.md]
E58  DECIDED  User confirmed app identity: display name ByeZapret, applicationId
    `io.github.firstagentdev.byezapret`; user approved GitHub-hosted Actions as Android
    execution runner. This resolves Q12 identity, but does not remove the admission block:
    Arena lacks local JDK/Android SDK/Gradle and Actions API results are not accessible
    through the current integration. Keep I02 active and I03 strictly gated on I02 completion.
    [user response; notes/open-questions.md, roadmap.md, increment-02]
E59  DECIDED  At implementation start the latest stable Android API is 37. Selected compileSdk /
    targetSdk 37 with minSdk 28, arm64-v8a release and x86_64 CI. Initial build tools are
    AGP 9.5.1, Gradle 9.6.0, JDK 17; validate the combination on GitHub Actions before
    product code. Sources: Android Developers Android 17 SDK setup
    `https://developer.android.com/about/versions/17/setup-sdk`, behavior changes
    `https://developer.android.com/about/versions/17/behavior-changes-17`, and AGP 9.5 release
    notes `https://developer.android.com/build/releases/agp-9-5-0-release-notes` (accessed
    2026-11-25). Android 17 local-network and loopback behavior must remain a target-device
    acceptance concern, not an assumed permission exemption. [Q4]
E60  FACT  User approved GitHub-hosted Actions and refreshed Actions permissions; `gh workflow
    list` / `gh run list` now succeed and show no existing workflows/runs. Added initial Gradle
    Android shell with selected identity, JVM/instrumentation acceptance sources, pinned PR CI
    workflow and tag-only signed-release workflow. These are test/setup scaffolding only; no
    DPI engine or working Proxy behavior has been implemented, and no Android test/build has
    run yet. [functions.bash, app/, .github/workflows/]
E61  FACT  First PR CI run `45669649837` at `f31e977bfebd2373b62e1ec84f7292c9f8ce1930`
    successfully set up JDK 17 and Gradle 9.6.0, but both jobs failed at the `Install Android
    SDK 37` action step. SDK package installation, build, selector collection, emulator boot and
    all tests were skipped. Attempted GitHub log retrieval returned EOF, leaving the exact
    action diagnostic unknown. Classify as setup ERROR/BLOCKED; this provides no feature or
    selector evidence and does not admit DPI implementation. Changed artifact upload's
    no-files behavior to warn so an early setup failure is not obscured by a secondary empty
    artifact failure. Immediate follow-up run `45669956965` at `f7a83c2` reproduced failure at
    the same SDK setup step in both jobs; build and tests again did not run. Therefore this is
    a reproducible setup block. User subsequently provided the detailed Actions trace:
    `android-actions/setup-android@v3` downloads cmdline-tools, accepts licenses, then runs the
    removed package command `sdkmanager tools`; current SDK repositories return `Failed to find
    package 'tools'` and exit 1. Replaced this action in CI/release workflows with explicit use
    of GitHub-hosted runner's preinstalled `ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager`,
    license acceptance and direct package installs. Upgraded artifact upload to pinned
    `actions/upload-artifact@v7.0.2` (Node 24), eliminating the Node 20 deprecation warning;
    no-files-found is warn to avoid masking setup errors. Run `45672540208` showed the first
    direct setup attempt failed before package installation; hardened root fallback and
    license-pipeline status handling. On run `45672787318` at `db29b7a`, `Configure Android SDK`
    succeeded in both jobs, confirming the setup fix, but SDK package installation then failed
    in both jobs. Build, selector collection, emulator boot and tests remain unrun; exact package
    failure is not visible through this environment's log endpoint. At that time, requested
    the failed package-step logs before changing versions. [gh runs 45672540208 and 45672787318,
    user-provided Actions logs, .github/workflows/]
E62  FACT  User supplied the failed sdkmanager output: `platforms;android-37` is not found.
    Android 17 SDK uses minor-versioned packages (`platforms;android-37.0`); Android's setup
    guide specifies compileSdk/targetSdk 37 and Build Tools 37.x.x, and AGP 9.5 exposes
    `compileSdkMinor` to select the minor platform. The pinned emulator-runner implementation
    (`a421e438...`) interpolates `api-level` into both `platforms;android-${apiLevel}` and
    `system-images;android-${systemImageApiLevel}` and installs Build Tools 37.0.0. Updated app
    config (`compileSdk = 37`, `compileSdkMinor = 0`, `buildToolsVersion = "37.0.0"`), CI
    package names, and emulator input to `"37.0"`. Removed duplicate emulator SDK package
    installation; the emulator action owns those packages. Consolidated tag-release lint/JVM/
    instrumented checks into its emulator action and verify release signature with the known
    Build Tools 37.0.0 path. These changes await CI execution; build and acceptance remain
    unverified. [https://developer.android.com/about/versions/17/setup-sdk,
    https://developer.android.com/reference/tools/gradle-api/9.5/com/android/build/api/dsl/CommonExtension,
    https://developer.android.com/tools/sdkmanager,
    https://github.com/reactivecircus/android-emulator-runner/blob/a421e43855164a8197daf9d8d40fe71c6996bb0d/lib/sdk-installer.js,
    .github/workflows/, app/build.gradle.kts]
E63  FACT  Run `45673918672` (user-provided logs) validates the API 37.0 package correction:
    the JVM/lint/debug-APK job passed, including exact application identity test. The emulator
    image installed, but emulator boot failed because android-emulator-runner could not access
    `/dev/kvm`, selected `-accel off`, and the emulator rejected software CPU emulation. adb then
    retried against a nonexistent device; instrumentation selectors did not run. Added the
    upstream action's documented KVM udev rule plus permissions assertion to CI and release,
    explicitly require hardware accel, use 4 emulator cores and disable metrics. This fail-fast
    mitigation awaits CI verification. [gh run 45673918672, user-provided emulator logs,
    https://github.com/reactivecircus/android-emulator-runner/blob/a421e43855164a8197daf9d8d40fe71c6996bb0d/README.md]
E64  FACT  User-provided run `45675635767` logs confirm the emulator now boots and starts the
    `connectedDebugAndroidTest` Gradle invocation. It then fails before tests are collected:
    `Unknown command-line option '--tests'`. Gradle's `--tests` filter belongs to JVM `Test`
    tasks, not Android's connected instrumentation task. Android's official command-line guide
    documents `class`/`method` test-runner filters via instrumentation arguments; replaced CI
    selectors with one `-Pandroid.testInstrumentationRunnerArguments.class=` argument containing
    comma-separated `Class#method` selectors and corrected all planned instrumentation commands.
    Updated plan-consistency tests to reject use of `--tests` for connected instrumentation.
    Fresh Actions run required; selector collection and feature assertions are still unverified.
    [https://developer.android.com/studio/test/command-line,
    .github/workflows/android-ci.yml,
    worklogs/android-dpi-tg-bypass/increments/increment-02-dpi-contour-foundation.md,
    worklogs/android-dpi-tg-bypass/acceptance/tests/test_plan_consistency.py]
E65  FACT  User committed `android-emulator-reports-45678009268.zip` (commit `f31bfd3`). Its
    JUnit XML for run `45678009268`, attempt 2, proves exact collection: 3 tests, 1 pass, 2
    failures, 0 errors, 0 skipped. `AppLaunchAcceptanceTest.mainActivityLaunchesAndShowsProductName`
    passes. `DpiProxyAcceptanceTest.startProxyAndCompleteRealSocksRequest` fails at the expected
    non-null response assertion because the inert shell does not start a SOCKS5 listener.
    `DpiConfigAcceptanceTest.rejectInvalidStrategyAndKeepLastGood` fails because
    `validation_error` remains empty instead of displaying the malformed-config message. The
    instrumentation environment, emulator, compilation and selectors are operational; the CI
    job is red on unfinished feature assertions, not setup. Product assertions remain unpassed.
    [android-emulator-reports-45678009268.zip, app/src/androidTest/, app/src/main/]
E66  CHANGE  Added `.github/scripts/summarize_android_test_results.py` and wired it after the
    emulator action with `if: always()`. It prints exact collection counts and concise failures
    into the job log/summary, rejects no-report, selector mismatch, duplicates or skips, and
    leaves assertion failures to the original test step so a red product gate is not masked.
    Validated locally against the committed run XML: 3 collected / 1 pass / 2 fail / 0 error / 0
    skipped. [functions.write_file, .github/workflows/android-ci.yml,
    .github/scripts/summarize_android_test_results.py]
E67  FACT  Run `45683879707` repeated both acceptance assertion failures on the same app
    source; its archived report records 3 selected / 1 pass / 2 fail / 0 errors / 0 skipped.
    A later pre-fix run `45685298693` completed failure in the acceptance step; Actions log and
    report download returned EOF during this session, so its individual test counts were not
    independently inspected. The JVM/lint/build job passed on that run.
    [android-emulator-reports-45683879707.zip, gh run view 45685298693]
E68  CHANGE  Implemented an explicit loopback-only SOCKS5 CONNECT listener on 127.0.0.1:1080
    with no-auth negotiation, IPv4/domain/IPv6 destinations, TCP forwarding and Stop/lifecycle
    shutdown. Wired Start/Stop controls and visible status. Strategy import now surfaces malformed
    JSON with the existing localized error and does not alter the last-good label. Existing
    acceptance tests/assertions were not changed. Commit `1042ce6`; awaiting emulator CI.
    [.github/workflows/android-ci.yml, app/src/main/kotlin/io/github/firstagentdev/byezapret/]
E69  CHANGE  Limited Android CI push/PR triggers to workflow/scripts/actions, app, Gradle
    wrapper/config and root Gradle settings/build files so unrelated documentation/archive-only
    commits do not cancel or rerun emulator work. Local plan-consistency suite passed (4 tests),
    `git diff --check` passed; local Android build could not run because this workspace has no
    Java/Gradle installation. [`.github/workflows/android-ci.yml`,
    `python3 worklogs/android-dpi-tg-bypass/acceptance/tests/test_plan_consistency.py`]
E70  GAP  Run `45686689137` passed JVM/lint/build but failed the exact Android acceptance
    selector step. The workflow summarizer and report upload succeeded; run log/artifact retrieval
    returned EOF, and check annotations only expose the generic Gradle process failure. Thus the
    exact per-test outcomes for commit `237c1bf` are not yet available in this session.
    [.github/workflows/android-ci.yml, gh run view/check-runs 45686689137]
E71  CHANGE  Added per-test `::notice` annotations to the instrumentation summarizer, preserving
    its exact-selector/error enforcement, so names/outcomes and first-line assertion details can
    be fetched from the GitHub Checks API when Actions log/artifact storage is unreachable.
    Validated output locally using run `45683879707` XML (same expected selector set); fresh CI
    verification pending. [`.github/scripts/summarize_android_test_results.py`]
E72  FACT  Run `45688503001` per-test annotations confirm 3 selected tests: AppLaunch PASS,
    DpiConfig PASS, DpiProxy FAIL. The SOCKS5 client received CONNECT status 5 (connection
    refused), not an assertion weakening or selector/runner error. `DpiProxyAcceptanceTest`'s
    fixture bound with `InetAddress.getLoopbackAddress()` but request destination is explicitly
    IPv4 127.0.0.1; corrected fixture to bind the same IPv4 address. All existing assertions
    remain unchanged; rerun required. [gh check-runs 139467380698 annotations,
    app/src/androidTest/java/dev/firstagent/androidbypass/acceptance/DpiProxyAcceptanceTest.kt]
E73  FACT  On commit `151210e`, Android CI run `45690027635` completed success. Both jobs
    passed: JVM tests/lint/debug APK and API 37 emulator acceptance. GitHub Checks annotations
    report PASS for all three exact selectors: app launch, real HTTP request through SOCKS5,
    malformed strategy rejection with last-good preservation. The summarizer step also passed,
    confirming exact selector collection with no duplicate, skip, error or missing report.
    No acceptance assertions were changed. [gh run view 45690027635,
    check-runs 139472704694 annotations, .github/scripts/summarize_android_test_results.py]
E74  GAP  CI success closes only the current shell-level selectors, not I02 Slice 1's real
    ByeDPI/HEV DoD. `Socks5ProxyServer` directly forwards TCP; `MainActivity.validateStrategy`
    treats JSON syntax as sufficient and accepts an empty object. The strategy schema is not
    specified, and no producer-removal or real-caller/EDGE-bypass witness result is recorded.
    I02 remains BLOCKED; Q24 now tracks the schema/validity contract. No production changes made
    while this contract is unresolved. [increment-02 Admission/CTs, MainActivity.kt,
    Socks5ProxyServer.kt, open-questions.md Q24]
E75  FACT  Updated I02 and roadmap admission wording to reflect run `45690027635`, kept I02
    BLOCKED, and opened Q24 for the missing supported strategy schema/engine-validity contract.
    Updated the acceptance README heading to distinguish passing shell selectors from engine
    admission. `python3 worklogs/android-dpi-tg-bypass/acceptance/tests/test_plan_consistency.py`
    passed all 4 checks; `git diff --check` passed. No production code or acceptance selector
    changed; producer-removal and caller/EDGE kill-checks remain NOT RUN pending the admission
    contract. [roadmap.md, increments/increment-02-dpi-contour-foundation.md,
    acceptance/tests/README.md, open-questions.md Q24]
E76  FACT/GAP  User resolved Q24 in favor of app-owned typed/versioned JSON, a strict allowlist
    derived from pinned ByeDPI and engine-side validation; ordered user-authored presets are
    desirable and must not import shell strings. Audited ByeDPI tag v0.17.3 at
    7efde1b1296eaaa187b70e951894dde17527489c (MIT): CLI parsing is inside `main()` and valid
    parsing continues through initialization to `run(&params.laddr)`; no parse-only API was found.
    `parse_offset()` returns success if `strtol()` consumes no numeric prefix (e.g. a nonnumeric
    position), so the upstream parser alone is not a sufficient strict schema oracle. The options
    include listener/daemon/transparent and file-backed parameters that must be excluded from the
    app allowlist. Exact per-parameter schema/allowlist, a no-listener native validator, and its
    acceptance tests remain unresolved; no product implementation or tests were changed. I02
    remains BLOCKED. [Q24, `/tmp/byedpi-v0173/main.c`, `/tmp/byedpi-v0173/params.h`,
    I02 admission]
E77  CHANGE/TEST-PLAN  Completed the v0.17.3 CLI option classification: parsed all 49 names in
    `options[]`, classified all 12 allowed and 37 excluded with no unclassified names. Recorded
    typed V1 schema, exact flag/value types and app bounds, ordered split/TLS-record rules, and
    explicit exclusions in Q24. Added TEST-I02-1.3 through 1.5, CT-I02-S1.3, two Android preset
    acceptance methods, an imported-preset real-request selector, CI filters/summarizer entries,
    and `e2e/dpi-custom-presets.md`. Documented the native file/build/release scope and the
    candidate `--version` parse exit; native state reset and clean validate-then-start remain
    unproven. Plan consistency passed (4 checks), Python byte-compilation and `git diff --check`
    passed; a synthetic six-case XML verified summarizer collection rules only. Android/NDK
    acceptance was NOT RUN because Java/Gradle/Android SDK are absent locally; no source compile,
    Actions result, or kill-check result is claimed. Production code is unchanged and I02 stays
    BLOCKED. [Q24, I02 admission/CTs, app/src/androidTest, `.github/workflows/android-ci.yml`,
    `.github/scripts/summarize_android_test_results.py`, `e2e/dpi-custom-presets.md`]
E78  TEST  Final local doc/selector gates pass: `test_plan_consistency.py` ran 4/4; Python
    byte-compilation and `git diff --check` passed. A source-table cross-check proves every one
    of ByeDPI v0.17.3's 49 CLI options is classified exactly once (12 allowlisted, 37 excluded).
    A synthetic XML fixture exercises the summarizer's exact 6-case collection contract only; it
    is not Android test evidence. Java, Gradle and CMake are absent locally, so the new Android
    selectors have not compiled/collected/run in Actions. No production code, native dependency,
    source build or kill-check result is claimed. [test_plan_consistency.py, Q24,
    `.github/workflows/android-ci.yml`, `.github/scripts/summarize_android_test_results.py`]
E79  FACT/GAP  For run `45699739132`, the failed selector step log archive and the uploaded
    `android-emulator-reports-45699739132` artifact download both returned EOF from
    `results-receiver`/`productionresultssa14.blob.core.windows.net`, so those download paths
    remain unreliable from this environment. The existing summarizer's per-test `::notice`
    annotations are independently readable through the GitHub Checks API
    (`GET /repos/first-agent-dev/test/check-runs/139506395400/annotations`); they exposed all six
    exact selector outcomes and first-line failure details, including three assertion failures,
    without changing or weakening selectors. Treat this as an effective log/result retrieval
    fallback, not a fix to the GitHub archive transport. [gh run download, Checks API, run
    45699739132; `.github/scripts/summarize_android_test_results.py`]
E80  TEST  Producer-removal sensitivity ran on commit `769473e` in Actions run
    `45701301075`, check `139511788759`. The exact Android selector step executed and finished
    `failure` after 9m14s; JVM/build job passed. Checks annotations show the intended
    `DpiProxyAcceptanceTest#startProxyAndCompleteRealSocksRequest` failed its real-request
    assertion (`Tapping Start Proxy must create a SOCKS5 path that completes a real HTTP
    request`). The same target selector passed in control run `45699739132` before the mutation;
    three unrelated preset/UI assertions remain red in both runs and are not counted as this
    sensitivity result. This is the expected assertion-red producer kill, not a green acceptance
    run. The temporary `Socks5ProxyServer.kt` mutation has now been reverted to the original
    loopback bind; real caller/EDGE bypass sensitivity is still NOT RUN and I02 remains BLOCKED.
    [Actions runs 45699739132 and 45701301075, Checks annotations; exact selectors;
    `Socks5ProxyServer.kt`]
E81  FAILED/GAP  Caller-bypass mutant commit `68a894e` ran as Actions run `45702957247`, check
    `139517527518`. The snapshot-generation action succeeded in 2m58s, but the selector step
    failed after 8m23s: five Espresso UI methods, including the targeted real-SOCKS selector,
    reported `RootViewWithoutFocusException`; only the app-title launch selector passed. This is
    a cached-emulator focus/runner failure, not the targeted caller assertion, so it is NOT a
    valid caller/EDGE sensitivity result and I02 stays BLOCKED. The cache was missed and not
    saved because `actions/cache@v5`'s combined action post step is `success()`-only; the failed
    job shows its post-cache step skipped. Workflow is being corrected to split restore/save,
    save the generated snapshot before tests, and wake/dismiss keyguard before Espresso. No
    acceptance selector/assertion was changed. [Actions run 45702957247, job/check
    139517527518 and annotations; actions/cache v5 action.yml; android-ci.yml]
E82  CHANGE/TEST  Corrected the emulator-cache workflow to use separate pinned cache restore/save
    actions and save the clean snapshot immediately after successful generation, independent of
    later acceptance-test outcome. Added explicit emulator wake/keyguard dismissal before the
    unchanged six-selector command. Result summarization now emits `::error` for FAIL/ERROR,
    `::warning` for SKIPPED, and returns nonzero when any collected test fails; summary labels
    these as CI gates. Local YAML parse, exact selector-string comparison, plan consistency
    (4/4), Python byte-compilation, `git diff --check`, and a synthetic six-case XML test of
    exact collection, failing annotation, and nonzero failure gate passed. These are local
    workflow/summarizer checks only; the updated workflow and caller-bypass mutation still need
    a fresh hosted Actions run. [`.github/workflows/android-ci.yml`,
    `.github/scripts/summarize_android_test_results.py`, `test_plan_consistency.py`]
E83  FAILED/DECIDED  A second caller-bypass attempt on the cache-hit snapshot, run
    `45706816605` / check `139530804988`, reproduced the same five `RootViewWithoutFocusException`
    results despite explicit wake/keyguard commands; the target Start Proxy test never reached
    its request assertion. Restore completed in 48s; selector execution lasted 9m17s and did not
    improve over the previous cold-boot selector run (9m14s), so no runtime benefit is
    demonstrated. Reject AVD snapshot caching for this Espresso workflow and restore the prior
    cold-boot (`-no-snapshot`) configuration; retain the already-working Gradle cache/KVM setup.
    This is not a caller sensitivity result. Run a cold-boot caller-bypass check separately;
    selectors remain unchanged and I02 stays BLOCKED. [Actions run 45706816605/check
    139530804988; run 45701301075; `.github/workflows/android-ci.yml`]
E84  FAILED/GAP  Cold-boot caller-bypass commit `6c718e7` ran as Actions run
    `45708532195`, check `139536631317`. The JVM/build job passed, but the Android job's
    `Run exact Android acceptance selectors` step remained in progress until the job was
    cancelled at the 45-minute execution limit (GitHub annotation: “The job has exceeded the
    maximum execution time of 45m0s”). The summary and report-upload steps never ran; no target
    selector outcome was collected. This is a runner timeout, not assertion-red and NOT caller
    sensitivity evidence. The temporary `MainActivity.startProxy()` caller-bypass mutation has
    now been reverted to `Socks5ProxyServer().also { it.start() }`; producer removal was already
    reverted after E80. Both required mutation outcomes are therefore recorded separately: the
    producer kill is demonstrated (E80), caller/EDGE kill remains NOT RUN. I02 remains BLOCKED.
    [Actions run 45708532195/check 139536631317; `MainActivity.kt`]
E85  FAILED/GAP  After both temporary mutations were restored, baseline commit `944ac4e` ran
    as Actions run `45716719954`, check `139564541642`. JVM/build passed; the emulator action
    step failed after 7m29s, while both `Summarize collected Android tests` and `Upload emulator
    reports` were skipped. The Checks API has no per-selector annotations for this run, and
    `gh run view 45716719954 --log-failed` again returned EOF from
    `results-receiver.actions.githubusercontent.com`. Thus this run supplies no acceptance PASS,
    assertion-red, or selector-result proof; the new summary severity/failure gate is only locally
    validated so far. Both production files are restored, producer sensitivity remains proven
    only by E80, caller/EDGE sensitivity remains NOT RUN, and I02 remains BLOCKED.
    [Actions run 45716719954/check 139564541642; Checks API; log retrieval attempt; git status]
E86  TEST  supersedes the caller/EDGE NOT RUN status in E84-E85: sensitivity is now
    demonstrated in a focused run. Commit
    `edfecea`, Actions run `45743865186`, check `139655093026` executed only the already-planned
    `TEST-I02-1.1` selector `DpiProxyAcceptanceTest#startProxyAndCompleteRealSocksRequest` while
    `MainActivity.startProxy()` was temporarily mutated to skip construction/start of
    `Socks5ProxyServer` but still display “running”. The hosted verifier required exactly one
    matching JUnit case and the exact assertion text; it accepted only
    `EXPECTED ASSERTION-RED: Tapping Start Proxy must create a SOCKS5 path that completes a real
    HTTP request`. The test action's expected nonzero result was consumed only by that strict XML
    verifier, and the witness job completed successfully in 9m14s. This is a caller-bypass kill,
    not an acceptance PASS. The temporary mutation, one-off verifier and witness workflow have
    now been removed; `MainActivity.kt` is restored. Producer-removal evidence remains E80.
    [run 45743865186/check 139655093026; `TEST-I02-1.1`; `MainActivity.kt`]
E87  TEST  Restored-source API 37 CI run `45744948591` on commit `474b8da` passed JVM/build
    and collected exactly the unchanged six emulator selectors; selector execution and the
    strict result-summary step completed in 7m23s. Checks annotations report 3 PASS:
    AppLaunch, `DpiConfigAcceptanceTest#rejectInvalidStrategyAndKeepLastGood`, and
    `DpiProxyAcceptanceTest#startProxyAndCompleteRealSocksRequest`; 3 assertion FAIL:
    `DpiProxyAcceptanceTest#startProxyWithImportedPresetAndCompleteRealSocksRequest` (active
    preset label absent), `DpiPresetAcceptanceTest#rejectWrongRevisionAndForbiddenFlagsWithoutReplacingLastGood`
    (validation error/last-good UI contract absent), and
    `DpiPresetAcceptanceTest#importOrderedTypedPresetAndKeepListenerStopped` (active preset/engine
    identity absent). No setup, selector-collection or runner failure occurred in this run. The
    summary correctly emitted error annotations and failed because three tests failed. This is
    verified expected-red test-first evidence, not an acceptance PASS or native engine proof.
    I02 remains BLOCKED pending pinned-engine integration, strict validator/reset/no-listener
    tests, real engine request-path proof and target-device evidence. [run 45744948591/check
    139658623160; Checks annotations; `.github/scripts/summarize_android_test_results.py`]
E88  DESIGN  Reviewed the exact pinned upstream tag `hufrea/byedpi` `v0.17.3` at
    `7efde1b1296eaaa187b70e951894dde17527489c` directly from its source. `main()` builds the
    long-option parser, creates one strategy group and uses `getopt_long`; `--version` exits
    after earlier argv options were parsed and calls `clear_params()` before the `get_default_ttl`,
    `mem_pool`, daemonization and `run(&params.laddr)` path. However, even this early path first
    calls `ipv6_support()`, which opens and closes an unbound AF_INET6 socket. It does not bind,
    listen, connect, or read an input file on the allowlisted generated strategy arguments.
    Repeated validation is not safe by merely calling `main()` repeatedly: `params` is global,
    `clear_params()` frees owned strategy resources but does not restore all default scalar fields,
    and getopt global state must be reset. Upstream `parse_offset()` also accepts a position with
    no numeric prefix. Therefore `--version` remains a source-informed candidate parser seam,
    not validated behavior; integration must strictly validate app-generated canonical argv,
    restore a pristine parameter baseline and getopt state after every result, and test repeated
    validation followed by start, malformed input rejection, and absence of a listening socket.
    No upstream source or production code was changed by this review. [upstream tag/source;
    `main.c`, `params.h`, `proxy.c`]
E89  CHANGE/TEST  Added the I02 native build foundation without changing the Android production
    caller: gitlink `app/src/main/cpp/byedpi` is exactly `hufrea/byedpi` tag `v0.17.3`, commit
    `7efde1b1296eaaa187b70e951894dde17527489c`; the upstream MIT license is copied to APK assets.
    `CMakeLists.txt` defines a static target from the upstream Makefile source set and renames
    `main` to `byedpi_engine_main`. Gradle pins NDK `27.2.12479018` / CMake `3.22.1`, includes
    debug `x86_64` + `arm64-v8a`, and restricts release to `arm64-v8a`; CI/release checkouts
    recurse submodules, install those SDK packages, and Android CI path filters include
    `.gitmodules`. A new plan-consistency check validates these build declarations and exact
    source pin. Local results: plan tests 5/5 PASS; Python byte-compile and `git diff --check`
    PASS; both workflow YAML files parse; submodule/license/source-list checks PASS. Host CMake
    3.31.6 + GCC 12.2 built `byedpi_engine` successfully using a temporary Android-log header
    stub; 16 upstream C99 variadic-macro warnings were emitted. This is a host compile only, not
    Android NDK/ABI/APK evidence. No local Java, Gradle, Android SDK/NDK toolchain exists, so
    hosted CI has not run on this workspace state. Targeted mutations were all killed by the
    new structural check: omitted `proxy.c`, removed either `.gitmodules` CI path filter, removed
    recursive submodule checkout from release, and removed the pinned NDK package from CI.
    These mutations verify build-wiring guard sensitivity only, not engine runtime producer or
    real caller/EDGE sensitivity. [`.gitmodules`, `app/src/main/cpp/CMakeLists.txt`,
    `app/src/main/assets/licenses/BYEDPI-LICENSE.txt`, `app/build.gradle.kts`,
    `.github/workflows/android-ci.yml`, `.github/workflows/android-release.yml`,
    `test_plan_consistency.py`; local CMake/host compiler; mutation script]
E90  BLOCKER  Before writing JNI/runtime integration, source review exposed an unresolved
    production lifecycle contract now tracked as Q25. Pinned ByeDPI has a blocking CLI `main()`;
    `run()` installs process-wide SIGINT/SIGTERM handlers, the event loop stores a process-global
    `server_fd`, and its cancellation handler is private upstream. An app-owned Proxy needs
    reliable readiness and bind-failure reporting, explicit stop/join and listener release, and
    repeated validate/start/stop without taking ownership of process-wide signals or leaving
    global parser state dirty. The static library build in E89 proves none of these properties.
    No runtime code was changed. Q25 records three architecture options and recommends first
    evaluating a minimal audited upstream lifecycle patch; production Slice 1 remains BLOCKED
    pending the user's architecture decision and tests for readiness, occupied-port failure,
    stop/join, repeated validation/start/stop and signal isolation. I02 remains BLOCKED; I03 was
    not started. [Q25; pinned upstream `main.c`, `proxy.c`, `params.h`]
E91  RESEARCH/REPLAN  The user requested a step back before adopting old ByeDPI code as the
    primary engine. Rechecked upstream state through GitHub on 2026-11-25. Correction to the
    earlier age-based concern: `hufrea/byedpi` itself is active; current `main` is at
    `e2684772fbda45f2ff4fc220922a010370534216` (2026-11-04). The newest published tag/release
    remains `v0.17.3` / `7efde1b1296eaaa187b70e951894dde17527489c` (2025-09-22), with 48 commits
    between it and `main`, including substantial `main.c` and `proxy.c` changes. Thus the
    repository is not abandoned, but the proposed stable pin is stale and a newer untagged
    revision is not approved by recency alone. The `bol-van/zapret` v1 README declares that
    feature line EOL and points to `zapret2`; `zapret2` remains actively developed (latest
    checked commit 2026-11-25), exposes Lua strategy functions over packet/payload dissections,
    and documents Linux packet ingress via root/NFQUEUE/iptables/nftables. That is not a
    drop-in no-root `VpnService` SOCKS engine. Public ByeDPI Android strategy corpus examples
    use ByeDPI option lines; they are not Zapret or zapret2 profile files. Some concepts
    overlap, but no direct config compatibility exists. The current Q24 typed schema supports
    only a narrow subset and would reject community constructs such as negative positions,
    `-A` grouping and `{sni}` templates. `hev-socks5-tunnel` is a separate TUN-to-SOCKS
    transport, not another DPI engine, and its upstream remains active. Sources and trade-offs
    are recorded in `notes/research-strategy-engines-and-technology.md` §6; Q26 now blocks
    engine/schema selection and asks for the exact Telegram source or a representative profile.

    To avoid implying that this engine was selected, removed the uncommitted v0.17.3 candidate
    from the workspace: `.gitmodules`, its gitlink/submodule checkout, copied license, CMake
    target, Gradle NDK/CMake wiring, Android CI/release native setup and the temporary
    build-wiring plan-consistency test. Restored original Gradle/workflow configuration. No
    app runtime or Android acceptance assertion was changed. E89 remains historical evidence
    that the candidate source host-compiled; no Android NDK build or runtime engine test ran.
    Q25 is now conditional if a ByeDPI engine is later selected. I02 remains BLOCKED pending
    Q26; I03 was not started. [GitHub API/repository pages for `hufrea/byedpi`,
    `bol-van/zapret`, `bol-van/zapret2`, `heiher/hev-socks5-tunnel`, and public ByeDPI Android
    strategy corpus; plan/research files]
E92  E2E/PLAN  Added `e2e/dpi-engine-compatibility.md` as a blocked, backend-neutral runbook
    for the next I02 engine slice. It defines the required representative-source provenance,
    typed-import and last-good negatives, no-listener dry validation, explicit real UI start,
    deterministic fixture request, truthful readiness/bind failure, stop/release, producer and
    caller/EDGE mutations, target-device evidence level, and ledger append fields. No exact
    TEST-ID, selector, engine, profile, or run result is claimed; Q26 plus a user-provided
    strategy source/example must close before it becomes executable. [new E2E procedure;
    Q26; I02 increment]

E93  LOOKUP/DECIDED  Audited actual profile examples from Flowseal `general.bat`, Zapret v1 `config.default`, and Zapret2 `config.default`: respectively Windows `winws.exe` per-protocol rules with hostlists/IP sets/fake payloads; `NFQWS_OPT` with `--dpi-desync`; and `NFQWS2_OPT` with payload/L7 filters plus Lua desync actions. They are distinct grammars and none proves no-root Android VpnService compatibility. User ByeByeDPI example includes `-j` CIDR and compound ordered operations; `-j` conflicts with Q9 domain-only and current provisional Q24 allowlist, so visibly reject absent a revised decision. Q26 remains blocking; no engine chosen or Android build/run/effectiveness claimed. Q27 records user's MTProto requirement for separate Telegram proxy contour. Approximately two-day target makes Zapret2 feasibility unproven; ByeDPI+HEV is only narrower spike candidate, not an approved integration. [upstream source files listed in `notes/research-strategy-engines-and-technology.md` §7; user examples; Q9/Q24/Q26/Q27; E2E plan]

E94  DECIDED/PLAN  User selected ByeDPI at immutable upstream main snapshot `e2684772fbda45f2ff4fc220922a010370534216`, not the older v0.17.3 tag and not floating HEAD. Zapret strategy conversion may be investigated only if a reproducible required capability gap motivates it; conversion must be explicit, per-profile, lossy where necessary, typed under the pinned ByeDPI schema, engine-validated and device-tested—no direct runtime import or equivalence claim. Q9 domain-only stands; `-j` CIDR/IPSet remains excluded. HEV is not selected: it is a candidate TUN-to-SOCKS adapter needed only for VPN mode (or an equivalent is needed); no demonstrated ROI for a broad alternative survey. Q28 tracks focused HEV-contract review before VPN slice 2. The attached 2026-11-26 round-two study identifies a Shizuku/test-TAP PoC, not reproduced here and not ordinary VpnService support; it does not alter the V1 ByeDPI choice. Q24/Q25 and device acceptance remain open; no runtime/build/effectiveness result claimed. [user decision; attached research `research-zapret2-android-noroot-round2.md`; Q9/Q24–Q28; roadmap/I02/research update]

E95  DECIDED/PLAN  User reaffirmed Q9 domain-only for V1 (reject CIDR/IPSet, including ByeByeDPI `-j`, visibly and preserve last-good); selected Q25 approach A to evaluate a small audited in-process ByeDPI validate/start/stop/readiness API patch first, with B/C reconsidered only if source audit shows the patch cannot be safe; selected HEV-first focused contract audit for Q28, adopting HEV only if it passes and comparing alternatives only against a named failed requirement. Q24/Q25 native integration and Q28 VPN data path remain acceptance blockers until source/build/test evidence is recorded. [user selections via ask_user; Q9/Q25/Q28; roadmap/I02]

E96  LOOKUP/GAP  Static audit at selected ByeDPI SHA confirms global `params`/getopt and incomplete reset in `clear_params()`, global listener state, process-wide signal handlers and blocking event loop; Q25 in-process option A needs explicit reset, no-signal lifecycle, wake/stop, bind-readiness and join tests, and must stop if patch scope becomes broad. HEV source audit at commit `867e1e59dcf30ed75c0ee840991e441539fafb92` confirms external TUN-fd API, Android NDK support and blocking run/quit, but stock JNI is singleton and start/isRunning do not report initialized data-plane readiness. Upstream AAR manifest/API floor is 29 vs product minSdk 28; require source build/API-28 proof and pinned submodule NDK build before V1 adoption. No code integration, Android build or device test ran. [ByeDPI selected commit `main.c`/`proxy.c`/`conev.c`; HEV selected commit `hev-main.c`/`hev-jni.c`/`Application.mk`/`.github/workflows/ci.yml`; Q25/Q28; research §9]

E97  DERIVED/LOOKUP  Selected ByeDPI SHA Q24 audit: the source Makefile host build completed with a GCC `kavl.h` array-bounds warning in `dump_cache` (no Android claim). CLI sentinel tests at unprivileged loopback port 1: `--split=+nmh`, `--fake=-1`, `--split=2+hm`, `--split=2+nmh` reached bind failure, while `--split=foo` failed parser validation. Source `parse_offset()` consumes only a fixed modifier prefix and can ignore trailing compound characters; `--version` identifies itself as `17.3`, not the pinned SHA. Update typed model to preserve signed offsets only by explicit enum/integer representation and canonical lowering; reject ambiguous raw `+nmh`, keep `--auto` groups/CIDR/files out of V1. Exact bounds remain candidate until parser patch and boundary tests. This is host source/parser evidence, not Android build/runtime/acceptance. [selected ByeDPI SHA `main.c`, `params.h`, `desync.c`; research §10; Q24; host Makefile + CLI smoke]

E98  DERIVED/DECIDED  To minimize friction with existing ByeDPI strategies, use a non-executing importer for one CLI-argument strategy per line and convert it to the app-owned typed AST/JSON; upstream `hufrea/byedpi` publishes a CLI dialect, not a canonical preset bank. Pinned downstream corpus audit: 60 lines each from romanvht/ByeByeDPI `ee87264e…` and EwenLoy/ByeByeDPI-x-tg `d89df181…`; all 120 reached a host CLI bind-failure sentinel after argument parsing (parser acceptance only). `-A` groups occur 23/60 in each, `{sni}` 14/17, negative offsets 25/60, modifier offsets 50/53, `-S` 3/7, and no `-j` in either. User delegated judgment: include typed native fallback groups for import (separate from I04 search), signed offsets, exact `{sni}` test-time binding and visible normalization warnings; capability-gate MD5SIG; keep Q9 CIDR excluded. No Android/runtime/proxy acceptance was run and no corpus is to be bundled without license review. [selected source CLI build/smoke; two pinned downstream strategy-list files; Q24/Q9; research §11]

E99  DECIDED/REPLAN  User confirmed typed ordered `-A` fallback groups in Q24; these remain internal ByeDPI profile behavior, not app-level I04 candidate search. User accepted numeric caps of signed offset/step magnitude 16384 and repeat count 16, with an explicit invariant: otherwise well-formed recognized values over cap are clamped to the nearest allowed value (preserve sign), effective capped values are stored/validated/run, original input is inert provenance only, and UI visibly identifies each capped parameter and effective value. Malformed/unknown/unsafe syntax still rejects atomically and preserves last-good; never silently clamp. User also chose minSdk 29 to match HEV's upstream declared floor, superseding Q4's earlier API 28 choice; Android 9/API 28 is excluded. This resolves policy only, not HEV build/readiness/data-path approval. Q24/Q25/Q28 implementation and runtime evidence remain open; I02 remains BLOCKED, I03 not started. [user answers to grouped blocker review; Q4/Q24/Q28; open-questions; roadmap; I02]

E100  DECIDED/REPLAN  User reaffirmed I02 execution in dependency order and selected HEV as the Android VpnService TUN-to-SOCKS adapter target; integration/build/readiness/data-path acceptance remains pending. User selected routing independence: exclude official Telegram package `org.telegram.messenger` and ByeZap `io.github.firstagentdev.byezapret` from the DPI VPN; Telegram uses the local MTProto↔WS proxy with direct relay egress, while other apps route through DPI. Q24 source check against pinned ByeDPI `e2684772fbda45f2ff4fc220922a010370534216` found signed offset but nonnegative skip/step and positive repeat (zero invalid); user confirmed preserving upstream grammar: offset ±16384, step 0…16384, repeat 1…16, clamp only otherwise-valid values above upper caps with visible warnings, reject invalid lower bounds. Replanned old v0.17.3 JSON acceptance selectors as TEST-DEFECT-I02-Q24-1 for selected-SHA CLI-line import; no product implementation or acceptance result yet. [user answers; Q24/Q28; INV1/INV4; I02; pinned source `main.c:parse_offset()`]

E101  TEST-DEFECT/REPLAN  Replaced the v0.17.3 JSON-only Q24 acceptance shape with TEST-DEFECT-I02-Q24-1 for the selected ByeDPI SHA and CLI-line importer. New exact Android selectors exercise a bounded community-style line (`-s-20000:17:20000+nmh`, `-A` group, ordered operations), visible cap/suffix warnings, malformed syntax, Q9 IPSet/unknown-flag rejection, last-good preservation, no listener during validation, and full selected-SHA identity on both default/imported real request paths. Updated workflow selector list and strict summarizer together. Plan consistency tests pass (4); Android collection not yet run and product assertions are expected-red against current JSON/direct-forwarder shell. Source audit confirmed offset is signed, repeat is positive, step is nonnegative; user selected offsets ±16384, repeat 1…16, step 0…16384 with upper-bound clamp warnings. Also recorded the user's VPN routing decision: official Telegram and ByeZap packages bypass the DPI TUN, local MTProto↔WS relay exits directly, all other eligible app traffic uses HEV→ByeDPI. No production importer/engine/HEV code changed in this E101 test-first step. [TEST-DEFECT-I02-Q24-1; Q24/Q28; CI workflow/summarizer; acceptance selectors; source `main.c:parse_offset()`]

E102  IMPLEMENTATION/UNVERIFIED  Wrote Q24's pure one-line CLI parser, app-owned typed groups/operations and provenance JSON, bounded numeric handling, visible clamp/normalization warnings, canonical argv lowering, exact `{sni}` binding checks and `-S` capability metadata; wired Import to a preview-only UI that leaves the active label and proxy lifecycle untouched. Added JVM grammar/negative/serialization tests, Android preview/rejection/listener-closed assertions, exact JVM selectors and strict XML collection guard; updated traceability. Static review caught/fixed a duplicated Android selector prefix, stale preview-summary matchers, empty fallback-group acceptance, non-ASCII numeric parsing, and inappropriate clamp behavior for native TTL/TLS-minor/UDP ranges. Initial in-environment verification was limited to `test_plan_consistency.py` 5 passed, Python compile and `git diff --check`; no local Java/Gradle/Android SDK was available. This entry was superseded by E103–E105 after hosted CI and mutation runs. [Q24; TEST-DEFECT-I02-Q24-1; `ByedpiCliImporter.kt`; JVM/Android tests; `.github/workflows/android-ci.yml`; initial implementation revision]

E103  CI/VERIFIED-SCOPED  On commit `7fdc2eb`, GitHub Actions run `45795821221`: JVM/lint/build job passed, including exact selector and XML-summary guards for 8 JVM cases (application identity + 7 importer tests). Android run collected all configured selectors; Q24 `importBoundedCommunityLineAndShowTypedGroups` and `rejectIpSetAndUnknownFlagsWithoutChangingActivePreset` passed, and `DpiConfigAcceptanceTest#rejectMalformedCliLineAndKeepLastGood` plus AppLaunch passed. Full emulator job remained failed: the two pre-existing `DpiProxyAcceptanceTest` paths failed the selected-SHA label assertion before request-path checks; no request-path outcome is inferred. The preview tests verify active selection stays default, valid import does not open port 1080, rejected input retains last-good preview, and listener stays closed. This verifies the Q24 pure parser/preview surface on the configured CI emulator only; no native validation, proxy-engine traffic, physical-device behavior or I02 acceptance is claimed. [run `45795821221`; JVM job `139826062439`; emulator job `139826063252`; TEST-DEFECT-I02-Q24-1]

E104  MUTATION/RESTORED  Producer-removal mutation commit `6111ea7` replaced accepted parser output with rejection. CI run `45791067261` produced assertion failures in both Q24 Android preview/order selectors, showing the preview assertions are sensitive to parser-producer removal; the JVM selector task and strict summarizer also failed, though the downloaded detailed log/artifact was unavailable. Caller-bypass mutation commit `ae70dcc` made the Import button a no-op. CI run `45792676140` failed the two Q24 preview tests and malformed-import caller assertion, demonstrating caller sensitivity; JVM/lint/build passed. Both source mutations were restored (`8a047a7`, `6234327`); later baseline run `45795821221` again passed the Q24 Android selectors. Mutations were deliberate CI failures, not product acceptance evidence. [producer mutation `6111ea7` / run `45791067261`; caller mutation `ae70dcc` / run `45792676140`; restoration commits; final source `7fdc2eb`]

E105  ACCEPTED-SCOPED  Q24's pure selected-SHA CLI importer and non-activating typed preview are accepted at the JVM + API 37 CI emulator evidence level after the exact Q24 tests and both required producer/caller mutations passed their sensitivity checks. Scope excludes the still-failing proxy-engine selectors, native dry validation, engine lifecycle, device acceptance and any bypass/effectiveness claim. Do not close CT-I02-S1.3 or start implementation of proxy activation based on this result. I02 remains blocked; Q25 is the next dependency, Q28 follows for the VPN adapter, and I03 remains unstarted. [Q24; E103–E104; INV4; CT-I02-S1.2]

E106  SPIKE/DECISION-REQUIRED  On pinned ByeDPI `e2684772fbda45f2ff4fc220922a010370534216`, the selected source compiled with its host Makefile. A reset probe showed `parse_args()` succeeded for one config but `clear_params()` left `params.dp_n=2` and changed default `params.resolve=0`; the ordinary API is not reusable. A loopback `run()` interrupted through SIGTERM returned but left the process-wide signal handler replaced. A disposable patch removing signal ownership, manually resetting the singleton params/getopt defaults and exposing stop via `shutdown(server_fd)` passed two serialized loopback TCP start/connect/stop/join/rebind cycles with port closure and unchanged SIGTERM handler. This was a host-only lifecycle spike, not Android/NDK or ByeDPI data-plane proof. Option A appears viable only as an explicitly single-owner singleton; true isolated instances require broader refactoring. Need user confirmation whether single-instance serialized lifecycle meets product scope before integrating the patch; otherwise compare Option B context refactor and Option C helper process. Q28 remains behind Q25. [Q25; pinned source `main.c`/`proxy.c`; temporary host probes; INV1/INV4]

E107  RESEARCH/CHOICE-REVISED  Compared high-adoption active Android derivatives of ByeDPI. `romanvht/ByeByeDPI` (7,365 stars, pushed 2026-11-18) and `EwenLoy/ByeByeDPI-x-tg` (624 stars, pushed 2026-11-20) use dedicated Android `:native` service process isolation, one-shot JNI `main(argv)`, mutex/atomic singleton guards, SOCKS5 greeting-based startup readiness, explicit native shutdown plus thread joins, and killing the isolated process for a clean state reset. Both pin the older submodule SHA `ba532298de7b28cfe854aea83d061369d13ca290`; neither provides the required no-listener native dry validator, so this is lifecycle-pattern evidence only. High-star `dovecoteescapee/ByeDPIAndroid` (5,611 stars) is stale since 2024; it factors `parse_args`/`reset_params` but its parser setup also binds a listening socket and stop resets params before a native join is visible. No fork was built or run. Research is recorded in Q25. [current repo snapshots: `ee87264e…`, `d89df181…`, `43db0955…`; Q25; E106]

E108  ARCHITECTURE-COMPARISON/PENDING-USER  User confirmed use of the latest upstream version with commits through 2026-11-26; GitHub API shows that the latest `hufrea/byedpi` HEAD on that date is still `e2684772fbda45f2ff4fc220922a010370534216` (latest commit 2026-11-04). Compared A (in-process singleton patch), B (true per-instance C context refactor), and C (isolated Android services). Recommendation: prototype C with a disposable `:validator` service invoking only `parse_args()` then exiting, and a separate one-shot `:engine` service that starts with the same canonical argv only after explicit Start. This preserves no-listener validation, avoids incomplete `clear_params()` resets, contains `run()` process-signal handlers/native crashes, and aligns with active derivative patterns. Costs are extra Android service/IPC/state-machine startup work; A remains fallback if tests show the process/IPC cost is unacceptable, and B is not justified without concurrent contexts. This is only a design recommendation; no Q25 implementation/acceptance or Q28 work started pending user choice. [Q25; upstream latest commit API; comparative source audit; E106–E107]

E109  DECIDED/TEST-REPLAN  User selected Q25 Option C: separate disposable `:validator` and one-shot `:engine` Android service processes, targeting latest ByeDPI SHA `e2684772fbda45f2ff4fc220922a010370534216`. Updated Q25 status to architecture selected, Q25 acceptance still open; added planned tests TEST-I02-1.14–1.16 for fresh-process parse-only/no-listener validation, SOCKS readiness + stop/rebind, and occupied-port/cancel failure paths. The current in-app SOCKS shell and Q24 preview remain unchanged. No native code/service implementation, Android NDK build, emulator test or production integration has occurred. Planning consistency tests pass (5); the selectors remain planned, not collected or run. [Q25; user decision; increment-02 acceptance table; E108]

E110  IMPLEMENTATION/UNVERIFIED  Began Q25 Option C prototype: vendored unmodified ByeDPI C sources/license from pinned SHA `e2684772fbda45f2ff4fc220922a010370534216`, added CMake/JNI parse-only entry, non-exported isolated `:validator` process with one typed-import request/process teardown, bounded arguments and distinct parse/rejection/infrastructure results. The app-owned validator client now routes CLI lines through Q24's typed importer and canonical lowering before JNI; the service cannot be started externally. Added API-37 tests TEST-I02-1.14/1.17, pinned NDK 27.2.12479018/CMake 3.22.1 in Gradle/CI, extended exact selector summarizer, and added E2E/mutation procedure. Host Makefile build passed (upstream `kavl.h` array-bounds warning); a parse-only host harness accepted valid argv and rejected unknown option while a reserved loopback port remained bound. Host unconditional-success-parser mutation accepted invalid argv, which the planned native-rejection assertion detects; synthetic XML baseline passed exact 8-selector summarizer and a missing-selector mutation failed collection. Planning consistency tests 5 passed; Python compile and `git diff --check` passed. No Java/Gradle/CMake/Android SDK exists locally; no Android NDK build, emulator test, or actual Android mutation run yet. Q25 remains NOT ACCEPTED; engine service/start/readiness/stop and real proxy path remain unimplemented. [Q25; TEST-I02-1.14/1.17; `e2e/dpi-engine-compatibility.md`; source pin; E109]

E111  CI/BLOCKED-RUNTIME  Pushed Q25 validator prototype as commit `317a04d` to the current branch. GitHub Actions run `45817355858`: JVM/lint/debug-assemble job `139900454693` passed, with externalNativeBuild configured and pinned NDK/CMake installed; API 37 emulator job `139900455074` failed before instrumentation with `Timeout waiting for emulator to boot`. Reran only that failed job (`139907297672`); it timed out at the same emulator startup step. No instrumentation selectors executed, and the strict summarizer correctly failed on absent XML. Log/artifact download returned EOF. Therefore Android NDK assemble is CI-verified, but service runtime, TEST-I02-1.14/1.17, and Android mutation sensitivity are not verified. Added Q29 with retry/alternate-runner/device-evidence options; stop before implementing the `:engine` service until validator runtime is tested. [Q25/Q29; run `45817355858`; TEST-I02-1.14/1.17; E110]

E112  CI-ROOT-CAUSE/MITIGATION-PENDING  User supplied the full emulator-runner log for Q29. It proves `userdata partition` creation failed: needed 7,372.80 MB, only 5,983.97 MB available under `/home/runner/.android/avd`; emulator never registered with adb, yielding 0 tests. Inspected the exact pinned runner action `a421e438…`: `disk-size` is validated as bytes/K/M/G and written to AVD `disk.dataPartition.size`. Set `disk-size: 4G` on the existing API 37 Google APIs x86_64 runner, retaining all selectors and the strict zero-test guard. This is an evidence-based CI infrastructure fix, not a selector/product change; runtime validation awaits the next run. [Q29; user log; pinned action source; `.github/workflows/android-ci.yml`]

E113  CI-DIAGNOSTICS/UNVERIFIED  Post-mitigation Actions run `45835763115` still failed at `Timeout waiting for emulator to boot`; API 37 job `139964076949` produced no instrumentation XML, while JVM/lint/debug-APK job `139964076373` passed. `gh api` confirmed the job-log endpoint redirects to external Actions-results blob storage; its download returned EOF, so the new failure cause and effective AVD config could not be inspected from this environment. Added a pre-launch diagnostic script for filesystem free space, AVD `config.ini` partition entries, emulator version and adb state; added a fixture test that verifies 4G capture and that arbitrary environment secrets are not dumped. The hook was then included in run `45838281114`: JVM/lint/build job `139972850169` passed, but API 37 job `139972850529` again timed out before instrumentation and emitted no XML; the diagnostics-surface and upload steps completed. The diagnostic artifact download also returned EOF from blob storage, so its contents could not be inspected. [Q29; runs `45835763115`, `45838281114`; `.github/scripts/capture_emulator_setup.py`; `.github/workflows/android-ci.yml`; `test_emulator_setup_diagnostics.py`]

E114  CI-DIAGNOSTICS-ACCESS/ROOT-CAUSE  Run `45840619635`, job `139980970736`, failed before tests, but its Checks API annotation exposed the diagnostic facts despite log/artifact blob downloads returning EOF. The AVD config contains the runner's appended `disk.dataPartition.size=4G` after the original `6G` entry; runner free space is 5.9 GB. More importantly, `/usr/local/lib/android/sdk/emulator/emulator -version` exits 127 because `qemu-system-x86_64` cannot load `libpulse.so.0`. This identifies a concrete emulator runtime dependency failure behind the timeout; zero instrumentation cases ran. [Q29; run `45840619635`; Checks API annotation; `.github/scripts/capture_emulator_setup.py`]

E115  CI-FIX/ROOT-CAUSE  User added `logs_124029685500.zip` and `android-jvm-and-debug-45842920290.zip` in commit `50a93ed`. Selectively inspected only `API 37 emulator acceptance/7_Install libpulse and verify emulator runtime.txt`: `apt-get update` and `apt-get install libpulse0` succeeded, and `ldconfig` listed `/usr/lib/x86_64-linux-gnu/libpulse.so.0`. The final `emulator -version` command failed with `/usr/local/lib/android/sdk/emulator/emulator: No such file or directory` (127). This is because the pinned emulator action installs the emulator SDK inside its own `main`, after regular workflow steps. Run `45842920290` therefore ran zero selectors; the action itself was never entered. This is a workflow ordering defect, not an apt package failure. [Q29; commit `50a93ed`; run `45842920290`; step-7 log]

E116  CI-DIAGNOSTICS/IMPLEMENTATION  Added `.github/scripts/ensure_emulator_runtime.py`, which records apt, `ldconfig`, emulator-version and on-failure `ldd` output, writes a report artifact and emits bounded Check annotations. Mocked tests cover package-name fallback, successful runtime verification and missing-library failure annotation. The first wiring attempted to invoke the helper before the runner action installed the emulator binary, so that wiring was invalid and was not accepted as runtime evidence. [Q29; `ensure_emulator_runtime.py`; `test_emulator_runtime_dependencies.py`]

E117  CI-ORDERING-FIX/INFRA-VERIFIED  Moved the runtime-dependency helper and AVD diagnostics into the pinned action's `pre-emulator-launch-script`, after SDK/AVD setup but before emulator launch. Run `45844824684` confirms this order: the hook found `libpulse.so.0`, `emulator -version` succeeded at 37.3.10.0, AVD config had appended 4G, and 5.8 GB was free. However, the emulator still timed out and produced no instrumentation XML; JVM/build job passed. Thus prior missing-library and too-early-check defects are resolved, but actual QEMU boot remains blocked. Nine local planning/diagnostic tests passed; YAML and command ordering were validated and reverse-order mutation detected. [Q29; run `45844824684`; `.github/workflows/android-ci.yml`; pinned action `a421e438…`]

E118  CI-QEMU-DIAGNOSTICS/ROOT-CAUSE  Run `45847336869`, job `140004298691`, exercised the process-output shim and failure collector. The Check annotation exposed QEMU's exact fatal cause: `Not enough space to create userdata partition. Available: 5858.02 MB ... need 7372.80 MB.` It also showed both `disk.dataPartition.size=6G` and `4G` in config.ini. The emulator still consumed the earlier default, so the `4G` appended by the runner did not take effect. The QEMU log shim successfully made this exact message available despite Actions blob storage restrictions. [Q29; run `45847336869`; Checks API annotation; `capture_emulator_boot_failure.py`]

E119  CI-AVD-CONFIG-FIX/MEASURED-INEFFECTIVE-ALONE  Added `normalize_avd_userdata_size.py` to collapse generated AVD `disk.dataPartition.size` entries to exactly one `4G`. Run `45849594981`'s annotations confirm the normalization worked, but QEMU still required 7372.80 MB with 5857.95 MB available, so config normalization alone does not satisfy the host-space requirement. Twelve local tests passed and a duplicate-retention mutation was detected. The exact gate remained blocked before instrumentation. [Q29; run `45849594981`; `.github/scripts/normalize_avd_userdata_size.py`; `test_avd_userdata_normalization.py`]

E120  CI-DISK-CAPACITY-FIX/VERIFIED  Added a measured ephemeral-runner cleanup helper to remove only unused `/usr/share/dotnet` and `/opt/ghc`, clean apt archives, report each path's size and `df -Pk` before/after, and fail before QEMU if free space remains below 9,000,000 KiB. Run `45852107083` verified it removed `/usr/share/dotnet` (6,584,568 KiB), raised free space from 5,998,648 KiB to 12,700,264 KiB, and allowed API 37 QEMU to boot. Fourteen local tests passed, YAML/prelaunch order parsed, and threshold mutation was detected. Q29's emulator-capacity blocker is resolved; selectors remain unchanged. [Q29; run `45852107083`; `.github/scripts/free_emulator_runner_space.py`; `test_emulator_runner_disk_space.py`]

E121  ANDROID-VALIDATOR-RUNTIME/PARTIAL  On commit `9adf584`, run `45852107083`, API 37 job `140020849484` booted successfully and collected exactly all eight selectors. Results: PASS AppLaunch, malformed CLI last-good, both preset import/reject cases, and Q25 `validateInFreshProcessWithoutBindingListener` (fresh isolated process IDs, reserved listener untouched). FAIL Q25 `invalidNativeArgumentsNeverReportAccepted` timed out in the test's 8-second ResultReceiver wait. FAIL both existing DpiProxy selectors at the selected-SHA visible-label assertion before the real SOCKS request path. The exact selectors and strict zero-test guard were unchanged. This is first Android runtime evidence for the positive parse-only path, not Q25 acceptance, not a native negative proof, and not proxy traffic proof. Q29 is resolved; investigate the native negative selector through device logcat then rerun unchanged selectors. [Q25/Q29; run `45852107083`; annotations on check `140020849484`; TEST-I02-1.14/1.17]

E122  ANDROID-TEST-TRIAGE/INSUFFICIENT-LOG-EVIDENCE  Commit `383df9b` added a failure-only `adb logcat` query after the emulator-runner action. Run `45854140637` preserved all eight selector results and confirmed the prior negative-case timeout again, but the collector's `adb logcat -d -t 1000` itself hit its 15-second timeout after the runner action returned. The captured annotation therefore contains no Android log lines and cannot identify why the ResultReceiver timed out. Downloads of the run log and artifact both terminated with `EOF` in this environment; GitHub check annotations were retrieved through the API and independently corroborate selector outcomes and collector timeout. This does not establish an app/native root cause. [Q25; run `45854140637`; check `140027953793`; commit `383df9b`]

E123  ANDROID-LOGCAT-BEFORE-TEARDOWN/INSUFFICIENT  Run `45856207765` (check `140035202958`; workflow-dispatch rerun check `140038064237`) did not produce Android instrumentation selector annotations or XML; the summarizer reported no collected tests. The failure annotation showed the connected-test task still had `adb -s emulator-5554 shell logcat -G 2M` running while QEMU remained alive and `adb devices -l` listed the emulator. The post-Gradle snapshot did not exist, so the failure collector again fell back to `adb logcat -d`, which timed out after 15 seconds. This establishes a separate emulator/ADB/logcat initialization stall before selector results, not a negative-validator runtime outcome. The run did not disprove the earlier eight-selector run. Log downloads returned EOF; API annotations are the evidence available here. [Q25; run `45856207765`; checks `140035202958`/`140035202958`]

E124  ANDROID-LOGCAT-STREAM-DURING-TEST/NO-SELECTOR-EVIDENCE  Run `45857998235`, check `140041381919`, exercised the background logcat capture and uploaded its diagnostics, but yielded no Android instrumentation selector annotations/XML; the strict summarizer failed rather than treating zero tests as PASS. QEMU remained alive, `adb devices -l` showed emulator-5554 online, and the captured tail contained repeated system `AppIdPermissionPolicy` GMS warnings only—not app/service/native fatal or validator-stage lines. The process snapshot showed the logcat stream and an `adb shell settings put system accelerometer_rotation 1` command alive during cleanup. This is another Android Gradle/ADB test-startup/teardown stall; it does not tell us whether the selectors ran or resolve the native negative timeout. [Q25; run `45857998235`; check `140041381919`; commit `75286b7`]

E125  VALIDATOR-STAGE-LOGGING/COMPILED-NO-RUNTIME-EVIDENCE  Added non-sensitive `ByedpiValidator` stage logs: request received with argv count, native parser entry, native return status/failure, and `ResultReceiver.send()` return. The tag is matched by the logcat filter, and no raw strategy arguments are logged. Plan consistency test checks the stages. Commit `115d71d` passed CI JVM tests, lint, and debug APK; API 37 instrumentation job `140044589952` failed with generic exit code 2 and no selector annotations/XML; captured logcat was empty and no validator-stage log was emitted. Thus the code compiles in the app build, but Android native negative proof remains untested on this run. Local 14-test suite, YAML/shell checks, and stage-log mutation pass. [Q25; run `45858945791`; check `140044589952`; `ByedpiValidatorService.kt`]

E126  ANDROID-RUNNER-LOGS/ROOT-CAUSE-CONFIRMED  Fetched user-pushed commit `01bbc31` containing `logs_124070263114.zip` (run `45857998235`, tested SHA `75286b7`) and `logs_124072795478.zip` (run `45858945791`, tested SHA `115d71d`). Both step-8 logs show the emulator completed boot (`sys.boot_completed=1`) and animation setup, then the pinned `reactivecircus/android-emulator-runner` executed each line of its `script` as a separate `/usr/bin/sh -c` call. The inline `stop_logcat` function did not survive to the separate trap shell (`stop_logcat: not found`); the following standalone `if gradle ... \\` line failed with `Syntax error: end of file unexpected (expecting "then")`, action exit 2. Gradle never ran and no selector executed. The QEMU text “Increasing screen off timeout, logcat buffer size to 2M” is informational, not an ADB/logcat startup failure. These two runs are workflow-harness failures, not validator/runtime evidence; run `45852107083` remains the last valid Q25 runtime result. The uploaded logs corrected the previous provisional interpretation. [Q25/INV8; `logs_124070263114.zip`; `logs_124072795478.zip`; pinned action `a421e43855164a8197daf9d8d40fe71c6996bb0d`; `src/script-parser.ts`]

E127  RUNNER-ADAPTER-E2E/LOCAL-VERIFIED-AWAITING-CI  Replaced the emulator action's multi-line `script` body with one command, `bash .github/scripts/run_android_acceptance.sh`; that Bash helper owns logcat PID/traps and the Gradle invocation, retains the same eight ordered Android selectors, and returns Gradle's exact status. Added `TEST-I02-CI.3` under `CT-I02-CI.1` / `INV8`, wired into JVM CI; its fake adb/Gradle E2E checks workflow→helper wiring, exact selector argv, logcat artifact and child cleanup for both status 0 and status 23. Producer-removal, logcat-cleanup-removal, and workflow/EDGE-bypass mutations each caused this test to fail and were restored. All 16 local acceptance/plan tests pass; YAML parses; Bash syntax, Python compilation and `git diff --check` pass. Actions run `45869734483` on commit `611887b` validated the correction: the JVM/build job and new harness E2E step passed, and all eight unchanged Android selectors were collected. Five passed, the negative native-argument selector again timed out waiting for the disposable validator, and the two proxy selectors failed at their pre-request selected-SHA label assertions. The strict summarizer failed, preserving the gate. Full run-log and emulator-artifact downloads returned EOF; GitHub check annotations expose per-selector outcomes. This is adapter runtime evidence only, not Q25 acceptance. Q25 remains open; keep the native failure distinct from both proxy label assertions. [INV8; CT-I02-CI.1; TEST-I02-CI.3; `.github/scripts/run_android_acceptance.sh`; `test_android_acceptance_runner.py`]

E128  Q25-NEGATIVE-CALLBACK-ROOT-CAUSE/BASELINE-PASS-MUTATIONS-PENDING  The diagnostic-only follow-up (commits `ab030a2`, `309d204`, `ae79a0c`; collector + synthetic tests only) retained crash context beside validator stage evidence, bounded streaming/output, and redacted `invalid value:` payloads. Runs `45876844283` and `45878232425` still timed out in the negative selector; the first annotation also clipped exception context, so capture priority was corrected. Run `45879663346` then exposed the actual harness defect: `ClassNotFoundException` for `DpiNativeLifecycleAcceptanceTest$validate$receiver$1` while the isolated app service unparcelled an AndroidTest-defined anonymous `ResultReceiver`. The production `ByedpiValidatorClient` callback is in the app APK and is loadable by that process. Commit `98e2ce0` therefore reuses that client callback for the same malformed argv (`--port`, `not-a-port`) and exact selector, while asserting a typed rejection, positive disposable-process ID, and the native parser rejection diagnostic; service code, selector, acceptance gate and native input were not weakened or changed. Run `45881310690`: JVM/lint/build job passed; API 37 collected all eight unchanged selectors, with six PASS including positive/no-listener and malformed-native rejection, and two existing Proxy selectors FAIL at the selected-SHA UI label before request-path assertions. The strict summarizer failed. This establishes the Q25 malformed-input negative baseline, not its required JNI/side-effect mutation sensitivity and not `:engine` acceptance. Next: execute Q25 producer-removal/force-success and no-side-effect mutation kill checks separately, restore and rerun baseline; only then may `:engine` start. Proxy caller/UI label failures and Q28 VPN adapter remain separate I02 blockers. Physical Nothing Phone (3a) Wi-Fi/cellular testing remains after runnable Proxy/VPN paths and CI/integration evidence; Telegram is I03. [Q25; commits `ab030a2`, `309d204`, `ae79a0c`, `98e2ce0`; runs `45876844283`, `45878232425`, `45879663346`, `45881310690`; checks `140121055535`; `capture_emulator_boot_failure.py`; `DpiNativeLifecycleAcceptanceTest`; `ByedpiValidatorClient`]

E129  Q25-ENGINE-TEST-FIRST/LOCAL-HARNESS-PASS-ANDROID-UNRUN  Added the already-planned TEST-I02-1.15 selector `engineReportsReadyAfterSocksGreetingAndStopReleasesPort`: app UI start, actual SOCKS5 no-auth greeting, isolated `:engine` process presence, RUNNING status, stop, process exit and listener release. Added this ninth exact Android selector to the runner and strict summary set; the prior eight selectors remain byte-for-byte and ordered unchanged. Updated local runner/plan consistency expectations and TEST-I02-CI.3 count. All 17 acceptance/plan Python tests pass, including the fake Gradle-status/logcat-cleanup runner E2E; `git diff --check` passes. Android compilation/runtime is NOT RUN: this checkout has no Gradle wrapper or installed `gradle`; no red runtime result is claimed. No engine production code changed. [Q25; TEST-I02-1.15; TEST-I02-CI.3; `.github/scripts/run_android_acceptance.sh`; `summarize_android_test_results.py`; `DpiNativeLifecycleAcceptanceTest`]

E130  Q25-ENGINE-TEST-FIRST/CI-ANDROID-RESULT-INDETERMINATE  Pushed `c7a21d0` on `arena/d6f170bf-test`; Actions run `45950230912` (JVM job `140344112332`, emulator job `140344112592`). JVM runner harness, lint, debug APK, exact JVM selectors and their summarizer passed. API 37 Android acceptance step and strict Android summarizer failed (job exit 1). The check annotations contain no per-selector result; `gh run view --log` and `gh run download` both returned EOF, and the artifact list shows an emulator report artifact but it could not be retrieved. Therefore do not classify the new lifecycle selector or any Android selector as PASS or FAIL from this run; selector collection and failure cause are NOT ESTABLISHED. This is not Android runtime acceptance or evidence of an engine implementation defect. No proxy-request result is claimed. The planned TEST-I02-1.15 test-first gate remains unresolved; do not start engine production work until a valid collected test-first result is available and reviewed. [Q25; run `45950230912`; checks `140344112332`, `140344112592`; commit `c7a21d0`]

E131  Q25-LIFECYCLE-TEST-IMPORT-FIX/CAUSE-UNCONFIRMED  A source review after run `45950230912` found the new Android test had dropped its `AndroidJUnit4` import during import editing; restored that import. This is a plausible Android-test compile blocker, but because the API job yielded no selector annotations/XML and its logs/artifact were unavailable, it is NOT established as the cause of run `45950230912`. The 17 Python acceptance/plan tests and `git diff --check` pass after the fix; Android Kotlin compilation remains unverified locally. Re-run unchanged gates on corrected source; only selector-level reports can establish test outcomes. [Q25; TEST-I02-1.15; `DpiNativeLifecycleAcceptanceTest`; run `45950230912`]

E132  Q25-ENGINE-TEST-FIRST/RED-AT-ISOLATED-PROCESS-ASSERTION  Corrected commit `0743bdf` run `45951287708` collected all nine exact Android selectors. JVM/build job passed. Six selectors passed, including both restored validator selectors; both existing Proxy selectors failed at selected-SHA labels before request assertions. TEST-I02-1.15 failed at `Ready ByeDPI engine must live in the isolated :engine process`: the prior SOCKS5 greeting assertion had passed, but no `:engine` process was present. Because the assertion aborted before the stop action, this run does not test process termination/listener release or establish an engine lifecycle. This is first valid test-first red evidence for the missing isolated engine path, not infrastructure failure or Q25 acceptance. Now implement only the planned TEST-I02-1.15 engine service/readiness/stop slice; TEST-I02-1.16 occupied-port/startup-cancellation remains a later separate gate. [Q25; TEST-I02-1.15; run `45951287708`; checks `140347496185`, `140347496542`; commit `0743bdf`]

E133  Q25-ENGINE-SLICE/IMPLEMENTED-LOCALLY-AWAITING-CI  After the valid TEST-I02-1.15 red, added app-owned `:engine` service in its own process, same typed argv validation before start, explicit READY only after a process-local listener-bound check plus SOCKS5 greeting, foreground notification, native cooperative stop (`request_stop`/listener shutdown), bounded process-kill fallback, and UI READY/STOPPING/STOPPED/FAILED states with pinned SHA label. The test now checks that SHA label after engine PID and greeting; stop still requires process disappearance and listener release. No request-path result is inferred from this lifecycle test. Local 17-test Python suite, XML parsing, shell syntax, `git diff --check`, and host GCC syntax checks for `main.c`/`proxy.c` pass (temporary `android/log.h` stub only); Android/Kotlin/NDK build and runtime were NOT RUN at this entry; follow-up run is recorded separately below. Mutation sensitivity, occupied-port/start-cancellation TEST-I02-1.16, Proxy HTTP selectors, and release/device evidence remain separate. [Q25; TEST-I02-1.15; `ByedpiEngineService.kt`; `ByedpiEngineClient.kt`; `ByedpiNativeBridge.kt`; `byedpi_jni.c`; `proxy.c`]

E134  Q25-ENGINE-CI/BUILD-AND-ESPRESSO-FOCUS-BLOCKED  Commit `bdde432`, Actions run `45953317841` (JVM job `140353958997`, API job `140353958647`). The JVM job failed at `Lint and assemble debug APK`; exact lint/build diagnostics and run logs were unavailable (log endpoint EOF), and JVM selector step was skipped. The API 37 runner collected all nine selectors and emitted individual annotations: PASS `AppLaunchAcceptanceTest`, both Q25 validator selectors; six Espresso UI selectors—including TEST-I02-1.15 and both Proxy selectors—failed with `RootViewWithoutFocusException` before the UI operations/assertions. Thus the engine lifecycle selector did not tap Start, perform a SOCKS greeting, observe `:engine`, or reach stop/release; all those results are NOT RUN. Proxy label failures from run `45951287708` remain the last label evidence; this run has no Proxy request-path result. Overall CI remains red. Do not treat these UI-focus errors or the inaccessible lint diagnostics as product acceptance/failures; investigate both before relying on lifecycle evidence. [Q25/INV8; run `45953317841`; checks `140353958647`, `140353958997`; commit `bdde432`]

E135  INV8-FAILURE-DIAGNOSTICS/LOCAL-TESTED-AWAITING-CI  Added fail-closed Gradle wrapper/reporting and TEST-I02-CI.4 to surface bounded lint/build diagnostics as a check annotation while preserving the exact Gradle exit status; added TEST-I02-CI.5 so `RootViewWithoutFocusException` is summarized as ERROR with bounded stack context, while exact selector mismatch/skip/zero/failure gates remain nonzero. Workflow now tests both helpers before build. All 20 local Python acceptance/plan tests pass; Bash syntax, XML, selector sync and `git diff --check` pass. These diagnostics are not yet verified in GitHub Actions. No Android engine lifecycle/request/device acceptance is inferred. [INV8; TEST-I02-CI.4/.5; `run_gradle_with_diagnostics.sh`; `summarize_android_test_results.py`]

E136  Q25-ENGINE-RUNTIME-PARTIAL/READY-CALLBACK-BLOCKED  Run `45955199380` on commit `2c837e5` verified both new diagnostic unit steps. The Gradle annotation surfaced the exact lint error: `ByedpiEngineService.kt:225` posts notifications on API 33+ without `POST_NOTIFICATIONS`; Lint found 1 error/9 warnings, so the JVM selectors were skipped and the JVM job stayed red. The API 37 run collected all nine selectors. PASS: AppLaunch, both Q25 validator selectors, config rejection, both preset import/reject selectors (six total). FAIL: the engine lifecycle selector reached and passed the external SOCKS greeting and `:engine` process assertions, then observed UI text `Запуск ByeDPI…` instead of the pinned-SHA READY label; stop/release were not reached. Both Proxy selectors failed before request traffic: the default Proxy selector also saw STARTING status, while the imported-preset selector saw `Активная стратегия: neutral-default`. The manifest lacked POST_NOTIFICATIONS, and `updateNotification()` ran before READY was sent; adding a permission guard should prevent a notification exception from suppressing the callback, but the exception itself was not separately captured. This is partial startup evidence, not readiness or stop acceptance; no HTTP/request-path or bypass result. [Q25/INV8; run `45955199380`; checks `140359962722`, `140359963010`; commit `2c837e5`]

E137  Q25-ENGINE-LIFECYCLE/SELECTOR-PASS-PROXY-SEPARATE-FAIL  Commit `c04c6d7` declares `POST_NOTIFICATIONS` and guards status notification updates when permission is ungranted. Run `45957050755`: JVM lint/assemble, all exact JVM selectors, and both CI diagnostic contract steps passed. API 37 collected all nine exact selectors; the engine lifecycle selector passed end-to-end, including SOCKS5 greeting/READY revision and stop releasing the engine port. App launch, both validator selectors, config rejection, and both preset parser selectors also passed. Overall run remains red only on the two Proxy selectors: default start status still read `Запуск ByeDPI…` at the immediate UI assertion; imported preset still showed `neutral-default` rather than selected revision. Both fail before the real SOCKS request assertions; do not claim request/bypass behavior. TEST-I02-1.15 engine lifecycle is now CI-verified on API 37, but broader I02 acceptance remains blocked by the separate Proxy UI/profile/request track and device/release evidence. [Q25/INV8; run `45957050755`; checks `140365844210`, `140365844470`; commit `c04c6d7`]

E138  Q25-ENGINE-NEGATIVE-LIFECYCLE/TEST-ADDED-FAILS-ON-INTERRUPTED-VALIDATION  With TEST-I02-1.15 verified, added the separately scoped TEST-I02-1.16 selector `occupiedPortAndStartupCancellationDoNotReportRunning`: an independently bound 127.0.0.1:1080 must remain owner while Start ends visibly failed/no engine process; a same-main-loop Start→Stop invalidates asynchronous validation before service launch and must remain stopped/no process/no listener. Run `45958656956` compiled and collected the new selector, but cancellation interrupted `ByedpiValidatorClient` at `CountDownLatch.await` and escaped as an uncaught `InterruptedException`; instrumentation process crashed, preventing reliable 1.15 retest. This is actionable negative evidence, not accepted 1.16 behavior. The exact 10-selector gate and local 20-test/plan suite passed; fix interruption cleanup and rerun. Artifact download via `gh run download` returned EOF; check annotation retains the interruption stack. Proxy, mutation, VPN, and device evidence remain separate. [Q25; TEST-I02-1.16; run `45958656956`; job `140370987540`; artifact retrieval EOF]

E139  Q25-VALIDATOR-CANCELLATION/CATCH-INTERRUPT-AND-CLEANUP-IMPLEMENTED  Updated `ByedpiValidatorClient.validateArguments()` to catch worker interruption during latch wait, stop the disposable validator service, restore the interrupt flag, and return a cancellation result instead of allowing an uncaught thread exception to kill the app process. This directly addresses TEST-I02-1.16's observed stack; UI generation invalidation still prevents stale callback state. Commit `ff43a9f` compiled and JVM/build checks passed; on run `45960128318`, instrumentation did not crash, but seven UI selectors including TEST-I02-1.16 errored on `RootViewWithoutFocusException` with `has-window-focus=false`, so neither occupied-port/cancel nor engine lifecycle was established in that run. [Q25/INV8; `ByedpiValidatorClient.kt`; run `45960128318`; API job `140375732017`]

E140  Q25-CURRENT-EMULATOR-FOCUS/TEST-RESULTS-UNESTABLISHED  Run `45960128318` on `ff43a9f`: JVM build and all JVM selectors passed; API runner collected reports but seven Espresso/UI selectors emitted `RootViewWithoutFocusException` after waiting 10 seconds, each root showing `has-window-focus=false`. AppLaunch and both native validator selectors passed. This is classified as infrastructure ERROR, not product FAIL; TEST-I02-1.16 has no result, and later UI lifecycle/Proxy outcomes are NOT RUN/NOT ESTABLISHED. User supplied `logs_124340159862.zip` (`b305e58`); it contains Actions step output and a post-run logcat excerpt, but not the instrumentation XML or a live-window snapshot. At teardown it shows the emulator already stopped and package removal, so the window-focus owner at failure time remains unknown; do not attribute the focus loss to a product defect yet. Added pre-teardown window/activity/input dumpsys capture to the Android runner for the next failure. [INV8; run `45960128318`; API job `140375732017`; artifact `15180591684`]

E141  Q25-VALIDATOR-RESTART/ROOT-CAUSE-FOUND-INITIAL-FIX-INSUFFICIENT  User-added Actions bundle `logs_124340159862.zip` (commit `b305e58`) confirms the supposedly one-shot validator killed its own process while still a started service: ActivityManager logged `Scheduling restart of crashed service` and launched validator PIDs 5913 and 5927 after PID 5899/5913 exited. `START_NOT_STICKY` alone did not cancel the outstanding start request. Fixed by calling `stopSelfResult(startId)` before intentional process death on both valid and invalid request paths. Extended TEST-I02-1.14 to require a 1.5s quiet window without a `:validator` process after two responses, which should catch delayed restarts. Also enhanced the acceptance runner to capture bounded `dumpsys window`, `activity activities`, and `input` focus snapshots before emulator teardown; these were absent from the supplied post-run bundle. Local Python/Bash/diff checks pass; Android build/runtime CI pending. Validator restart is a confirmed product lifecycle defect; the Espresso no-window-focus root cause remains unresolved and is not attributed to it. [Q25; TEST-I02-1.14; TEST-I02-1.16 diagnostics; archive commit `b305e58`; run `45960128318`]

E142  Q25-ENGINE-NEGATIVE-RESULTS/15-16-PASS-SECONDARY-RACES-FIX-PENDING-CI  Run `45962621573` on `5207b8e` collected all 10 Android selectors: eight passed including TEST-I02-1.14/1.15/1.16; the only test failures were the two separate Proxy selectors, both still failing at UI labels before request traffic. RootViewWithoutFocusException did not recur. The saved logcat did reveal two independent lifecycle defects during teardown: (1) `:engine` readiness executor threw uncaught `InterruptedException` from `Thread.sleep()` when service teardown interrupted readiness; (2) validator processes still showed ActivityManager restarts, indicating the initial `stopSelfResult`-after-callback fix left a race with the next serialized start. Follow-up source changes now move `stopSelfResult(startId)` before callback delivery, prevent `onDestroy()` from killing a normal terminalization before callback delivery, set engine state to STOPPING before interrupting readiness, and convert readiness sleep interruption to a clean false return. The runner now captures window/activity/input focus state before emulator teardown. These changes are not yet CI-verified. TEST-I02-1.14/1.15/1.16 results from 459626 are valid API 37 passes on that tested commit; broader Q25 has these teardown races to close, and I02 remains blocked by the separate Proxy request path plus device/release evidence. [Q25/INV8; run `45962621573`; checks `140383764068`, `140383763810`; commit `5207b8e`]

E143  Q25-VALIDATOR-TERMINALIZATION/45M-API-JOB-TIMEOUT-UNDIAGNOSED  Run `45964323239` built `7b83917`: JVM/build job passed, but API 37 `Run exact Android acceptance selectors` remained in progress for 45 minutes; GitHub canceled the job at its max execution time before reports/failure diagnostics/upload ran. No selector result is established for this commit. `gh run view --log-failed` returned EOF for server-side log bundle `logs_124351293307.zip`, and no run artifact was uploaded. The suspected deadlock boundary was validator `stopSelfResult(startId)` called from its worker before callback; the next revision moved terminalization onto the service main Handler but still stopped before callback. Run `45971773243` then shows that order suppresses the response because Android kills the isolated process as soon as the started service is stopped. The Android runner now bounds connected tests to 25m and captures live window/activity/input dumpsys on failure, leaving time for failure steps/artifact upload. The exact failure was surfaced in run `45971773243` annotations; no further archive is needed for that diagnosis. [Q25/INV8; run `45964323239`; API job `140389257911`; commit `7b83917`]

E144  Q25-VALIDATOR-RESPONSE-ORDER/CALLBACK-BEFORE-STOP-PENDING-CI  Run `45971773243` built `6194016`; JVM/build and diagnostics tests passed, but Android validators returned timeout and the engine lifecycle test consequently could not complete its SOCKS greeting. TEST-I02-1.16 passed; config/preset/AppLaunch passed; both Proxy selectors still failed at labels before request traffic. The failure annotation and logcat show ActivityManager killing `:validator` with `isolated not needed` immediately after native validation, before the callback reached the caller; the attempted `stopSelfResult`-before-callback ordering suppressed the response. Corrected ordering now sends `ResultReceiver` on the service main Handler first, then `stopSelfResult(startId)`, then kills the process in that same main-thread turn. This avoids the prior worker/stop race while ensuring Android cannot terminate the isolated process before delivering the response. Run stayed within 11m and uploaded artifacts. Validator response + fresh-process quiet gate and engine lifecycle are not verified on this new ordering; rerun required. [Q25/INV8; run `45971773243`; checks `140413678518`, `140413679058`; commit `6194016`]

E145  Q25-VALIDATOR-ORDER-FIX-PROVEN/ENGINE-UI-AND-IMPORTED-PRESET-STILL-BLOCKED  Run `45973579146` built `0f90d83`: JVM/lint/build passed; all 10 exact API 37 selectors executed in 10m42s and focus exceptions did not recur. Crucially, both `validateInFreshProcessWithoutBindingListener` and `invalidNativeArgumentsNeverReportAccepted` now PASS after callback-before-stop; TEST-I02-1.16 and config/preset/AppLaunch also PASS. `engineReportsReadyAfterSocksGreetingAndStopReleasesPort` still fails because status remained `Запуск ByeDPI…` after the test had already observed a successful SOCKS5 greeting and `:engine` PID; this is not a focus error and does not establish the full selector (UI callback/stop/process release remain unproven). Default Proxy selector likewise failed its immediate status assertion before request assertions. Imported-preset selector failed at the active profile label (`neutral-default`) before HTTP traffic; this confirms the known product gap—import is preview-only and does not yet activate validated argv. No SOCKS request/bypass success is inferred. New source waits boundedly for async status in lifecycle/default-path tests, retains the imported-preset SHA assertion, and adds bounded engine-tag/process logcat evidence ahead of validator details in failure annotations. CI report artifact and job log downloads returned EOF, so no archive needed for the evidence already in annotations; next run should expose focused engine lifecycle logs. Local 20 acceptance Python tests and `git diff --check` pass; local Gradle build was not run because repository has no `gradlew`. Changes are pending CI. [Q25/INV8; run `45973579146`; API job `140419672749`; JVM job `140419672963`; commit `0f90d83`]

E146  Q25-ENGINE-UI-POLL/DEFAULT-REAL-SOCKS-PASS-IMPORTED-PRESET-REMAINS-BLOCKED  Run `45975453214` built `eb2e47b`: JVM/lint/build passed. The bounded status wait resolved the engine UI ambiguity: `engineReportsReadyAfterSocksGreetingAndStopReleasesPort` now PASS end-to-end (greeting, pinned revision status, isolated process termination, listener release). The ordinary `startProxyAndCompleteRealSocksRequest` selector also PASS, establishing a real local HTTP fixture response through the default SOCKS path only. Validator positive/negative selectors, occupied-port/cancel, config/preset parser and AppLaunch all PASS. Focus errors absent. The only failing Android selector is `startProxyWithImportedPresetAndCompleteRealSocksRequest`, still stopped at `Активная стратегия: neutral-default` instead of selected SHA before any HTTP traffic. Thus native lifecycle + default local SOCKS request now pass, but imported-profile activation/request, external Proxy bypass, VPN, and device/release remain unresolved and distinct. The new engine-only log filter was too broad and its bounded tail was crowded by validator process entries; tighten it to `:engine` and add explicit non-sensitive engine stage logs before relying on it. Report artifact/log downloads still returned EOF. [Q25/INV8; run `45975453214`; API job `140425934433`; JVM job `140425934814`; commit `eb2e47b`]
E147  Q25-IMPORT-DRY-VALIDATION-TO-ACTIVE-ARGV-PENDING-CI  To close the imported-preset blocker without weakening TEST-I02-1.5, Import now remains preview-first but validates the exact lowered preset argv plus loopback/listener args in isolated `:validator`; only RESULT_ACCEPTED promotes it to last-good active UI/argv. Rejected, unsupported-capability, or lowering-failed candidates preserve prior active args, and validation does not start `:engine` or bind port 1080. Proxy start reuses the exact accepted argv without spawning a duplicate validator, then passes it to `:engine`; default args still receive native validation at first start. Added the planned dedicated TEST-I02-1.6 selector `DpiPresetAcceptanceTest#importPresetAndNativeDryValidateWithoutStartingListener` (exact API selector list now 11), updated existing preset/Proxy assertions to preserve last-good semantics, and added non-sensitive engine lifecycle logs with a narrowed `:engine` diagnostic filter. Local acceptance Python suite 20/20, shell syntax, resource XML and diff checks pass; repository has no `gradlew`, so no local Android compile/runtime check. This is not CI-verified; exact API 37 run pending. Imported HTTP request, external bypass, mutation, VPN, device/release remain distinct gates. [Q25; TEST-I02-1.5/1.6; based on run `45975453214`; implementation pending CI]

E148  ACCEPTANCE-PERFORMANCE-OPTIMIZATION/CACHE-REF-SETUP-FAIL-AND-CORRECTED  Run `45979747701` built `53b9b9c` failed API job setup in 2s because the guessed `actions/cache` pin `0c45773...` does not exist; the API 37 selectors did not run, so this is not an Android test result. The consolidated JVM/lint/build job passed in 2m52s, including the new missing-SDK bootstrap tests and one combined Gradle invocation for lint/assemble/unit tests. Queried GitHub's `actions/cache` v4 ref and corrected the immutable commit pin to `0057852bfaa89a56745cba8c7296529d2fc39830`; the optimization has not yet been runtime-verified. [run `45979747701`; API job `140440331525`; JVM job `140440331946`; commit `53b9b9c`]

E149  PERFORMANCE-BASELINE/ALL-11-SELECTORS-PASS-WARM-CACHE-PATH-CORRECTION  Run `45980232656` built `20c803c` completed success: API job `140441977237` passed in 11m13s; JVM/lint/build passed in 3m22s, including one Gradle invocation for lint + APK + JVM selectors. All 11 exact API selectors are green (including both validator calls, engine readiness/stop, imported preset dry validation without binding, default and imported local HTTP/SOCKS requests, and negative startup); the single UI-focus error is absent. JUnit timing annotations show the visible cases totaling about 53s, so emulator setup/boot and build dominate this run; full action logs/artifacts still return EOF. The cache path was initially keyed at `android-37`, but the pinned emulator action constructs system image package `system-images;android-37.0;google_apis;x86_64`; cache API shows no new key after this run. Corrected cache path to `system-images/android-37.0/google_apis/x86_64`; warm-cache hit/save remains pending. Do not revive the old full-AVD snapshot cache: earlier run `45706816605` restored it in 48s, then selectors ran 9m17s versus 9m14s cold, and AVD wake/keyguard issues caused UI errors; it was explicitly removed in commit `6c718e7`. [run `45980232656`; API `140441977237`; JVM `140441977668`; commit `20c803c`; prior cache evaluation E83]

E150  PERFORMANCE-RETRY/EMULATOR-ACTION-EXCEEDED-JOB-LIMIT-UNDIAGNOSED  Run `45982032789` built `604a2f3`: JVM/lint/build passed in 2m51s, but API job `140448078894` stayed in `Run exact Android acceptance selectors` beyond the 45m job limit; GitHub ended it after about 55m. No instrumentation annotations or artifact were produced, so no selector outcome is established and no causal link to the corrected system-image cache path is established. The prior successful `45980232656` already proves all 11 selectors on the same app/test code before this cache-path-only commit. Cache API still showed no new image-cache entry (post-cache step never ran). Hardened failure focus collection by putting independent 15s/2s-kill timeouts on each `adb dumpsys` call so a disconnected emulator cannot hang diagnostics after the 25m Gradle cap. Current local suite 22/22 and shell syntax/diff checks pass; this timeout hardening and cache path need another hosted run. [run `45982032789`; API job `140448078894`; commit `604a2f3`]

E151  MUTATION/PRODUCER-REMOVAL-SENSITIVE  Replaced the selected ByeDPI `main(argv)` engine producer in JNI with an immediate return, leaving validator, service, UI, listener readiness and exact selectors intact. API 37 run `45995636276` built mutation commit `dca01db`; collection/setup succeeded and the required engine readiness selector plus both exact Proxy request selectors failed at their real SOCKS readiness assertions, while parser/validator/preset/config/AppLaunch selectors passed. This is expected assertion-red sensitivity evidence: no SOCKS listener was produced, so no HTTP fixture request could pass. JVM/build passed. [CT-I02-S1.1; TEST-I02-1.1/1.5; run `45995636276`, API job `140494215380`; mutation `dca01db`]

E152  MUTATION/CALLER-BYPASS-SENSITIVE  Disabled the actual `MainActivity` Import button callback while leaving importer/native services and engine available. API 37 run `45997434904` built mutation commit `6f86010`; exact selectors collected, and the imported preset request selector failed because no imported preview/revision reached the UI; typed preview/activation and malformed-import callers also failed their visible UI assertions. Ordinary default Proxy request and unrelated validators passed. This is expected assertion-red sensitivity to bypass of the real import caller, not a setup/collection failure. [CT-I02-S1.2/S1.3; TEST-I02-1.2/1.3/1.5/1.6; run `45997434904`, API job `140500257452`; mutation `6f86010`]

E153  SLICE-I02-1/RESTORED-BASELINE-PASS  Restored production commit `6e6fa2b` run `45999085212` passed both jobs: JVM/lint/build in 3m33s and all 11 exact API 37 selectors in 9m55s. All validator, engine readiness/stop, imported preset dry-validation, default and imported local SOCKS/HTTP request, rejection/cancellation and AppLaunch selectors passed. Combined with E151/E152, producer removal and real Import caller bypass are execution-closed at CI emulator/local-fixture level; target-phone external bypass remains NOT RUN. Proceeding to Slice 2 acceptance-first work does not close I02. [run `45999085212`; jobs `140505853758`/`140505853301`; commit `6e6fa2b`; TEST-I02-1.1–1.17]

E154  SLICE-I02-2/ACCEPTANCE-FIRST-SKELETON-LOCAL-VERIFIED-AWAITING-CI  On restored Slice 1 baseline `6e6fa2b` / run `45999085212` (E153), opened the next serial slice: added exact `DpiVpnAcceptanceTest#startHevVpnExcludeTelegramAndRelayAndRevoke` to the API 37 runner and strict result summarizer. Its current test-first skeleton asserts app-owned `VpnService` discovery, `BIND_VPN_SERVICE`, and visible “Запустить VPN” control; the current product source lacks the service so API instrumentation should report the named assertion-red if collection/build succeed. The same selector is explicitly not complete acceptance: before VPN production code it must be extended for Android consent, actual TUN/HEV→ByeDPI fixture traffic from a distinct test UID, package exclusions, and system revoke/cleanup. Updated Slice 2 plan/README and plan consistency traceability. Local 22/22 Python tests, Bash syntax, and `git diff --check` pass. No VPN/HEV production code was changed; Android compile/selector collection pending hosted Actions. [INV7; CT-I02-S2.1; TEST-I02-2.1; files: `DpiVpnAcceptanceTest.kt`, acceptance runner/summarizer, I02 plan]

E155  SLICE-I02-2/TEST-FIRST-COLLECTION-AND-EXPECTED-RED  Commit `948945f` run `46000995967`: JVM/lint/build passed in 3m36s; API 37 runner and all 12 exact selectors collected, but the API job correctly failed because `DpiVpnAcceptanceTest#startHevVpnExcludeTelegramAndRelayAndRevoke` asserted the missing app-owned VpnService. Annotation is a direct JUnit assertion (`VpnService` producer absent), not setup/selector/runner failure. The other 11 selectors passed. This closes only test collection and the first missing-producer witness; no VPN/HEV product behavior, consent, traffic, package policy or revoke was tested. The selector must be extended to the full CT before production code is admitted. [run `46000995967`; jobs `140512292500`/`140512292033`; commit `948945f`; TEST-I02-2.1]

E156  SLICE-I02-2/EXPANDED-ACCEPTANCE-ORACLE-UNVERIFIED  After the expected-red collection run `46000995967` (E155), expanded TEST-I02-2.1 before any VPN production code: it now specifies system consent, active VPN, a distinct androidTest-package UID client, deterministic host fixture response through the TUN, VPN UID-range assertions for test/app/Telegram, system Settings disconnect, stopped state and independent Proxy listener. Added test-only service/manifest and a local host fixture with bounded startup/cleanup in the Android runner; added UiAutomator dependency for system consent/revoke. Local 22/22 Python tests pass (including runner fixture process cleanup), Bash syntax and `git diff --check` pass. No Android/Kotlin compile or execution of the expanded test has occurred; the only runtime red remains the earlier service-absent assertion on the simpler body. Keep production VPN/HEV unmodified until hosted compile exposes any harness defects. [INV7; CT-I02-S2.1; TEST-I02-2.1; E154–E155]

E157  SLICE-I02-2/EXPANDED-TEST-RUN-ERROR-RESULT-UNKNOWN  Run `46003036244` built `5db6535`: JVM/lint/build and the Android runner harness passed, but API job `140519245662` failed in the exact-selector command and strict summarizer. No per-selector annotations or instrumentation XML outcome was available; artifact and run-log downloads returned EOF, and no per-test Android result annotations were emitted. The other job confirms JVM code, not Android test-source compilation. Therefore the expanded DpiVpn selector outcome is NOT ESTABLISHED; do not classify it as expected-red or infer a Kotlin compile error. Before changing test assertions or adding VPN production code, improve the runner to emit bounded Gradle failure diagnostics and retain its command log as an artifact, then rerun. [run `46003036244`; API job `140519245662`; commit `5db6535`]

E158  SLICE-I02-2/GRADLE-FAILURE-DIAGNOSTICS-AND-ARTIFACT-LOCAL-VERIFIED  Because run `46003036244` had no accessible per-test output, the Android acceptance helper now captures the full Gradle/timeout output at `artifacts/android-acceptance-gradle.log`, emits it into the job log, runs the existing bounded/redacting `summarize_gradle_failure.py` annotation on failure, preserves the exact Gradle/timeout status, and uploads the log. Runner harness asserts the fixture and logcat cleanup plus status 0/23 behavior; Python suite 22/22, Bash syntax and `git diff --check` pass. Android retry is pending; this is diagnostics-only and no product/test outcome is upgraded. [INV8; TEST-I02-CI.3/.4; `run_android_acceptance.sh`; `summarize_gradle_failure.py`; run `46003036244`]

E159  SLICE-I02-2/TEST-SOURCE-COMPILE-DEFECT-IDENTIFIED  Run `46004627788` built diagnostics commit `f542912`; JVM/lint/build passed. The new failure annotation identified why the expanded API selector produced no XML: `:app:compileDebugAndroidTestKotlin` rejected hidden/non-public `NetworkCapabilities.uids` at `VpnTrafficProbeService.kt` (plus derivative unresolved `it`/`none` references). No Android selector executed on that revision. Replaced hidden UID-range inspection with public per-calling-UID network observations: the test-package probe service must see `TRANSPORT_VPN`, while the target app's own active network must remain non-VPN. This is strictly a test-oracle compile correction; no VPN/HEV production code changed and Telegram's physical package-exclusion check remains required. [run `46004627788`; API job `140524582913`; commit `f542912`; test source]

E160  SLICE-I02-2/UI-AUTOMATOR-API-COMPILE-DEFECT-IDENTIFIED  Retry `46006249655` on `4157e54` compiled past the earlier UID issue but failed `:app:compileDebugAndroidTestKotlin`: `By.textMatches` is unavailable, and `BySelector` cannot be directly constructed in this UiAutomator API. No Android selector executed; strict result summarizer correctly reported incomplete results. Corrected by using supported `By.text` plus a bounded, localized exact-text polling helper; the existing `By.textContains` path remains. Compile/run retry required. [run `46006249655`; API job `140530030099`; test source]

E161  SLICE-I02-2/EXPANDED-SELECTOR-COLLECTED-EXPECTED-PRODUCER-RED  Hosted run `46009154610` on `e8f9994` compiled the androidTest sources and collected exactly 12 instrumentation selectors. Eleven existing tests passed. `DpiVpnAcceptanceTest#startHevVpnExcludeTelegramAndRelayAndRevoke` failed at the first intentional JUnit assertion: no app-owned Android `VpnService` is registered. Strict result summarizer failed because of this collected assertion failure; this is expected-red producer absence, not a collection/compile error or VPN acceptance. The VPN test exits before consent, fixture HTTP, per-UID route observation, Settings revoke, stopped UI, and Proxy independence; none of those behaviors are evidenced. Updated README and slice status to distinguish confirmed test collection/missing producer from unexecuted assertions. Stop before implementing VPN/HEV: first satisfy non-feature fixture evidence and make producer-removal plus real caller-bypass sensitivity protocol executable as required by the project admission workflow. No I02 Slice 2 or I02 closure; no Telegram, real target-device, provider, YouTube or bypass efficacy claim. [CI run `46009154610`; API job `140539892823`; commit `e8f9994`; selectors: 12 total, 11 PASS, 1 FAIL]

E162  CI-PERFORMANCE/IMAGE-CACHE-WARM-HIT-OBSERVED-SPEEDUP-NOT-CONTROLLED  Queried Actions job timings and cache API rather than assuming the cache helped. The corrected system-image cache now contains a 2,039,433,174-byte (~1.90 GiB) key, last accessed by API job `140539892823`; the warm cache step took 69s in run `46009154610` (and 70s in `45999085212`). The first path-populating run `45989882534` took 11m25s for API job and saved the entry in its post step (51s); warm run `45999085212` took 9m55s, about 90s / 13% shorter. This is suggestive, not a controlled same-revision comparison (source/test workload differed). Latest run `46009154610` took 10m27s with the same warm cache, so no consistent per-run speedup is established; the cache's restore cost is itself material. JVM/build job moved 4m07s → 3m33s between those earlier runs, but latest was 4m10s; likewise not controlled. Retain the image cache and combined Gradle invocation as plausible optimizations, but claim only an observed ~1.5 minute end-to-end difference across unequal runs—not a benchmark or guaranteed gain. [Actions runs `45989882534`, `45999085212`, `46009154610`; cache API key `android-api37-google-apis-x86_64-Linux-v1`]

E163  SLICE-I02-2/TEST-FIXTURE-PREFLIGHT-ADDED-13-SELECTOR-GATE-PENDING-CI  From run `46009154610`, confirmed the VPN test's expected missing-service assertion aborts before fixture traffic; the hosted runner's fixture readiness only proves process startup, not emulator-to-host HTTP. Added exact supplemental `DpiVpnAcceptanceTest#preflightTestPackageUidReachesFixtureWithoutVpn` (TEST-I02-CI.6), which performs the same test-APK-UID request against the host fixture before VPN and asserts the deterministic 200/body, distinct UID and no active VPN. It is ordered before the VPN lifecycle selector. The existing 12 selectors remain unchanged; runner and strict summarizer now require all 13. Added plan traceability and mutation kill target for broken host mapping/response or UID collapse. Local Python suite 22/22, Bash syntax and diff check pass. Android compile and preflight result are pending hosted CI; no production VPN code changed. [TEST-I02-CI.6; CT-I02-CI.1; run `46009154610`; files: `DpiVpnAcceptanceTest.kt`, runner, strict summarizer, increment]

E164  SLICE-I02-CI.6/ANDROID-PREFLIGHT-RUNTIME-DEFECT-FOUND-FIXED-PENDING-RETRY  Run `46012480920` compiled and strictly collected the unchanged 12 selectors plus new TEST-I02-CI.6 (13 total). Eleven existing selectors passed. TEST-I02-2.1 remained expected-red on absent `VpnService`. Preflight failed after 15.03s because the test service process crashed with `NoClassDefFoundError: kotlin.Result` at `runCatching`; this is a test-APK runtime/classpath defect, not host-route failure and not fixture reachability. Replaced Kotlin `Result`-based handling with explicit try/catch so the probe can return request/error evidence without that runtime class reference. Local host tests do not exercise Android class loading; retry required before claiming fixture connectivity. [run `46012480920`; API job `140551213058`; annotation `AndroidRuntime`]

E165  SLICE-I02-CI.6/TEST-APK-STDLIB-HELPER-DEFECT-FOUND-FIXED-PENDING-RETRY  Follow-up `46014370072` on explicit try/catch commit `3864763` collected the same 13 selectors. AndroidRuntime now showed `NoClassDefFoundError: kotlin.io.CloseableKt` in `VpnTrafficProbeService` from Kotlin `.use`; again the fixture socket/result path was never reached. Subsequent Espresso selectors also reported RootViewWithoutFocus errors after the test-service crash, so those are instrumentation errors, not product failures. Reworked the service to avoid Kotlin runtime extensions (`runCatching`, `.use`, `toByteArray`, `let`, etc.) and use Java `getBytes`, explicit socket/stream close, and ordinary conditionals. No fixture route evidence yet; retry required. [run `46014370072`; API job `140557604384`; TEST-I02-CI.6]

E166  SLICE-I02-CI.6/RETRY-RUN-STUCK-NO-SELECTOR-EVIDENCE  Retry `46016443272` on `cd0df28`: JVM/lint/build job passed in 2m58s. The API 37 job completed setup and cache/package/KVM steps, then remained in the compound emulator-runner step for more than 45 minutes. GitHub emitted no selector, Gradle, or fixture annotations/XML; it is unknown whether emulator startup or the helper/Gradle portion stalled. A cancellation request was submitted, but Actions API still reported the run in progress at last inspection. Treat test-source compilation, preflight execution, and VPN selector outcomes for this revision as NOT ESTABLISHED. Do not infer a test failure or success. Investigate the stuck runner/action through logs/status before another blind retry. This does not close the emulator fixture gate or permit VPN production work; no device test is ready. [run `46016443272`; API job `140564690170`; commit `cd0df28`]

E167  SLICE-I02-CI.3/FIXTURE-LOCAL-HTTP-PREFLIGHT-LOCAL-PASS  Strengthened the host runner's precondition after the Android test-service errors: once fixture readiness is signaled, `run_android_acceptance.sh` now performs a real bounded GET to `127.0.0.1:18080/vpn-check` and requires exact body `vpn-fixture-ok` before invoking Gradle. Failure exits early with a scoped annotation while cleanup trap still reaps fixture/logcat; runner harness exercises this actual curl against its launched fixture (not a fake curl). Updated TEST-I02-CI.3 evidence contract. Acceptance tests 22/22, shell syntax and diff checks pass. This isolates host fixture implementation/response from emulator mapping and per-UID transport; it is not Android route or VPN evidence. Existing selectors unchanged (13 required). [TEST-I02-CI.3; CT-I02-CI.1; `.github/scripts/run_android_acceptance.sh`; run not yet hosted]

E168  SLICE-I02-CI.6/PROBE-API-COMPILE-DEFECT-FOUND-JAVA-SERVICE-REPLACEMENT  Run `46024327950` completed API job `140592995283` in 9m51s; JVM/harness passed in 4m00s. The Android selector command failed at `:app:compileDebugAndroidTestKotlin`: `String.getBytes` is not a Kotlin-visible API in this source context, so no instrumentation XML/selectors were collected. The earlier hung run `46016443272` eventually concluded cancelled, still without selector diagnostics. Replaced `VpnTrafficProbeService` Kotlin with a Java androidTest service to eliminate test APK's missing Kotlin stdlib extensions and use Java `String.getBytes(Charset)` directly. The exact 13-selector set is unchanged; Java compile and TEST-I02-CI.6 execution pending. [run `46024327950`; API job `140592995283`; TEST-I02-CI.6]

E169  SLICE-I02-CI.6/ANDROID-JAVA-PROBE-COLLECTED-FIXTURE-SOCKET-TIMEOUT  Run `46026294128` on Java-service commit `5842f8c` compiled and collected all 13 selectors: 11 existing PASS, TEST-I02-2.1 FAIL at the intentional absent-VpnService assertion, and TEST-I02-CI.6 FAIL after 8.04s with `SocketTimeoutException` during its test-UID request. This is the first actual emulator preflight execution, but no HTTP response/UID-route evidence; the local host GET passed in the runner harness but emulator-to-host port mapping/data path did not. Strict summarizer correctly rejected these two test failures. Reworked probe to annotate which phase (connect/write/read) timed out and added bounded fixture request log output to Gradle-failure diagnostics; next run should distinguish host mapping vs response/read failure. No VPN production code or feature acceptance. [run `46026294128`; API job `140598429378`; TEST-I02-CI.6; commit `5842f8c`]

E170  SLICE-I02-CI.6/CONNECT-TIMEOUT-CLASSIFIED-ROOTVIEW-ERRORS-SEPARATE  Run `46028048187` on phase-reporting commit `6e7c389` collected all 13 selectors. Results: 2 FAIL (VPN producer absent; preflight `connect:SocketTimeoutException` after 8.04s), 3 PASS, and 8 ERROR due to Espresso `RootViewWithoutFocusException`. These eight are instrumentation focus errors, not product assertions; strict summary did not pass. TCP did not establish to `10.0.2.2:18080`, so host fixture response and UID route remain unproven. Run-log/artifact downloads still returned EOF; API annotations did not contain fixture server request lines. Added a bounded Check annotation carrying the final host fixture log lines on Gradle failure, enabling the next run to distinguish whether any emulator request reached the host. Stop before VPN/HEV production work until this local-fixture preflight resolves and sensitivity gate is executable. [run `46028048187`; API job `140604427499`; TEST-I02-CI.6]

E171  SLICE-I02-CI.6/EMULATOR-ROUTE-DIAGNOSTIC-ADDED-NEXT-RUN-PENDING  Run `46030041697` on `04537b4` failed again: all 13 selectors were collected; 11 non-VPN selectors PASS, VPN selector fails at the intentionally absent VpnService, and test-UID preflight still times out at connect (8.06s). The new fixture-log annotation contains only `vpn-fixture listening on 0.0.0.0:18080` and the runner's local `GET /vpn-check`, so there is no observed emulator HTTP request. This does not yet prove whether emulator shell networking itself reaches the host listener. Added failure-only diagnostics for emulator `ip route get 10.0.2.2` and a best-effort shell TCP connect to `10.0.2.2:18080`, surfaced as Check annotation; the next run should separate emulator host-mapping failure from test-package-specific access. Local harness 22/22, Bash syntax and diff check pass. No VPN/HEV production behavior and no acceptance gate closure. [run `46030041697`; API job `140611219148`; commit `04537b4`; TEST-I02-CI.6]

E172  SLICE-I02-CI.6/EMULATOR-SHELL-REACHABLE-TEST-UID-LOCAL-NETWORK-GATED  New failure diagnostics in run `46032020574` resolve the host-mapping question: emulator shell route to `10.0.2.2` is `dev wlan0 src 10.0.2.16`, and shell TCP connect to `10.0.2.2:18080` exits 0, while the test APK UID still times out during connect. Fixture log has only runner's own host-side GET. This narrows the defect to app/test UID network access, not host listener or emulator routing. Given API 37/target 37 local network protections, added `android.permission.ACCESS_LOCAL_NETWORK` to androidTest manifest and use UiAutomation runtime-grant for the test package before preflight and VPN probes. This is a hypothesis-driven test-harness permission correction; it is unverified until CI. No main manifest/production code change. Local tests 22/22 and diff checks pending after edit. [run `46032020574`; API job `140617927182`; commit `a2e999c`; TEST-I02-CI.6]

E173  SLICE-I02-CI.6/ACCESS-LOCAL-NETWORK-PERMISSION-DECLARED-GRANT-API-NOOP  Run `46033690017` confirms Android 17 local-network gating hypothesis at the manifest layer: the new test package permission check was denied (`-1`) before the HTTP probe in both VPN selectors; 11 unrelated selectors passed. `UiAutomation.grantRuntimePermission` returned without throwing but did not change the test package permission state, so no fixture connect attempt occurred and no permission-gate closure. Replaced it with `UiAutomation.executeShellCommand("pm grant <test-package> android.permission.ACCESS_LOCAL_NETWORK")`, capture command output, then assert `checkSelfPermission` is GRANTED before probing. Test-only change, verification pending CI. [run `46033690017`; API job `140623608416`; commit `c3a1844`; TEST-I02-CI.6]

E174  SLICE-I02-CI.6/PM-GRANT-NOOP-APP-OP-PROBE  Run `46035507501` still collected all 13 selectors; 11 existing PASS; both VPN selectors failed immediately because `checkSelfPermission(ACCESS_LOCAL_NETWORK)` remained denied after shell `pm grant` (empty output), so no socket request. Android reports describe ACCESS_LOCAL_NETWORK as app-op gated; revised test harness now verifies the merged instrumentation package requests the permission, sets `appops ... ACCESS_LOCAL_NETWORK allow`, and checks `appops get` output before the fixture probes. This is a test-only harness adjustment, no product code; API result pending. [run `46035507501`; API job `140629778018`; commit `03e59ab`; TEST-I02-CI.6]

E175  SLICE-I02-CI.6/APP-OP-ALLOW-REACHES-FIXTURE-STRICT-RESULT-UNCONFIRMED  Run `46037180585` on `b26937a` passed JVM/lint/build. API 37 job failed as expected on missing app-owned VpnService; host fixture log now shows two complete `GET /vpn-check` 200s (runner-local preflight plus one emulator-originated test-UID request), and shell route/connect diagnostics remain healthy. This indicates the test APK manifest/app-op adjustment allows test-UID packets to reach fixture. However Checks API exposes only 10 PASS annotations plus the VPN FAIL (11 of 13), and Actions artifact/log downloads again return EOF; exact complete XML and explicit preflight selector PASS classification cannot be confirmed. Strict job/summarizer remains red; do not close TEST-I02-CI.6 yet from request log alone. No user VPN consent, TUN, HEV route, revoke or Telegram exclusion evidence. [run `46037180585`; API job `140635431467`; commit `b26937a`; TEST-I02-CI.6 / TEST-I02-2.1]

E176  CI-OBSERVABILITY/BOUNDED-SELECTOR-VERDICT-SUMMARY-ADDED  Recent warm-cache full Actions runs take 10m00s–12m38s end-to-end. In run `46037180585`, the API 37 job spent 71s restoring the ~2.04 GB emulator-image cache, 37s ensuring SDK packages, then 7m49s in the combined emulator-runner/connected-test step; JVM job completed in 3m25s concurrently. Most turnaround is emulator boot/connected-test step, not the local acceptance harness (22 tests <1s). Added one compact Check annotation from the strict summarizer containing exact count, each selector verdict, and missing/unexpected set, to distinguish XML collection from GitHub's incomplete per-test annotations without downloading artifacts. Local harness validates it; hosted verification pending. Process recommendation: retain full 13-selector and sensitivity gates as the release/merge oracle, but add an opt-in focused API37 fixture/preflight lane that skips unrelated selectors for iteration; do not interpret a focused pass as full acceptance. Cache-key churn is not justified by present evidence; restore is ~1m of ~10–12m. [runs `46028048187`–`46037180585`; API job `140635431467`]

E177  SLICE-I02-CI.6/PREFLIGHT-PASS-13-SELECTORS-EXPECTED-VPN-PRODUCER-RED  User-supplied archive `logs_124566221102.zip` for run `46044291164` provides the full report (no further artifact request needed): exact 13/13 selectors collected; 12 PASS, 1 FAIL, 0 ERROR/SKIPPED; no missing/unexpected. TEST-I02-CI.6 passed in 0.69s with deterministic response from the separate androidTest UID, verified distinct from target app and no VPN active. TEST-I02-2.1 is intentionally expected-red at the initial app-owned `VpnService` discovery assertion in 0.04s. It therefore never starts the UI caller or reaches VPN consent/TUN/HEV traffic/revoke/cleanup/Proxy-independence. This closes the CI fixture preflight evidence at emulator/local fixture only, not VPN feature acceptance or device evidence. The only Android test FAIL is the planned missing producer; no unexpected failure is present. [run `46044291164`; revision `ca1236a`; TEST-I02-CI.6, TEST-I02-2.1]

E178  QUALITY/ANDROID-WARNINGS-TRIAGED  In the same API 37 build logs, fixed the genuine variadic format mismatch in vendored `extend.c` (`tls_rec_size` is `int`, so `%zd` was undefined behavior; changed to `%d`). Suppressed the deprecated `ConnectivityManager.allNetworks` warning narrowly at the acceptance helper with a comment: the target app is deliberately outside VPN, so querying its `activeNetwork` cannot observe the VPN network used by the separate test UID. Remaining C warnings (`nonstring` attribute unsupported by this Clang and existing unused helpers/variables) are non-fatal upstream/vendor warnings and are not broadly silenced. Hosted compilation of these cleanup edits pending.

E179  SLICE-I02-CI.6/NEGATIVE-FIXTURE-RESPONSE-ORACLE-ADDED  Following run `46044291164`'s explicit 13-selector/12-pass/one-expected-red summary (E177), strengthened TEST-I02-CI.6 without production changes: before the positive fixture GET, the same separate test UID requests `/not-vpn-check`, requires an HTTP 404 and verifies that response cannot satisfy the exact success predicate. The positive `/vpn-check` still requires 200 + deterministic body, UID distinction, and no VPN. This makes a bad route/status response an explicit negative acceptance assertion; Android execution pending. Added test-only request-path extra to `VpnTrafficProbeService`. Also fixed upstream native `%zd`/`int` mismatch and narrowly suppressed explained `allNetworks` deprecation (E178). No VPN/HEV implementation started. [TEST-I02-CI.6; CT-I02-CI.1; run `46044291164`; no CI for these edits yet]

E180  SLICE-I02-CI.6/NEGATIVE-404-PASS-UI-FOCUS-ERRORS-RECUR  Run `46047668030` on `a5a4fab` was watched with `gh run watch ... --exit-status --interval 15`; final exit code 1. JVM/lint/build job PASSed in 3m09s. API 37 collected all 13 selectors exactly: 4 PASS, 1 expected-red FAIL (missing app-owned VpnService), 8 ERROR, 0 skipped; no missing/unexpected selectors. TEST-I02-CI.6 PASSed in 1.07s, including same-UID negative `/not-vpn-check` HTTP 404 rejected by the success predicate and correct `/vpn-check` 200/body. The eight UI selectors failed with Espresso `RootViewWithoutFocusException`, and teardown snapshot shows `NexusLauncherActivity` held focus; strict summarizer correctly classified them as ERROR, not product failures. This resembles earlier run `46028048187` and blocks using the full suite as feature evidence. Artifact `android-emulator-reports-46047668030` exists (2,272,475 bytes), but one CLI download attempt returned EOF from `productionresultssa18.blob.core.windows.net`; no repeated request attempted. Request this single artifact from user to inspect JUnit/HTML/logcat activity transitions; do not start another full emulator run until diagnosis or a targeted recovery change is ready. [run `46047668030`; API job `140670879930`; TEST-I02-CI.6, TEST-I02-2.1]

E181  PROCESS/GITHUB-ACTIONS-REVIEW-AND-WATCH-RULE-CODIFIED  Re-read `.github/skills/github-actions-runners/SKILL.md` after user's instruction. Added mandatory adversarial diff review checklist before every Actions launch and requirement to use `gh run watch RUN_ID --exit-status --interval 15` immediately after obtaining the run ID and wait for its exit status. Reviewed current `a5a4fab` diff after that run had already started (not retroactive pre-review): no selector removed, assertion weakened, or strict summary gate changed; the only new behavior is an additional negative fixture path assertion, a narrow warning fix, and explanatory comments/docs. This process rule is now persisted in the skill; no new Actions run was launched for these documentation-only edits.

E182  PROCESS/ACTIONS-CHECKS-FIRST-DIAGNOSIS-ALGORITHM-RECORDED  Updated `.github/skills/github-actions-runners/SKILL.md` with a repeatable main-page-first collection order: verify run/SHA, enumerate every job/step and timing, fetch all Check annotations (especially exact `Android instrumentation summary`), inspect runner/fixture/focus diagnostics, list artifact metadata without downloading, and attempt logs/artifacts only once when a specific unresolved question requires them. EOF is recorded as separate `LOG_TRANSPORT_FAILURE`; ask the user for a single named artifact only if deeper root-cause evidence is unavailable. The 460476 page/Checks data is sufficient to classify all test outcomes; only the focus-transition root cause remains unknown. Documentation-only update; no Actions run launched.

E183  CI/ROOT-FOCUS-DIAGNOSTICS-SURFACED-IN-CHECKS  To avoid depending on downloading the 2.27 MB `android-emulator-reports-46047668030` artifact when artifact transport returns EOF, the acceptance runner now saves the bounded pre-teardown window/activity/input dumpsys snapshot as `artifacts/window-focus-diagnostics.txt` and uploads it alongside instrumentation logcat. If XML contains `RootViewWithoutFocusException`, the strict summarizer emits the affected selector names plus bounded ActivityTaskManager/WindowManager/focus lines in an `Android UI focus diagnostics` Check annotation and job summary. Annotation explicitly says the final dumpsys snapshot is post-suite and not time-correlated to each test. Selector set, verdict classification, and fail gate are unchanged. Summarizer unit test, full 22-test local Python suite, shell syntax, Python compile, and `git diff --check` pass locally. Hosted run `46051755580` succeeded for JVM/build and uploaded the updated artifact; it collected all 13 Android selectors (12 PASS, one expected-red missing-VpnService FAIL, zero ERROR/SKIP, no selector mismatch). RootView focus did not recur, so the conditional focus annotation path was not exercised by this run; the uploaded window/logcat files are available if a concrete diagnostic question arises. No VPN behavior is accepted.

E184  CI/FOCUS-ERROR-NOT-REPRODUCED-CURRENT-RUN  Run `46051755580` on `7f0f2c24741a1ad68d680c6372ef17cab53a7daf`: API 37 job reached instrumentation and strict summarizer; all 13 exact selectors collected, 12 PASS, one expected-red `DpiVpnAcceptanceTest#startHevVpnExcludeTelegramAndRelayAndRevoke` FAIL at absent app-owned `VpnService`, zero ERROR/SKIPPED and no missing/unexpected selectors. Thus the previous eight focus errors did not reproduce on this run, but their root cause is not established and the conditional `Android UI focus diagnostics` annotation did not fire. JVM/lint/build job PASSed. Artifact metadata confirms `android-emulator-reports-46051755580` uploaded (1,538,057 bytes) and contains the new focus snapshot plus logcat; no download attempted. The Actions exit status is 1 because the strict API acceptance job correctly preserves the expected-red missing VPN producer. [run `46051755580`; API job `140684540571`; JVM job `140684540794`; commit `7f0f2c2`]

E185  CI/CLOSED-LOOP-FAILURE-DIAGNOSTICS-BROADER-LOCAL-VALIDATION  Expanded the Android result summarizer from focus-only reporting to emit bounded `Android failure diagnostics` whenever the instrumentation gate has any FAIL/ERROR/SKIP, missing XML, parse issue, or exact-selector mismatch. It filters on-run logcat for AndroidRuntime crash context, app/service process and activity/window lifecycle events; includes the final focused-window/resumed-activity fields; and extracts only fixture method/path/status while allowlisting known paths and dropping query strings/other paths. It labels all event excerpts as run-level, not per-test correlated. The exact selector EXPECTED set, outcome classification and strict exit gate are untouched. Added synthetic tests for mixed product FAIL + focus ERROR, ordinary failure, source/query redaction, and clean all-PASS quiet behavior. Full local plan/harness suite 24/24, shell syntax, Python compile, and `git diff --check` pass. Hosted Check annotation behavior pending; no Actions run launched yet.

E186  CI/FAILURE-ANNOTATION-NOISE-ADVERSARIAL-FIX-PENDING-HOSTED-VERIFY  Run `46054828742` on `ee1cf1266db28ee496b7e2118bca29445ef1d8de` verified that a non-PASS suite now emits `Android failure diagnostics` directly in the readable Check annotations, while the exact 13-selector summary remains 12 PASS + one expected-red missing-VpnService FAIL, zero errors/skips/mismatches; JVM/build passed. Adversarial review of the annotation found false positives: generic `AndroidRuntime` matched a clean VM exit, lifecycle regex included unrelated system package deletion, and grep context lines containing `allowCaptureByFocusedWindow` were mistaken for focus-state fields. Refined filters to require real crash markers, app/launcher/settings identity on lifecycle events, exact `field=value|field:...` dumpsys keys, and retained only bounded app-relevant context; fixture routes remain allowlisted and query-free. Synthetic tests now assert these noise lines are absent. Full local suite 24/24, Python compile, shell syntax and `git diff --check` pass. Refined hosted Check output is pending a new SHA/run; no VPN acceptance is implied. [run `46054828742`; API job `140694658431`; JVM job `140694658625`]

E187  CI/BOUNDED-FAILURE-DIAGNOSTICS-CHECKS-HOSTED-VERIFIED  Run `46057833843` on `69d489a93b9ee1878c899c0051f93575200555c5` validates the refined delivery path. The JVM/lint/build job passed; API37 instrumentation collected all 13 selectors (12 PASS, one expected-red missing-app-owned-VpnService FAIL, zero ERROR/SKIP/mismatch). `Android failure diagnostics` is accessible through the GitHub Checks annotations API and contains exact selector verdicts, focused/resumed launcher state, selected validator lifecycle lines, and fixture `/not-vpn-check` 404 + `/vpn-check` 200, with query data removed. The benign VM-exit, unrelated system-process, grep-context, broad non-Android `Caused by`, and known service-cleanup lines are filtered; one test-package `pkg removed` teardown line remains and is clearly run-level/unattributed. The XML/strict gate is unchanged. This removes the need to fetch the artifact for routine CI diagnosis; raw JUnit/logcat still remain in the uploaded artifact, which the Arena sandbox cannot download from Azure Blob. RootView did not recur in this run, so no focus root cause is claimed. [run `46057833843`; API job `140704540017`; JVM job `140704539583`; commit `69d489a`]

E188  Q28-HEV-NATIVE-BUILD-LOAD/SMOKE-PASS-FULL-API-GATE-ERROR  Commit `4043118c470792bb6c1675c05b3bcade7bd7003e` on `arena/d6f170bf-test` (plan STEP-I02-2.0 / CT-I02-S2.2 / TEST-I02-2.2). Push run `46119193975` was cancelled at `Set up Gradle 9.6.0` when the subsequent manual dispatch became the higher-priority request in the branch concurrency group; it ran no tests and is not build evidence. The watched dispatch run `46119211990` (`gh run watch --exit-status --interval 15`, final exit 1) had JVM/lint/debug assemble PASS; emulator job reached API 37 x86_64 instrumentation and collected the exact 14-selector set with no missing, unexpected or skipped selectors: 5 PASS, 1 FAIL, 8 ERROR. Crucial TEST-I02-2.2 `DpiVpnAcceptanceTest#hevNativeBridgeLoadsPinnedRevisionAndExposesStats` PASSed in 0.01s, verifying the APK can load the pinned library, compare the revision marker and call the linked four-counter stats API. The configured debug native build covers arm64-v8a and x86_64; runtime load evidence is x86_64 emulator only. TEST-I02-CI.6 preflight also PASSed. TEST-I02-2.1 FAILed at its first app-owned `VpnService` assertion (0.04s); no consent, TUN, readiness, routed traffic, revoke or Proxy independence occurred. Eight other UI selectors were instrumentation ERRORs caused by Espresso `RootViewWithoutFocusException` (`has-window-focus=false`), consistent with the unresolved Q29 residual; they are not product FAILs. Thus the workflow is red and does not establish full I02/VPN acceptance, despite the isolated native smoke PASS. Local consistency suite was 25/25; four static mutations (revision pin, CMake→JNI-shim edge, static dependency edge, exact stats-call producer) were killed by the updated plan test. The planned producer-removal/JNI caller-edge mutation against the exact Android smoke selector was NOT RUN, so leave STEP-I02-2.0 unchecked; STEP-I02-2.1 remains separately open. Artifact metadata: `android-emulator-reports-46119211990` (2,205,833 bytes) and `android-jvm-and-debug-46119211990` (1,375,799 bytes); neither downloaded because Check annotations gave the needed verdicts. One `gh run view --log-failed` attempt returned EOF (`LOG_TRANSPORT_FAILURE`); no retry. This emulator evidence is not physical-device, carrier/DPI, Telegram, YouTube, or VPN data-plane evidence. [run `46119211990`; API job `140899795390`; JVM job `140899795044`; Q29 residual]

E189  Q29-ROOT-FOCUS-DIAGNOSTIC/LAUNCHER-ANR-SNAPSHOT-CONFIRMED-CAUSE-UNKNOWN  User-provided commit `61605f3` adds `logs_124764098770.zip` (243,693 bytes; SHA-256 `c1ab04291d485c18178bc0231c25806d52f705538445aa9c438f6f59cb8a5000`). It contains 38 GitHub Actions step-log text files (1,310,348 uncompressed bytes), but no JUnit XML, raw emulator logcat or ANR trace. In the API job's final pre-teardown snapshot at `07:13:45Z`, `mCurrentFocus`/`mFocusedWindow` are `Application Not Responding: com.google.android.apps.nexuslauncher`; `mFocusedApp`, `topResumedActivity` and `ResumedActivity` are `NexusLauncherActivity`, and input dispatch timeout is 5,000 ms. The strict test summary attributes eight UI selector ERRORs to Espresso `RootViewWithoutFocusException` (`has-window-focus=false`); native smoke and fixture preflight remain PASS, while TEST-I02-2.1 remains the missing-VpnService FAIL. This confirms a launcher ANR was present at teardown, not when or why it began: the snapshot follows the failing test task and is not per-selector time-correlated. The archive has no ANR stack or preceding `am_anr`/InputDispatcher logcat timeline, so root cause and causal direction (launcher ANR→focus loss versus post-failure consequence) remain UNKNOWN. Do not classify this as an app product defect or emulator-root-cause closure. Keep Q29 open; a targeted follow-up needs live/preceding ANR logcat and `dumpsys activity lastanr`/bugreport evidence captured at the first focus failure. No new Actions run or production change. [commit `61605f3`; archive `logs_124764098770.zip`; run `46119211990`; API job `140899795390`; Q29]

E190  Q29-RAW-ARTIFACT-ANALYSIS/SYSTEM-ANR-AND-CPU-PRESSURE-EVIDENCE  User-provided commit `4a00503` adds the full `android-emulator-reports-46119211990.zip` (2,205,833 bytes; SHA-256 `5a0bf0205fe81ae83711cc4e2e76b32ca61d84f8ef989626c55542fb21ffaf05`) and `android-jvm-and-debug-46119211990.zip` (1,375,799 bytes; SHA-256 `4a3feade1832b3507cf47131a3729eec6ca096e874633ee51992c17f8afa8f66`). JUnit XML confirms 14 instrumentation tests, 5 passing and 9 XML `<failure>` nodes; the strict summarizer correctly classifies the 8 `RootViewWithoutFocusException` cases as ERROR and the missing-app-owned-VpnService assertion as the sole product FAIL (0 skipped). The 9.65 MB full instrumentation logcat has four Android `ActivityManager: ANR in ...` records, all for system Google packages and none for `io.github.firstagentdev.byezapret`: first `com.google.android.apps.nexuslauncher` PID 1545, reason `executing service ... TouchInteractionService, waited 20016ms`; subsequent ANRs include `com.google.android.gms.persistent` waiting on `PersistentApiService`, `com.google.android.as` not responding to `EchoJobService`, and another GMS persistent broadcast. Around the first ANR, ActivityManager measured 97% total CPU (32% user, 60% kernel, 1.3% iowait, 3% IRQ, 0.8% softirq), CPU PSI `some avg10=73.02`, `avg60=37.84`, and I/O PSI `some avg10=23.57`, `full avg10=0.97`. The emulator-process log also warns it is using 2 virtual CPU cores although 4 would run more smoothly, and QEMU says 4 SMP CPUs exceed the KVM-recommended 2. These independent system-service ANRs plus high CPU/I/O stalls make runner/emulator resource pressure the strongest explanation for the launcher ANR/focus failures; they are not evidence of an app ANR or a HEV/VPN product defect. However the artifact has no ANR thread stack and no per-selector time correlation, so the specific TouchInteractionService stall trigger and causal relation to each Espresso failure remain UNKNOWN. JVM artifact contains passing lint/unit/debug-APK reports (4.06 MB APK); native smoke/PREFLIGHT verdicts and the separate missing-VpnService FAIL remain as E188. Keep Q29 as a runner/test-execution issue, preserve all 14 selectors and strict verdict classification, and do not infer full I02 acceptance. No new Actions run. [artifact commit `4a00503`; run `46119211990`; API job `140899795390`; JVM job `140899795044`; Q29]

E191  Q29-TARGETED-LANE-AND-RESOURCE-ALIGNED-FULL-RUN/LOCAL-AND-CI-OBSERVATIONS  Commit `d9a03eb` adds a fixed manual `q29-diagnostic` lane within the already dispatchable Android workflow (kept in the existing workflow because GitHub only accepts `workflow_dispatch` for a workflow file on the default branch). The manual mode has a distinct `android-q29-diagnostic-{ref}` concurrency group, runs only the 3 approved selectors, uses 2 emulator cores, is visibly NON-GATING, and is rejected by strict summarization if collection/outcome differs. Full push/PR mode remains all 14 selectors with unchanged assertions and the strict full-set summarizer; emulator cores are 2 to match observed KVM capacity. Local suite: 29/29, Bash/Python syntax, YAML parse, exact baseline-vs-current full selector sequence comparison (14/14), strict subset mutation tests, and `git diff --check` all pass. Push run `46122773966` (`gh run watch --exit-status --interval 15`) passed JVM/lint/build and collected exactly 14 Android selectors with 13 PASS, 1 FAIL, 0 ERROR/SKIP/mismatch. The only FAIL was the existing app-owned `VpnService`-absent assertion in `DpiVpnAcceptanceTest#startHevVpnExcludeTelegramAndRelayAndRevoke`; this is not VPN acceptance. All focus-path selectors passed, including the Q29 lifecycle selector in 6.53s and HEV JNI smoke. Manual dispatch run `46123780041` (`gh run watch --exit-status --interval 15`) executed only the exact diagnostic subset: AppLaunch PASS, HEV smoke PASS, lifecycle `engineReportsReadyAfterSocksGreetingAndStopReleasesPort` ERROR with Espresso `RootViewWithoutFocusException` (16.33s); no missing/unexpected/skipped selectors. Teardown window snapshot showed `mCurrentFocus=Application Not Responding: com.android.systemui` while the launcher was resumed. This is run-level teardown evidence only; thread stack, per-selector ANR timing, PSI values, and causal direction are not established. Artifact `android-q29-diagnostic-46123780041` uploaded, but `gh run download` and `gh run view --log-failed` hit Azure Blob/Actions results EOF, so its `dumpsys activity lastanr` and CPU/memory/I/O PSI snapshot could not be inspected here. The contrast (focus path passed in the 14-test run but errored in the focused run, both at 2 cores) is variable evidence, not proof that fewer cores caused or cured the issue. Full Android gate remains red on missing VpnService and mandatory for merge/I02 closure. [CT-I02-S2.2; Q29; runs `46122773966` / API job `140910675307`, `46123780041` / diagnostic job `140913757863`; artifact `android-q29-diagnostic-46123780041`]

E192  Q29-UPLOADED-DIAGNOSTIC-ARTIFACT/BOOT-ANR-PRESSURE-TIMELINE-ANALYZED  User commit `94cb7b7` adds `android-q29-diagnostic-46123780041.zip` (1,678,649 bytes; SHA-256 `e0c28fc275c4248dbc30ccd5c2a3212fd054057a42f031cb998bbcb9c375fb87`). Inspected directly from the branch after the Actions Blob download had returned EOF. JUnit XML confirms exactly 3/3 selectors, 2 PASS, 1 XML failure reclassified ERROR, 0 skipped/missing/unexpected: AppLaunch PASS (10.097s), HEV JNI smoke PASS (0.001s), and lifecycle selector ERROR (16.332s) with `RootViewWithoutFocusException` at `DpiNativeLifecycleAcceptanceTest.kt:72`, where the app root reports `has-window-focus=false`. Per-test logcat time: AppLaunch 08:10:56.359–08:11:06.478, lifecycle 08:11:06.627–08:11:23.161, HEV smoke 08:11:23.227–08:11:23.278. The full instrumentation logcat contains nine `ActivityManager: ANR in ...` records, all system packages, between 08:04:26 and 08:07:53; all predate the first selector, which started 08:10:56. First record is `com.android.systemui/.SystemUIService`, waited 20,071ms, load 12.59 / 3.72 / 1.31; ActivityManager's ANR dump reports CPU PSI `some avg10=83.43`, `avg60=48.17`, `avg300=14.51`; memory PSI some avg10=0.51/full=0.09; I/O PSI some avg10=28.31/full=0.21. Later startup ANRs show CPU PSI some avg10 up to 96.47. The final focus snapshot at teardown names `Application Not Responding: com.android.systemui` as focused window while `NexusLauncherActivity` is resumed. Yet `dumpsys activity lastanr` reports “no ANR has occurred since boot”; direct post-test shell reads of CPU and memory PSI return Permission denied. Post-test I/O PSI is some avg10=9.35/full=0.14; `top` reports 189% idle across 2 virtual CPUs, while the captured `dumpsys cpuinfo` interval is 08:07:53–08:09:25. Those later snapshots must not be treated as the ANR-time/failing-selector state. No `/data/anr` thread stack or ANR within the selector's 08:11 interval was captured. The temporal ordering plus lingering SystemUI ANR window is consistent with system/emulator UI interference, but it does not establish that the earlier boot ANRs caused this selector's focus loss. Same-commit full run `46122773966` passed this lifecycle selector in 6.53s, reinforcing run/order variability rather than a product failure. Full 14-selector gate remains red solely on the existing absent app-owned VpnService assertion (13 PASS, 1 FAIL). No new runtime rerun or product change. Corrects the artifact-access limitation recorded contemporaneously in E191; E191 described the initial failed download before the user committed this archive. [archive commit `94cb7b7`; run `46123780041`; job `140913757863`; full run `46122773966`; Q29]

E193  Q29-RAW-ARCHIVE-RECHECK/I02-BLOCKER-REMEDIATION-ASSESSED  Re-opened and independently parsed `android-q29-diagnostic-46123780041.zip` in the current turn; SHA-256 remains `e0c28fc275c4248dbc30ccd5c2a3212fd054057a42f031cb998bbcb9c375fb87`. JUnit/logcat confirm exactly 3 selectors (AppLaunch PASS 10.097s; HEV JNI smoke PASS 0.001s; lifecycle ERROR 16.332s at `DpiNativeLifecycleAcceptanceTest.kt:72`, `has-window-focus=false`). Nine `ActivityManager: ANR in ...` records identify system processes only; their own CPU-report time windows run 08:04:26–08:07:53, before first selector 08:10:56. First is SystemUI service waited 20,071 ms, load 12.59/3.72/1.31, CPU PSI some avg10=83.43, memory PSI some avg10=0.51, I/O PSI some avg10=28.31; later system CPU PSI peaks at some avg10=96.47. Teardown window snapshot still focuses SystemUI's ANR window while launcher is resumed, but `lastanr` says no ANR since boot, later CPU/memory PSI reads are denied, and no thread stack or selector-time ANR is archived. Evidence supports possible system/emulator UI interference only; it does not prove startup ANRs caused the Espresso focus ERROR. Preserve ERROR classification and assertions. Returned to Slice 2: STEP-I02-2.0's exact JNI smoke/build evidence exists, but its required runtime producer-removal and JNI caller/API-edge mutations remain NOT RUN. STEP-I02-2.1 has a concrete product blocker: no app-owned VpnService, VPN UI, or HEV start/stop/readiness seam; current acceptance fails at service discovery and has not reached consent or traffic. Wrote a remediation design and evidence mapping to `notes/q29-artifact-recheck-and-i02-blockers.md`; no production code or acceptance assertion was changed. Local execution cannot safely validate Android/native changes: checkout has no `gradlew`, `gradle`, Java, or configured Android SDK. Do not mark either STEP complete or start Actions. Once the pinned build environment is available, implement real consent → VpnService/TUN → HEV-to-existing-ByeDPI route and truthful native lifecycle, exclude the app UID and Telegram from the VPN, identify any relay package rather than guessing it, then run exact acceptance/mutation checks and the unchanged full 14-selector gate. [Q29 archive; TEST-I02-2.2; TEST-I02-2.1; E188–E192]

E194  TEST-I02-2.2-RUNTIME-MUTATIONS-PASS/STEP-2.0-CLOSED; VPN-SLICE-2.1-STILL-RED  Commit `314434c9b8fa7ddc2a050ac3cff53131ae19b3d6`; Actions push run `46130467855` completed failure after 15m33s. Required `gh run watch 46130467855 --exit-status --interval 15` was run through completion (exit 1). JVM/lint/debug APK job `140934246116` passed, including all five host harness suites, HEV mutation-harness tests, lint/build and exact JVM selectors. In API job `140934245931`, the workflow command is `bash .github/scripts/run_i02_hev_acceptance.sh`; that wrapper uses `set -e`, runs `run_hev_smoke_mutations.py`, and only then `exec`s the unchanged full Android acceptance runner. The full-run annotations prove the wrapper advanced past the mutation suite: its internal gate therefore accepted baseline smoke PASS, exact HEV producer-removal assertion kill (`UnsatisfiedLinkError`), exact JNI stats caller-edge assertion kill (native output sentinel), byte-for-byte source restoration and restored smoke PASS. The phase artifacts were uploaded (`android-emulator-reports-46130467855`, 1,828,999 bytes) but `gh run download` hit EOF, so individual phase XML/logs were not directly inspected; the mutation verdict relies on the explicit fail-closed wrapper control flow plus successful entry into the subsequent full-selector run, not on absence of a failure annotation. Full API gate collected exactly all 14 required selectors: 13 PASS, 1 FAIL, 0 ERROR, 0 skipped, no missing/unexpected. Sole FAIL is `DpiVpnAcceptanceTest#startHevVpnExcludeTelegramAndRelayAndRevoke`: `VPN mode must be produced by an app-owned Android VpnService, not the Proxy listener`, at the initial service-presence assertion. It does not reach consent, TUN/HEV, routed fixture traffic, revoke, cleanup, or Proxy-independence checks. The strict Android summary failed as required; Q29 diagnostic job was skipped, as expected for a push run. This closes CHECK-I02-2.2 / STEP-I02-2.0 only. STEP-I02-2.1 remains open and the full gate remains red. No selector/assertion was weakened; no user-device, carrier/DPI, Telegram/YouTube or release-efficacy evidence is inferred. Artifact/log retrieval EOF is recorded; no new policy Q is raised because implementation direction is already specified and relay identity must not be guessed. [CT-I02-S2.2; TEST-I02-2.2; run `46130467855`; API job `140934245931`; JVM job `140934246116`; commit `314434c`]

E195  CI-I02-VPN-CANDIDATE-BUILD-PASS-EMULATOR-COLLECTION-BLOCKED  Commit `35dc2bd3401dab7cab308f8257308117dc38e9e1`; push run `46133820911` and its `--failed` rerun both completed with overall failure. JVM job `140944604075` passed host harnesses, lint, debug APK assembly and exact JVM selectors. API 37 job attempts `140944603913` and `140948102487` failed in `run_i02_hev_acceptance.sh` before any Android test collection: strict summarizer reports 0/14 (0 pass/fail/error/skip), all 14 missing. The VPN mutation runner's `adb shell pm path io.github.firstagentdev.byezapret` returned nonzero on entry to its first phase; the previous runner version omitted stdout from this error, so the precise adb message is unavailable. Post-failure annotations show an empty `adb devices -l` and no emulator process, but this is captured after job-step teardown and does not prove why the device disappeared. No VPN phase ran to an XML selector outcome; do not classify as product PASS or FAIL. Artifact download and job logs returned EOF from Actions result storage, so detailed raw logs could not be inspected. Code audit exposed an independent deterministic harness defect: VPN mutations invoked the exact routed-fixture selector directly through Gradle without starting `vpn_http_fixture.py`; unlike `run_android_acceptance.sh`, their baseline could not exercise the required local HTTP origin. Fixed the VPN mutation runner to launch and host-preflight the same fixture, keep it active across every phase, and stop it in `finally`; host tests now verify fixture presence and teardown. This correction has local harness evidence only and is awaiting hosted compile/API37 verification. I02 and STEP-I02-2.1 remain open; no device, route, Telegram, YouTube or release evidence. [run `46133820911`; attempts API jobs `140944603913` / `140948102487`; JVM job `140944604075`; commit `35dc2bd`]

E196  CI-I02-VPN-FIXTURE-TESTED-NOT-REACHED/ADB-DIAGNOSTIC-IMPROVEMENT  Commit `af7c0e9dd835b13cd157138947fdfdf3e184059d`; push run `46136186434` completed failure after 12m34s; API job `140951908094` failed in the acceptance wrapper and strict summary remained 0/14. JVM job `140951908388` passed host tests, lint, debug APK assembly and exact JVM selectors, including the updated VPN mutation harness. This run included the corrected host-fixture lifecycle, but the VPN runner again failed before the first Android phase at `adb shell pm path`; no VPN selector or full-suite test executed, so the fixture correction has no emulator verdict and there is no product PASS/FAIL. The post-failure snapshot again shows no connected emulator after teardown; cause remains unknown. This runner version still had neither explicit `-s ${ANDROID_SERIAL:-emulator-5554}` on its adb calls nor a same-time device-list capture, and its `finally` cleanup error obscured the primary failure. Updated the runner to use the explicit serial convention of `run_android_acceptance.sh`, capture `adb devices -l` on package-query error, include command stdout/stderr, and report primary plus cleanup errors while preserving byte-for-byte source restoration. Added a host regression test for ADB setup failure diagnostics and cleanup. The current host suite now passes 37/37. These changes await hosted build/emulator validation. [run `46136186434`; API job `140951908094`; JVM job `140951908388`; commit `af7c0e9`]

E197  CI-I02-ADB-EMPTY-AFTER-HEV-PHASES/ACTIVE-VPN-RUNNER-ISOLATED  Run `46137293711` on commit `548fed3c749839b6a9afd3db876d1b294caf02a7` completed failure after 10m31s. JVM job `140955329161` passed host harnesses, lint/build and exact unit selectors. API job `140955329208` again collected `0/14`; the VPN mutation runner failed before its baseline selector. The improved diagnostic now gives contemporaneous `adb devices -l`: it returned only `List of devices attached` at the failed target-package query, confirming no device was connected at that moment. The workflow had already returned successfully from the preceding `run_hev_smoke_mutations.py` before entering the VPN runner; this temporally associates the device loss with the four repeated connected-test sessions but does not prove why the emulator disappeared. No VPN mutation, full selector, consent, TUN or data-path outcome exists. The failure is runner/setup BLOCKED, not a product result. Because STEP-I02-2.0 runtime mutation sensitivity is recorded complete in E194, removed its redundant four-session replay from the active wrapper; retain its host harness job, then run the required VPN sequence followed by the unchanged full 14 selectors. This is a runtime-budget/isolation correction, not a weakened selector or VPN gate. [run `46137293711`; API job `140955329208`; JVM job `140955329161`; commit `548fed3`]

E198  CI-I02-WRAPPER-CONTRACT-HOST-FAIL/ADB-EMPTY-API-BLOCKED  Push run `46138190579` on `677b7467c08b86d47c4418a6d793b4db0be13460` was a failed iteration, not VPN product evidence. The JVM job's `test_android_acceptance_runner` still asserted that the closed HEV runtime mutation replay must be present in the active wrapper; this stale harness assertion failed after the intentional E194-based removal. Updated the host runner contract to require VPN mutations before full acceptance and forbid the already-closed HEV runtime replay. The independent API 37 job also failed before collection (`0/14`) when the initial explicit-serial `pm path` query returned no device; its same-time ADB list was empty. No fixture phase, Android test, VPN mutation or full selector ran. Full local host suite passes 37/37 with the corrected contract. API-runner device availability remains unresolved; next hosted attempt will validate the reduced active sequence and collect device diagnostics. [run `46138190579`; API job `140958087372`; JVM job `140958087601`; commit `677b746`]
