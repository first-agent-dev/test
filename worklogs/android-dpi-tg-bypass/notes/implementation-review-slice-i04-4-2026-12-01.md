# Implementation review — SLICE-I04-4 (TG transport hardening)

- **Reviewed tree:** branch `arena/7f2363ac-test`, commits `569d117`…`868620b` (10 implementation commits plus 6 test-log commits), built directly on the reviewer's plan commit `1011a2b`.
- **Reviewed against:** `increments/increment-04-tg-contour.md` (CT-I04-4.1…4.5, STEP-I04-4.1…4.6), `invariants-and-contracts.md` (INV1/INV3/INV6/INV7), `ledger.md` (`E293`), `roadmap.md` deferred table, `notes/adversary-review-tg-transport-ideas-2026-12-01.md` (P0.1…P2.12), upstream `Flowseal/tg-ws-proxy` v1.12.0 (`proxy/cf_h2.py`, `proxy/utils.py`, `proxy/pool.py`, `proxy/default_config.py`) and OkHttp `parent-4.12.0`.
- **Date:** 2026-12-01. **Reviewer role:** senior engineer accountable for this code in production.
- **Verification limitation (read first):** this sandbox has **no JVM, no Kotlin compiler and no Gradle** (`which java javac kotlinc gradle mvn` → all absent). Every fix in §G is therefore **UNVERIFIED by execution**: it was reasoned line by line, checked for brace/paren balance, symbol resolution against existing call sites, and import ordering, but not compiled or run. The only executed test evidence in this review is theirs (§E). Nothing here may be reported as "tests green".

## Verdict

| Area | Verdict |
|------|---------|
| Contract coverage CT-I04-4.1 / .2 / .4 / .5 | **Substantially met**; verified in source line by line (§A) |
| Contract coverage CT-I04-4.3 | **Partially met**; items (a)-(c) correct, item (d) implemented as an ineffective probe — root cause was the contract text itself (§B D1, §C) |
| Honesty of committed evidence | **Good**: run manifests carry `source_commit`, `source_tree_clean`, `tracked_diff_sha256`; a genuinely RED run was committed rather than hidden (§E) |
| Test sensitivity | **Mixed**: 24 of 27 tests are mutation-sensitive; one fixture edit blinded the suite to a real product race (§D) |
| Diff minimalism / dependency order | **Good**: steps landed in plan order 4.1→4.5, each with its own green run-log; source delta 13 files `+2086/−147` |
| Device evidence (STEP-I04-4.6) | **Not started**: EVIDENCE-GAP open; `RM-android-bypass-I04` must not be marked COMPLETE |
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
- **Added by this review (4 tests, 27 → 31):** `terminationKeepsErrorWhenPumpsRaceAndNeverDowngradesAnErrorCause`, `dnsResolutionFailureIsNotTlsClassAndDoesNotFlipSchemePreference`, `protocolViolationsCoolRouteWhileNativeMtprotoErrorDoesNot`, `debouncedSwitchStillRecordsHandleSoLaterJitterIsIgnored`; plus one strengthened assertion in `TgDialBudgetTest` (typed `cancelled`) and one rewritten test in `TgRouteHealthIsolationTest`.

## E. Evidence audit

- **Their executed evidence is real and well-formed.** Six run-logs under `acceptance/run-logs/20261202T0*` each carry `run-manifest.json` with `source_commit`, `source_branch`, `source_tree_clean: true`, `tracked_diff_sha256`, a Windows/`emulator-5554` platform block and the exact Gradle command. The final one (`20261202T094246Z-4848cd2299bb`, `result = PASS`) covers 22 test classes / 105 tests / 0 failures / 0 errors / 0 skips across `testDebugUnitTest`, `lintDebug` and `assembleDebug`.
- **A RED run was committed, not hidden** (`20261202T083615Z-d6ff18b340bc`, `FAIL_OR_INTERRUPTED`). That is good practice and is what made D3 provable. How it was *responded to* is the defect (§B D3).
- **Artifact noise:** the six run-logs add 321 files / +56 252 lines, almost all `app/build/**` test-result payloads force-added despite `.gitignore:2` (`**/build/`). This is a pre-existing repo pattern (1 047 such files already tracked at `1011a2b`, 1 350 now), so it is not introduced here — but five intermediate logs for one slice is disproportionate. Recommendation: keep only the final green run-log per slice gate and stop committing `app/build/**` payloads. Not changed in this review: rewriting history or deleting other slices' evidence is out of scope and needs an explicit decision.
- **Host acceptance suite re-run by this review (the only execution evidence it could produce):** `acceptance/tests` under `pytest 9.2.0` gives `3 failed, 164 passed, 20 subtests passed` on this tree, and the **identical three test IDs** fail on a clean checkout of `868620b` in a separate worktree — so the review's edits add zero new failures. The three are `test_android_acceptance_runner.py::test_workflow_helper_preserves_selectors_logcat_and_exit_status`, `test_plan_consistency.py::test_emulator_startup_diagnostics_do_not_weaken_acceptance_gate` and `test_plan_consistency.py::test_i02_rc_release_requires_same_mutation_and_strict_android_gates`; the latter two fail on a missing `increments/increment-05-ux-automation-and-release.md`. Note for the next runner: the baseline recorded in STEP-I04-4.6 DoD (1) as "2 failures + 1 error" is the same three tests under an older pytest, which classified one of them as an error rather than a failure. The suite also writes stray `artifacts/test-gate-console/` and `acceptance/run-logs/<ts>/` directories; the local copies were deleted after the run.
- **Do not misread `run-logs/20261202T101343Z-868620bb28bb` (commit `fd094a2`) as a product failure.** It was published automatically by the platform's `Arena Android test log publisher` while this review ran: `command = bash .github/scripts/run_android_acceptance.sh`, `platform = Linux … glibc2.36`, `python = 3.11.2`, `android_serial = emulator-5554`, `result = FAIL_OR_INTERRUPTED`, `test_exit_code = 2`, `source_tree_clean = false`. Its single 100-byte console artifact contains only `::error::Unsupported ANDROID_ACCEPTANCE_PROFILE=q29-diagnostic,full (allowed: full, q29-diagnostic)` — a harness configuration error: the combined profile string is rejected before anything is built or tested. No Gradle, JVM or Android toolchain exists in this sandbox, so the Android gate could not have run here regardless. The commit is merged into this branch as-is (evidence is not rewritten) and is annotated rather than deleted.
- **Device evidence is absent.** STEP-I04-4.6's five binary DoD items are untouched: no Wi-Fi run with a ≥5 MB download, no cellular run, no 443-blocking Wi-Fi run showing `via=H2_MEDIA` with `down>0`, no DPI stop/start continuity check, no new `ledger.md` E-entry for the slice, no `e2e/parallel-contours.md` rows. The pre-existing gaps from STEP-I04-3.1/3.2 (multi-MB Wi-Fi+cellular downloads, the claimed `0xdd`/`0xee` tag swap, the 2.3/1.9/1.7 MB `http://` Nothing Phone (3a) result) also remain unevidenced — and the tag swap claim is contradicted by upstream `proxy/utils.py:25-27`, where the three tags match `MtprotoObf2.kt:9-11` exactly.
- **Consequence:** `RM-android-bypass-I04` must **not** be marked COMPLETE, and STEP-I04-4.3 is now formally re-opened (§C).

## F. Process review

- **Dependency order respected:** commits land STEP-4.1 → 4.2 → 4.3 → 4.4 → 4.5 in plan order, each followed by its own run-log commit, matching ORDERING at `increments/increment-04-tg-contour.md:150`.
- **Diff minimalism good:** 13 Kotlin files, `+2086/−147`; no unrelated refactors, no new modules, no speculative abstractions, no CI scripts. Two intermediate commits (`19b396d`, `1259e59`) are honest follow-up fixes to their own tests/findings.
- **Layering respected:** all new logic is headless JVM-testable Kotlin; `MainActivity` untouched; no `VpnService`, `requestNetwork` or `bindProcessToNetwork` anywhere in the slice (CT-I04-4.5c).
- **Generation/run-ID discipline respected:** scheme preference and verified-URL cache are generation-scoped, stale callbacks are rejected by handle comparison, and no READY/STOPPED-style state is reported after a failed cleanup in the paths reviewed.

## G. Changes made by this review — all UNVERIFIED (no JVM in sandbox)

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

## I. Index

- Plan: `increments/increment-04-tg-contour.md:121-152` (contracts, steps, ordering, out-of-scope).
- Escalations: `notes/open-questions.md` — `Q39` (blocking table row 18, full section at the end), `Q40` (blocking table row 19, full section at the end), `Q41` (non-blocking table row 44).
- Prior adversarial idea review (P0.1…P2.12 and the nine user ideas): `notes/adversary-review-tg-transport-ideas-2026-12-01.md`.
- Upstream parity references: `Flowseal/tg-ws-proxy` v1.12.0 `proxy/cf_h2.py:26-42`, `:352-361`, `:484-490`, `:734-772`, `:794-801`; `proxy/utils.py:25-27`, `:64-69`; `proxy/default_config.py:17`; `proxy/pool.py` (`PER_DC_LIMIT=1`, `FAILURE_COOLDOWN=60`).
