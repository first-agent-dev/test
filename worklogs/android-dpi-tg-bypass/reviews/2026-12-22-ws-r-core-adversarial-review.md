# WS-R core — strict adversarial review (2026-12-22)

- **Mode:** review+fix (owner standing mode «Ты делаешь всё, я проверяю на практике» + «смотри сам»; skill `android-adversarial-review`).
- **Review unit:** WS-R L3 core shipped in L3-1..L3-4 — `RealProbeRun.kt`, `RealProbeReport.kt`, `RealProbeRunAction.kt`, `ProbeFetcher.kt` (+`DeadlineProbeFetcher`), `ProbeOutcomeClassifier.kt`, `ProbeCatalog.kt`/`ProbeTargetProfile.kt`, `RankingSkeleton.kt` (`RankingScorer`), `RankingSnapshotStore` run-log path, `EngineListenerProbe.kt`, `WsRankingWiring.newRealController`, TEST-WSR-L3-01..04.
- **Revision under review:** `e089e4f8` (v0.6.2-rc4) on `arena/1a6b86a9-test`; production call path: DiagnosticsActivity → `WsRankingEntryUi` → `RankingRunController` (daemon executor) → `RealProbeRunAction.runTaskFor` → `RealProbeRun.run` → `HttpProbeFetcher` (direct / SOCKS 127.0.0.1:1080) → `ProbeOutcomeClassifier` → `RealProbeReport.render` → `RankingSnapshotStore.appendRunLog` (cap 8).
- **Settled contracts checked against:** V-05 (honest provenance, no fake passes), INV5 (engine is operator-managed; probe never touches it), HTTPS-only :443 (ADR §5.4), built-in/versioned catalog with no self-learning, 8 s/attempt design budget, 300 s FGS budget, CT-I06-1.7 (UI ≤250), «environment is never a penalty».

## WS-R-ADV-1 — attempt wall-clock unbounded; run can outlive the 300 s FGS budget — **Confirmed**, High, P1, **verified-fixed** (`fix-run-budget` commit)

- **Impact:** Availability. On blackhole networks a single attempt ran 65–123 s (device evidence: ws-r-run-4/5 first wave, ws-r-run-1/2 second wave on LTE); run-5 consumed ~290 s of the 300 s FGS budget. A fully-blackholed 30-attempt run would be killed mid-flight and lose its log. The next calibration wave runs on LTE (the blackhole case).
- **Reachability:** any real probe run on a network that blackholes a target host; DNS/connect-stack time is outside `connectTimeout=8s`/`readTimeout=8s` (those bound only their phases).
- **Confidence:** High — reproduced on device twice (elapsed 65863/64829/64867/123430/88392/64916 ms), source-traced (`HttpURLConnection` phases do not cover name resolution / SYN retries).
- **Root cause:** `RealProbeRun.attempt` calls the fetcher synchronously with no deadline; `HttpProbeFetcher` bounds connect+read phases but not DNS; abort predicates (captive / `degradedControls > 2`) ran only after ALL rounds.
- **Correction (landed):** `DeadlineProbeFetcher` decorator (daemon-thread join, `ATTEMPT_DEADLINE_MS = 12_000` — covers 8 s + 8 s phases plus DNS slack; preserves the genuine 8.9 s yt-home 302 observation) wrapped around every fetch in `RealProbeRunAction.runTaskFor`; abort predicates moved inside the round loop (identical predicates and thresholds — `suspectCaptivePortal` per round, `degradedControls > 2` running counter — evaluated per completed round). Worst-case run now bounded ≈ 2 rounds × 10 attempts × 12 s = 240 s < 300 s.
- **Regression test:** TEST-WSR-L3-03 `unstableControlsAbortEarlyInsteadOfBurningAllRounds`, `captivePortalAbortsAfterTheFirstPoisonedRound`; TEST-WSR-L3-04 `hungAttemptIsCutByTheWallClockDeadline`, `fastAttemptPassesThroughTheDeadlineWrapper`. Mutations: deadline fallback `-1`→`200` **KILLED**; `degradedControls > 2`→`false` **KILLED**.

## WS-R-ADV-2 — log implies the engine ran the pool line (V-05 provenance overclaim) — **Confirmed**, Medium, P2, **verified-fixed (v2, owner correction)**

- **Impact:** Honesty/interpretation. `# strategyLine=` was the only strategy fact in the log and read as “the engine ran this line”. Device evidence: both calibration waves logged `--udp-fake 0` as the strategy while the engine actually ran `-f-1 -Qr -r1+s -d8+s` (owner 2026-12-22); the operator himself was misled.
- **Correction v1 (superseded):** `# engineArgv=NOT_VERIFIED …` disclaimer — owner rejected («в логах должно быть написано, какая стратегия реально загружена в движок в данный момент. и все.»).
- **Correction v2 (landed, owner 2026-12-22):** the report states the FACTS read display-only from the orchestrator active-strategy triple at task start (INV5 read is allowed): `# engineStrategy=<line actually applied | (none; neutral default)>` and `# engineArgv=<argv the engine process runs>`. `# strategyLine=` stays as pool provenance.
- **Regression test:** TEST-WSR-L3-03 `reportCarriesRealEngineStrategyAndMeasuredTransport` (also pins the absence of NOT_VERIFIED), `reportShowsTheEngineStrategyActuallyLoaded`; TEST-WSR-L3-04 `runLogCarriesEngineStateFactsAndMeasuredTransport`. Mutation (engineStrategy render → static) **KILLED**.

## WS-R-ADV-3 — `# network=` is a user-toggled label presented as fact — **Confirmed**, Low, P3, **verified-fixed (v2, owner correction)**

- **Impact:** Interpretation. Wave 1 logs carried `network=WIFI` on all four runs while two were on LTE; a reader cannot tell label from measurement.
- **Correction v1 (superseded):** `(operator-asserted label; INV5 display-only)` suffix — owner prefers facts over disclaimers and confirms the toggle must keep changing `# network=` («пусть кнопка тоггл меняет значение. оно ведь так сейчас?» — yes, unchanged).
- **Correction v2 (landed, owner 2026-12-22):** `# network=` stays exactly the toggle value; a new measured fact `# transport=WIFI|CELLULAR|ETHERNET|VPN|UNKNOWN (measured at run start)` is read via ConnectivityManager (`ACCESS_NETWORK_STATE` already in the manifest). Auto-detection is possible, so it is done; the toggle remains the manual value.
- **Regression test:** same tests as ADV-2 v2.

## WS-R-ADV-4 — locally-poisoned DNS defeats the engine arm (proxy receives the poisoned IP) — **Probable**, Medium, P3, **open (needs validation)**

- **Evidence:** sandbox spike (2026-12-22): `URL.openConnection(Proxy.SOCKS)` sends **unresolvable** hosts to the proxy as SOCKS5 DOMAIN (engine resolves — correct bypass semantics), but **locally-resolvable** names as IPv4. A poisoned local resolver that answers with a bogus IP therefore hands the engine the bogus IP and the strategy cannot recover.
- **Not blocking the next wave:** the owner's networks resolve YouTube correctly (the direct 302 → `https://m.youtube.com/` proves it), so local resolution is currently benign there.
- **Resolves when:** one run on a DNS-poisoned network, or a socks-spy capture on device (see spike script in the review session) showing ATYP=1 for a probe host. Fix direction if confirmed: manual SOCKS5 CONNECT with DOMAIN for the engine arm.

## WS-R-ADV-5 — run-log cap 8 rotates calibration evidence — **Hardening**, Low, P3, **open (owner decision)**

- Eight runs are kept (`RankingSnapshotStore.maxRunLogs`); a 12-run session before pulling logs loses the oldest four. Current waves are 4 runs — acceptable if the owner pulls logs promptly; otherwise raise the cap or export-on-run.

## WS-R-ADV-6 — fetcher cleanup detail — **Hardening**, Informational, P4, **open**

- `connection.disconnect()` is not on a finally path and a mid-body IOException collapses to `status=-1` (partial evidence lost). No user-visible impact observed; cleanup only.

## Rejected leads (Not a defect)

- **SOCKS DNS leak (hypothesis):** rejected by spike — unresolvable hosts traverse the SOCKS hop as DOMAIN (engine-side resolution); see ADV-4 for the poisoned-resolver residual.
- **BodyTruncated false-negative on large google-home body:** rejected — `ProbeOutcomeClassifier` punishes truncation only for `COMPLETE_SMALL_BODY`; `READ_TO_CAP` is status-judged (code evidence).
- **Per-probe scoring exclusions invisible in the log:** rejected — `EXCL strategy=<probe> round=<n> reason=NEUTRAL_ENVIRONMENT` lines ARE rendered (device log run-4 line 53).
- **`RankingScorer` division by zero on 0 valid rounds:** rejected — guarded (`n == 0` → 0.0/0.0/1.0), and `workability` requires ≥3 valid rounds (UNCONFIRMED otherwise; matches run-4 `validRounds=2 → UNCONFIRMED`).
- **Exact Location match misses `m.youtube.com` variants (no slash / `?hl=`):** by design (ADR §5.4 forbids wildcards and self-learning); alternatives are added per observed record only.

## Gates

- JVM unit/contract: full local gate **OK** (248 + 5 new = green); targeted classes 15/15 (L3-03) + 10/10 (L3-04) + 6/6 (L3-01) + 11/11 (L3-02).
- Mutations: 2/2 KILLED (deadline fallback, early-abort gate) + prior session kills intact.
- Instrumentation/device: not run in this review (device evidence from the two owner-run waves is cited as reproduction).

## Addendum 2026-12-22 (wave-3 owner report: «проверка падает в „готово“»)

- **WS-R-ADV-7 — Confirmed → fixed this commit (Medium/UI-Trust):** an aborted run
  (ENGINE_LISTENER_UNREACHABLE / CAPTIVE_PORTAL_SUSPECT / CONTROL_CATALOG_UNSTABLE)
  ended as `Done(logSeq, 0)` and rendered as «Готово» — the reason existed only in
  the run log. Owner: «проверка запускается и падает в готово». Fix: `RankingRunOutput.abortedReason`
  rides the terminal `Done` state; the real-run status renders «Прервано: …» with the
  mapped cause + log number (RU strings `diagnostics_wsr_real_aborted` + per-reason);
  an aborted run still never commits a ranking snapshot (pinned by
  RankingRunControllerTest#abortedRunCarriesTheReasonAndNeverCommitsASnapshot).
- **WS-R-ADV-8 — Probable → fixed (Hardening):** `InetAddress.getLoopbackAddress()`
  in EngineListenerProbe/WsRankingWiring can resolve to `::1` while byedpi binds the
  IPv4 literal `127.0.0.1` (ByedpiEngineService:311) — a false `engineArm=DEAD` on
  dual-stack devices. Fix: `EngineDefaults.LISTENER_HOST = "127.0.0.1"` literal used
  by the probe default and the SOCKS address; pinned by the default-host assertion in
  RealProbeRunActionTest#engineListenerProbeReflectsRealTcpState.

## Addendum 2 (2026-12-22, owner correction: «прокси и VPN работали — проблема в харнессе»)

- **WS-R-ADV-9 — Confirmed → fixed (High/Diagnostic-Trust):** the engine-arm
  preflight LIED in two independent ways, so a healthy engine could be reported DEAD
  with a confident caption:
  1. `EngineListenerProbe` dialled `InetAddress.getLoopbackAddress()` (can resolve to
     `::1`) while the engine binds the IPv4 literal `127.0.0.1` (ByedpiEngineService) —
     and `RealProbeReport` HARDCODED the caption `# engineArm=DEAD (listener
     127.0.0.1:1080 refused …)`, so the log showed an address the socket never dialled
     and a verdict ("refused") that was never measured (`reachable()` swallowed every
     IOException into `false`).
  2. single-shot probe: a listener still binding at run start false-DEAD'd and aborted.
  Fix: `EngineListenerProbe.probe()` reports BOTH loopback endpoints with each side's
  REAL outcome (verbatim exception text), decides on the bind literal `127.0.0.1`
  (the `::1` attempt stays visible for mismatch diagnosis); `probeWithRetry()`
  (4×300 ms) tolerates late binding; the report's `# engineArm=` and ACTION-REQUIRED
  lines echo the probe detail verbatim (`abortedDetail` rides the terminal state into
  the UI status). Pins: RealProbeRunTest engineArm-caption pin,
  RealProbeRunActionTest real-endpoint/real-failure-text + late-bind-retry tests,
  RankingRunControllerTest abortedDetail passthrough. Mutations 3/3 KILLED (hardcoded
  caption, hardcoded "refused", retry removed).
- **Correction of the rc7 diagnosis:** the wave-3 abort cause is NOT proven to be a
  dead engine — the owner confirms proxy+VPN worked during the run. The rc6/rc7
  harness could not distinguish ::1-mismatch, late-bind, or a genuinely dead listener,
  and its caption claimed "127.0.0.1:1080 refused" regardless. The next wave's log
  shows both real probe lines and settles it.
