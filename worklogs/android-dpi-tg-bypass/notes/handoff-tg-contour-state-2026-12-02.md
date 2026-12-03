# Handoff — SLICE-I04-4 TG contour: state, verified findings, next moves (2026-12-02)

**Audience:** the next agent picking this up cold. Self-contained — every claim below cites where it is proven, so this file can be read without the 637-line
review, but nothing here is load-bearing on its own: follow the citation before changing code.

**Branch/commit:** `arena/30be8868-test`. The state described here is the tree at **`cddf5ed`** (pushed, clean, 2767 tracked files = HEAD 2767); this file
itself landed in a docs-only commit on top of it, so all line numbers and commit references below are as of `cddf5ed` and no product code changed in between.
**UPDATE 2026-12-02 (later the same day): the branch moved.** `arena/7f2363ac-test` was fetched and fast-forwarded into this
branch, so HEAD is now **`549c98e`** (27 commits, 3200 tracked files). What that changes in this file:

- **R1 is DONE and went further than proposed** — `SLICE-I04-5.1` (`c70f7c1`) removed `callTimeout` *and* added
  `writeTimeout(65, SECONDS)`, because `h2HttpClient` never set a write timeout and therefore inherited OkHttp's **10 s** default
  (audit finding A-2). Current derived client: `connectTimeout(8s)`, `readTimeout(65s)`, `writeTimeout(65s)`, no `callTimeout`
  (`TgWsTransport.kt:68-72`).
- **R7's slot half is DONE** — `DEFAULT_SLOT_ACQUIRE_TIMEOUT_MS` raised to 65 s with a typed `H2MediaSlotTimeoutException`, plus a
  new close cause **`LOCAL_CAPACITY`** so local queueing is never counted as a route failure (A-1).
- **R6 is DONE** — close cause **`CLIENT_GONE`** added and wired for abrupt client disconnects (`TgRelaySession.kt:97`, `:100`,
  `:329`, `:358`, `:378`, `:486`, `:513`). STEP-I04-5.2 is still unticked pending its host gate.
- **M4 telemetry started** — new `TgAttemptTelemetry.kt` (222 ln) + `TgAttemptTelemetryTest.kt` (717 ln) give per-dial
  `elapsedMs`/`stage`/`route`/`attempts=` (`ad85b9d`); next slice is SLICE-I04-6.
- **R2 is DOWNGRADED to an experiment** — audit A-3 shows the idle-cut diagnosis is unproven (a peer FIN after 95–130 s of silence
  could be an edge timeout, a middlebox, or an unrelated reset) and that a non-zero `pingInterval` adds its own failure mode
  (OkHttp fails the socket when a PING goes unanswered within one interval). Treat route-scoped pings as **X-3**, not as a fix.
- **Two of my numbers were corrected by the audit** — the worst case for one `connect()` is **~86 s and 16–19 dials**, not
  158 s / 48 (A-4); and the 5.1–5.2 s Wi-Fi pause is consistent with **two** local 2.5 s waits, so it does not prove a 5 s TLS
  handshake. Read `notes/adversarial-audit-tg-contour-2026-12-02.md` (A-1…A-12) and
  `notes/category-2-3-tg-plan-2026-12-02.md` before acting on any R-item.
- **New in the tree:** `notes/research-telegram-transport-and-blocking-2026-12-02.md` — the transport/blocking/bypass research with
  ten diagrams, a verified upstream mechanism inventory, and the ported/adapted/not-taken table; `Q50` (WS frame alignment vs
  upstream `MsgSplitter`); and a **correction to Q44** (upstream *does* implement fake-TLS, `proxy/fake_tls.py`).
- Line numbers in §8 below are as of `cddf5ed` and have **drifted** for `TgWsTransport.kt`, `TgH2MediaTransport.kt`,
  `TgRelaySession.kt`, `TgRelayService.kt` and `TgUpstreamTransport.kt`. Re-grep before citing.

**Governing rule:** no production code without plan/contract backing; every claim traceable to a published bundle, a source line, or a computed log aggregate.
**Sandbox limits (unchanged):** no JVM, no kotlinc, no Gradle, no PowerShell, no Android device. Kotlin edits here are statically checked only — never claim
"tests green" before the user's Windows host runs them.

---

## 1. Start here: what is done, what is owed

| Item | State | Where |
|---|---|---|
| SLICE-I04-4 implementation (their branch) + review fixes | Committed, compiled, **tests green on host** | `§I.7`, `§I.8`, `§I.9` of the review |
| DoD (1) gradle trio + host suite baseline | **MET** at bundle `ac9afb5` = `acceptance/run-logs/20261202T114632Z-9bc2c06d903c`: 111 tests / 0 F / 0 E / 0 skipped in 22 classes, the five SLICE-I04-4 files 33/33, lint 35 W / 0 E; host suite 3 failed / 164 passed / 20 subtests = the recorded baseline | `increments/increment-04-tg-contour.md` STEP-I04-4.6 |
| Mutation check: new tests must be RED against `868620b` | **OWED** (see §9.1 for the exact edits and expected failures) | review `§I.9` |
| DoD (2)–(5) | **OPEN**, all need device runs; (2)/(3) now have a *known code defect in the way* (R1) | STEP-I04-4.6 |
| `e2e/parallel-contours.md` result rows | **OWED**, the file still says "PLANNED / NOT RUN" | `e2e/parallel-contours.md:3` |
| Parity verdict vs the PC path | Delivered twice: `§I.10` (network where `DIRECT_WS` connects) and `§I.11` (network where it does not). Read **both** — they cover disjoint halves of the design | review |
| Open decisions | `Q39`–`Q49`; blocking: `Q39`(re-scoped), `Q40`, `Q42`, `Q43`, `Q45`, `Q47`; non-blocking: `Q41`, `Q44`, `Q46`, `Q48`, `Q49` | `notes/open-questions.md` |

The user's standing goal, in their words: **"feature parity с апстримом … обход блокировки ТГ в РФ на андроидах работал так же хорошо, как и на ПК, или даже
лучше и эффективнее в плане сетевого кода и UX"**. The PC reference is upstream `tg-ws-proxy` behind Cloudflare. `DIRECT_WS`-only operation is *not* parity.
Deliverables they asked for: (a) verdict on the cause, (b) an efficient verification method, (c) code faults — what is missing or done wrong. All three are
answered in §I.10/§I.11 and condensed into the register below.

---

## 2. Evidence base: five device runs, two networks, one device

Device: Nothing Phone (3a), serial `00151157P001599`, build under test `9bc2c06`. Runs are published by the user's host script
`.github/scripts/run_usb_dogfood.ps1 -Serial 00151157P001599 -Launch` (so the manifest carries provenance) or pasted as logcat. **Do not `adb uninstall`
between runs** — and note §7.5: the "uninstall wiped the secret" story was wrong.

| Run | Network | Sessions | Routes used | Headline |
|---|---|---|---|---|
| (i) pre-fix, 20+ sessions | office Wi-Fi #1 | 20+ | `DIRECT_WS` only | `setupMs=306..1098`; most sessions `UPSTREAM_ERROR … : null` after 170 KB–1.06 MB ⇒ direct-WS-never-cools **confirmed** (Q42) |
| (ii) 15:56:01–15:57:22 | office Wi-Fi #1 | 23 | `DIRECT_WS` only | **14 `HANDSHAKE_REJECTED` in 1.2 s**; 7 `UPSTREAM_ERROR … EOFException` (`setupMs=347–966`, `dur=563–6443ms`, five within 16 ms across dc1/dc2/dc4); then healthy `CLIENT_EOF` with 302 KB / 6.3 s and 572 KB / 39 s |
| (iii) 17:13:50–17:14:32, PID 5834 | office Wi-Fi #1 | 14 | `DIRECT_WS` only | `dur=4748..12282ms`; **one** `UPSTREAM_ERROR` (dc=2, `down=184303B, setupMs=451, dur=5271ms`); zero rejects |
| (iv) 17:17:20–17:18:26, PID 14102 | office Wi-Fi #1 | 11 | `DIRECT_WS` only | DPI warmup visible (`SOCKS5 readiness probe did not pass` → `passed`, +3.6 s); **all `CLIENT_EOF`**, incl. dc=2 `down=183136B dur=14353ms` |
| (v) 17:26:23.960–17:30:04.069, PID 14102 | **office guest Wi-Fi** ("для посетителей") | **44** | **CF_WS 28, H2_MEDIA 16, DIRECT_WS 0** | 20.38 MB down (H2 19.94 MB = 98%), 0.58 MB up; largest 5.03 / 3.80 / 3.08 / 2.87 / 1.41 MB, all H2; 5 `UPSTREAM_ERROR`, 7 `LOCAL_ERROR`, 32 `CLIENT_EOF` |

The same ~183 KB dc=2 transfer dies at 5.3 s in run (iii) and completes in 14.4 s in run (iv) ⇒ failure rate varies run to run on one network, so **no remedy
keyed on a raw consecutive-failure count is acceptable** (Q42's correlation guard). Run (v) is analysed in full in review `§I.11`, findings A–G, which the
register below turns into actions.

---

## 3. Defect register — every recommendation through three lenses: the logs, upstream's code, our code

Priority order is benefit per changed line. "Minimal change" means the smallest edit that a contract revision could bless; **none of these may be applied
without the corresponding Q being answered**, because each touches a contract clause.

### R1 — `callTimeout(65s)` on the H2 media client cancels large downloads. `Q47`, **BLOCKING**

- **Logs (run v):** two H2_MEDIA sessions ended `error=u2c: H2 media stream failed: timeout` at `dur=65382ms` / `65761ms`; two more ended **13 ms apart** at
  `dur=66730ms` / `66743ms`, both `setupMs=147` (simultaneous start), both `dc=-2`, carrying the run's two largest transfers (**3.80 MB and 5.03 MB**), with
  `u2c-local: Broken pipe`. A 2.87 MB download that was served across several calls **survived 107 s**. Reading: both calls hit one 65 s call timeout, the
  channel closed, Telegram hung up ~1.7 s later, our write to the dead socket produced `Broken pipe`.
- **Upstream (verified, not assumed):** `cf_h2.py:31-33` `DOMAIN_COOLDOWN=30.0` / `REQUEST_TIMEOUT=65.0` / `SETUP_TIMEOUT=8.0`; `cf_h2.py:635`
  `httpx.Timeout(REQUEST_TIMEOUT, connect=8, pool=REQUEST_TIMEOUT)` on `httpx[http2]==0.28.1` (`pyproject.toml:40`). In httpx the first positional argument is
  the default for read/write/pool (`httpx/_config.py`, `class Timeout.__init__`), and httpcore applies `read` **per network read**: `_async/http2.py:434-441`
  (`timeout = timeouts.get("read", None)` → `await self._network_stream.read(self.READ_NUM_BYTES, timeout)` inside the receive loop; `_async/http11.py:174`,
  `:200` likewise per received event). **Neither library has a whole-call timeout.** Upstream's 65 s is an idleness bound re-armed on every chunk.
- **Our code:** `TgWsTransport.kt:67-72` — the derived client sets `connectTimeout(8s)`, `readTimeout(65s)`, **`callTimeout(65s)`**, `pingInterval(0)`.
  Timeout expiry surfaces via `TgH2MediaTransport.kt:185` (`IOException("H2 media stream failed: ${failure.message}")`), and `onFailure`/`onResponse`
  (`:132-141`, `:157-168`) drop the cached URL, call `onRouteFailure` and close the channel.
- **Contract:** CT-I04-4.2(a) mandates `callTimeout(65, SECONDS)` and cites `cf_h2.py:31-32` as its parity basis — **the citation does not support it**, so the
  contract text needs revision, not just the code.
- **Why it blocks:** DoD (2) and (3) each require a **≥5 MB download**. A single 5 MB response cannot complete in 65 s below ~640 kbit/s, so the DoD is
  unreachable as configured, and the failure is mislabelled (upstream timeout or "local error").
- **Minimal change:** delete `.callTimeout(65, TimeUnit.SECONDS)` at `TgWsTransport.kt:70`, keep `readTimeout(65s)`; revise CT-I04-4.2(a) to state the verified
  upstream semantics. Optionally raise the slot-admission bound in the same pass (R7).
- **Test:** `TgH2ValidationTest.hungPostCompletesWithinCallTimeout` (`:76-105`) **survives** the change — it derives its own client with
  `callTimeout(400ms)` + `readTimeout(400ms)`, so it is insensitive to the production value (and therefore protects nothing). Add the discriminating test:
  a loopback server that streams a body in chunks for ~2 s with no gap >400 ms, against a derived client with `readTimeout(400ms)` and **no** `callTimeout` —
  must **succeed**; the same test with `callTimeout(400ms)` must fail. That pair is the mutation kill for this defect and runs in ~2 s.
- **Boundary:** do not touch the WS clients' timeouts here (that is R2), the 8 s connect timeout, or `MAX_H2_ATTEMPTS`.

### R2 — the keepalive was removed for one route and is missing on the route that needs it. `Q43`, **BLOCKING**

- **Logs (run v):** all three CF_WS `UPSTREAM_ERROR` sessions are `WebSocket stream failed for cf-ws:dcN:plain: EOFException` at `dur=94059ms`, `94819ms`,
  `131458ms` with `down` = 98 B, 103 B, 772 B; a busy CF_WS session lived 128 s and ended `CLIENT_EOF` with 217 KB. The cut correlates with **idleness**, not
  age. Two of three landed within 0.8 s of each other at ~94 s — consistent with an edge/middlebox idle policy in the 90–100 s range, **unattributable from
  the log** (Cloudflare's docs are unreachable from this sandbox), so keep it a hypothesis.
- **Logs (run ii):** the *other* route's evidence — `DIRECT_WS` cuts at `dur=563..6443ms` after 170 KB–1.06 MB, five within 16 ms. Any watchdog tuned from
  "25 s" is wrong; tune from these distributions.
- **Upstream:** silent toward Telegram by design — `raw_websocket.py` builds only `OP_BINARY` (`:204`, `:213`), `OP_CLOSE` (`:227`) and `OP_PONG` as a reply to
  a server `OP_PING` (`:234-241`); it never sends an unsolicited PING. But upstream's CF-fronted WS rung is a *client toward the Worker*
  (`cf_websocket.py:connect_cf_domains`), a different peer class from kws, and upstream bounds that connect phase with escalating timeouts (R5).
- **Our code / history:** the base client had `.pingInterval(25, TimeUnit.SECONDS)`; commit `3fb3707` removed it with the reason *"Telegram
  kws\*.web.telegram.org/apiws drops connections with EOFException on unsolicited WebSocket PING frames (observed at exact +25s intervals)"* — evidence about
  the **`DIRECT_WS` peer only**. `TgTransportResources.httpClient` (`TgWsTransport.kt:33-59`) is shared by every WS route, and `TgRelayService.kt:140` builds
  **one** `TgWsTransport` used for both `directWsConnector` and `cfWsConnector` (`:150-152`), so CF_WS lost its keepalive too. Base client today:
  `connectTimeout(8s)`, `readTimeout(0)`, no `callTimeout`, no `pingInterval`; plus `clientSocket.soTimeout = 0` after handshake
  (`TgRelaySession.kt:207`) ⇒ a black-holed flow never terminates and permanently holds one of `maxRequests = 128` dispatcher slots.
- **Contract:** CT-I04-4.2(a) still asserts the base client "keeps `readTimeout(0)` + `pingInterval(25s)`" — **stale since `3fb3707`**. It needs an explicit
  revision (it states what the implementation must do), and the revision should say *which route* gets pings.
- **Minimal change:** add a third derived client in `TgTransportResources`, e.g. `cfWsHttpClient = httpClient.newBuilder().pingInterval(25, SECONDS).build()`
  (shares Dispatcher/Pool per okhttp 4.12.0 `OkHttpClient.kt:502-503`, so the derived-client-sharing invariant holds), and construct a **separate**
  `TgWsTransport(cfWsHttpClient, schemePreference = …)` for `cfWsConnector` at `TgRelayService.kt:150-152`, leaving `directWsConnector` on the silent client.
  The chain already takes the two connectors as distinct parameters, so this is wiring plus one client.
- **Boundary:** **no `callTimeout` on any WS client** — CT-I04-4.2(a)'s own warning: a live WebSocket holds its dispatcher slot for its whole lifetime
  (`RealWebSocket.kt:194` calls `loopReader()` inside `onResponse`), so a call timeout would kill healthy sessions. Dead-peer detection with a 25 s ping arrives
  at ~50 s (`RealWebSocket.kt:551-573`), which is *tighter* than the observed ~94 s idle cut — that is the argument that pings fix it, and it is testable.
- **Test:** a JVM loopback WS server that answers pings ⇒ session survives >94 s of idleness; one that never answers ⇒ `onFailure` within ~2 intervals. Plus
  the device prediction in §10.

### R3 — nothing remembers that a network has no `DIRECT_WS`, and the re-probe tax is measured. `Q45`, **BLOCKING**

- **Logs (run v):** `setupMs` median 586 ms, but **17 of 44 sessions ≥2 s**, 11 ≥5 s, maximum **13 179 ms** (that session delivered `down=0B`, lived 12 ms and
  the client closed it — Telegram gave up). Cumulative **88.1 s of setup delay in a 3.5-minute window**, ≈5 slow setups/min, matching the six DCs in play
  against the 60 s per-`dcIdx` cooldown.
- **Upstream:** the ladder is `ws_pool.get(dc, is_media)` first and `do_fallback` only when the pool returns `None` (`tg_ws_proxy.py:325-341`), with fallback
  methods `['cf_worker', 'cf', 'tcp']` (`bridge.py:150-157`) — but upstream's *lane* failures cool a domain for `FAILURE_COOLDOWN = 60.0` (`pool.py:240`,
  `:445`) and a `429` until the end of the UTC day (`pool.py:433-436`), and H2 domains cool for `DOMAIN_COOLDOWN = 30.0` (`cf_h2.py:31`, `:801`). So upstream
  cools *the thing that failed*, on a per-endpoint basis, rather than re-probing a route that has already proven unusable on this network.
- **Our code:** `TgUpstreamTransport.kt:108-119` — `directWsAllowed = now >= (directWsBlockedUntil[dcIdx] ?: 0)`, cleared on a successful handshake (`:113`)
  and set **only when `connect()` throws** (`:117`); `DEFAULT_DIRECT_WS_COOLDOWN_MS = 60_000` (`:217`). Each probe costs one `wss://kws{dc}` attempt for text
  DCs and **two** for media DCs (`kws{dc}-1` then `kws{dc}`, `TgWsTransport.kt:145-156`, `:322-323`, `:334`, matching upstream `utils.py:64-69`) under an 8 s
  connect timeout.
- **Decision needed (Q45):** (a) rely on Q42 cooling only; (b) persisted per-network route memory; (c) explicit user intent that reorders the ladder;
  (d) wait and re-measure. (b) and (c) change CT-I04-4.4 and (c) adds product surface. This review recommends (b) or (c) — the 88.1 s number is the argument.
- **Boundary:** do not implement per-network persistence before the storage/privacy/staleness questions in Q45 are answered; it interacts with CT-I04-4.5b
  (network-generation reset).

### R4 — mid-stream failures never reach route selection on `DIRECT_WS`. `Q42`, **BLOCKING** (unchanged by run v)

- **Logs (runs i–iv):** the office network is where `DIRECT_WS` *connects* and then dies mid-transfer — `UPSTREAM_ERROR … EOFException` after 170 KB–1.06 MB.
  Because a successful handshake clears the cooldown (`TgUpstreamTransport.kt:113`), the route is never blocked and no lower rung is ever reached: runs (i)–(iv)
  are 100% `DIRECT_WS`, `CF_WS`/`H2_MEDIA` never attempted, despite `h2MediaEnabled = true` and 20 CF domains decoding from `UPSTREAM_CFPROXY_ENC`
  (`TgRelayConfig.kt:112-119`).
- **Contrast (run v):** where `DIRECT_WS` cannot *connect*, the existing cooldown works and the ladder falls through — 44 sessions, zero `DIRECT_WS`. So the
  defect is specific to *connects-then-dies*, and any remedy must not regress run (v)'s behaviour.
- **Upstream:** cools lanes/domains on failure (`pool.py:240/:445`, `cf_h2.py:799-801`) and — important nuance — **refuses to cool a domain for a 4xx
  challenge or misconfigured route** (`pool.py:439-443`: "A challenge or a misconfigured route is not a reason to disable the whole domain").
- **Designed remedy (NOT implemented):** a `noteStreamFailure/noteStreamSuccess` seam from `TgRelaySession` into the chain, a per-`dcIdx` counter, 3
  consecutive proven `UPSTREAM_ERROR` ⇒ 60 s block, reset on any EOF-class close, **plus a mandatory ≈1 s correlation guard** (run (ii) had five failures
  within 16 ms across different DCs — a raw counter would block a healthy route). Rejected: the `down < 256B` heuristic. Still open: per-dc vs per-host,
  media-only vs all DCs, and `UPSTREAM_ERROR` attribution ambiguity (proposed `first=<firstCause>`).
- **Note:** H2 already has the feedback hook (`onRouteFailure` wired at `TgRelayService.kt:144`); `DIRECT_WS` has none.

### R5 — the scheme preference learns from the wrong signal and has no scheme dimension. `Q49`, non-blocking but substantive

- **Logs (run v):** the run worked **because** the preference had flipped to cleartext — all three CF_WS failures carry the `:plain` label that
  `TgWsTransport.kt:160`/`:171` append only when `secure = false`. On a TSPU-filtered network cleartext port-80 traffic is the easiest to classify and block, so
  a sticky global flip is a bypass liability even though it rescued this run.
- **Upstream (`cf_websocket.py:19-98`), five divergences:** (1) learns from **successes** — `_cf_connection_stats.tls`/`no_tls` increment only on a successful
  connect (`:93-98`) and `cf_prefers_tls()` is `tls >= no_tls`, ties to TLS; (2) **alternates the scheme per attempt inside one dial sequence**
  (`use_tls = secure and (tls_first != bool(timeouts % 2))`, `:51`); (3) cools **per `(domain, scheme)`** for `CF_TIMEOUT_COOLDOWN = 30.0`, on timeouts only,
  clearing on any other outcome (`:19`, `:21`, `:70-73`, `:91`); (4) **gates the H2 rung on `cf_prefers_tls()`** (`bridge.py:165`) — with cleartext winning, upstream
  would not have attempted H2 at all, while our port tried it 16 times and moved 19.94 MB, so *this divergence is what made run (v) succeed*; (5) escalates
  connect timeouts `CF_CONNECT_TIMEOUTS = (3.0, 3.0, 5.0, 5.0, 10.0)` capped at `timeout=10.0` (`:20`, `:65`).
- **Our code:** one generation-scoped `TgSchemePreference` shared by CF_WS and H2 (`TgRelayService.kt:137`, `:140`, `:145`); the retry gate is
  `val isTlsClass = wsFail?.tlsClass ?: true` (`TgWsTransport.kt:165`), i.e. **any** unrecognised first-attempt failure counts as TLS-class; the second
  (other-scheme) attempt happens only on `isTlsClass` or `responseCode in 300..399` (`:167-175`); `TgRouteHealthStore` has no scheme dimension; connect timeout
  is a flat 8 s. `DIRECT_WS` never tries cleartext (`:145-156` hardcodes `wss://`).
- **Recommendation:** require two consecutive TLS-class failures before flipping **and** make the default not-TLS-class (fixes the accidental flip); make the
  preference per-route. Decide divergence (4) explicitly — copying upstream's H2 gate verbatim would have cost run (v) all of its media traffic.

### R6 — `LOCAL_ERROR` absorbs benign client hangups. `Q48`, non-blocking

- **Logs (run v):** all 7 `LOCAL_ERROR` sessions (16% of 44) are H2_MEDIA `dc=-2` `u2c-local: Broken pipe` — Telegram closing the local socket while we wrote —
  including the two R1 cases and five sessions where the client simply went away mid-download (0.78–3.08 MB each).
- **Upstream:** separates exactly this case — a client-side write/read `OSError` becomes `_NativeDeliveryError` (`cf_h2.py:946-949`) and is logged at **debug**
  as "native closed" (`:993-994`), while an upstream-side failure is a **warning** "bridge ended" (`:995-999`).
- **Our code:** every IOException on the client-facing socket is `LOCAL_ERROR` (`TgRelaySession.kt:286-287` and `:426-427` for `u2c-local:`, `:310-311` and
  `:448-449` for `c2u-local:`, `:513` sets `closedBy`), while a clean EOF is `CLIENT_EOF` — so `close_local_error` (`TgStats.kt:21-34`) mixes benign behaviour
  with real defects, and CT-I04-4.1a demands a truthful cause.
- **Recommendation:** a distinct `CLIENT_GONE` cause (cleanest, but it changes the enum CT-I04-4.1 enumerates and adds a `TgStats` key), else a separate
  counter without touching causes. Do **not** map it to `CLIENT_EOF` — an abrupt reset is not a clean EOF.

### R7 — latent divergences worth folding into R1's pass

- **Slot admission:** CT-I04-4.2(c) mandates `tryAcquire(8_000, MILLISECONDS)` (`TgH2MediaTransport.kt:51`, `:108`, `:402`
  `DEFAULT_SLOT_ACQUIRE_TIMEOUT_MS = 8_000`, throwing `IOException("H2 media slot timeout")` at `:115`), citing upstream; upstream actually bounds its capacity
  waits with `asyncio.wait_for(…, REQUEST_TIMEOUT)` = **65 s** (`cf_h2.py:387` channel capacity, `:667` lane capacity). Ours is ~8× stricter. Unexercised in run
  (v) — no `H2 media slot timeout` in the log — but under heavier concurrency we would fail a request upstream would have queued.
- **Replay engine:** upstream re-sends overdue requests on the same channel via `_recover` (`cf_h2.py:536-575`) with `REPLAY_IDLE_SECONDS=1.0`,
  `REPLAY_REQUEST_SECONDS=3.0`, `REPLAY_CHECK_SECONDS=0.25`, `REPLAY_MAX_AGE=30.0`, `REPLAY_HISTORY_BYTES=64 KiB`, `REPLAY_HISTORY_PACKETS=16`,
  `MAX_CHANNEL_REPLAYS=2`, `REPLAY_SLOT_SECONDS=30.0`, `REPLAY_RETRY_SECONDS=2.0`, `REPLAY_MAX_ATTEMPTS=3` (`cf_h2.py:34-43`). We have **none** of it; it is
  already recorded as deferred **P2.10** (`TgRelaySession.kt:348-349`). This is what `Q39` should be re-scoped to (§7.1).
- **In-flight/channel caps:** upstream `MAX_CHANNEL_REQUESTS = 8`, `MAX_CHANNEL_BYTES = 8 MiB`, `MAX_LANE_REQUESTS = 64`, `MAX_LANE_BYTES = 32 MiB`,
  `MAX_LANE_REPLY_BYTES = 32 MiB`, `MAX_PACKET = 4 MiB` (`cf_h2.py:24-30`). Our `MAX_IN_FLIGHT_PER_CHANNEL` semaphore (`TgH2MediaTransport.kt:95`) and the
  64/128 dispatcher limits (`TgWsTransport.kt:42-43`) match the request caps; byte-cap parity was not audited in this pass — **open, unverified**.

### R8 — dormant configuration and UX defects (already escalated, no new evidence)

- **`Q44` fake-TLS dead end:** `validate()` accepts any well-formed `fakeTlsDomain` (`TgRelayConfig.kt:169-172`, `:188`) and `linkSecret()` emits
  `ee<secret><domainHex>` (`:16-25`), but the only parser is obf2 (`TgRelaySession.kt:190`, tag check `MtprotoObf2.kt:88`, tags `:8-24`) — so such a link is
  rejected 100% with the same silent signature as a stale secret. Dormant: no UI sets the field (`MainActivity.kt:342` only preserves it). Recommendation (a):
  reject `fakeTlsDomain != null` in `validate()` until a termination exists. Upstream has no fake-TLS server either.
- **`Q46` rejection silence:** during the ~1.5 s window after a fresh install Telegram retried 14 times (run ii) and the user saw nothing. Recommendation (b):
  a foreground-notification hint after N rejects in a window.
- **`Q41` 3xx on the media POST**, **`Q40` debounce cache reset**: unchanged, still open, non-blocking / blocking respectively — see `open-questions.md`.
- **Telemetry (M4):** `TgStats.recordOutcome` gives `sessions_total`, `close_<cause>`, `via_<kind>`, `via_<kind>_<close>`, `bytes_up/down` (`TgStats.kt:21-34`)
  and `formatSummary()` (`:44`) is emitted only when the accept loop ends. There is no per-route mid-stream counter and no rejection-reason counter. Both R4 and
  R6 need one; the cheapest first step is a periodic summary, which also makes the user's next logcat self-describing.

---

## 4. What the parity verdict now says

On a network that blocks the direct route the app **does** what the PC does: it reaches Telegram through a Cloudflare-fronted contour and moves real volume
(20.38 MB in 3.5 minutes, including a 2.87 MB media download over 107 s and a 217 KB text-DC session over 128 s). On a network that merely *cuts* flows
mid-transfer it does not, because nothing feeds that failure back into route selection (R4). So the gap is **policy and bounds, not transport quality** — and
it is now a short list of mostly single-line defects (R1, R2, R5, R7) plus two policy decisions (R3, R4) and two reporting defects (R6, R8/telemetry). One
earlier belief was retired rather than added (§7.1), which removes work.

---

## 5. Logcat error taxonomy (code-verified) — how to read the next log

| Log fragment | Meaning | Source |
|---|---|---|
| `close=HANDSHAKE_REJECTED, dc=null, via=null, up=0B, error=Unsupported MTProto protocol tag` | 64 B read, decrypted with the configured secret, tag matched none of `ef×4/ee×4/dd×4`. No fake-TLS branch exists, so an `ee` link **or** a stale secret both produce it | `MtprotoObf2.kt:8-24`, `:67-99`, `:88`; `TgRelaySession.kt:186`, `:190`, `:199` |
| `error=u2c: WebSocket stream failed for <label>: EOFException` | connect succeeded, then the peer's TCP ended without a WS Close frame. Recorded only when `!tornDown`, so it means "an upstream failure was observed before teardown completed", **not** "the upstream moved first" | `TgWsTransport.kt` `onFailure`/`receive()` rethrow/`describeWsFailure` ≈`:232`/`:289`/`:351`; `u2c:` at `TgRelaySession.kt:268`/`:408` |
| `error=u2c: H2 media stream failed: timeout` | OkHttp `InterruptedIOException` from the derived client's **65 s `callTimeout`** ⇒ R1 | `TgH2MediaTransport.kt:185` (only source of this string); `TgWsTransport.kt:70` |
| `error=u2c: H2 media slot timeout` | in-flight semaphore exhausted after `slotAcquireTimeoutMs` — a *different* error from the above | `TgH2MediaTransport.kt:108`, `:115` |
| `error=u2c-local: Broken pipe` with `close=LOCAL_ERROR` | **our** write to the *client* socket failed ⇒ Telegram already gone. Local/attribution artefact, not an upstream fault ⇒ R6 | `TgRelaySession.kt:286-287` (H2 pump), `:426-427` (WS pump) |
| `error=c2u-local: …` | same, client→upstream direction | `TgRelaySession.kt:310-311`, `:448-449` |
| `close=CLIENT_EOF, error=null` | Telegram closed normally ⇒ healthy | `TgSessionCloseCause` `:80-93`, `isEofClass()` = CLIENT_EOF‖UPSTREAM_EOF |
| label suffix `:plain` | that attempt used the **cleartext** scheme (`ws://`, `http://`); absence means TLS | `TgWsTransport.kt:139`, `:160`, `:171` |
| `dur=` / `setupMs=` | always use these; **never** derive timings from logcat thread ids or timestamps | added by this branch's review work |

No main-source code dials `127.0.0.1:1443` (`ServerSocket()` at `TgRelayService.kt:104` is the only listener), so handshake rejects always come from an
external client — i.e. from Telegram itself.

---

## 6. Upstream reference sheet (all re-verified 2026-12-02 against the real sources)

Re-download recipe, because `/tmp` copies do not survive: the repo is **`Flowseal/tg-ws-proxy`** (a first attempt under a guessed org returned a 404 HTML body
that `tar` reported as "not in gzip format"), so
`curl -sL https://codeload.github.com/Flowseal/tg-ws-proxy/tar.gz/refs/tags/v1.12.0`. For timeout semantics also pull upstream's **own pinned** dependencies
from PyPI: `httpx 0.28.1` (`pyproject.toml:40`) and the `httpcore` it resolves to (1.0.9).

| Fact | Where |
|---|---|
| `MAX_PACKET=4 MiB`, `MAX_CHANNEL_REQUESTS=8`, `MAX_CHANNEL_BYTES=8 MiB`, `MAX_LANE_REQUESTS=64`, `MAX_LANE_BYTES=32 MiB`, `MAX_LANE_REPLY_BYTES=32 MiB` | `cf_h2.py:24-30` |
| `DOMAIN_COOLDOWN=30.0`, `REQUEST_TIMEOUT=65.0`, `SETUP_TIMEOUT=8.0` | `cf_h2.py:31-33` |
| `REPLAY_*` (10 constants) | `cf_h2.py:34-43` |
| `httpx.Timeout(REQUEST_TIMEOUT, connect=8, pool=REQUEST_TIMEOUT)` — read/write = 65 s, connect = 8 s | `cf_h2.py:635` + `httpx/_config.py` |
| the `read` timeout is applied **per network read**, and there is **no whole-call timeout** | `httpcore/_async/http2.py:434-441`, `_async/http11.py:174`, `:200` |
| capacity waits bounded by `REQUEST_TIMEOUT` (65 s) | `cf_h2.py:387`, `:667` |
| domain cooldown on `httpx.HTTPError`/`OSError`/`ValueError`/`BufferError`; `_MTProtoTransportError` and `_ReplyBufferFull` re-raised **without** cooling | `cf_h2.py:794-801` |
| `_fail` closes the channel, drains the queue, pushes the error | `cf_h2.py:352-361` |
| `bridge_h2` = upload + download + `_recover` under `FIRST_COMPLETED`, always `finally: await channel.close()`; native 4-byte error written only when `transport_error` is set | `cf_h2.py:945-1001` |
| client-side socket errors become `_NativeDeliveryError`, logged at **debug** | `cf_h2.py:946-949`, `:993-994` |
| **no in-session re-bridge**: `do_fallback` returns True after `bridge_h2`; handler logs "fallback closed" and returns | `bridge.py:171-172`, `tg_ws_proxy.py:334-340` |
| ladder: `ws_pool.get()` first, fallback methods `['cf_worker','cf','tcp']`; H2 only for `is_media` **and** `cf_prefers_tls()` | `tg_ws_proxy.py:325-341`, `bridge.py:150-172`, `:165` |
| `cf_prefers_tls()` = success tally, ties to TLS; per-attempt scheme alternation; per-`(domain,scheme)` 30 s timeout cooldown; `CF_CONNECT_TIMEOUTS=(3,3,5,5,10)` | `cf_websocket.py:19-98` (`:19` cooldown, `:20` connect timeouts, `:31` `cf_prefers_tls`, `:52` per-attempt alternation, `:65` escalating timeout, `:70-73`/`:91` cooldown set/clear, `:95`/`:97` success tally) |
| `PER_DC_LIMIT=1`, `FAILURE_COOLDOWN=60.0`; 429 ⇒ end of UTC day; ≥500 ⇒ 60 s; other handshake codes ⇒ **no** penalty; `OSError`/`TimeoutError` ⇒ 60 s | `pool.py:237`, `:240`, `:427-450` |
| `ws_domains`: `dc==203 ⇒ 2`; non-media `[kws{dc}]`; media `[kws{dc}-1, kws{dc}]` | `utils.py:64-69` |
| never sends an unsolicited PING: only `OP_BINARY`, `OP_CLOSE`, `OP_PONG` in reply to `OP_PING` | `raw_websocket.py:95-98`, `:204`, `:213`, `:227`, `:234-241` |
| non-200 outside `{403,404,429,444}` ⇒ `ConnectionError` (Q41); 3xx handling | `cf_h2.py:734-780` |

OkHttp `parent-4.12.0` (source no longer in the sandbox; re-clone from `square/okhttp` tag `parent-4.12.0` if a citation must be re-checked):
`maxRequests=64`/`maxRequestsPerHost=5` defaults; `Builder(other)` shares Dispatcher/Pool/Dns (`OkHttpClient.kt:502-503`); `readTimeout(0)` ⇒ untimed TLS
handshake; **a live WS holds a dispatcher slot for its whole lifetime** (`RealWebSocket.kt:194` `loopReader()` inside `onResponse`); WS reads with
`soTimeout=0`; dead-peer detection only via a missing pong within ~2 intervals ≈50 s (`RealWebSocket.kt:551-573`); `Dispatcher.kt:120-122` skips per-host
sharing when `forWebSocket` is true, `:171` counts every running async call.

---

## 7. Retracted and dead claims — do not repeat these

1. **"Upstream keeps the channel alive on a per-request failure, so in-session fallthrough is a parity requirement."** **WITHDRAWN 2026-12-02.** `_fail`
   closes the channel and the client connection ends (`cf_h2.py:352-361`, `:945-1001`, `bridge.py:171-172`, `tg_ws_proxy.py:334-340`). `Q39` should be
   **re-scoped** to "port the P2.10 replay engine, or explicitly decide not to". The withdrawal is recorded in the Q39 section itself, not silently deleted.
2. **"The kws endpoint cuts flows at ~+25 s."** Dead. Cuts land at 0.56–6.4 s, healthy sessions run 1.2–39 s, one run had zero failures. The stale comment
   carrying it was fixed in `5cc2fa0`. Any watchdog must be tuned from the measured distributions, not from a 25 s assumption.
3. **D6 (`onDestroy` leak)** is false; **D1's original framing** is false — the fault was the contract text, not the code.
4. **"A live WebSocket does not hold a dispatcher slot."** False — it holds one for its whole lifetime. This is why no WS client may get a `callTimeout`.
5. **"The 14 `HANDSHAKE_REJECTED` lines were caused by the user's `adb uninstall` wiping the secret."** Incomplete and effectively wrong; the user objected and
   was right. PIDs settle it: runs (ii) and (iii) share PID 5834 (no reinstall between them), run (iv)/(v) are PID 14102 with zero rejects. The rejects are the
   ~1.5 s window between a fresh install generating a new secret (`MainActivity.kt:294`) and Telegram applying the deep link
   (`toTelegramProxyUri()` at `:27`, fired from `:317`, clipboard `:324`). It is a product/UX defect (`Q46`), **not** user error. Do not restate it as fact.
6. Do not adopt agent-2's invented counter/string names; the real names are in §5 and `TgStats.kt`.
7. **"Upstream has no fake-TLS server either"** (asserted in `E300`/Q44 and repeated in this file's R8). **WRONG, withdrawn 2026-12-02.** Upstream v1.12.0 implements fake-TLS termination completely: `proxy/fake_tls.py` (~16 KB) with `verify_client_hello` `:122`, `parse_client_hello` `:156`, `build_server_hello` `:232`, X25519 `:208-224`, `FakeTlsStream` `:371`, `proxy_to_masking_domain` `:458` (forwards non-matching hellos to the real masking site — active-probe resistance), `_ReplayCache` `:86`, `probe_appdata_len` `:300`; wired via `--fake-tls-domain` (`config.py:75`, `tg_ws_proxy.py:284`/`:658`/`:711`) and documented in `docs/RU/FakeTlsNginx.md`. Our tree still cannot serve an `ee…` link, so Q44's substance stands, but its option (c) is a **port**, not an invention. The audit reached the same correction independently (A-6).
8. Method lesson that produced (1): an upstream citation copied from memory survived two review rounds and was still wrong. **Re-download and read** before
   asserting parity; `/tmp` copies vanish.

---

## 8. Code map (line numbers verified at `cddf5ed`; re-grep before citing — they drift)

All under `app/src/main/kotlin/io/github/firstagentdev/byezapret/`.

- **`TgWsTransport.kt`** (~358 ln) — `TgTransportResources` `:32-72`: dispatcher 64/128 `:42-43`, base client `connectTimeout(8s)` `:46`, `readTimeout(0)` `:47`,
  the corrected no-ping comment `:48-56`, derived `h2HttpClient` `:67-72` (**R1 target: `:70`**). `TgWsTransport` ctor `:122-127` (`client`,
  `connectTimeoutMs=2_500`, `maxQueueFrames`, `schemePreference`). `connect()` `:135+`: label `:139`, direct media hosts `:145-156`, `firstSecure` `:159`,
  `:plain` `:160`/`:171`, retry gate `:165-175` (**R5 target: `:165`**), `onTransportFailure` `:173`; `directWsMediaHosts` `:322-323`; host prefix `:334`;
  `openLatch.await(connectTimeoutMs)` `:249`; `TelegramWsDns` + `prioritizeIpv4` `:103-118`; KDoc cites upstream issue #1695.
- **`TgUpstreamTransport.kt`** — `connect()` `:95-175`: `directWsAllowed` `:108`, cooldown cleared `:113`, set on throw `:117`, `H2_MEDIA` `:121-141`
  (`maxH2Tries` `:123`), `CF_WS` `:143-161` (`maxCfTries` `:145`), `DIRECT_TCP` `:163+`; `directWsBlockedUntil` `:73`, reset `:79`; companion `:216-224`
  (`DEFAULT_DIRECT_WS_COOLDOWN_MS=60_000` `:217`, `MAX_H2_ATTEMPTS=3` `:218`, `MAX_CF_WS_ATTEMPTS=5`). **R3/R4 targets.**
- **`TgH2MediaTransport.kt`** — ctor `:51-52` (`slotAcquireTimeoutMs`, `onRouteFailure`), semaphore `:95`, `send()` `:105`, `tryAcquire` `:108`,
  slot timeout `:115`, POST/enqueue `:123-129`, `onFailure` `:132-141`, `onResponse` `:143-171` (both: `verifiedApiUrls.remove` + `onRouteFailure` +
  `streamError.compareAndSet` + close), `receive()` `:176-191` (**the only source of "H2 media stream failed" is `:185`**), `close()` `:192-196`,
  queue overflow `:222`, redirect handling `:232-233`, `DEFAULT_SLOT_ACQUIRE_TIMEOUT_MS=8_000` `:402`, preflight `callTimeout` `:378`. **R1/R7 targets.**
- **`TgRelayService.kt`** — `ServerSocket()` `:104`, resources `:134`, scheme preference `:137`, `h2Health` `:138`, balancer `:139`,
  **one** `wsTransport` `:140` used for both `directWsConnector` and `cfWsConnector` `:150-152` (**R2 target**), `h2Transport` `:141-146` with `onRouteFailure`
  `:144`, chain `:148-158`, session `:159-166`; stats summary only in the accept loop's `finally`.
- **`TgRelaySession.kt`** — `TgSessionCloseCause` `:80-93`, `HANDSHAKE_TIMEOUT_MS`/`soTimeout` `:174`, rejects `:186`/`:199`, `parseClientInit` `:190`,
  `soTimeout = 0` after handshake `:207`, `u2c:` `:268`/`:408`, `u2c-local:` `:286-287`/`:426-427`, `c2u-local:` `:310-311`/`:448-449`, P2.10 replay note
  `:348-349`, `closedBy = LOCAL_ERROR` `:513`. **R6 target.**
- **`TgStats.kt`** (49 ln) — `recordOutcome` `:21-34`, `formatSummary()` `:44`. Pure; contract invariant 4.1.
- **`TgRelayConfig.kt`** — data class `:7-39`, `linkSecret()` `:16-25`, `toTelegramProxyUri()` `:27`, `validate()` `:151-193` (fakeTls `:169-172`, `:188`),
  `UPSTREAM_CFPROXY_ENC` `:109`, `DECODED_DEFAULT_CF_DOMAINS` `:112-119`, `decodeUpstreamDomains()` `:125`.
- **`TgDomainBalancer.kt`** — `TgRouteHealthStore` `:70`, `TgSchemePreference` `:98`/`:108`/`:113`, `isDnsResolutionFailure` `:126-135`.
- **`MtprotoObf2.kt`** — tags `:8-24`, `parseClientInit` `:67-99`, unsupported tag `:88`. **`MainActivity.kt`** — `generateSecretHex()` `:294`, deep link
  `:317`, clipboard `:324`, `fakeTlsDomain` carry-over `:342`.
- **Tests** `app/src/test/kotlin/dev/firstagent/androidbypass/acceptance/` (19 files): `TgSessionOutcomeTest` 6/326 ln, `TgRouteHealthIsolationTest` 7/267,
  `TgH2ValidationTest` 7/409, `TgNetworkGenerationTrackerTest` 7/176, `TgDialBudgetTest` 6/141 ⇒ **33**. Top-level extension functions in the product package
  are invisible from the test package without an explicit import (that was the `isDnsResolutionFailure` compile failure, fixed in `9bc2c06`); `internal` main
  declarations *are* visible. Deterministic assertions placed after `assumeTrue` are silently skipped.

---

## 9. The three owed items, made executable

### 9.1 Mutation check vs `868620b` (proves the new tests are RED without the fixes)

| Mutation | Expected RED |
|---|---|
| Remove the time/DNS bound in `isDnsResolutionFailure` (`TgDomainBalancer.kt:126-135`) | `TgRouteHealthIsolationTest.dnsFailureClassifierIsPureBoundedAndRejectsTlsErrors` (`:235`) must fail |
| Revert `describeWsFailure` to `failure.message` only | `TgRouteHealthIsolationTest.wsFailureDescriptionNamesExceptionClassWhenMessageIsNull` (`:258`) must fail |
| Re-add `.callTimeout(65s)` **after** R1 lands | the new slow-stream test from R1 must fail |
| Drop `onRouteFailure` from `TgH2MediaTransport.onFailure`/`onResponse` | `TgH2ValidationTest.http429SurfacesNativeErrorWithoutCoolingWhile520CoolsRoute` (`:241`) and `hungPostCompletesWithinCallTimeout` (`:76`, asserts `routeFailures == 1`) must fail |

Command on the user's host: `.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug` (the `:app:` prefixes matter). Host acceptance suite:
`/tmp/ptvenv/bin/pytest tests -q` under `worklogs/android-dpi-tg-bypass/acceptance/`; baseline **3 failed / 164 passed / 20 subtests** (the pre-existing
"2 failures + 1 error at `0a3d1cc`"). `python3 -m pip install` fails (PEP 668) — use the venv.

### 9.2 DoD (2)–(5) — what each still needs

- (2) Nothing Phone (3a), **Wi-Fi**, CT-I04-3.1 items 1–4 incl. a **≥5 MB download** and the DPI stop/start continuity check — **blocked by R1** until
  `callTimeout` is decided; run (v) proves 5.03 MB can be *attempted* and shows it being cancelled at 65 s.
- (3) the same four items over **cellular** — no cellular evidence exists at all.
- (4) a Wi-Fi network that blocks outbound 443 ⇒ media over plain HTTP with `via=H2_MEDIA` — run (v) is *adjacent* (it ran cleartext, `:plain`, and H2 carried
  19.94 MB) but 443 was not blocked, so it does **not** satisfy (4).
- (5) a new ledger E-entry **plus result rows in `e2e/parallel-contours.md`** — the E-entries exist (`E299`, `E300`, `E301`); the e2e rows do not. The file's
  scenario table has an **Evidence** column (`e2e/parallel-contours.md:3`, scenarios `E2E-01`…`E2E-16`), and its "Setup to record per run" list is the minimum
  per row: date, tester, build/commit + APK SHA-256, exact device model/fingerprint/API/ABI, Telegram version, network type and ISP, private-DNS/VPN/battery
  state, selected contours and strategy, foreground/background, plus per-transport byte counters from `TgStats.snapshot()`. Privacy: never record the MTProto
  secret, `tg://` query values, Worker domains, hostlists or chat/file details — sizes and pass/fail only.

### 9.3 Verification plan for the next device session (cheapest first, each falsifiable)

1. Switch the TG proxy off and read the single `TG stats summary:` line — predicts `via_direct_ws ≈ sessions_total` on the office network (validates M4/telemetry
   reading without any code change).
2. Point `cfDomains` at the Worker the PC actually uses — separates "our CF domains are unusable" from "the route policy is wrong" (issue #761's INV1: the relay
   and Telegram are excluded from the DPI TUN, so our own CF domain gets no local bypass).
3. Add a **test-only** `preferredRouteOverride: TgTransportKind?` seam to `TgTransportChain` and run three 5-minute sessions per pinned route on the same Wi-Fi.
   The only experiment that separates route quality from everything else; **must not change default behaviour**.
4. Extend `notes/tg-transport-model.py` with run (v)'s `setupMs` distribution and runs (ii)/(iii)'s cut distribution; compare raw-count vs
   windowed-with-≈1 s-correlation-guard vs bytes-weighted remedies. Prediction: the raw count blocks a healthy route inside run (ii)'s 16 ms burst.
5. Black-hole a live flow (AP client isolation) and measure how long the session is held. Prediction: **no session line ever appears today** (R2's
   `soTimeout = 0` + `readTimeout(0)` case).
6. After R1+R2 land, re-run on the guest network. Prediction: **zero** sessions dying at 65–67 s, and **zero** `EOFException` on an idle CF_WS session.

---

## 10. Environment traps and working rules (all learned the hard way)

- **Mid-turn sandbox re-clone has happened twice.** Symptoms: `git diff --stat` shows far more insertions than expected; `git log -1` sits at the base
  `0a3d1cc`; reflog shows only `clone` + `checkout`; `git cat-file -t <your-commit>` says "Not a valid object name" while `origin` still holds your last push.
  Recovery order: `git ls-remote origin refs/heads/<branch>` → explicit-refspec `git fetch` → `git reset --mixed origin/<branch>` (moves HEAD+index only) →
  **inspect `git status` for `D` entries and compare tracked-file counts before committing**. Once, 391 tracked files under `acceptance/run-logs/*/app/build/**`
  were missing from the snapshot; committing first would have deleted published evidence. Restore with `git checkout -- <path>`.
- **Single-branch clone:** `git fetch origin` / `git pull` never update other branches. Always
  `git fetch origin +refs/heads/<branch>:refs/remotes/origin/<branch>`. Permanent fix: `git config remote.origin.fetch "+refs/heads/*:refs/remotes/origin/*"`.
- **An auto-publisher commits to this branch** and causes non-fast-forwards (noise commits `fd094a2`, `e3ddb10`, `1ba972f`, `990f038`). Always fetch + merge +
  annotate; **never rewrite or delete their evidence commits**. `5b532f8`, `5cc2fa0` and `cddf5ed` pushed cleanly, so rejection is not guaranteed — check with
  `git ls-remote` first.
- **Never judge a diff by `--stat`** when HEAD may have moved. Verify after every push: remote sha, `git rev-list --left-right --count HEAD...origin/<branch>`
  = `0 0`, clean status, tracked-worktree count == HEAD count (currently 2767).
- **Never clean artifacts by mtime.** `find -newermt … -exec rm -rf` once destroyed 1946 tracked run-log files. Use `git clean -nd` then `-fd <path>`.
- **Markdown:** a 6-cell row in a 5-column table trips MD056 — audit every table with a cell-count pass before committing; do not apply default `mdformat`
  output. Line numbers drift after edits: re-grep before citing.
- **Shell/tooling:** large bash heredocs (~24 KB) and double heredocs in one call fail (`shell_error`, empty output) — write the file first, then run a short
  separate command; an unbalanced `"` inside a grep pattern aborts the whole call, so prefer single quotes; `write_file` currently only accepts workspace paths
  (use a `.scratch/` dir and delete it before committing, and add explicit paths to `git add`, never `-A`).
- **Evidence discipline:** every number in a doc must come from a bundle, a source line, or a computed aggregate of a pasted log — say which. Record withdrawals
  in place instead of deleting them. State the verification limit (no JVM/device here) in every entry.

---

## 11. Immediate next actions

1. **Ask the user for the R1 (`Q47`) decision** — it is blocking, one line of code, and DoD (2)/(3) cannot pass without it. Recommended: drop `callTimeout`,
   keep `readTimeout(65s)`, revise CT-I04-4.2(a), add the discriminating slow-stream test.
2. **Ask for the R2 (`Q43`) decision** — route-scoped `pingInterval(25s)` for CF_WS via a second derived client + a separate `TgWsTransport` instance at
   `TgRelayService.kt:150-152`, and revise the stale CT-I04-4.2(a) sentence about the base client.
3. **Ask for the R3 (`Q45`) and R4 (`Q42`) policy decisions** — these change CT-I04-4.4 and add product surface, so they cannot be inferred.
4. Run the owed **mutation check** (§9.1) on the user's host and record the result in the review and ledger.
5. Add the **`e2e/parallel-contours.md` result rows** for runs (i)–(v) (§9.2) — this is DoD (5) and is pure documentation from data already in hand.
6. Only then re-open device work for DoD (2)–(4), ideally after 1–2 land, using the predictions in §9.3.

## 12. Document pointers

- `notes/implementation-review-slice-i04-4-2026-12-01.md` (637 ln) — `§A`–`§I` findings; **`§I.10`** parity verdict from runs (i)–(iv), gaps M1–M5, the
  five-step plan; **`§I.11`** run (v), findings A–G; `§J` index.
- `notes/open-questions.md` (584 ln) — three summary tables plus detail sections `Q39`–`Q49`; each carries dated evidence paragraphs, including Q39's
  **withdrawn** claim and Q47/Q48/Q49's verified upstream comparisons.
- `increments/increment-04-tg-contour.md` — CT-I04-4.1…4.5 (the normative text any change must satisfy or revise), STEP-I04-4.1…4.6, the "DoD (1) MET" bullet
  and the run-(v) note naming `Q47` as a new blocker.
- `ledger.md` — append-only; `E298` compile fixes, `E299` green gate + run (ii) analysis, `E300` parity verdict + the re-clone incident, `E301` run (v) +
  the upstream re-verification that corrected Q39.
- `notes/adversary-review-tg-transport-ideas-2026-12-01.md` (1475 ln) — P0.1…P2.12 defect list the contracts were built from; P2.10 is the replay engine.
- `notes/tg-transport-model.py` — the simulation to extend in §9.3 step 4. `notes/invariants-and-contracts.md` — INV1/INV3/INV6/INV7/INV8.
- `e2e/parallel-contours.md` — the runbook whose rows are owed. `roadmap.md` — `RM-android-bypass-I04` closes only after DoD (1)–(5).
