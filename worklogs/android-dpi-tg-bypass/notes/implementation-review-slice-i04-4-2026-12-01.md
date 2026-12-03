# Implementation review — SLICE-I04-4 (TG transport hardening)

- **Reviewed tree:** branch `arena/7f2363ac-test`, commits `569d117`…`868620b` (10 implementation commits plus 6 test-log commits), built directly on the reviewer's plan commit `1011a2b`.
- **Reviewed against:** `increments/increment-04-tg-contour.md` (CT-I04-4.1…4.5, STEP-I04-4.1…4.6), `invariants-and-contracts.md` (INV1/INV3/INV6/INV7), `ledger.md` (`E293`), `roadmap.md` deferred table, `notes/adversary-review-tg-transport-ideas-2026-12-01.md` (P0.1…P2.12), upstream `Flowseal/tg-ws-proxy` v1.12.0 (`proxy/cf_h2.py`, `proxy/utils.py`, `proxy/pool.py`, `proxy/default_config.py`, and since §I.11 also `proxy/bridge.py`, `proxy/tg_ws_proxy.py`, `proxy/cf_websocket.py`, `proxy/raw_websocket.py` together with upstream's own pinned dependencies `httpx 0.28.1` and `httpcore 1.0.9`, whose sources were read to verify timeout semantics rather than assumed) and OkHttp `parent-4.12.0`.
- **Date:** 2026-12-01. **Reviewer role:** senior engineer accountable for this code in production.
- **Verification limitation (read first):** this sandbox has **no JVM, no Kotlin compiler and no PowerShell**, so every source edit below was checked statically only. **Update (2026-12-02, §I.7):** the user's Windows host ran `:app:assembleDebug` at this branch's tip `4cb06c8fb382` and `compileDebugKotlin` **executed and succeeded** (one pre-existing deprecation warning at `TgRelayService.kt:55`), so all `app/src/main` edits in §F and §G are now **compiled**. `testDebugUnitTest` and `lintDebug` did *not* run, so the behaviour of those changes and all five acceptance test files remain **UNVERIFIED**. **Second update (§I.8):** the full trio was then run on the host at `8a4ed4d` and **failed**: `:app:compileDebugUnitTestKotlin` reported five `Unresolved reference 'isDnsResolutionFailure'` errors — a missing import in a test this review added. Fixed (one import), together with a second defect found while fixing it: the deterministic classifier assertions sat after an `assumeTrue`, so a wildcard-DNS host would silently skip them. Test count is now 33. **Third update (§I.9): the trio was re-run at `9bc2c06` and PASSED** — 111 tests, 0 failures, 0 errors, **0 skipped**, 33/33 in the five SLICE-I04-4 files, lint 35 warnings / 0 errors, host suite at its recorded baseline. STEP-I04-4.6 DoD (1) is discharged; DoD (2)–(5) (device runs) remain open, and the mutation check against `868620b` is still owed. **Update (2026-12-02, §I.11):** unchanged, with one addition — the upstream sources had been deleted from this sandbox's `/tmp`, so every parity claim in §I.11 was re-checked against a fresh download of the upstream tag and of upstream's pinned `httpx`/`httpcore`; one earlier claim of this review (Q39's "upstream keeps the channel alive") failed that check and is **withdrawn in the document**, not silently removed.

## Verdict

| Area | Verdict |
|------|---------|
| Contract coverage CT-I04-4.1 / .2 / .4 / .5 | **Substantially met**; verified in source line by line (§A) |
| Contract coverage CT-I04-4.3 | **Partially met**; items (a)-(c) correct, item (d) implemented as an ineffective probe — root cause was the contract text itself (§B D1, §C) |
| Honesty of committed evidence | **Good**: run manifests carry `source_commit`, `source_tree_clean`, `tracked_diff_sha256`; a genuinely RED run was committed rather than hidden (§E) |
| Test sensitivity | **Mixed**: 24 of 27 tests are mutation-sensitive; one fixture edit blinded the suite to a real product race (§D) |
| Diff minimalism / dependency order | **Good**: steps landed in plan order 4.1→4.5, each with its own green run-log; source delta 13 files `+2086/−147` |
| Device evidence (STEP-I04-4.6) | **Not started**: EVIDENCE-GAP open; `RM-android-bypass-I04` must not be marked COMPLETE. A user-supplied office Wi-Fi log (2026-12-02) is analysed in §I — it is diagnostic evidence, not a DoD artifact |
| Parallel-branch commit `fb5a5df` (ping removal) | **Accepted on parity grounds, causal claim rejected as unproven**; cherry-picked as `3fb3707`, comment corrected, diagnostics added (§I.3-§I.4) |
| Defects found | 9 (2×P0, 4×P1, 3×P2) + 1 unverified observation (D10) + 2 self-reported plan defects; all fixed, recorded or escalated (§B, §C, §H) |

## A. What holds up (verified in source)

These were checked against the contract text, not assumed from commit messages.

1. **`TgTransportResources` (`TgWsTransport.kt:32-71`) matches CT-I04-4.2 exactly.** Base client: `followRedirects(false)` + `followSslRedirects(false)`, dispatcher 64/128 with a KDoc that correctly explains the WebSocket slot cost, `readTimeout(0)` plus `pingInterval(25s)`. Derived client: `connectTimeout(8s)`, `callTimeout(65s)`, `readTimeout(65s)`, `pingInterval(0)`, and — critically — the base client does **not** get a `callTimeout`, which would kill live WebSocket sessions. `close()` cancels the dispatcher, calls `evictAll()` and shuts the executor. Cross-checked against OkHttp `Dispatcher.kt:46/65` and `OkHttpClient.kt:502-513` (`Builder(other)` shares Dispatcher/Pool/Dns).
2. **Validation ladder order in `TgH2MediaTransport.handlePostResponse` is correct and every rung is counted**: native `{403,404,429,444}` → 3xx → non-2xx cooldown → `h2_downgraded_replies` → `h2_html_rejected` → `h2_oversize_rejected` → streaming 4 MiB re-check → `h2_misaligned_rejected` → `h2_mtproto_transport_error` → `h2_reply_queue_overflows`. Constants match upstream `cf_h2.py:26-42` (`MAX_PACKET_BYTES` 4 MiB, `MAX_IN_FLIGHT_PER_CHANNEL` 8, `MAX_QUEUE_REPLIES` 64, slot/preflight timeouts 8000 ms).
3. **`TgSchemePreference` (`TgDomainBalancer.kt:98-117`) is single, generation-scoped and flips only on `tlsClass == true`**, with an early return otherwise — CT-I04-4.3c met, and the per-domain scheme-learning cost the plan rejected is not reintroduced.
4. **Route health is genuinely split**: `TgRouteHealthStore` (`TgDomainBalancer.kt:70-92`) is keyed `"abs(dc):domain".trim().lowercase()` with injectable `clockMs`; `h2Health` and `cfWsHealth` are separate instances and `markSuccess` clears only the owning store — CT-I04-4.3a/b met, CT-I04-2.2 selector semantics not weakened.
5. **`TgStats` (49 lines) is INV3-clean**: keys are metric identifiers and enum names only (`sessions_total`, `close_<cause>`, `via_<kind>`, `via_<kind>_<cause>`, `bytes_up/down`); no domain or URL can enter a key.
6. **Byte counters are real**: accumulated at `TgRelaySession.kt:261/300` (H2 branch) and `:401/441` (stream branch) and read at all three summary-emission sites, after the 2 s drain — so `drainTimeoutPreservesAccumulatedDownstreamBytesInsteadOfZero` is a meaningful test, not a tautology (CT-I04-4.1c / P1.2 met).
7. **One log line per session** (`TgRelayService.kt:195`, `Log.w` on error else `Log.i`) and every censor call site uses `effectiveDomains = config.effectiveCfDomains()` (`:102`), so built-in default CF domains are redacted even when the user list is empty (CT-I04-4.1d / P1.5 met).
8. **`TgNetworkGenerationTracker`** is `@Synchronized`, ignores `TRANSPORT_VPN` and unvalidated events, records a baseline handle without resetting, ignores same-handle jitter, debounces 1500 ms, and uses `NO_HANDLE = -1L` — CT-I04-4.5a met on all six plan points.
9. **`registerNetworkResetCallback` (`TgRelayService.kt:282-318`)** unregisters any previous callback first, resets exactly the three caches named in CT-I04-4.5b plus `network_generation_resets`, handles `Ignore`/`Debounce` explicitly rather than falling through, and wraps registration in `try/catch (Throwable)`. **`onDestroy` does call `unregisterNetworkResetCallback()`** (`:268`) — an earlier suspicion in this review was wrong and is withdrawn (§B D6).
10. **`TgDirectTcpTransport.resolveTcpHost`** precedence (`overrides[abs]` → `hosts[abs]` → `overrides[norm]` → `hosts[norm]`) and the DC map (dc1 `149.154.175.50`, dc2/dc4 `149.154.167.220`, dc5 `149.154.171.5`, `203 → 91.105.192.100`, `±203 → 2`) match upstream `default_config.py:17` and `utils.py:64-69`; `directWsMediaHosts(absDc) = [kws{dc}-1, kws{dc}]` and the locked `buildEndpointUrl` signature are respected (CT-I04-4.4 met).
11. **Dial budgets, cooldowns and backoff** in `TgTransportChain` satisfy P0.3/0.4/0.6/0.8: ≤2 direct-WS media, ≤3 H2, ≤5 CF_WS, ≤1 TCP; TCP backoff 1→2→4 s capped at 30 s with dedup; `tryAttempt` censors every error string; `isCancelled` is an optional trailing parameter (CT-I04-4.4a).
12. **Their doc commits did not weaken the plan.** `git diff 1011a2b 868620b` over `increments/`, `roadmap.md`, `ledger.md`, `notes/` shows only: five STEP checkboxes ticked `[ ]`→`[x]` (4.6 left unticked), and one new deferred roadmap row ("Typed external data config", I06). No contract text, DoD item or invariant was edited to match the implementation.

## B. Defects found

Severity: **P0** = user-visible failure or false capability claim; **P1** = wrong behaviour in a plausible production path; **P2** = divergence, dead code or hygiene.

### D1 (P1, was reported as P0 — downgraded after attribution) — In-session `H2_MEDIA → CF_WS` fallthrough was an ineffective probe

- **Where (as reviewed, `868620b`):** `TgRelaySession.kt:313-325` plus `TgUpstreamTransport.connectCfWsFallthrough` (`:86-111`).
- **What it did:** on `closedBy == UPSTREAM_ERROR` the session epilogue incremented `h2_cfws_fallthrough_attempts`, dialled CF_WS through the real connector, incremented `h2_cfws_fallthrough_connected` on success, then immediately `close()`d the connection. This ran **after** `tearDownBoth()` and after the `u2cFuture` drain, i.e. after the Telegram socket was already gone. No byte was ever relayed over the replacement transport, `transportKind` stayed `H2_MEDIA`, and the session died with `UPSTREAM_ERROR` exactly as it would have without the probe.
- **Why it matters:** (1) the counter pair `h2_cfws_fallthrough_attempts`/`_connected` advertised a recovery capability that did not exist — an observability lie of the kind CT-I04-4.1 exists to remove; (2) each failed media session burned a real TLS+WS handshake against a CF edge for nothing; (3) the probe called `cfBalancer.markSuccess`/`markFailure`, so a throwaway dial could rewrite CF_WS route health — the `P0.8` pollution class this slice was written to prevent.
- **Attribution (important for fairness):** the contract demanded this. CT-I04-4.3(d) at `1011a2b` read "attempts `CF_WS` once for the same `dcIdx` *before failing the session*", and STEP-I04-4.3 DoD item (5) required only "exactly one CF_WS attempt … before the session fails" with the mutation kill "remove the fallthrough ⇒ (5) fails". The implementer satisfied that letter precisely and wrote a test matching it. **The defect is in the reviewer's contract, not in the implementation.** See §C.
- **Fix applied:** probe removed; `connectCfWsFallthrough` deleted as dead code (28 lines, `TgUpstreamTransport.kt`); the epilogue now records `h2_media_failed_recovery_deferred_to_next_session` and relies on per-session recovery, which is real: the failing `(dc, domain)` is cooled in `h2Health` by the transport's own `onRouteFailure` (`TgH2MediaTransport.kt:136`, `:164`, `:242`, `:259`, `:273`, `:288`), so Telegram's reconnect reaches CF_WS through the normal `connect()` ladder. Current site: `TgRelaySession.kt:344-356`.
- **Test:** `TgRouteHealthIsolationTest.establishedH2ChannelFailureMidTransferReportsErrorWithoutThrowawayCfWsProbe` (renamed from `…AttemptsCfWsFallthroughOnce`) asserts `closedBy = UPSTREAM_ERROR`, non-null `error`, **zero** CF_WS dials and the new counter. Mutation kill: re-add a probe ⇒ the zero-dial assertion fails; drop `onRouteFailure` from the mid-transfer paths ⇒ `TgH2ValidationTest.protocolViolationsCoolRouteWhileNativeMtprotoErrorDoesNot` fails.
- **Escalated:** real in-session recovery (upstream `_fail` parity) needs the `REPLAY_*` engine deferred as `P2.10` → **`Q39`**.

### D2 (P0) — Protocol-violation replies did not cool the route

- **Where:** `TgH2MediaTransport.handlePostResponse`, oversize (`Content-Length > 4 MiB`) and misaligned (`size % 4 != 0`) branches.
- **What it did:** counted `h2_oversize_rejected` / `h2_misaligned_rejected`, set `streamError`, closed the channel — but never invoked `onRouteFailure`, and never dropped `verifiedApiUrls`.
- **Why it matters:** upstream cools the domain for exactly these cases: `cf_h2.py:747-748` and `:767-768` raise `BufferError`/`ValueError`, and `:799-801` maps them to `failed_until = now + DOMAIN_COOLDOWN`. Without the cooldown the next session retries the same edge that just proved it is not speaking MTProto — an infinite stall loop on a hijacked or misbehaving domain, which is the failure mode this whole slice exists to break.
- **Fix applied:** `verifiedApiUrls.remove(cacheKey)` + `onRouteFailure?.invoke(dcIdx, normalizedDomain)` in both branches (`TgH2MediaTransport.kt:273`, `:288`). The native 4-byte MTProto error path deliberately does **not** cool (`:298-301`), matching `cf_h2.py:794-796` where `_MTProtoTransportError` is re-raised without a cooldown, and `{403,404,429,444}` remain non-cooling as CT-I04-4.2 requires.
- **Test:** `TgH2ValidationTest.protocolViolationsCoolRouteWhileNativeMtprotoErrorDoesNot` counts `onRouteFailure` across four cases: oversize ⇒ 1, misaligned ⇒ 2, native `-404` ⇒ still 2, truncated body ⇒ 3.

### D3 (P0) — `recordTermination` race discarded the real error; the suite was then made blind to it

- **Where (as reviewed):** `TgRelaySession.kt:213-218`:

  ```kotlin
  fun recordTermination(cause: TgSessionCloseCause, err: String? = null) {
      if (closeCause.compareAndSet(null, cause) && err != null) {
          sessionError.compareAndSet(null, err)
      }
  }
  ```

- **What it did:** cause and error were coupled into one compare-and-set, and the first writer won outright. When the upstream→client pump recorded a clean `UPSTREAM_EOF` first, the client→upstream pump's later `UPSTREAM_ERROR` **with its message** was dropped on both fields: the summary reported `closedBy = UPSTREAM_EOF, error = null`.
- **Why it matters:** that is verbatim the P1.1/P1.6 symptom SLICE-I04-4 was created to remove ("`close=CLIENT_EOF, error=null, down=0B`" in `ledger.md`). On a real device a stream that ends cleanly on one side while the other side fails is the common case, not an exotic one.
- **This was not hypothetical — their own CI proved it.** Run-log `acceptance/run-logs/20261202T083615Z-d6ff18b340bc/run-manifest.json` records `result = FAIL_OR_INTERRUPTED`, `test_exit_code = 1`, `source_commit = d6ff18b340bc`, and its `TEST-…TgRouteHealthIsolationTest.xml` contains `java.lang.AssertionError: expected:<UPSTREAM_ERROR> but was:<UPSTREAM_EOF>`. The very next commit, `59d8783` — *"block fake H2 receive() until close() in TgRouteHealthIsolationTest to avoid premature UPSTREAM_EOF race"* — changed only the test fixture (`receive(): ByteArray? = null` became `closeLatch.await(5, SECONDS); return null`, `close()` counts the latch down; 8 insertions, 2 deletions, one file). The producer race was left in place and the only test that could observe it was silenced. That is papering over a flaky test instead of fixing the root cause, which this project explicitly forbids.
- **Fix applied:** recording moved into a small, directly testable seam `TgSessionTermination` (`TgRelaySession.kt:115-132`) with `TgSessionCloseCause.isEofClass()` (`:92`). Cause and error are stored independently; the first error text wins; a later error-class cause replaces an already-recorded EOF-class cause, while an EOF-class cause can never downgrade an error-class one. Both summary sites now read `termination.cause()` / `termination.error()` (`:344`/`:357` and `:486`/`:487`).
- **Test:** `TgSessionOutcomeTest.terminationKeepsErrorWhenPumpsRaceAndNeverDowngradesAnErrorCause` — four deterministic cases (EOF-then-error, error-then-EOF, error-then-error, nothing recorded). Reverting to the coupled CAS fails the first case immediately; no latches or sleeps are involved, so the race is covered without depending on thread timing. The fixture latch in `TgRouteHealthIsolationTest` is left in place: it is a legitimate model of a channel that stays open until torn down, it just is no longer load-bearing for correctness.

### D4 (P1) — Every preflight `IOException` was classified as TLS-class

- **Where (as reviewed):** `TgH2MediaTransport.preflightReply` catch block returned `TgApiReply.TransportFailure(cause = ioe, tlsClass = true)` unconditionally.
- **Why it matters:** `tlsClass` is the only input that flips the single generation-scoped scheme preference (CT-I04-4.3c). A DNS failure — `UnknownHostException`, the dominant transient during a Wi-Fi↔cellular switch — cannot be repaired by moving from `https://` to `http://`, yet it silently downgraded **every** later request in that generation to cleartext: a functional regression, a detectability regression and a needless loss of the TLS path.
- **Fix applied:** shared classifier `isDnsResolutionFailure()` (`TgDomainBalancer.kt:119-135`) walking a bounded 4-deep cause chain (OkHttp wraps the original failure); preflight now uses `tlsClass = !ioe.isDnsResolutionFailure()` (`TgH2MediaTransport.kt:392`) and `TgWsTransport` uses `response == null && !t.isDnsResolutionFailure()` (`:228`). The WS path was already mostly correct; it is now consistent.
- **Test:** `TgRouteHealthIsolationTest.dnsResolutionFailureIsNotTlsClassAndDoesNotFlipSchemePreference` resolves a `.invalid` host through the real client and asserts `tlsClass == false` and `prefersTls() == true` afterwards. Mutation kill: hardcode `tlsClass = true` ⇒ both assertions fail.

### D5 (P1) — Cancellation was string-typed

- **Where (as reviewed):** `TgRelaySession` selected the close cause with `connectResult.reason.startsWith("cancelled:")`; `TgDialBudgetTest` asserted `reason.contains(TgTransportChain.CANCELLED_REASON)`.
- **Why it matters:** a control-flow decision (`CANCELLED` vs `UPSTREAM_ERROR`) hinged on a human-readable message prefix. Any rewording of the reason silently reclassified client-gone sessions as upstream failures, and the test asserting the string could not catch it.
- **Fix applied:** `TgConnectResult.Failed` gained `val cancelled: Boolean = false` (`TgUpstreamTransport.kt:51`), set at all four cancel return sites (`:104`, `:126`, `:148`, `:165`); the session reads `connectResult.cancelled`. The reason string stays for logging.
- **Test:** the existing cancellation case in `TgDialBudgetTest` now also asserts `(result as TgConnectResult.Failed).cancelled`, so the typed flag — not the wording — is what keeps the test green.

### D6 — withdrawn (no defect)

`TgRelayService.onDestroy` **does** call `unregisterNetworkResetCallback()` at `:268`, before closing the server socket and shutting both executors. An earlier note in this review claimed otherwise; it was wrong and is withdrawn. Related hygiene fix kept: the shutdown stats line is now censored like every other emission (`:217-226`), because `TgStats.increment(name)` is public and a future caller could put a domain into a key (INV3 defence in depth).

### D7 (P2) — Dead code and divergences worth recording, not blocking

1. `preflightReply` never returns `TgApiReply.Ok`, so `isPreflightAccepted`'s `Ok` branch and `VerifiedEndpoint.secure` are unreachable. Left in place: removing them would change a sealed hierarchy that STEP-I04-4.2's contract names explicitly, and the branch is cheap. Recorded as a cleanup candidate for I05.
2. A fresh derived client was built per preflight call instead of reusing the shared one — wasteful but bounded (preflight happens once per channel open) and it shares Dispatcher/Pool via `Builder(other)`, so it does not leak sockets.
3. POST 3xx is terminal (`h2_redirect_rejected`, verified-URL cache dropped) while the plan's "re-resolve once with the opposite scheme" retry exists only in preflight's `shouldTryOpposite`. Upstream is also terminal on a POST redirect — any non-200 outside `{403,404,429,444}` raises `ConnectionError` (`cf_h2.py:739-741`) — so not retrying is acceptable parity and the plan text over-promised. Recorded, not changed: adding an unproven retry path with no device evidence would be worse than the divergence. The cooldown half of that divergence is D9 below.

### D8 (P1) — The most common mid-transfer failure did not cool the route

- **Where (as reviewed):** the `catch (ioe: IOException)` wrapping `handlePostResponse` (`TgH2MediaTransport.kt:157-163`) removed the verified URL and set `streamError` but never called `onRouteFailure`.
- **Why it matters:** that catch is exactly where a body-read failure lands — connection reset, stall, truncated frame — i.e. the dominant "established channel fails mid-transfer" case and the one D1's per-session recovery depends on. Without the cooldown, the next session re-dials the same broken edge. Upstream cools on `OSError` here (`cf_h2.py:799-801`).
- **Fix applied:** `onRouteFailure?.invoke(dcIdx, normalizedDomain)` added (`:164`) with a comment naming the upstream line. This one catch also covers the streamed-oversize throw in `readBoundedBody` (`:327-329`, upstream `cf_h2.py:751-752` `BufferError`), which upstream cools and this port previously did not. A body shorter than its declared `Content-Length` (upstream `cf_h2.py:763-766`, `ValueError('incomplete H2 response body')`) reaches the same catch **only if** OkHttp throws on a truncated fixed-length body — see D10, which is unverified here.
- **Test:** case 4 of `TgH2ValidationTest.protocolViolationsCoolRouteWhileNativeMtprotoErrorDoesNot` — the loopback server answers `Transfer-Encoding: chunked` and streams 4 MiB + 64 KiB, so `readBoundedBody` aborts mid-read and the failure reaches this catch. Chunked encoding is used deliberately: with no `Content-Length` the declared-length branch cannot fire first, so the assertion pins the mid-transfer path and nothing else.

### D9 (P2, deliberately NOT fixed) — A `3xx` on the media POST cools the route upstream but not here

- **Where:** `TgH2MediaTransport.handlePostResponse` redirect branch (`:228-234`) counts `h2_redirect_rejected`, drops the verified-URL entry and closes the channel, but does not call `onRouteFailure`.
- **Upstream:** any non-200 outside `{403,404,429,444}` raises `ConnectionError` (`cf_h2.py:739-741`), which `:799-801` maps to `failed_until = now + DOMAIN_COOLDOWN` — so upstream cools the domain for 30 s on a redirect.
- **Why copying that blindly would be wrong here:** upstream only ever POSTs over `https://`, so it can never receive a cleartext→TLS redirect. This port can, because CT-I04-4.2's `http://` fallback is a first-class path. Cooling for 30 s a domain that simply wants TLS would penalise a healthy route and push traffic to a worse one — and the more accurate reading of such a redirect is a *scheme* signal (flip the generation preference back to TLS), not a route-health signal.
- **Decision:** not guessed. Escalated as non-blocking **`Q41`** with the current behaviour as the standing default and a concrete trigger for revisiting it (device counters showing `h2_redirect_rejected` on cleartext POSTs).

### D10 (observation, NOT a claimed defect — needs one device/host run to settle)

Upstream rejects a body whose received length differs from its declared `Content-Length` (`cf_h2.py:763-766`, guarded by `content-encoding == 'identity'`). This port has no such comparison: `readBoundedBody` stops on `read() <= 0` and returns whatever arrived, so a truncated but 4-byte-aligned body would be accepted as a valid MTProto reply **unless** OkHttp itself throws `unexpected end of stream` for a truncated fixed-length body. That OkHttp behaviour is very likely (it is long-standing `Http1ExchangeCodec.FixedLengthSource` behaviour) but **could not be verified in this review**: the OkHttp `parent-4.12.0` checkout under `/tmp` was gone and this sandbox has no JVM to run a probe.

- **Do not add the comparison speculatively.** If OkHttp throws, the check is dead code and D8's fix already handles the case correctly.
- **Verification step (cheap):** on a JDK-17 host, serve `Content-Length: 32` with 8 body bytes and close; assert that `receive()` throws and that `onRouteFailure` fired. If instead the 8 bytes are accepted, add the identity-guarded length comparison per `cf_h2.py:763-766` with its own counter and test.

## C. Self-reported plan defects (reviewer's own, corrected in place)

1. **CT-I04-4.3(d) mandated an ineffective mechanism.** "Attempts CF_WS once … before failing the session" describes a probe whose only products are counters and a wasted handshake; it cannot help the user because the client socket is already torn down. The contract is now revised in `increments/increment-04-tg-contour.md` to forbid throwaway probes and to define recovery per session, with the real decision escalated as `Q39`. STEP-I04-4.3 DoD item (5) and its mutation-kill list were rewritten to match, and **STEP-I04-4.3 was unticked** (`[x]` → `[ ]`, with a RE-OPENED note): items (a)-(c) are done and verified, item (d) is not.
2. **CT-I04-4.5(a) under-specified the handle filter.** It required a debounce that yields "exactly one reset" per burst but said nothing about recording the handle of a debounced event, which is what allows a later jitter event to re-enter the reset path. Annotated in place, with the residual policy choice (does a debounced network still deserve one deferred reset?) escalated as `Q40` rather than guessed.

## D. Test-sensitivity audit

Their five new test classes contain 27 test methods. Each was assessed by asking: *if the producer logic were deleted, would this test fail?*

- **Mutation-sensitive (24):** all six `TgH2ValidationTest` cases (they drive real loopback sockets and assert both the surfaced error and the counter), all four `TgRouteHealthIsolationTest` store-isolation cases, all six `TgNetworkGenerationTrackerTest` cases, all six `TgDialBudgetTest` budget/backoff/DC-override cases, and four of the five `TgSessionOutcomeTest` cases.
- **Weak (3):**
  1. `establishedH2ChannelFailureMidTransferAttemptsCfWsFallthroughOnce` asserted only `cfWsAttempts == 1` and the attempt counter. It could not fail if the probe relayed nothing, closed the connection instantly, or polluted CF_WS health — i.e. it certified D1 as correct. Replaced (§B D1).
  2. `tgStatsKeysNeverContainDomainsOrUrls` asserts on **keys only**. A censored-by-accident error string carrying a built-in domain would pass. Acceptable given `TgLogCensor` has its own coverage, but the name overstates what is proven; recorded, not rewritten.
  3. Nothing asserted that an error outranks an EOF (D3) or that a DNS failure leaves the scheme preference alone (D4) — the two behaviours with the largest production impact. Both now have dedicated deterministic tests.
- **Fixture change that blinded the suite:** commit `59d8783` (§B D3). Counted as a test-quality defect, not a code defect.
- **Added by this review (6 tests, 27 → 33; count corrected here after `§I.8`):** `terminationKeepsErrorWhenPumpsRaceAndNeverDowngradesAnErrorCause`, `dnsResolutionFailureIsNotTlsClassAndDoesNotFlipSchemePreference`, `protocolViolationsCoolRouteWhileNativeMtprotoErrorDoesNot`, `debouncedSwitchStillRecordsHandleSoLaterJitterIsIgnored`, `wsFailureDescriptionNamesExceptionClassWhenMessageIsNull` (§F) and `dnsFailureClassifierIsPureBoundedAndRejectsTlsErrors` (§I.8, split out of the DNS test so a wildcard-DNS host cannot skip it); plus one strengthened assertion in `TgDialBudgetTest` (typed `cancelled`) and one rewritten test in `TgRouteHealthIsolationTest`.

## E. Evidence audit

- **Their executed evidence is real and well-formed.** Six run-logs under `acceptance/run-logs/20261202T0*` each carry `run-manifest.json` with `source_commit`, `source_branch`, `source_tree_clean: true`, `tracked_diff_sha256`, a Windows/`emulator-5554` platform block and the exact Gradle command. The final one (`20261202T094246Z-4848cd2299bb`, `result = PASS`) covers 22 test classes / 105 tests / 0 failures / 0 errors / 0 skips across `testDebugUnitTest`, `lintDebug` and `assembleDebug`.
- **A RED run was committed, not hidden** (`20261202T083615Z-d6ff18b340bc`, `FAIL_OR_INTERRUPTED`). That is good practice and is what made D3 provable. How it was *responded to* is the defect (§B D3).
- **Artifact noise:** the six run-logs add 321 files / +56 252 lines, almost all `app/build/**` test-result payloads force-added despite `.gitignore:2` (`**/build/`). This is a pre-existing repo pattern (1 047 such files already tracked at `1011a2b`, 1 350 now), so it is not introduced here — but five intermediate logs for one slice is disproportionate. Recommendation: keep only the final green run-log per slice gate and stop committing `app/build/**` payloads. Not changed in this review: rewriting history or deleting other slices' evidence is out of scope and needs an explicit decision.
- **Host acceptance suite re-run by this review (the only execution evidence it could produce):** `acceptance/tests` under `pytest 9.2.0` gives `3 failed, 164 passed, 20 subtests passed` on this tree, and the **identical three test IDs** fail on a clean checkout of `868620b` in a separate worktree — so the review's edits add zero new failures. The three are `test_android_acceptance_runner.py::test_workflow_helper_preserves_selectors_logcat_and_exit_status`, `test_plan_consistency.py::test_emulator_startup_diagnostics_do_not_weaken_acceptance_gate` and `test_plan_consistency.py::test_i02_rc_release_requires_same_mutation_and_strict_android_gates`; the latter two fail on a missing `increments/increment-05-ux-automation-and-release.md`. Note for the next runner: the baseline recorded in STEP-I04-4.6 DoD (1) as "2 failures + 1 error" is the same three tests under an older pytest, which classified one of them as an error rather than a failure. The suite also writes stray `artifacts/test-gate-console/` and `acceptance/run-logs/<ts>/` directories; the local copies were deleted after each run. **Cleanup trap, recorded so it is not repeated:** the suite *touches* the pre-existing tracked `run-logs/*` directories while it runs, so a time-based sweep (`find … -newermt -10 minutes -exec rm -rf`) deletes tracked evidence — it removed 1 946 tracked files here before `git checkout -- worklogs/android-dpi-tg-bypass/acceptance/run-logs/` restored them (verified: `git status` shows zero deletions and the tracked run-log file count equals `HEAD`, 1 948). Clean only untracked paths: preview with `git clean -nd`, remove with `git clean -fd <path>`, and never by mtime.
- **Do not misread `run-logs/20261202T101343Z-868620bb28bb` (`fd094a2`), `run-logs/20261202T102527Z-3fb37072b3e9` (`e3ddb10`) or `run-logs/20261202T105132Z-a6e993da7dcb` (`1ba972f`) or `run-logs/20261202T111715Z-df3862ef7569` (`990f038`) as product failures.** It was published automatically by the platform's `Arena Android test log publisher` while this review ran: `command = bash .github/scripts/run_android_acceptance.sh`, `platform = Linux … glibc2.36`, `python = 3.11.2`, `android_serial = emulator-5554`, `result = FAIL_OR_INTERRUPTED`, `test_exit_code = 2`, `source_tree_clean = false`. Its single 100-byte console artifact contains only `::error::Unsupported ANDROID_ACCEPTANCE_PROFILE=q29-diagnostic,full (allowed: full, q29-diagnostic)` — a harness configuration error: the combined profile string is rejected before anything is built or tested. No Gradle, JVM or Android toolchain exists in this sandbox, so the Android gate could not have run here regardless. Every such commit is merged into this branch as-is (evidence is not rewritten) and annotated rather than deleted. All four are identical in nature — same `::error::Unsupported ANDROID_ACCEPTANCE_PROFILE=q29-diagnostic,full`, same `test_exit_code = 2`, same `platform = Linux` (this sandbox, not the user's Windows host), differing only in `source_commit` (`868620bb28bb`, `3fb37072b3e9`, `a6e993da7dcb`, `df3862ef7569`) — and each appeared right after one of this review's host-suite re-runs. **That is causal, not coincidental:** the publisher runs inside this sandbox and is triggered by the acceptance suite itself, so *every* `pytest tests -q` run here produces one such commit on the remote and one non-fast-forward push. The handling is therefore routine and must never be "delete the noise": explicit-refspec fetch (`git fetch origin refs/heads/<branch>:refs/remotes/origin/<branch>`), `git merge --no-edit`, annotate, push. Expect one more of these after any future host-suite run in a sandbox. Together they are evidence about the harness, not about `SLICE-I04-4`: **the Android acceptance gate has never executed in this sandbox**, so nothing here may be read as an Android test result.
- **Device evidence is absent.** STEP-I04-4.6's five binary DoD items are untouched: no Wi-Fi run with a ≥5 MB download, no cellular run, no 443-blocking Wi-Fi run showing `via=H2_MEDIA` with `down>0`, no DPI stop/start continuity check, no new `ledger.md` E-entry for the slice, no `e2e/parallel-contours.md` rows. The pre-existing gaps from STEP-I04-3.1/3.2 (multi-MB Wi-Fi+cellular downloads, the claimed `0xdd`/`0xee` tag swap, the 2.3/1.9/1.7 MB `http://` Nothing Phone (3a) result) also remain unevidenced — and the tag swap claim is contradicted by upstream `proxy/utils.py:25-27`, where the three tags match `MtprotoObf2.kt:9-11` exactly.
- **Consequence:** `RM-android-bypass-I04` must **not** be marked COMPLETE, and STEP-I04-4.3 is now formally re-opened (§C).

## F. Process review

- **Dependency order respected:** commits land STEP-4.1 → 4.2 → 4.3 → 4.4 → 4.5 in plan order, each followed by its own run-log commit, matching ORDERING at `increments/increment-04-tg-contour.md:150`.
- **Diff minimalism good:** 13 Kotlin files, `+2086/−147`; no unrelated refactors, no new modules, no speculative abstractions, no CI scripts. Two intermediate commits (`19b396d`, `1259e59`) are honest follow-up fixes to their own tests/findings.
- **Layering respected:** all new logic is headless JVM-testable Kotlin; `MainActivity` untouched; no `VpnService`, `requestNetwork` or `bindProcessToNetwork` anywhere in the slice (CT-I04-4.5c).
- **Generation/run-ID discipline respected:** scheme preference and verified-URL cache are generation-scoped, stale callbacks are rejected by handle comparison, and no READY/STOPPED-style state is reported after a failed cleanup in the paths reviewed.

## G. Changes made by this review — COMPILED (§I.7) and TESTED GREEN on the user host (§I.9); mutation check still owed

| File | Change | Defect |
|------|--------|--------|
| `TgRelaySession.kt` | `TgSessionTermination` seam + `isEofClass()`; both summary sites read it; typed `cancelled`; probe replaced by deferred-recovery counter | D3, D5, D1 |
| `TgUpstreamTransport.kt` | `Failed.cancelled`; four cancel sites set it; `connectCfWsFallthrough` deleted (dead code) | D5, D1 |
| `TgH2MediaTransport.kt` | cooldown + cache drop on oversize/misaligned; cooldown on body-read failure; DNS-aware `tlsClass` | D2, D8, D4 |
| `TgWsTransport.kt` | DNS-aware `tlsClass` in `onFailure` | D4 |
| `TgDomainBalancer.kt` | `isDnsResolutionFailure()` shared classifier | D4 |
| `TgNetworkGenerationTracker.kt` | record handle on the `Debounce` path | Q40 (partial) |
| `TgRelayService.kt` | censor the shutdown stats summary line | INV3 defence |
| 4 test classes | 4 new tests, 1 rewritten, 1 strengthened, 1 renamed, 1 import added | D1-D5, D8, Q40 |
| `increments/increment-04-tg-contour.md` | CT-I04-4.3(d) + DoD(5) + mutation kills revised; STEP-4.3 unticked and re-opened; CT-I04-4.5(a) annotated | §C |
| `notes/open-questions.md` | `Q39` and `Q40` rows plus full sections | §H |
| `roadmap.md` | `P2.10` row cross-referenced to `Q39` | §H |
| `ledger.md` | `E294` review entry with explicit UNVERIFIED status | §E |

Static checks performed in place of compilation: brace/paren balance per file, grep-verification that no reference to a removed symbol survives (`connectCfWsFallthrough`, `closeCause`, `sessionError` all return zero hits), every new call site matched against an existing signature (`onRouteFailure`, `TgLogCensor.censor`, `TgStats.increment`, `TgSchemePreference.onTransportFailure`), and alphabetical import order preserved. **This is not a substitute for `:app:testDebugUnitTest :app:lintDebug :app:assembleDebug`, which must be run on a machine with a JDK 17 toolchain before these changes are trusted.**

## H. Required before `RM-android-bypass-I04` may be marked COMPLETE

1. Run `gradle :app:testDebugUnitTest :app:lintDebug :app:assembleDebug` on a JDK-17 host against this tree; all 31 tests in the five new classes must pass, and the four added tests must be confirmed RED against `868620b` (mutation check) before being trusted.
2. Answer `Q39` (per-session recovery versus upstream `_fail` parity) and `Q40` (deferred reset after a debounced switch). Both are policy choices with device-observable consequences; neither may be resolved by guessing. `Q41` (3xx on POST: route cooldown versus scheme signal) is non-blocking — the current behaviour stands as the default until device counters say otherwise.
3. Discharge STEP-I04-4.6's five binary DoD items on Nothing Phone (3a), including the 443-blocking Wi-Fi case showing `via=H2_MEDIA` with `down>0`, and write the evidence to `ledger.md` and `e2e/parallel-contours.md`.
4. Settle D10 with the one-run probe described there (truncated fixed-length body) and add the identity-guarded length comparison only if OkHttp does not already throw.
5. Re-verify the host acceptance suite under `acceptance/tests` against the recorded pre-existing baseline (2 failures + 1 error at `0a3d1cc`); no new failures.

## I. Device evidence of 2026-12-02 and review of `fb5a5df` (parallel branch)

Added after the user supplied a real device log from office Wi-Fi (Nothing Phone (3a), `00151157P001599`, 13:52-13:57 local) and after the parallel branch `arena/7f2363ac-test` published one further commit, `fb5a5df`. That branch does not contain this review's fixes; the two branches are converging by cherry-pick, not by shared history.

### I.1 What the log actually shows

- 20+ sessions, **every one `via=DIRECT_WS`**. `setupMs=306..1098`: the WebSocket handshake to `kws*.web.telegram.org/apiws` always succeeded.
- Most sessions end `close=UPSTREAM_ERROR` with `error=u2c: WebSocket stream failed for ws:dcN: null`. Media DCs (`dc=-2`, `dc=-4`) moved 720 KB, 1.06 MB, 714 KB, 170 KB before being cut; later sessions were cut after 93-218 B.
- A minority end `close=CLIENT_EOF, error=null` with real traffic (`up=19684B, down=10770B`), i.e. normal completions.
- **Zero `H2_MEDIA` and zero `CF_WS` sessions**, although `h2MediaEnabled` defaults to `true` (`TgRelayConfig.kt:13`) and `effectiveCfDomains()` supplies the 20 built-in domains, so both paths were configured and available.

### I.2 Claim-by-claim verification of the parallel analysis

| Claim | Verdict | Grounds |
|-------|---------|---------|
| `message == null` means the exception was almost certainly `EOFException` — the flow was cut without a Close frame | **Plausible, not proven** | Consistent with OkHttp surfacing a bare `EOFException` on an unexpected end of stream, but the class was never logged: `TgWsTransport.kt:282` printed only `${failure.message}`. A `SocketException` (reset) or an `SSLException` with a null message would look identical in this log. Now fixed by `describeWsFailure()`. |
| `directWsBlockedUntil` never fires because the handshake succeeds, so the chain keeps choosing `DIRECT_WS` and never tries `H2_MEDIA`/`CF_WS` | **CONFIRMED in source** | `TgUpstreamTransport.kt:109-119`: `DIRECT_WS` is attempted first, its cooldown is *cleared* on a successful connect (`:113`), and `directWsBlockedUntil[dcIdx]` is set only when `connect()` throws (`:116-118`). Mid-stream failures occur inside `TgRelaySession` after `connect()` returned and are never reported to the chain. `H2_MEDIA` sits behind `isMediaDc && h2MediaEnabled` **and** behind that attempt (`:121`). This is the strongest finding in the whole exchange — see `Q42`. |
| The cuts happened "exactly every 25 s" and were caused by our `pingInterval(25s)` | **NOT SUPPORTED by the data** | The quoted intervals (+25.6 s, +30 s) were measured between consecutive log lines that share a thread id. Those ids are `sessionExecutor` pool threads reused across sessions, and the log line contains no start timestamp — only `setupMs`, which is handshake time. No session duration was ever established, so "every download broke at exactly 25 s" cannot be derived from this log. Independent counter-evidence: a server that objects to a standard RFC 6455 PING is expected to close with a status code (OkHttp would report a Close code, not `null`), while a bare TCP EOF is at least as consistent with a middlebox cut — which `ledger.md E293` already proved happens for these exact hosts (`kws2.web.telegram.org`, `149.154.167.51:443`). No post-fix device log was supplied. |
| Upstream `tg-ws-proxy` sends no WebSocket PING frames | **CONFIRMED** | `proxy/raw_websocket.py` implements its own client and builds only `OP_BINARY` (`:204`, `:213`), `OP_CLOSE` (`:227`) and `OP_PONG` as a *reply* to a server ping (`:234-241`). `OP_PING` exists solely as a constant (`:97`) and as an incoming-frame case; nothing ever sends it. Telegram's endpoint does ping clients, and OkHttp answers received pings automatically, so removing `pingInterval` does not disable server-initiated keep-alive. |

### I.3 Review of `fb5a5df`

- **Diff:** 1 file, 2 insertions, 1 deletion — `.pingInterval(25, TimeUnit.SECONDS)` removed from the shared base client in `TgTransportResources`, replaced by a two-line comment. Nothing else.
- **Accepted, on parity grounds.** Matching upstream is a standing principle of this port, upstream demonstrably sends no unsolicited pings, and the change also retires the battery/detectability cost recorded as P2.11. Cherry-picked into this branch as `3fb3707`.
- **Commit message overstates the change.** The subject promises "…log exception class", but the diff contains no logging change; both inserted lines are comment text. The one diagnostic that would have tested the causal claim was announced and not delivered.
- **The code comment asserted an unproven cause as fact** ("Telegram kws…drops connections with EOFException on unsolicited WebSocket PING frames (observed at exact +25s intervals)"). Rewritten in this branch to state what is verified (upstream parity, with file and line citations) and what is not (the causal claim, the missing start time, the missing exception class), cross-referenced to `Q43`.
- **Side effect that must not be lost.** P2.11 in the ideas review already quantified it: WS streams read with `soTimeout = 0`, so a silently dropped socket was detectable *only* through a missing pong, within roughly two ping intervals (~50 s, `RealWebSocket.kt:551-573`). With no ping there is no such detection: a half-open connection now ends only when Telegram closes its local socket, and the session is then likely reported as `CLIENT_EOF` instead of `UPSTREAM_ERROR` — a regression against CT-I04-4.1a, and one that also weakens `Q42`, because a stall would no longer count as a proven upstream failure. The same base client serves `CF_WS`, whose peer is a Cloudflare Worker where pings are ordinary and the parity argument does not apply. Options and a recommendation are in `Q43`.

### I.4 What this review changed on top of the cherry-pick

1. `describeWsFailure(failure)` (`TgWsTransport.kt:340-355`) — names the exception class alongside the message, used at both the connect (`:256`) and stream (`:289`) failure sites, so the next device log distinguishes `EOFException` (cut mid-flow) from `SocketException` (reset) and `SSLHandshakeException` (TLS). Class names carry no domain or secret, so INV3 is unaffected.
2. `dur=<ms>` in the per-session log line (`TgRelayService.kt:186-199`), measured around `relaySession.handle(client)` and therefore covering teardown. This is the field whose absence made the 25 s claim unfalsifiable: with it, "does every media session die at ~25 s?" is a direct read-out.
3. `TgRouteHealthIsolationTest.wsFailureDescriptionNamesExceptionClassWhenMessageIsNull` — deterministic, no sockets: `EOFException()` ⇒ `"EOFException"`, `SocketException()` ⇒ `"SocketException"`, `IOException("boom")` ⇒ `"IOException: boom"`, `null` ⇒ `"no-error"`. Reverting to `${failure.message}` fails the first two cases.
4. `Q42` and `Q43` escalated with device evidence, source citations and concrete designs. **The behavioural fix for `Q42` was deliberately not implemented here**: a consecutive-failure threshold, a cooldown and a new session→chain feedback seam are contract additions, and this project escalates such choices instead of guessing them.

### I.5 What the next device run must capture (evidence recipe)

Run on the same office Wi-Fi, same photo/video chat, with a build containing this branch:

1. `adb logcat -d -s TgRelayService:V` and keep the full sequence, including the `TG local listener bound` line and the `TG stats summary:` line emitted at shutdown.
2. For each session record `via=`, `close=`, `up=`, `down=`, `setupMs=`, **`dur=`** and the exception class now present in `error=`.
3. The three questions this settles: (a) do `DIRECT_WS` media sessions still cluster at a fixed `dur=` (≈25 s) after the ping removal — if yes, the ping theory is refuted and a time-based middlebox cut is confirmed; (b) is the class `EOFException`, `SocketException` or `SSLHandshakeException`; (c) do sessions that previously ended `CLIENT_EOF, error=null` now end with a class-named upstream error, which would show that stalls are being misattributed to the client.
4. Repeat once with `H2_MEDIA` reachable (i.e. after `Q42` is implemented, or by temporarily blocking `DIRECT_WS`) to prove the CF path carries a media download on this network: expect `via=H2_MEDIA` with `down>0`, which is also STEP-I04-4.6 DoD item (4).

### I.6 Source provenance of device builds — which code was actually on the phone

Prompted by the user's question after a build/install cycle on Windows: "I have a feeling I built the other agent's branch, not yours."

**The manual snippet handles the source not at all.** `.\gradlew.bat testDebugUnitTest lintDebug assembleDebug` compiles whatever the working tree contains at that moment; nothing records the branch, the commit or whether the tree was dirty, and the APK carries no identity, so after the fact the question "which code produced this log?" is unanswerable from the build itself. Two further practical notes: the tasks are unqualified, so they run in every subproject that defines them (the harness uses `:app:testDebugUnitTest :app:lintDebug :app:assembleDebug`), and `adb uninstall` wipes app data, so saved settings (secret, CF-domain list, `h2MediaEnabled`) revert to defaults on every cycle — worth controlling explicitly when comparing runs.

**The repository already has a provenance standard, and the USB script was below it.** `publish_android_test_logs.py:224-311` (`snapshot_source_provenance`) captures `source_commit`, `source_branch`, `source_tree_clean`, `tracked_diff_sha256`, `untracked_inputs` and a tree fingerprint **at run start**. `run_usb_dogfood.ps1` instead recorded only `git rev-parse --short=12 HEAD`, **after** the build and the install, with no branch and no dirty flag; with `-SkipBuild` it attributed a possibly stale APK to the current HEAD.

**The consequence is already visible in the repo's only device artifact.** `run-logs/usb-20261201T141405Z/run-manifest.json` names `source_commit: 7617b7cf237e`; `git cat-file -t 7617b7cf237e` answers `fatal: Not a valid object name`, the SHA appears in no local ref and is no remote tip. So the device evidence behind STEP-I04-3.1 (ticked `[x]` at `increments/increment-04-tg-contour.md:115`) cannot be tied to any source — it is unverifiable, not merely thin.

**For the 2026-12-02 device log, provenance does exist and settles the question.** The parallel branch's own run-log `58dd8dc` (`run-logs/20261202T104407Z-fb5a5dfff760`) records `result = PASS`, `test_exit_code = 0`, `branch = arena/7f2363ac-test`, `source_commit = fb5a5dfff760`, `source_tree_clean = true`, `platform = Windows-11`, JDK 17, at 10:44 UTC — about eight minutes before the first device log line at 13:52 local (UTC+3). The APK that produced the analysed log was therefore the **parallel branch at `fb5a5df`**, not this review branch: it had no `dur=` field, no exception class in the error text, and still contained the throwaway CF_WS probe. The user's suspicion was correct, and it is now backed by an artifact rather than inference. That same manifest is also the first *executed* evidence for `fb5a5df` (Gradle trio green there); this review branch's Kotlin changes remain compile-unverified.

**Fixes applied to `run_usb_dogfood.ps1`** (UNVERIFIED — no PowerShell in this sandbox; statically checked for brace/paren/quote balance and absence of escape subtleties): provenance captured **before** the build (`source_branch`, short and full SHA, `source_tree_clean`, up to 20 `dirty_paths`); APK identity recorded (`apk_sha256`, `apk_modified_utc`) plus `apk_built_by_this_run` so a `-SkipBuild` run cannot claim a build; loud warnings for a dirty tree and for `-SkipBuild`; and a new `-ExpectBranch <name>` guard that fails before wasting a build, printing the explicit fetch command for single-branch clones.

**The single-branch clone trap (this hit the review sandbox too, in mirror image).** If `git config --get-all remote.origin.fetch` returns a single pinned ref such as `+refs/heads/arena/7f2363ac-test*`, then `git fetch origin` and therefore `git pull` never update `origin/arena/30be8868-test`: switching to that branch and pulling reports "Already up to date" while the tip stays stale, and the build silently uses old code. Explicit form that always works:

```text
git fetch origin refs/heads/arena/30be8868-test:refs/remotes/origin/arena/30be8868-test
git switch arena/30be8868-test
git merge --ff-only origin/arena/30be8868-test
git rev-parse --abbrev-ref HEAD ; git rev-parse --short=12 HEAD ; git status --porcelain
```

Permanent form: `git config remote.origin.fetch "+refs/heads/*:refs/remotes/origin/*"` then `git fetch origin`.

**Runtime discriminators, when the repo is not at hand** — from `adb logcat -d -s TgRelayService:V`: this review branch emits `dur=<N>ms` in the session line and names the exception class in `error=` (for example `WebSocket stream failed for ws:dc2: EOFException`), and its shutdown `TG stats summary:` can contain `h2_media_failed_recovery_deferred_to_next_session`; the parallel branch has no `dur=`, prints `error=…: null`, and can emit `h2_cfws_fallthrough_attempts`. Source-level markers: `describeWsFailure` in `TgWsTransport.kt` and `TgSessionTermination` in `TgRelaySession.kt` exist only here; `connectCfWsFallthrough` in `TgUpstreamTransport.kt` exists only there.

### I.7 The `emulator-5554` install failure, and the first compile evidence for this branch (2026-12-02)

**Symptom.** The user ran `run_usb_dogfood.ps1` on Windows. It printed the attached devices — exactly one, the physical phone
`00151157P001599  device  product:Asteroids  model:A059  device:Asteroids` — and then failed at the install step with
`adb.exe: device 'emulator-5554' not found` / `Write-Error: adb install -r failed with exit code 1`.

**Root cause.** `adb` resolves its target from `-s <serial>`, and when `-s` is absent, from the `ANDROID_SERIAL` environment variable. The script passed
no `-s` at all, so the environment decided. Every harness script in this repository defaults that variable to the emulator —
`publish_android_test_logs.py:722`, `run_android_acceptance.sh:101`, `run_vpn_acceptance_mutations.py:173`, `run_candidate_data_mutations.py:118`,
`run_candidate_recovery_mutations.py:184`, `run_i02_hev_acceptance.sh:33`, `android_target_state.py:127` — so `ANDROID_SERIAL=emulator-5554` is almost
certainly pinned in the user's Windows profile from earlier emulator work. That is the only possible source of the name: with no `-s` and no
`ANDROID_SERIAL`, adb would have used the single attached phone. The variable is inherited by child processes as well, including Gradle/AGP and the
Python harnesses, so it silently retargets anything the script spawns.

**Corroborating detail.** The Gradle bundle published the same morning (`df3862e`, `run-logs/20261202T110723Z-4cb06c8fb382`) records
`android_serial = emulator-5554` although no device was involved. That field is `os.environ.get("ANDROID_SERIAL", "emulator-5554")`, so it cannot
distinguish "the emulator was the target" from "the variable was unset": in manifests of build-only runs it must be read as a default, not an observation.

**Fixes applied to `run_usb_dogfood.ps1`** (123 → 215 lines; UNVERIFIED — no PowerShell in this sandbox; statically checked: braces 38/38, parens 79/79,
zero backtick escapes, every line quote-balanced, 23 blocks open and close, and **zero adb invocations without `-s $Serial`** apart from the discovery
call `adb devices`):

- a `-Serial` parameter; the resolved serial is written to `$env:ANDROID_SERIAL` so every child process (adb, Gradle, AGP, Python harnesses) targets the
  same device, and it is passed as `-s` on *every* adb call — `devices -l`, `install -r`, `uninstall`, `logcat -c`, `monkey`, `getprop`, `logcat -d`;
- explicit device-state diagnostics instead of a bare "not found": if nothing is in the `device` state the script prints `adb devices -l` and names the
  attached-but-unusable serials (`unauthorized`, `offline`), which is what "the phone is plugged in but the RSA prompt was never accepted" looks like;
- device resolution moved **before** the build, so a missing phone no longer costs a build. With `-Serial`, the device must be attached and in `device`
  state, otherwise the script prints `adb devices -l` and fails listing the ready serials. Without `-Serial` it prefers the single ready
  **non-`emulator-`** device, then a single ready device of any kind, and otherwise fails rather than guessing;
- `android_serial` (the serial actually used) is recorded in the manifest next to the source fields;
- `-CleanInstall` now warns that `adb uninstall` wipes app data, so the secret, the CF-domain list and `h2MediaEnabled` revert to defaults and the run is
  not comparable with previous ones unless reconfigured;
- a second, targeted capture `logcat-tgrelay.txt` (`-s TgRelayService:V VpnModeService:V AndroidRuntime:E`) alongside the unfiltered 500-line dump,
  because the TG session lines are the evidence I04 needs and they were being diluted by unrelated traffic.

**The first compile evidence for this branch.** The same bundle carries the Gradle console log, and its provenance is complete and matches the code under
review: `source_branch = arena/30be8868-test`, `source_commit = 4cb06c8fb382c9a33fe7b483bdbebff0404fc89b`, `source_tree_clean = true`,
`untracked_inputs = []`, platform Windows-11, JDK 17.0.21, `result = PASS`, `test_exit_code = 0`. The command was `gradlew :app:assembleDebug` **only**.
In the log, `> Task :app:compileDebugKotlin` is *executed* (not `UP-TO-DATE`), followed by `BUILD SUCCESSFUL in 5s` and `42 actionable tasks: 9 executed,
33 up-to-date`. The single warning is `TgRelayService.kt:55:28`, the deprecated `getParcelableExtra` overload; that line is byte-identical at `868620b`,
so the warning is pre-existing and unrelated to this review's edits.

**What this proves, and what it does not.** It proves that every `app/src/main` change from §F and §G — the deleted CF_WS fallthrough probe, the cooldown
on oversize and misaligned bodies, `TgSessionTermination`, `isDnsResolutionFailure`, `describeWsFailure`, the `dur=` field, the cancellation flag —
compiles with kotlinc on a JDK-17 host at this branch's tip. It does **not** prove any behaviour: `:app:testDebugUnitTest` and `:app:lintDebug` do not
appear in the task list, so the 32 acceptance tests of that commit had never been executed anywhere, and `test_exit_code = 0` describes `assembleDebug` alone. The full trio *was* run on the host an hour later, at `8a4ed4d`, and failed at test compilation — see §I.8. The standing requirement is unchanged: run
`gradle :app:testDebugUnitTest :app:lintDebug :app:assembleDebug` on the host, then the mutation check that the new tests are RED against `868620b`.

### I.8 The trio finally ran on the host — and failed to compile the tests (`8a4ed4d`, bundle `91124c7`)

**This is the first execution of the full gate against this branch, and it is a failure of my own code.** `run-logs/20261202T113647Z-8a4ed4d8e764`:
`source_branch = arena/30be8868-test`, `source_commit = 8a4ed4d8e7643c660d5cabb04fb4996776962467`, `source_tree_clean = true`, `untracked_inputs = []`,
Windows-11, command `gradle :app:testDebugUnitTest :app:lintDebug :app:assembleDebug`, `result = FAIL_OR_INTERRUPTED`, `test_exit_code = 1`,
15 s wall clock. The console log ends with `BUILD FAILED in 12s`, `53 actionable tasks: 13 executed, 40 up-to-date`, and five errors from
`:app:compileDebugUnitTestKotlin`:

    e: …/TgRouteHealthIsolationTest.kt:223:83 Unresolved reference 'isDnsResolutionFailure'.
    e: …/TgRouteHealthIsolationTest.kt:231:51 Unresolved reference 'isDnsResolutionFailure'.
    e: …/TgRouteHealthIsolationTest.kt:232:75 Unresolved reference 'isDnsResolutionFailure'.
    e: …/TgRouteHealthIsolationTest.kt:233:60 Unresolved reference 'isDnsResolutionFailure'.
    e: …/TgRouteHealthIsolationTest.kt:234:46 Unresolved reference 'isDnsResolutionFailure'.

**Root cause.** `isDnsResolutionFailure` is a *top-level extension* declared in package `io.github.firstagentdev.byezapret`
(`TgDomainBalancer.kt:126`, `internal fun Throwable?.isDnsResolutionFailure(): Boolean`). The test lives in a different package
(`dev.firstagent.androidbypass.acceptance`) and used the extension on five receivers without importing it. Kotlin requires an explicit import for a
top-level extension; there is no fully-qualified call syntax for one. I had imported the sibling helper `describeWsFailure` (also top-level, also
`internal`, `TgWsTransport.kt:350`) and missed this one — the defect was introduced with the D4 fix in `c093c17` and survived four commits because this
sandbox has no kotlinc. Two useful corollaries: the compiler's silence about `describeWsFailure` proves that `internal` declarations of `main` **are**
visible to the unit-test source set (AGP friend paths), so no visibility change was needed; and `:app:compileDebugKotlin` plus `:app:assembleDebug` were
`UP-TO-DATE`, so §I.7's conclusion about `app/src/main` still holds. `lintAnalyzeDebug*` ran but `:app:lintDebug` never produced a report — the build
aborted first — so lint remains unexecuted, and **no test has executed yet on any commit of this branch**.

**Fix.** One line: `import io.github.firstagentdev.byezapret.isDnsResolutionFailure`, placed in ASCII order between `describeWsFailure` and
`java.io.EOFException`. Statically re-checked afterwards: 37 imports sorted with no duplicates and none left unused, braces and parens balanced, six
call sites, and a repo-wide re-scan of every `Tg*Test.kt` against all 103 top-level declarations of the main package found **zero** further unresolved
references (the scan strips comments and string literals and ignores fully-qualified uses, which is what produced two earlier false positives).

**A second, subtler defect found while fixing the first.** The four deterministic classifier assertions sat *inside*
`dnsResolutionFailureIsNotTlsClassAndDoesNotFlipSchemePreference`, **after** an `assumeTrue` that aborts the test when the host's resolver answers for
`.invalid` (corporate and ISP resolvers with wildcard DNS do). An aborted JUnit test skips everything below the assumption, so on exactly those hosts the
classifier behind CT-I04-4.3c — the code that decides whether a failure may flip the shared scheme preference — would never have been asserted, and the
suite would have reported "skipped", not "failed". That is a silent hole in the evidence, of the same family as the fixture change in §B D3.

The deterministic part is now its own test, `dnsFailureClassifierIsPureBoundedAndRejectsTlsErrors`: no sockets, no resolver, no `TgTransportResources`,
so it cannot be skipped by an assumption. It also closes two gaps the original four assertions left:

- a `null` receiver must answer `false` (the extension's receiver is `Throwable?`, and main calls it with `.cause`-style values);
- both sides of the **bounded** walk are asserted — `UnknownHostException` wrapped 3× is detected, wrapped 5× is not — because the bound (`depth < 4`)
  is what stops a long or cyclic OkHttp cause chain from looping forever. Before this, a mutation removing the bound would have passed every test.

The network-dependent test keeps the deterministic loopback refusal case *before* its `assumeTrue`, so a wildcard-DNS host still verifies that a refused
connect stays `tlsClass = true`.

**Test count: 32 → 33** in the five SLICE-I04-4 files (`TgSessionOutcomeTest` 6, `TgRouteHealthIsolationTest` 7, `TgH2ValidationTest` 7,
`TgNetworkGenerationTrackerTest` 7, `TgDialBudgetTest` 6). §D's tally of tests added by this review is corrected to six (27 → 33).

**Still outstanding, unchanged in substance.** `gradle :app:testDebugUnitTest :app:lintDebug :app:assembleDebug` must be re-run at the commit carrying
this fix; only then does any behaviour of §F/§G have evidence. The mutation check (new tests RED against `868620b`) is still owed, and it is now better
defined: `dnsFailureClassifierIsPureBoundedAndRejectsTlsErrors` must fail if the cause-chain bound is removed, and
`wsFailureDescriptionNamesExceptionClassWhenMessageIsNull` must fail if `describeWsFailure` reverts to printing `failure.message`.

**Outcome:** the trio was re-run at `9bc2c06` and passed — see §I.9. The mutation check is still outstanding.

### I.9 The gate is green on the host, and what the second office Wi-Fi log proves (build `9bc2c06`, 2026-12-02 15:56 local)

**STEP-I04-4.6 DoD (1) is discharged.** Bundle `ac9afb5`, `run-logs/20261202T114632Z-9bc2c06d903c`: `source_branch = arena/30be8868-test`,
`source_commit = 9bc2c06d903c64dfdd02077e90b309225288bcb5`, `source_tree_clean = true`, Windows-11, `result = PASS`, `test_exit_code = 0`, command
`gradle :app:testDebugUnitTest :app:lintDebug :app:assembleDebug`. The 22 JUnit XMLs total **111 tests, 0 failures, 0 errors, 0 skipped**. The five
SLICE-I04-4 files are all present and all executed: `TgSessionOutcomeTest` 6, `TgRouteHealthIsolationTest` 7, `TgH2ValidationTest` 7,
`TgNetworkGenerationTrackerTest` 7, `TgDialBudgetTest` 6 = **33, none skipped**. The zero skip count matters: it means the `assumeTrue` inside
`dnsResolutionFailureIsNotTlsClassAndDoesNotFlipSchemePreference` passed, so this host's resolver refused `.invalid` and the network-dependent DNS case
really ran — the hole §I.8 closed by splitting the classifier out is not load-bearing here, but it would have been on a wildcard-DNS host.
`lint-results-debug.xml` holds **35 warnings and 0 errors** (`ApplySharedPref` ×5 in `MainActivity`, `OldTargetApi`, `GradleDependency` for
compileSdk 35 → 37, `UnspecifiedRegisterReceiverFlag` in androidTest, and similar), so `lintDebug` passes. The host acceptance suite re-run by this
review at the same tip gave 3 failed / 164 passed / 20 subtests — the recorded pre-existing baseline (2 failures + 1 error at `0a3d1cc`) — so there are
no new failures. **DoD (2)–(5) remain open**; all four need device runs. This retires "all Kotlin UNVERIFIED" and §I.8's "no test has executed on any
commit of this branch". What a green suite at one commit does **not** prove is test sensitivity: the mutation check (new tests RED against `868620b`) is
still owed.

**The 14 `HANDSHAKE_REJECTED` lines are a wiped secret, not a network fault.** The reinstall used `adb -s 00151157P001599 uninstall
io.github.firstagentdev.byezapret` followed by `install -r`. `uninstall` deletes app data, and the MTProto proxy secret is generated randomly
(`MainActivity.kt:294` → `TgRelayConfigCodec.generateSecretHex()`) and persisted in app settings, so the fresh process came up with a **new** secret
while Telegram still held the **old** one. The local handshake path is `TgRelaySession.kt:190` → `MtprotoObf2.parseClientInit(initFrame, secretHex)`:
it decrypts the 64-byte obf2 init with `sha256(init[KEY_OFFSET…], secretBytes)` and requires the four bytes at `PROTO_TAG_OFFSET` to be `0xefefefef`,
`0xeeeeeeee` or `0xdddddddd` (`MtprotoObf2.kt:8-11`, byte-identical to upstream `utils.py:25-27`). With the wrong secret, AES-CTR yields garbage, the
tag check fails, and the session is rejected with exactly the logged reason — `Unsupported MTProto protocol tag` (`MtprotoObf2.kt:88`) — with
`dc=null, via=null, up=0B, down=0B, setupMs=0, dur=1..20ms`. Telegram retried 14 times in 1.2 s across two alternating threads and then began using the
new secret: the first accepted session appears at 15:56:04.3, about 1.1 s after the last rejection. This is the hazard already recorded for
`-CleanInstall` in §I.6 and E296, reached through the manual command instead of the script. It is not evidence about the transport contour and must not
be counted as a product failure. It is falsifiable in one step: compare the secret shown in the app UI with the one in Telegram's proxy entry — a
mismatch reproduces the burst on demand.

**What `close=UPSTREAM_ERROR, error=u2c: … EOFException` proves.** Both diagnostics added by §F are earning their keep: the first office log read
`error=u2c: WebSocket stream failed for ws:dc2: null`, this one names the class. The path is OkHttp's WS reader hitting end-of-stream with no Close
frame → Okio throws a message-less `EOFException` → `onFailure` (`TgWsTransport.kt:231-244`) records `streamError` and offers the EOF marker →
`receive()` (`:288-292`) rethrows it as `IOException("WebSocket stream failed for <label>: EOFException")` through `describeWsFailure` → the u2c pump
records `UPSTREAM_ERROR` (`TgRelaySession.kt:265-271`). The meaning is therefore precise: **the peer's TCP connection ended without a WebSocket Close
frame.** Attribution is guarded — the pump records only when `!tornDown.get()`, `tearDownBoth()` sets `tornDown` *before* closing anything, and a local
`close()` offers the EOF marker *without* setting `streamError` — so a teardown we initiated cannot be logged as an upstream error. One residual race is
worth stating rather than hiding: the c2u pump records `CLIENT_EOF` and only then runs `finally { tearDownBoth() }`, so in the window between those two
steps an upstream failure can still be recorded, and `TgSessionTermination`'s "a later error outranks an EOF-class cause" rule (D3) upgrades the final
cause. `close=UPSTREAM_ERROR` thus means "an upstream failure was observed before teardown completed", not "the upstream moved first". A `first=` field
would remove the ambiguity, but it needs a new field on `TgSessionSummary` plus another device cycle, and no open decision depends on it — so it is
noted, not built.

**The burst is correlated and self-healed, which changes Q42's remedy.** Seven `UPSTREAM_ERROR` sessions, all short. Five ended within **16 ms of each
other** (15:56:04.348 / .351 / .361 / .361 / .364) with near-identical `dur=810..822ms` and `setupMs=558..562`: all five were established in the same
instant (~03.53, right after Telegram picked up the new secret) and cut in the same instant, having moved `up=251..759B` and `down=0..16B`. Two more at
04.92 (`dur=563ms`, `1381ms`) and one at 11.37 (`dur=6443ms`, `up=4276B`, `down=3790B`) — the only genuinely mid-transfer cut. Five independent TCP
connections spanning dc1, dc2 and dc4 dying inside 16 ms is **one event, not five**: a middlebox or the peer edge dropping a burst of simultaneous new
flows. And the route healed itself: ~1.5 s later the same `DIRECT_WS` path carried `down=302502B` in 6.3 s, and later `down=572253B` over 39 s on
`dc=-2`, with `close=CLIENT_EOF` throughout. Consequence for Q42 (blocking, escalated, deliberately not implemented): the proposed trigger — three
consecutive proven `UPSTREAM_ERROR` ⇒ `directWsBlockedUntil = now + 60 s` — **would have fired at 15:56:04 and blocked a route that was healthy 1.5 s
later**, forcing every later session including the 572 KB download onto CF_WS. A remedy must treat failures inside a short window (≈1 s) as one
correlated event and require persistence across a window rather than a raw consecutive count.

**The CF contour still never engages, and that is the difference from the PC.** As in the first office log, every session is `via=DIRECT_WS`;
`H2_MEDIA` and `CF_WS` appear **zero** times although both are enabled. `DIRECT_WS` targets Telegram's own hosts
(`wss://kws{dc}[-1].web.telegram.org/apiws`, locked by `TgTransportFallbackTest.buildsUpstreamCompatibleKwsEndpointUrlsForDirectAndCfProxy`), whereas the
PC setup that "just works" runs upstream `tg-ws-proxy`, whose client-facing endpoint is a **Cloudflare** deployment — a different path with a different
blocking profile. Because the WS handshake always succeeds, the chain never falls through (Q42), so the phone is never offered the CF-fronted path the PC
has. That is a chain-policy difference, not a radio difference, and it is the most likely reason the same network behaves differently on the two
machines. Honest limit: this log cannot prove that office DPI cut those five flows — nothing in it identifies the cutter. The discriminating experiment
is cheap: set `cfDomains` to the user's own working Worker and re-run; if the early burst disappears under `via=CF_WS`, the Telegram-domain path is what
gets cut.

**The "+25 s" theory is now contradicted, not merely unproven.** Failures land at `dur=563ms..6443ms`; healthy sessions run 1.2–39 s with no clustering
at any fixed period; nothing in this log repeats at ~25 s. Together with §I.5 (upstream sends no unsolicited PING), the claim that cuts happened
"exactly every 25 s because of our `pingInterval(25s)`" now has no support in either device log, and `dur=` — added precisely to make it falsifiable —
has falsified the fixed-period part. Q43's substance is unchanged: dropping `pingInterval` on the base client removed OkHttp's only dead-peer detection
(~50 s via a missing pong), so a silently black-holed flow is now found by TCP timeout instead; and for `CF_WS`, whose peer is a Cloudflare Worker where
pings are normal, their absence is a real if still unmeasured regression.

**What to run next.** (i) the mutation check at `868620b`; (ii) DoD (2) — Wi-Fi CT-I04-3.1 items 1-4 with a ≥5 MB download and the DPI stop/start
continuity check — without `adb uninstall` between runs, so the secret stays stable; (iii) the `cfDomains` experiment above, which is also the first
real exercise of the CF_WS contour; (iv) DoD (4) on a 443-blocking Wi-Fi, for the first `via=H2_MEDIA, down>0` evidence.

### I.10 Parity verdict: why the phone is behind the PC, what is actually broken, and how to prove it (2026-12-02, logs 17:13 and 17:17)

**First, the `HANDSHAKE_REJECTED` question is settled by the user's own logs, and the user's objection is right in substance.** The workflow is: install,
then press "Подключить Telegram", which fires `config.toTelegramProxyUri()` = `tg://proxy?server=127.0.0.1&port=1443&secret=dd<hex>` (`MainActivity.kt:317`,
with the same string copied to the clipboard at `:324`). So the current secret *is* delivered every time. The 14 rejections are therefore not a forgotten
step but the **window between a fresh install (new random secret) and Telegram applying the deep link**. Three facts from the pasted logs pin this down:

- the 15:56 log (with 14 rejections) and the 17:13 log (with **zero** rejections) share **PID 5834** — the same process, so no reinstall happened between
  them; the listener merely re-bound at 17:13:50;
- the 17:17 log is a new process (**PID 14102**) after "restarted everything except the phone", and again has **zero** rejections — the persisted secret
  survived, so Telegram's configuration stayed valid;
- rejections therefore appear only in the ~1.5 s after a fresh install, exactly as a stale-secret window predicts, and the first accepted session follows
  the last rejection by ~1.1 s (the time a deep-link handover takes).

The mechanism claimed in §I.9 stands; the framing "your `adb uninstall`" was incomplete — the user's normal workflow closes the window in about a second.
What remains is a **product defect, not a user error**: during that window Telegram retries 14 times in 1.2 s and the user sees nothing at all. The app
knows (it counts `close_handshake_rejected`) and stays silent. Escalated as `Q46`.

**The parity verdict.** The user's goal — TG bypass on Android at least as good as upstream `tg-ws-proxy` on the PC — is currently unreachable **by
policy, not by transport quality**, and the logs prove which policy is missing:

1. Every session in all three logs is `via=DIRECT_WS`. `H2_MEDIA` and `CF_WS` are never *attempted* (no `via=` value other than `DIRECT_WS` ever appears),
   although `h2MediaEnabled = true` and 20 default CF domains decode from `UPSTREAM_CFPROXY_ENC` (`TgRelayConfig.kt:112-119`).
2. The reason is the ladder in `TgUpstreamTransport.kt:95-175`: `DIRECT_WS` is tried first; `H2_MEDIA` only when `isMediaDc && h2MediaEnabled &&
   !cfBalancer.isEmpty()`; `CF_WS` only after `DIRECT_WS` **fails to connect**; `DIRECT_TCP` last. A successful WS *handshake* returns immediately and even
   clears any cooldown (`directWsBlockedUntil.remove(dcIdx)`, `:113`).
3. Consequence in a blocking network: when the TLS+WS handshake to `kws{dc}[-1].web.telegram.org` completes but the flow is cut mid-transfer, the ladder
   has no signal at all (Q42), so it picks the same route forever. The PC never has this problem because the user's Telegram talks to a **Cloudflare**
   endpoint (upstream `tg-ws-proxy` is CF-fronted) and never touches `kws` directly.
4. The device data shows exactly that shape: the 15:56 run had seven mid-stream cuts (`EOFException`), the 17:13 run had one cut **after 184 KB
   downstream** (`dc=2, up=37590B, down=184303B, setupMs=451, dur=5271ms`), and the 17:17 run had none. Failure rate varies run to run on the same
   network — which is why any remedy based on a raw consecutive-failure count is wrong (already recorded in Q42).

**What is missing or wrong in the code, concretely.**

- **M1 — no mid-stream feedback into route selection (policy, Q42, blocking).** `directWsBlockedUntil` is set only when `connect()` throws
  (`:116-118`) and cleared on any success (`:113`). Upstream parity is the opposite shape: `pool.py` `FAILURE_COOLDOWN = 60` and `cf_h2.py`
  `DOMAIN_COOLDOWN = 30.0` cool a lane after failures, not only after connect errors.
- **M2 — no stall or dead-peer detection on `DIRECT_WS` (Q43, blocking).** The base client has `connectTimeout(8s)`, `readTimeout(0)` and **no**
  `callTimeout`/`pingInterval` (`TgWsTransport.kt:46-57`), and the session sets `clientSocket.soTimeout = 0` after the handshake
  (`TgRelaySession.kt:207`). A silently black-holed flow therefore never terminates: no session line, no timeout, and — because a live WebSocket holds a
  dispatcher slot for its whole lifetime — each one permanently consumes a slot of `maxRequests = 128`. Upstream bounds its lanes with
  `REQUEST_TIMEOUT = 65.0` and `SETUP_TIMEOUT = 8.0` (`cf_h2.py:26-42`). This is the single most likely source of "works on PC, hangs on phone" UX
  reports, and it is still unmeasured.
- **M3 — a configuration the transport cannot serve (dormant, escalated as `Q44`).** `validate()` accepts any well-formed `fakeTlsDomain`
  (`TgRelayConfig.kt:169-172`) and `linkSecret()` then emits an `ee<secret><domainHex>` secret (`:20-24`). Telegram answers an `ee` secret by speaking
  **fake-TLS** — a real TLS ClientHello — while the relay's only handshake parser is obf2 (`TgRelaySession.kt:190` → `MtprotoObf2.parseClientInit`, tag
  must be `0xefefefef`/`0xeeeeeeee`/`0xdddddddd`). No fake-TLS termination exists anywhere in `app/src/main` (the only other `fakeTls` hit is an unrelated
  ByeDPI CLI JSON key). So that configuration would reject **every** connection with `Unsupported MTProto protocol tag` — the same log signature as a stale
  secret, and equally silent. It is not reachable from the UI today (no layout field; `MainActivity.kt:342` only preserves the value), which is why nobody
  has hit it yet.
- **M4 — telemetry too thin to decide anything (diagnostics, cheap).** `TgStats.recordOutcome` yields `sessions_total`, `close_<cause>`,
  `via_<kind>`, `via_<kind>_<cause>`, `bytes_up`, `bytes_down` (`TgStats.kt:21-34`) — enough to prove the ladder never escapes — but there is **no**
  counter for mid-stream failures per route, none for handshake-rejection reasons, and the summary is emitted **only when the accept loop ends**
  (`TgRelayService.kt`, `finally` of the listener block). Field evidence is therefore one line per session and one aggregate at shutdown.
- **M5 — a stale comment that now contradicts evidence.** `TgWsTransport.kt:48-56` still says a device session "suggested Telegram's kws endpoint cuts the
  TCP flow at ~+25 s" and calls the claim UNPROVEN. Two device logs with `dur=` now contradict the periodicity (cuts at 0.56–6.4 s, healthy sessions
  1.2–39 s, no clustering), so the comment misleads the next reader. Fixed in this commit (comment only).

**How to check it efficiently — five steps, cheapest first, each with a falsifiable prediction.**

1. **Aggregate telemetry, zero code, 30 s.** Turn the TG proxy off in the app; the shutdown path logs one `TG stats summary:` line. Prediction if M1 is the
   real gap: `via_direct_ws ≈ sessions_total`, `via_cf_ws` and `via_h2_media` absent, `close_upstream_error > 0`, `close_client_eof` dominant. If instead
   `via_cf_ws` is non-zero, the ladder *is* escaping and this whole analysis is wrong — that is what makes the step worth doing first.
2. **Point `cfDomains` at the Worker the PC already uses, zero code.** This does not by itself change the route (the handshake still succeeds), but it makes
   step 3 meaningful and tests that the 20 default domains are not the reason CF_WS is unreachable. Prediction: no visible change in `via=` until step 3.
3. **One debug seam to pin the route (small, test-only, no policy change).** Add an optional `preferredRouteOverride: TgTransportKind?` to `TgTransportChain`
   that skips the rungs above the pinned kind, plumb it from settings, and run three 5-minute sessions on the same Wi-Fi: pinned `DIRECT_WS`, pinned
   `CF_WS`, pinned `H2_MEDIA` (media DC only). Compare `close_*` and `bytes_down` distributions. This is the only experiment that separates "route quality"
   from "everything else", and it is what Q42/Q45 need to be decided on data instead of argument. It must be a test seam: it changes no default behaviour.
4. **Simulate the policy before building it, zero device.** Extend `notes/tg-transport-model.py` with the observed cut distribution (five cuts inside 16 ms,
   one cut after 184 KB, runs with zero cuts) and compare candidate remedies: raw consecutive count, windowed count with a ~1 s correlation guard, and
   bytes-transferred-weighted evidence. Prediction: the raw count blocks a healthy route in the 15:56 trace within one burst, the windowed variant does not.
   This is the cheapest way to choose Q42's remedy and it needs no hardware.
5. **Measure M2's cost directly, one device, ~10 min.** Start a large download over `DIRECT_WS`, then black-hole the flow without closing it (router/AP
   client isolation, or drop the uplink while keeping the association). Prediction with today's code: **no session line ever appears** and the slot stays
   occupied; the session only ends when Telegram gives up. That number — how long a dead flow is held — is exactly what Q43 says nobody has measured, and it
   is what a stall watchdog's timeout would have to beat.

**What this review will not do without a decision.** M1 and M2 are the two changes that would actually close the parity gap, and both are blocked questions
(Q42, Q43) whose remedies change contracts (`CT-I04-4.4` fixes the ladder order; `CT-I04-4.2a` fixes the shared base client). The user's stated goal — RF
bypass at least as good as the PC — additionally implies a policy the current contracts do not express at all: whether the ladder order should depend on
persisted per-network route memory or on an explicit "bypass blocking" intent rather than always trying `DIRECT_WS` first. That is escalated as `Q45`
(blocking) instead of being guessed, because choosing it wrongly would make the app slower on every unblocked network in order to survive blocked ones.

### I.11 A second network where the ladder works: 44 sessions, `CF_WS` 28 / `H2_MEDIA` 16 / `DIRECT_WS` 0 (guest Wi-Fi, 2026-12-02 17:26–17:30, build `9bc2c06`)

This is the first field evidence that the CF contour and the H2 media contour run at all, and it re-scopes §I.10: on a network where `DIRECT_WS` **cannot
connect**, the ladder falls through exactly as contracted. Aggregates computed from the pasted log (44 rows tabulated, not estimated): `via` = CF_WS 28,
H2_MEDIA 16, DIRECT_WS **0**; `close` = CLIENT_EOF 32, LOCAL_ERROR 7, UPSTREAM_ERROR 5; **20.38 MB downstream** (H2_MEDIA 19.94 MB = 98%, CF_WS 0.44 MB)
and 0.58 MB upstream; largest transfers 5.03 / 3.80 / 3.08 / 2.87 / 1.41 MB, all H2_MEDIA. DC mix includes text DCs 1/2/4/5 and media DCs −2/−4.

**Finding A — `callTimeout(65s)` is not upstream parity, and it is killing multi-megabyte media downloads. The most serious defect in the log.** Two H2_MEDIA
sessions died with `error=u2c: H2 media stream failed: timeout` at `dur=65382ms` and `dur=65761ms`; two more died **13 ms apart** at `dur=66730ms` and
`dur=66743ms`, both `setupMs=147` (so both calls started at the same instant), both `dc=-2`, carrying the run's two largest transfers (**3.80 MB and
5.03 MB**), with `error=u2c-local: Broken pipe`. The coherent reading: both calls hit the same 65 s call timeout simultaneously, the failure path closed the
channel (`TgH2MediaTransport.kt:132-141`, `:157-168`), Telegram saw the stream stall and hung up ~1.7 s later, and the u2c pump's next write to the dead
client socket produced `Broken pipe`. Supporting rather than weakening this: the 2.87 MB session that **survived 107 s** must have been served by several
calls each inside 65 s.

The parity claim behind that timeout does not hold, and it was checked against the real upstream sources rather than the contract's citation. `cf_h2.py:31-33`
defines `DOMAIN_COOLDOWN = 30.0`, `REQUEST_TIMEOUT = 65.0`, `SETUP_TIMEOUT = 8.0`, and `cf_h2.py:635` applies them as
`httpx.Timeout(REQUEST_TIMEOUT, connect=8, pool=REQUEST_TIMEOUT)` on `httpx[http2]==0.28.1` (`pyproject.toml:40`). In httpx the first positional argument is
the **default for read, write and pool** (`httpx/_config.py`, `class Timeout.__init__`), so upstream runs read = 65 s, write = 65 s, connect = 8 s. httpcore
then applies that `read` value **per network read**: `_async/http2.py:434-441` does `timeout = timeouts.get("read", None)` and
`await self._network_stream.read(self.READ_NUM_BYTES, timeout)` inside the receive loop (`_async/http11.py:174`, `:200` do the same per received event). So
upstream's 65 s is an **idleness bound re-armed on every chunk**, and neither httpx nor httpcore has any whole-call timeout at all. OkHttp's `callTimeout`
bounds the entire call including the response body, so `TgWsTransport.kt:70` is *stricter than the parity CT-I04-4.2(a) claims* — the contract cites
`cf_h2.py:31-32` for a `callTimeout(65, SECONDS)` that upstream does not have, so the contract itself needs revision, not just the code. Consequence: a single
media response too large to deliver in 65 s is cancelled regardless of progress, whereas a stalled request would already die at 65 s of silence under
`readTimeout` alone. Escalated as **Q47 (blocking)** — DoD (2) and (3) each require a **≥5 MB download**, and the two largest transfers in this run died at
exactly that ceiling; on any link slower than ~640 kbit/s for one 5 MB response the DoD is unreachable as configured. Dropping `callTimeout` and keeping
`readTimeout(65s)` is therefore not a relaxation but the faithful port.

**Finding B — a negative result: upstream does *not* recover in-session either, so Q39's premise is wrong and the four lost sessions belong to Finding A
alone.** The natural reading of those four deaths is "upstream would have survived them". It would not, structurally. Verified in v1.12.0: `_fail`
(`cf_h2.py:352-361`) sets `closed = True`, drains the queue and pushes the error; `bridge_h2` (`:945-1001`) runs `upload()`/`download()`/`channel._recover()`
under `asyncio.wait(…, FIRST_COMPLETED)`, cancels all three, and always ends with `finally: await channel.close()`; `do_fallback` then does `return True`
(`bridge.py:171-172`), and the per-connection handler logs `"fallback closed"` and returns (`tg_ws_proxy.py:334-340`). So a mid-stream H2 failure ends
upstream's client connection exactly as it ends our session — there is no re-bridge and no in-session route switch. What upstream genuinely has and we lack is
narrower: (i) when `channel.transport_error` is set it writes a **native 4-byte MTProto error** to the client before the bridge ends (`:988-990`, the class
whose docstring is *"An endpoint error that the native client must receive, not just EOF"*, `:84-85`) — but that path is for `_MTProtoTransportError`
(HTTP 403/404/429/444, negative payload), which CT-I04-4.2(e) already mandates, so parity; (ii) the **replay engine** — `_recover` (`:536-575`) re-sends
overdue requests on the same channel with `REPLAY_IDLE_SECONDS=1.0`, `REPLAY_REQUEST_SECONDS=3.0`, `REPLAY_MAX_AGE=30.0`, `REPLAY_HISTORY_BYTES=64 KiB`,
`REPLAY_HISTORY_PACKETS=16`, `MAX_CHANNEL_REPLAYS=2`, `REPLAY_SLOT_SECONDS=30.0`, `REPLAY_RETRY_SECONDS=2.0`, `REPLAY_MAX_ATTEMPTS=3` — already recorded in
our tree as deferred **P2.10** (`TgRelaySession.kt:348-349`); (iii) a 30 s domain cooldown on `httpx.HTTPError`/`OSError` (`:799-801`), for which our
`onRouteFailure` is the equivalent. Since a per-read idleness bound would never have fired on a 5 MB response that keeps arriving, and a truly stalled request
dies at 65 s in both implementations, **all four sessions are attributable to the `callTimeout` deviation** — which is why Q47 is the actionable one and why
Q39 should be re-scoped from "add in-session fallthrough" (not parity) to "port the replay engine P2.10, or don't".

**Finding C — 39% of sessions pay ≥2 s of setup, because a route that never works is re-probed forever.** `setupMs` median 586 ms, but 17 of 44 sessions
≥2 s, 11 ≥5 s, maximum **13 179 ms** (`dc=-2, H2_MEDIA, up=80B, down=0B` — it then lived 12 ms and the client closed it, i.e. Telegram gave up), totalling
**88.1 s of cumulative setup delay in a 3.5-minute window** (~5 slow setups/min, matching the six DCs in play). The cost is `TgWsTransport.kt:141-156`
burning one `wss://kws{dc}.web.telegram.org` attempt for text DCs and **two** for media DCs (`kws{dc}-1` then `kws{dc}`) under an 8 s connect timeout before
the chain falls through, and `DEFAULT_DIRECT_WS_COOLDOWN_MS = 60_000` per `dcIdx` (`TgUpstreamTransport.kt:217`) expiring every minute so the probe is
re-paid indefinitely. Nothing remembers that this network has no `DIRECT_WS` at all. This is the quantified cost side of **Q45** and the strongest argument
for its options (b)/(c) over (a)/(d).

**Finding D — idle `CF_WS` sessions are cut at ~94–131 s, and the reason is a ping that was removed for the *other* route.** All three CF_WS
`UPSTREAM_ERROR` sessions are `WebSocket stream failed for cf-ws:dcN:plain: EOFException` at `dur` = 94 059 ms, 94 819 ms and 131 458 ms with almost no
traffic (`down` = 98 B, 103 B, 772 B); a busy CF_WS session lived 128 s and ended `CLIENT_EOF` with 217 KB. The cut correlates with **idleness**, not age —
the number Q43 said nobody had measured. Two of the three landed within 0.8 s of each other at ~94 s, consistent with an edge or middlebox idle policy in the
90–100 s range; the log cannot attribute it and this sandbox cannot reach Cloudflare's documentation, so that attribution stays a hypothesis.

The history makes it actionable. The base client used to have `.pingInterval(25, TimeUnit.SECONDS)`; commit `3fb3707` removed it with the justification
*"Telegram kws\*.web.telegram.org/apiws drops connections with EOFException on unsolicited WebSocket PING frames (observed at exact +25s intervals)"* —
evidence specific to the **`DIRECT_WS` peer**. But `TgTransportResources.httpClient` is shared by every WS route, so the same removal also silenced
**`CF_WS`**, whose peer is not Telegram but the user's Cloudflare-fronted tg-ws-proxy — a peer that answers pings, and exactly the peer for which an idle
timeout is the known failure mode. Two consequences. First, CT-I04-4.2(a) is **stale**: it still asserts "The base client in `TgTransportResources` … keeps
`readTimeout(0)` + `pingInterval(25s)`", false since `3fb3707` — the same class of defect as M5, and it needs an explicit contract revision rather than a
silent edit because it states what the implementation must do. Second, Q43's remedy is now evidence-backed from both sides: pings measurably hurt on kws, and
their absence coincides with idle CF_WS cuts, so the only configuration satisfying both is **route-scoped keepalive** — a second derived client with
`pingInterval` for CF_WS only, leaving the kws path silent as parity requires. Upstream is silent toward Telegram for the same reason (`raw_websocket.py`
builds only OP_BINARY/OP_CLOSE/OP_PONG), but its CF-fronted WS rung is a *client* toward the Worker, a different peer class from kws.

**Finding E — the run is on cleartext `ws://`, and our scheme preference diverges from upstream in five specific ways.** All three CF_WS failures carry the
`:plain` label that `TgWsTransport.kt:160`/`:171` append only when `secure = false`, so the generation-scoped preference had flipped to cleartext and the CF
contour then worked over `ws://` — the mechanism CT-I04-4.3c/P2.2 describes, and what made this network usable. Reading upstream's actual implementation
(`cf_websocket.py:19-98`) shows the port is not faithful here: (1) upstream **learns from successes** — `_cf_connection_stats.tls`/`no_tls` are incremented
only on a successful connect (`:95`, `:97`) and `cf_prefers_tls()` is `tls >= no_tls`, i.e. ties go to TLS — whereas ours **flips on a failure class**, and the
retry path defaults any first-attempt failure that is not a `WsConnectFailure` to TLS-class (`val isTlsClass = wsFail?.tlsClass ?: true`,
`TgWsTransport.kt:165`), so the trigger is broader than "TLS actually failed" (D4's `isDnsResolutionFailure` narrowed one case, not this default);
(2) upstream **alternates the scheme per attempt inside one dial sequence** (`use_tls = secure and (tls_first != bool(timeouts % 2))`, `:52`), while ours
commits to one scheme for a whole generation and only tries the other on a TLS-class failure; (3) upstream cools **per `(domain, scheme)`** for
`CF_TIMEOUT_COOLDOWN = 30.0` (`:19`) on timeouts only and clears it on any other outcome (`:70-73`, `:91`), while our `TgRouteHealthStore` has no scheme
dimension; (4) upstream **gates the H2 media rung on `cf_prefers_tls()`** (`bridge.py:165`) — so with cleartext winning it would not have attempted H2 at
all, whereas our port tried it 16 times and moved 19.94 MB, meaning this divergence is what made the run succeed; (5) upstream escalates connect timeouts
`CF_CONNECT_TIMEOUTS = (3.0, 3.0, 5.0, 5.0, 10.0)` capped at 10 s (`:20`, `:65`), while ours is a flat 8 s. `DIRECT_WS` never tries cleartext in our port
(`:141-156` hardcodes `wss://`), so the preference only ever affects the CF and H2 contours. On a TSPU-filtered network cleartext port-80 traffic is the
easiest to classify and block, so a sticky global flip is a bypass liability even though it rescued this run. Escalated as **Q49** (non-blocking), with (1) and
(3) as the substantive gaps.

**Finding F — `LOCAL_ERROR` is absorbing benign client hangups.** All seven `LOCAL_ERROR` sessions (16% of the run) are H2_MEDIA on `dc=-2` with
`u2c-local: Broken pipe` — Telegram closing the local socket while we wrote — including the two Q47 cases and five sessions where the client simply went away
mid-download (0.78–3.08 MB each). Every IOException on the client-facing socket is recorded as `LOCAL_ERROR` (`TgRelaySession.kt:286`, `:310`, `:426`,
`:448`) while a clean EOF is `CLIENT_EOF`, so `close_local_error` mixes benign behaviour with real defects and a reader of `TG stats summary:` cannot tell
them apart. CT-I04-4.1a requires a truthful close cause. Escalated as **Q48** (non-blocking). Upstream separates the same case explicitly: a client-side
write/read `OSError` becomes `_NativeDeliveryError` and is logged at **debug** as "native closed" (`cf_h2.py:946-949`, `:993-994`), i.e. normal, not an error.

**Finding G — one more parity divergence, latent in this log.** CT-I04-4.2(c) mandates `tryAcquire(8_000, MILLISECONDS)` for the in-flight slot semaphore
(`TgH2MediaTransport.kt:402` `DEFAULT_SLOT_ACQUIRE_TIMEOUT_MS = 8_000`), citing upstream; upstream actually bounds its capacity waits with
`asyncio.wait_for(…, REQUEST_TIMEOUT)` = **65 s** (`cf_h2.py:387` channel capacity, `:667` lane capacity). Our admission bound is therefore ~8× stricter. It
cost nothing here — no `H2 media slot timeout` appears in the log — but under heavier concurrency we would fail a request upstream would have queued.
Recorded for completeness; not escalated separately, since its remedy (raise to 65 s) is a one-constant change that can ride with Q47's decision.

**What this run proves about parity.** On a network that blocks the direct route the app does what the PC does: it reaches Telegram through a
Cloudflare-fronted contour and moves real volume — 20.38 MB in 3.5 minutes, including a 2.87 MB media download over 107 s and a 217 KB text-DC session over
128 s. The gap to parity is no longer "the CF contour never engages" (§I.10, true on the first network) but a set of quantified, mostly single-line defects: a
whole-call timeout upstream does not have, killing the largest downloads (A); a keepalive removed for one route's benefit and missing on the route that needs
it (D); a scheme preference that learns from the wrong signal and lacks a scheme dimension (E); a recurring multi-second setup tax for re-probing a dead route
(C); plus two reporting defects (F, G). One earlier belief was retired by this pass: in-session fallthrough is **not** a parity requirement (B), which removes
work rather than adding it. Note the symmetry with §I.10 — the two networks exercise disjoint halves of the design, so neither run alone can validate the
ladder, which strengthens verification step (iii) of §I.10's plan.

## J. Index

- Plan: `increments/increment-04-tg-contour.md:121-152` (contracts, steps, ordering, out-of-scope).
- Escalations: `notes/open-questions.md` — `Q39` (blocking row 18), `Q40` (blocking row 19), `Q42` (blocking row 20, mid-stream `DIRECT_WS` feedback), `Q43` (blocking row 21, keep-alive after `fb5a5df`), each with a full section at the end; `Q41` (non-blocking row 44, 3xx on POST).
- Prior adversarial idea review (P0.1…P2.12 and the nine user ideas): `notes/adversary-review-tg-transport-ideas-2026-12-01.md`.
- Build/source provenance: `§I.6`, `.github/scripts/run_usb_dogfood.ps1` (hardened here), `.github/scripts/publish_android_test_logs.py:224-311` (the repository standard).
- Device selection, the `emulator-5554` failure and the first compile evidence: `§I.7`.
- First execution of the full gate on the host, its compile failure and both fixes: `§I.8`, `run-logs/20261202T113647Z-8a4ed4d8e764` (`91124c7`).
- Green gate on the host (111 tests, 0 failures, 0 skipped; lint 0 errors) and the second office Wi-Fi device log: `§I.9`, `run-logs/20261202T114632Z-9bc2c06d903c` (`ac9afb5`).
- Parity verdict, the settled `HANDSHAKE_REJECTED` question, five code gaps (M1-M5) and a five-step verification plan: `§I.10`, `Q44`, `Q45`, `Q46`.
- A network where the ladder works (44 sessions, CF_WS 28 / H2_MEDIA 16 / DIRECT_WS 0, 20.38 MB down), seven findings A-G, and the upstream check that retires Q39's in-session-recovery premise: `§I.11`, `Q47`, `Q48`, `Q49`.
- Upstream parity references: `Flowseal/tg-ws-proxy` v1.12.0 `proxy/cf_h2.py:26-42`, `:352-361`, `:484-490`, `:734-772`, `:794-801`; `proxy/utils.py:25-27`, `:64-69`; `proxy/default_config.py:17`; `proxy/pool.py` (`PER_DC_LIMIT=1`, `FAILURE_COOLDOWN=60`).
