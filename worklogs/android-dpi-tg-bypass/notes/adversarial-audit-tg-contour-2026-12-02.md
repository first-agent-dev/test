# Adversarial audit of the TG WS proxy contour — independent re-derivation, 2026-12-02

> Author: this session's agent, on `arena/19a8d30c-test` (base `3b58706`).
> **Analysis only — no product code was changed by this audit.** No JVM, kotlinc, Gradle,
> Android SDK or device exists in this sandbox, so every Kotlin finding is *static source
> audit* and every device number is *re-derived from committed run-logs and the review
> notes*, never reproduced here.
>
> Document under review: `notes/handoff-tg-contour-state-2026-12-02.md` (ledger `E302`).
> It was treated as an untrusted source: each claim was re-checked against (a) this repo's
> Kotlin at the working tree, (b) a fresh download of `Flowseal/tg-ws-proxy` v1.12.0,
> (c) a fresh download of `okhttp` `parent-4.12.0`. The parallel agent's answer to this
> task was **not read**. The 2026-12-01 adversary review was read only as far as its
> verdict table and its P0/P1/P2 titles, to tell "new" from "already known"; its §10
> cross-check of another agent's report was deliberately not read.

## 0. Method, provenance, and what was not read

| Source | How obtained | Scope read |
|---|---|---|
| This repo: 11 TG sources, `TgLogCensor.kt`, `MainActivity.kt` (link sites) | working tree | 100 % of the TG files |
| This repo: 10 `Tg*Test.kt` files (57 tests) | working tree | `TgH2ValidationTest` 100 %; `TgConfigAndLinkTest` 100 %; the other eight by test inventory |
| `Flowseal/tg-ws-proxy` v1.12.0 | `codeload.github.com/Flowseal/tg-ws-proxy/tar.gz/refs/tags/v1.12.0`, 1 764 991 B | all 16 `proxy/` modules (4 914 lines) except `network_debug.py`, `_aes.py`; `fake_tls.py` 100 %; `tg_ws_proxy.py` 118–208 and 230–629; `.github/cfproxy-domains.txt` |
| `okhttp` `parent-4.12.0` | `codeload.github.com/square/okhttp/tar.gz/refs/tags/parent-4.12.0`, 1 666 607 B | `OkHttpClient`, `RealCall`, `RealWebSocket`, `Exchange`, `RealConnection`, `Http2ExchangeCodec`, `Http2Connection`, `Http2Stream`, `Dispatcher`, `WebSocketWriter` |
| `notes/tg-transport-model.py` | working tree | run end-to-end (exit 0, 159 lines of output) |

Not read: upstream `tests/` (17 files); `notes/open-questions.md` Q1–Q38;
`implementation-review-slice-i04-4-2026-12-01.md` except §I.11's numeric findings
(lines 517–626); `adversary-review-tg-transport-ideas-2026-12-01.md` beyond §0 and the
P0/P1/P2 titles; `ledger.md` E1–E260.

Tooling present: `python3` 3.11.2, `pip3`, `curl`, `git`. Absent: `java`, `javac`,
`kotlinc`, `gradle`, Android SDK, `file`.

**Provenance gap (finding A-0).** The handoff is written "at `cddf5ed`" on branch
`arena/30be8868-test`; this session is on `arena/19a8d30c-test` at merge commit
`3b58706`. What can be established here:

* The clone is **shallow** (`.git/shallow` holds 2 entries; `git rev-list --count HEAD`
  was 2 before this audit's commit), so `cddf5ed`, `868620b`, `ac9afb5`, `9bc2c06` and
  `3fb3707` are **not local objects** and `git diff cddf5ed..HEAD` cannot be run as-is.
* `3b58706`'s message is *"Merge branch 'arena/30be8868-test' … into
  'arena/7f2363ac-test'"*, so the handoff's branch was merged into the base of this
  branch.
* The handoff file itself is present at exactly the 416 lines `E302` describes, and the
  run-log bundle it cites (`acceptance/run-logs/20261202T114632Z-9bc2c06d903c`) is in
  the tree.
* The tree had **2834** tracked files at `3b58706` against the handoff's **2767**, so it
  is *not* identical to `cddf5ed`; 67 extra tracked files exist whose location cannot be
  determined without history.
* Line counts of all nine product files match the handoff's §8 code map (`TgStats.kt` is
  50 lines against the handoff's 49, within one-line drift), and every R1–R8 claim was
  re-verified against the working tree.

Conclusion: the audited product code behaves as the handoff describes, but object-level
equivalence with `cddf5ed` is unproven. The proof needs an unshallowed fetch (a large
download, since run-log bundles are committed) followed by
`git diff cddf5ed..HEAD -- app/src`.

## 1. What the handoff gets right (re-verified)

| # | Handoff claim | Verified against | Verdict |
|---|---|---|---|
| R1 | `callTimeout(65 s)` on the H2 client | `TgWsTransport.kt:70` | confirmed |
| R1 | upstream has no whole-call bound | `cf_h2.py` `httpx.Timeout(65, connect=8, pool=65)`; `h2_transport.py` applies read per `changed.wait()`, pool for slot waits, write for flow control | confirmed |
| R1 | OkHttp's call timeout is whole-call; `timeoutEarlyExit` is what exempts WebSockets | `RealCall.timeoutExit` returns the cause unchanged once `timeoutEarlyExit` is set; `Exchange.newWebSocketStreams()` calls it | confirmed |
| R2 | no ping on any WS route; one `TgWsTransport` serves direct and CF | `TgWsTransport.kt:48-53`; `TgRelayService.kt:140,150-151` | confirmed |
| R2 | a live WS holds a dispatcher slot for life | `Dispatcher`: WS calls are exempt from `maxRequestsPerHost` but counted in `runningAsyncCalls` | confirmed |
| R3 | DIRECT_WS cooldown (60 s) only on a connect throw | `TgUpstreamTransport.kt:108-119`, `:217` | confirmed |
| R4 | no mid-stream feedback into route selection | `TgRelaySession.kt:263-268,321-326,403-408,462-467` — every pump failure only records a termination | confirmed |
| R5 | scheme preference flips on `tlsClass` failure, defaults to `true`, no success learning | `TgWsTransport.kt:159-175`; `TgDomainBalancer.kt:98-115` | confirmed, but the *coupling* is mis-described (A-5) |
| R5 | upstream gates the H2 rung on `cf_prefers_tls()` | `bridge.py do_fallback` | confirmed |
| R6 | client `Broken pipe` recorded as `LOCAL_ERROR` | `TgRelaySession.kt:285-287`, `:425-427`, `:513` | confirmed |
| R7 | slot admission 8 s vs upstream 65 s | `TgH2MediaTransport.kt:108,402`; `cf_h2.py` `_HttpLane._reserve` `wait_for(REQUEST_TIMEOUT=65)` | confirmed |
| R8 | any well-formed `fakeTlsDomain` is accepted and `linkSecret()` emits `ee` | `TgRelayConfig.kt:16-25,169-171,186-188` | confirmed, but "the parser handles only `dd/ee/ef`" is **wrong for this tree** (A-6) |

Verified parity fact worth recording: our `UPSTREAM_CFPROXY_ENC` (20 entries,
`TgRelayConfig.kt:89-110`) is byte-identical **and in the same order** to upstream
v1.12.0's `.github/cfproxy-domains.txt`. The decoder yields the expected `.co.uk`
names (e.g. `noskomnadzor.co.uk`).

## 2. Findings of this audit

Each finding: what, where, why it matters, confidence, and what would falsify it.
A-1 … A-6 are the ones I would act on; A-7 … A-12 are corrections, re-rankings and
limits. A-0 is the provenance gap, covered in §0.

### A-1  `H2 media slot timeout` is recorded as an **upstream** failure — it is a local capacity event

`TgH2MediaTransport.kt:105-118`: `send()` waits `tryAcquire(8 s)` on the 8-permit
in-flight semaphore and, on failure, increments `h2_slot_timeouts` and throws
`IOException("H2 media slot timeout")`. That exception propagates out of
`upstream.send(packet)` on the **client→upstream** pump of the H2 branch, where
`TgRelaySession.kt:321-326` records `UPSTREAM_ERROR` with `"c2u: …"` and the summary
therefore increments `close_upstream_error`.

No upstream byte was lost and no upstream fault occurred. The slot is occupied by *our
own* eight POSTs that have not been answered — i.e. by replies that are slow, which in
the current build is mostly the 65 s whole-call cap (A-2) holding slots open. So the
project's "is the upstream broken?" telemetry is wrong in exactly the regime the user
cares about (large media on a slow link), and any future mid-stream route feedback
(R4) keyed on `UPSTREAM_ERROR` would demote a route that is merely slow.

*Confidence: high (read the full path).* Falsifier: a log where a slot timeout
coincides with an independently demonstrated route fault — that would make the label
right by accident, not by design.

Fix: a distinct close cause (`LOCAL_CAPACITY`) or at minimum a separate summary field,
never feeding route health. See P3.

### A-2  The 65 s call cap and the inherited 10 s write timeout are one coupled defect; deleting one line is not parity

R1 proposes deleting `callTimeout(65 s)`. Agreed — but the chain is:

1. `callTimeout(65 s)` (`TgWsTransport.kt:70`) kills any POST whose *total* lifetime
   exceeds 65 s. That is what cancelled the 3.80 MB and 5.03 MB transfers in run (v).
2. With the cap gone, the remaining bounds are `readTimeout(65 s)` — correct per-read
   semantics, matching upstream — **and `writeTimeout`, which `h2HttpClient` never
   sets** (`:68-71`) and which is therefore inherited from the OkHttp default of 10 s
   (`OkHttpClient.Builder` defaults; `newBuilder()` copies every field).
3. For H2, `Http2ExchangeCodec.writeRequestHeaders` copies the chain's write timeout
   onto the stream, and `Http2Connection.writeData` waits on **connection-level flow
   control** with no timeout of its own (the connection window is 16 MiB). A 10 s
   per-write bound therefore aborts a healthy upload whenever the peer's window stays
   full for 10 s. Upstream uses 65 s for writes.

So "delete one line" leaves the upload direction stricter than upstream.
*Confidence: high on the inheritance and the default; high on the untimed flow-control
wait (read `Http2Connection.writeData`); medium-high that the 10 s write bound is
reachable in practice on a slow uplink — that part is a hypothesis until measured.*

Fix: delete `callTimeout`, add `writeTimeout(65 s)`, keep `readTimeout(65 s)`. Add the
slow-stream regression test T-2.

### A-3  The idle-cut diagnosis (R2) is not established, and the proposed fix adds a failure mode

Run (v) shows three CF_WS sessions cut at 94.1 / 94.8 / 131.5 s with `EOFException`
and 98 / 103 / 772 B down, against a busy CF_WS session that lived 128 s. That is a
**peer FIN with no close frame** after ~95–130 s of silence. On a Cloudflare edge that
is consistent with (a) an edge idle timeout, (b) a middlebox/NAT idle timeout, (c) an
unrelated connection reset. Nothing in the log separates them.

A 25 s client PING helps (a) and (b) and does nothing for (c). It also adds a failure
mode: with a non-zero `pingInterval` OkHttp fails the socket when the previous PING is
unanswered within one interval (server PINGs are answered regardless —
`RealWebSocket.onReadPing` always enqueues a PONG). And it re-introduces, on a different
route, the behaviour that was deliberately removed in `3fb3707` for kws-specific
reasons — while Telegram's own keepalives already keep DIRECT_WS sessions alive for
minutes without any client ping (runs i–iv).

*Confidence: high that the cause is unproven; medium that ping helps; low that it is
safe to ship unmeasured.* This is an experiment (X-3), not a fix.

### A-4  Corrected worst case for one `connect()`: ~86 s and 16–19 upstream dials — not 158 s / 48

The handoff and `tg-transport-model.py` (E5/E6) both cite 158 s and 48 attempts. Those
numbers predate two fixes that are in the tree:

* the CF_WS branch is capped at **5** domains per `connect()`
  (`TgUpstreamTransport.kt:145` with `MAX_CF_WS_ATTEMPTS = 5` at `:219`; test
  `cfWsFanoutIsCappedAtFiveAttemptsAcrossTwentyDomains` asserts exactly 5 dials);
* the H2 preflight is bounded at **8 s** by a derived client
  (`TgH2MediaTransport.kt:376-380`).

Recomputed from the source for a media DC with everything failing and the client still
connected:

| Rung | Attempts | Worst case |
|---|---|---|
| DIRECT_WS (media: `kws{dc}-1` then `kws{dc}`, hardcoded `wss://`) | 2 | 5.0 s |
| H2_MEDIA (≤3 domains; each preflight 8 s, +8 s if the opposite scheme is tried) | 3–6 HEAD | 24–48 s |
| CF_WS (≤5 domains × ≤2 schemes × 2.5 s) | 10 | 25 s |
| DIRECT_TCP | 1 | 8 s |
| **Total** | **16–19** | **62–86 s** |

Upstream bounds the equivalent search to ~26 s (five escalating connect timeouts
3,3,5,5,10 with a hard break) and keeps a 30 s per-DC "use WS instead" penalty after one
failed H2 setup. We have neither a wall-clock budget nor a per-DC memory that CF is
dead. The re-probe tax in run (v) — 17/44 sessions with `setupMs ≥ 2 s`, max 13 179 ms,
88.1 s cumulative in 3.5 min — is consistent with exactly this: `5 s` (one direct media
probe) + `8 s` (one failed H2 preflight) ≈ the 13.2 s maximum, repeated every 60 s per
DC because DIRECT_WS is the only rung whose memory outlives 30 s.

*Confidence: high on the arithmetic; the attribution of the 13.2 s maximum is a
plausible reconstruction, not a measurement.*

### A-5  The scheme preference couples **CF_WS and H2_MEDIA** — not DIRECT_WS — and it is global, not per-domain

R5 describes the preference as shared across routes. Re-reading the call sites:

* DIRECT_WS never touches it. Non-media direct uses `buildEndpointUrl(..., secure = true)`
  and media direct loops two hosts with a hardcoded `wss://` (`TgWsTransport.kt:141-157`).
* The single bit is read and written by **CF_WS** (`TgWsTransport.kt:159,173`) and by
  **H2_MEDIA** (`TgH2MediaTransport.kt:338,359`) only.

So the real defects are:

1. **Cross-route coupling.** A TLS-class failure on one Cloudflare domain flips the
   scheme used by *every* domain and by the H2 preflight/POST; an H2 preflight failure
   flips the scheme used by every later CF_WS dial. Upstream keeps these separate: its
   CF state is per `(domain, scheme)`, and H2 is gated on a CF-only success tally.
2. **No domain or DC dimension.** One bad domain changes global behaviour.
3. **No success learning.** `onTransportFailure` is a single CAS
   (`TgDomainBalancer.kt:108-111`); a route that worked fifty times is demoted exactly
   like one that failed fifty times.
4. **A connect timeout is always `tlsClass = true`** (`TgWsTransport.kt:249-252`). On a
   network where everything times out, the flag flips to cleartext and the next dial is
   a plain `ws://`/`http://` to Cloudflare — a different, more observable flow — with no
   evidence that TLS was the problem.

*Confidence: high on the mechanics; the harm is a hypothesis until measured.*
Note (A-12): our missing H2 gate is what let run (v) move 19.94 MB over H2. Restoring
upstream's gate is a *risk*, not an obvious improvement.

### A-6  Fake-TLS: upstream v1.12.0 **has** it, our tree advertises it without implementing it

Q44 and R8 call `fakeTlsDomain` a dormant option because "upstream has none". Upstream
v1.12.0 has a complete implementation (`proxy/fake_tls.py`, 504 lines) wired into the
listener (`tg_ws_proxy.py:118-208`):

* first byte `0x16` + configured masking domain → read the ClientHello, `verify_client_hello`
  (record `0x16`, handshake `0x01`, `HMAC-SHA256(secret, hello with client_random
  zeroed)[:28] == client_random[:28]`, bytes 28–31 XOR expected = LE timestamp ±120 s);
* on success `build_server_hello` (ServerHello + CCS + one 64–160 B ApplicationData
  record, 8–24 ms delay) and the session continues inside `FakeTlsStream`;
* on verify failure **or a replayed hello** (241 s / 65 536-entry cache) the connection
  is transparently proxied to the masking site; a non-TLS first byte gets a `301` there;
* `probe_appdata_len` profiles the masking site's record sizes (5 s budget).

Our tree: `validate()` accepts any well-formed `fakeTlsDomain`
(`TgRelayConfig.kt:169-171`), `encode`/`decode` round-trip it (`:194-243`),
`linkSecret()` emits `ee<secret><domainHex>` (`:16-25`), `TgLogCensor.kt:45` is written
to redact `ee` secrets — and **the relay never looks at the first byte**. Two existing
tests assert the `ee` behaviour as correct (`TgConfigAndLinkTest.buildsEeProxyUriWhenFakeTlsDomainIsProvided`,
`roundTripsVersionedJsonAndRejectsSchemaOrHostTampering`).

Correction to R8: there is **no inbound link parser** anywhere in `app/src`. `dd`/`ee`/`ef`
never get parsed; the prefixes exist only on the outbound side. So the defect is not
"the parser accepts `ee`" but "the product advertises a capability it does not have".

This is a product decision with two honest options: (a) reject `fakeTlsDomain` and stop
emitting `ee` (cheap; must rewrite the two tests above), or (b) implement fake-TLS
(large, security-sensitive, and itself a detection surface). It is not a parity gap to
close silently. *Confidence: high (read both sides).*

### A-7  The replay engine is the one place where the port is strictly less capable — and it matches the reported symptom

Upstream's H2 channel re-POSTs retained packets when a request has been silent for ≥3 s:
≤16 packets / 64 KiB keyed by the first 8 bytes, ≤3 attempts, ≤2 concurrent, 2 s
spacing, 30 s max age; `_make_upload_room` cancels the oldest sent-but-not-receiving
request. `TgH2MediaTransport` has no equivalent (deferred as P2.10). The handoff files
this under "latent divergences"; I rank it higher, because it is upstream's mechanism
for surviving exactly the failure the user reports — a request that goes silent on a
lossy middlebox — and because A-2 currently prevents even attempting it.

Counter-weight: replay is also a detection surface (duplicate MTProto packets to a
Cloudflare worker), and Q39's in-session-recovery premise was withdrawn. Measure first
(X-7), port second.

### A-8  CF_WS cools a domain on **any** failure; upstream cools only on timeouts

`TgUpstreamTransport.kt:158` calls `cfBalancer.markFailure(cfDomain)` for every failed
attempt, and a failure includes an answered 403/404/5xx or a DNS failure
(`TgWsTransport.kt:232-237` classifies those as `tlsClass = false`, so the opposite
scheme is not tried and the exception propagates). Upstream's `cf_websocket.py` cools a
`(domain, scheme)` pair only on timeout. So a single challenge response removes a
healthy domain from our pool for 30 s. This is the opposite asymmetry to the one the
2026-12-01 idea list assumed (model E1 already showed it).

### A-9  The cancellation predicate cannot observe a client hangup

`TgRelaySession.kt:214` passes
`isCancelled = { clientSocket.isClosed || clientSocket.isInputShutdown }` into the chain,
which checks it before every rung and before every H2/CF attempt
(`TgUpstreamTransport.kt:103,125,147,164`). But `Socket.isClosed()` and
`Socket.isInputShutdown()` are **local** state: `isInputShutdown()` becomes true only
after a local `shutdownInput()`, and `isClosed()` only after a local `close()`. A remote
FIN — Telegram giving up — sets neither. Nobody reads from `clientSocket` during
`connect()` (`soTimeout` is set to 0 at `:207` and the read loop starts afterwards), so
the predicate is effectively `false` for the whole search.

Net effect: the 2026-12-01 review's P0.3 ("no cancellation when the client leaves") was
*wired* but not *fixed*. The model file's E6 conclusion is therefore substantively right
even though its stated reason ("nothing observes clientSocket") is wrong.

Fix sketch: a watcher that reads from `clientIn` with a short `soTimeout` during the
search, pushes any bytes it reads into a bounded handoff queue that the c2u pump drains
first, and treats `read() == -1` as cancellation. Hazards: the watcher and the pump must
never read the socket concurrently; the queue must be bounded; a partial MTProto packet
must survive the handoff. *Confidence: high on the semantics; the fix is a design, not a
patch.*

### A-10  `tg-transport-model.py` is stale in three specific ways — do not cite E5/E6

| Model text | Current code |
|---|---|
| CF_WS walks the entire pool: `tries = max(1, snapshot_available_count())`; "40 WebSocket handshakes" | capped at 5 domains (`TgUpstreamTransport.kt:145`) |
| "a HEAD /api preflight … blocks the session thread FOREVER. There is no callTimeout" | preflight uses a derived client with `callTimeout(8 s)` + `readTimeout(8 s)` (`TgH2MediaTransport.kt:376-380`) |
| "Nothing observes clientSocket during the search" | `isCancelled()` is checked before every rung/attempt — but see A-9 for why it cannot fire |

The model's `TgTransportChain` port is parameterised and its E1–E4, E7 experiments remain
usable; only the hard-coded budget text in E5/E6 is wrong. I did **not** modify the file,
so the review that cites it stays internally consistent; the corrected numbers are in
A-4 above.

### A-11  Test-suite observations that matter for the rollout

* `TgH2ValidationTest.hungPostCompletesWithinCallTimeout` builds its **own** 400 ms
  client, so it survives removing the production `callTimeout(65 s)` and therefore
  protects nothing about the production value.
* No test covers: the production H2 client's timeout triple, WS write/ping behaviour,
  scheme-preference coupling or success learning, DIRECT_WS cooldown after a mid-stream
  death, a connect wall-clock budget, or the cancellation predicate.
* `TgConfigAndLinkTest` currently *requires* the `ee` behaviour (see A-6).
* Constraint for future tuning (model E4, still valid): a live WebSocket counts against
  `maxRequests = 128` for its whole life, so 128 long-lived sessions would starve every
  H2 POST. Current headroom is fine; it bounds any "raise the caps" change.

### A-12  Evidence limits that no recommendation may paper over

* No device, no JVM, no carrier here. Nothing in this document was executed against a
  network.
* The five device runs are on two networks (office Wi-Fi ×4, guest Wi-Fi ×1). **There is
  no cellular run at all**, and `e2e/parallel-contours.md` is still "PLANNED / NOT RUN".
  The user's goal says "on any network"; the evidence base does not yet contain the
  network type that matters most for a mobile app.
* Run (v)'s 19.94 MB over H2 happened *because* of a divergence from upstream (A-5).
  Restoring upstream's gate could remove the only large-media success in the evidence
  base. That must be an explicit, measured decision.

## 3. Verdict on the handoff's recommendations

| Handoff item | Verdict after audit | Why |
|---|---|---|
| R1 drop `callTimeout(65 s)` | **Agree, and extend** | also set `writeTimeout(65 s)` (A-2); reclassify the slot timeout (A-1) |
| R2 CF-only `pingInterval(25 s)` | **Do not ship as specified** | cause unproven; adds a failure mode; reverses a deliberate removal (A-3). Experiment X-3 |
| R3 DIRECT_WS re-probe tax | **Agree, with corrected numbers** | 62–86 s worst case, 16–19 dials, not 158 s / 48 (A-4); the tax is the sum of every rung's first-failure cost, with DIRECT_WS dominant because it is the only rung with a 60 s memory |
| R4 mid-stream feedback | **Agree in principle** | must not key on the misclassified slot timeout (A-1); correlation guard mandatory |
| R5 scheme-preference alignment | **Partly disagree** | the coupling is CF_WS ↔ H2, not "all routes" (A-5); split first, measure the rest |
| R6 `CLIENT_GONE` cause | **Agree** | reporting only |
| R7 latent divergences | **Re-rank** | replay (A-7) outranks the 8 s slot wait; byte caps still unaudited |
| R8 fake-TLS "dormant dead end" | **Disagree** | upstream has it; we advertise `ee` without implementing it, and there is no inbound parser to fix (A-6) |

## 4. Recommendations by ROI

Cost = engineering effort in this repo. Confidence = my belief that the change is an
improvement *before* measurement. "Gate" = what must pass before it is called done.

| # | Change | Files | Cost | Benefit | Confidence | Gate |
|---|---|---|---|---|---|---|
| 1 | H2 client: delete `callTimeout(65 s)`, add `writeTimeout(65 s)`, keep `readTimeout(65 s)` | `TgWsTransport.kt:68-71` | 2 lines | unblocks >5 MB media below ~640 kbit/s; removes the measured 65 s deaths; restores upstream write semantics | High | T-1, T-2, T-2b → X-1 |
| 2 | Stop advertising fake-TLS: reject `fakeTlsDomain`, never emit `ee` | `TgRelayConfig.kt`, `TgLogCensor.kt` (no change needed), 2 tests | ~20 lines + 2 test rewrites | removes a false capability and a broken-link class | High | product decision + T-3 |
| 3 | Classify `H2 media slot timeout` as local capacity, not upstream error | `TgH2MediaTransport.kt`, `TgRelaySession.kt`, `TgStats.kt` | ~15 lines | correct telemetry; protects R4 from a wrong signal | High | T-4 → X-2 |
| 4 | Split the scheme bit: one preference for CF_WS, one for H2_MEDIA | `TgDomainBalancer.kt`, `TgWsTransport.kt`, `TgH2MediaTransport.kt`, `TgRelayService.kt` | ~40 lines | stops one route's TLS failure from changing the other route's scheme | Medium-high | T-5 → X-4 |
| 5 | Connect budget: wall-clock cap (~30 s) for one `connect()`, plus a per-DC "CF is dead" memory | `TgUpstreamTransport.kt` | ~40 lines | bounds 62–86 s to ~30 s; stops re-paying a dead search | High | T-6 |
| 6 | Make cancellation real: watcher + handoff queue so a client FIN stops the search | `TgRelaySession.kt` | ~60 lines | stops 16–19 dials for a client that already left | Medium | T-9 → X-9 |
| 7 | DIRECT_WS cooldown after a mid-stream death, with a ≥1 s correlation guard and a minimum-session-age floor | `TgUpstreamTransport.kt`, `TgRelaySession.kt` | ~50 lines | removes the repeated 5 s probe where direct "connects then dies" | Medium | T-8 → X-5 |
| 8 | `CLIENT_GONE` close cause for client-side hangups | `TgRelaySession.kt`, `TgStats.kt` | ~10 lines | clean triage signal | High | T-7 |
| 9 | CF_WS: cool a domain only on timeout-class failures | `TgUpstreamTransport.kt` / `TgDomainBalancer.kt` | ~15 lines | keeps good domains through 4xx/5xx blips | Medium | X-6 |
| 10 | CF-only keepalive — **experiment**, not a default | `TgWsTransport.kt`, `TgRelayService.kt` | ~25 lines | may fix the 95–130 s idle cuts | Low-medium | X-3 |
| 11 | Replay engine (port of upstream `_recover`) | `TgH2MediaTransport.kt` | ~200 lines | upstream's mechanism for silent-request stalls | Low-medium | X-7 |
| 12 | Gate the H2 rung on a CF success tally (upstream parity) | `TgUpstreamTransport.kt` | ~30 lines | parity; **may reduce** media success (A-12) | Low | X-8 |
| 13 | Remote CF-domain list refresh | new | ~80 lines | fresh domains (ours already equals upstream's list today) | Low | product decision |

Landing order: 1, 3, 8 together (behaviour-preserving or behaviour-correcting), then 2
once the product decision is made, then 4, 5, 6, 7 one at a time with field evidence.
Items 10–12 are experiments with a real chance of being worse than the status quo.

## 5. How to implement and test this properly

### 5.1 Rules

1. One behavioural change per commit; each names the finding (A-n) and the prediction it
   is meant to satisfy.
2. A change is not done when it compiles. It is done when (a) a JVM test is RED on the
   parent and GREEN on the change, and (b) the field prediction in §5.4 holds on at least
   one network, with counter-evidence recorded.
3. Never tune a constant and a policy in the same commit.
4. Every field run records the full row set from `e2e/parallel-contours.md` §"Setup to
   record per run" plus the TG session summary lines; the file's privacy rules apply
   (no secret, no `tg://` query values, no payload capture).

### 5.2 JVM tests to add first (host JDK; no device)

| ID | Test | Where | RED on parent because |
|---|---|---|---|
| T-1 | `h2ClientHasNoWholeCallTimeout` — `resources.h2HttpClient.callTimeoutMillis == 0` | new `TgH2ClientConfigTest` | `callTimeout(65 s)` present |
| T-2 | `slowStreamSurvivesPastFormerCallCap` — loopback server sends 200 headers, then trickles a 5 MiB body over 90 s; assert the reply arrives intact | `TgH2ValidationTest` | whole-call cap cancels at 65 s |
| T-2b | `h2ClientWriteTimeoutIs65s` — `writeTimeoutMillis == 65_000` | same | inherited 10 s |
| T-3 | `fakeTlsIsRejectedAndNeverAdvertised` — `validate(fakeTlsDomain = …)` is `Rejected`; `linkSecret()` never starts with `ee`; `decode` of a persisted config with `fakeTlsDomain` is `Rejected` | rewrite 2 cases in `TgConfigAndLinkTest` | current acceptance + `ee` emission |
| T-4 | `slotTimeoutIsLocalCapacityNotUpstreamError` — saturate the 8 slots with hung POSTs; assert the new cause and `close_upstream_error == 0` | `TgSessionOutcomeTest` | current `UPSTREAM_ERROR` |
| T-5 | `schemePreferenceIsPerRoute` — a TLS-class CF_WS failure leaves the H2 preference unchanged, and vice versa | `TgRouteHealthIsolationTest` | single shared boolean |
| T-6 | `connectBudgetStopsSearch` — 20 domains, every dial hangs; assert elapsed < cap and dials ≤ budget | `TgDialBudgetTest` | full 62–86 s search |
| T-7 | `clientBrokenPipeIsClientGone` — write to a closed client socket; assert `CLIENT_GONE` | `TgSessionOutcomeTest` | `LOCAL_ERROR` |
| T-8 | `directWsCooldownAfterMidStreamDeath` — a direct WS that connects then dies twice within the guard window cools the route for 60 s | `TgTransportFallbackTest` | cooldown only on connect throw |
| T-9 | `clientFinStopsTheSearch` — close the client socket during `connect()`; assert the chain stops within one attempt | `TgDialBudgetTest` | predicate cannot see a remote FIN |

Mutation discipline (the repo's own rule): for each test, revert the production line,
show RED, restore, show GREEN, and record both run IDs in `ledger.md`.

### 5.3 Field protocol

Per network (office Wi-Fi, guest Wi-Fi, **cellular** — the missing one), per build:

* 10 minutes: 5 text messages, then one download ≥ 8 MB and one upload ≥ 8 MB, then 5
  more texts.
* Repeat the download with the uplink throttled to ~512 kbit/s if the device allows —
  the regime where the 65 s cap killed the 3.80 MB / 5.03 MB transfers.
* Record per session: `via=`, `setupMs`, `dur`, `bytes_up/down`, close cause, and the
  route counters.

Minimum evidence to accept a change: one cellular run and one Wi-Fi run on a network
where the parent build fails, with the same file sizes.

### 5.4 Falsifiable predictions

| ID | Change | If the change is right | If it is wrong |
|---|---|---|---|
| X-1 | #1 timeouts | no session ends with `H2 media stream failed: timeout` at `dur ≈ 65 000 ms`; a ≥8 MB download completes at 512 kbit/s | 65 s deaths persist → the cap was not the cause |
| X-2 | #3 classification | slot timeouts carry the local cause; `close_upstream_error` stays 0 during slow-media runs | slot timeouts keep inflating upstream-error counts |
| X-3 | #10 keepalive | CF_WS idle sessions live > 300 s with ping vs ~95–130 s without, same network, ≥5 sessions each | no difference, or ping sessions die sooner |
| X-4 | #4 split | a CF_WS TLS failure no longer changes the H2 scheme and vice versa; H2 and CF success rates unchanged or better | either success rate drops |
| X-5 | #7 cooldown | where DIRECT_WS connects-then-dies, `setupMs` p90 falls ≥50 % and no healthy direct route is demoted | setup time unchanged, or healthy routes demoted |
| X-6 | #9 CF cooldown | domains survive 4xx/5xx blips; fewer "no CF route" windows | more repeated failures on the same domain |
| X-7 | #11 replay | silent-request stalls (≥3 s without headers) recover without a session restart in ≥50 % of cases | no recovery, or duplicate-packet side effects |
| X-8 | #12 H2 gate | media success via H2 unchanged or better | the run (v) pattern (19.94 MB over H2) disappears |
| X-9 | #6 liveness | after a client FIN, ≤1 further upstream dial per session | dials continue as today |

### 5.5 Owed before any DoD claim

1. `git fetch --unshallow` (or a fetch of `arena/30be8868-test`), then
   `git diff cddf5ed..HEAD -- app/src` (A-0) — prove the audited tree.
2. The RED-mutation check against `868620b` already owed by the increment.
3. Cellular rows in `e2e/parallel-contours.md` — currently "PLANNED / NOT RUN".
4. A `ledger.md` entry per change, with run IDs.

## 6. Claims to stop repeating

| Claim | Status | Where it came from |
|---|---|---|
| "Upstream `tg-ws-proxy` has no fake-TLS" | **false** — `proxy/fake_tls.py`, wired at `tg_ws_proxy.py:118-208` | Q44, R8 |
| "The parser handles only `dd/ee/ef`" | **wrong for this tree** — there is no inbound link parser; the prefixes are emitted, never parsed | R8 |
| "Removing `callTimeout` restores parity" | **incomplete** — the inherited 10 s write timeout is still stricter than upstream's 65 s | R1 |
| "The idle CF_WS cuts are caused by a missing keepalive" | **not established** — three candidate causes, none separable from the log | R2 |
| "One `connect()` can take 158 s / 48 dials" | **stale** — 62–86 s / 16–19 dials after the 5-domain cap and the 8 s preflight bound | model E5/E6, handoff |
| "Nothing observes the client socket during the search" | **wrong reason, right conclusion** — `isCancelled` is checked between rungs but cannot see a remote FIN | model E6 |
| "A `H2 media slot timeout` is an upstream failure" | **wrong** — it is our own 8-permit admission policy | implicit in the log taxonomy |
| "Cancellation when the client leaves is fixed (P0.3)" | **not fixed** — the predicate only sees local closure | 2026-12-01 review |
| "The scheme preference is shared by all WS routes" | **imprecise** — DIRECT_WS is isolated; CF_WS and H2_MEDIA share it | R5 |
