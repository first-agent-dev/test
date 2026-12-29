# SLICE-I07-23 — final adversarial disposition

## Scope and verdict

Review of the TG configuration, relay lifecycle, collision rotation, route cooldown/transport,
storm handling, shared shade notification and journal changes. The code review is complete for the
changes in the corrective `0.6.6-rc2` candidate. `v0.6.6-rc1` was published before the final
initialization-cleanup findings and remains untouched for history; rc2 supersedes it. Findings are
fixed below or explicitly retained as residuals; this document is not a device-acceptance claim.

## Confirmed findings and dispositions

| ID | Disposition |
|---|---|
| F1 — early probe could burn the DC slot without dialling | Fixed with claim-only-if-mine (`claimEarlyProbeFor`); chained TCP/WS regression witnesses are in `TgRouteCooldownTest`. |
| F2 — negative and positive DC keys used different slots | Fixed by sign-normalizing the early-probe slot key. |
| F3 — refused rotation could still look successful | `TgCollisionPolicy.closeCurrent` returns `Boolean`; refusal aborts the policy transition and preserves counters. The narrow persist-to-swap window remains documented and needs the device collision drill. |
| F4 — stale rotation could overwrite a newer run's config | Listener/config publication is token-guarded and the listener/config swap is serialized with run state. |
| F5 — a freshly minted busy port had no recovery path | Bounded same-secret mint re-pick is implemented; loaded configs still fail honestly. Cross-instance revision invalidation has a regression test. |
| PR-1 — rotation action was invisible when VPN owned the shade | The pending flag and immutable connect action are attached by both TG and VPN renderers. |
| PR-2 — candidate port above 65535 could crash binding | Candidate range is checked before bind/persist; counters remain untouched at the range edge. |
| F6 — A24/A26 selectors did not prove their claims | Selectors now name the real notification/held-socket instrumentation witnesses. Those tests have not been executed here. |
| H3 — journal rollup could lose data after directory deletion | Directory existence is rechecked/recreated before writes and rollup flushes; `rollupFlushRecreatesDeletedDirectory` covers a prior successful record. |
| H8 — legacy read errors could be mistaken for absence | Legacy reads are fail-closed through the adopter. |
| H9 — load state could be published out of order | `load()` publishes its state in the store critical section. |
| Final lifecycle review — rapid Stop→Start could let old cleanup clear the new run | Run acquisition/config/token publication is atomic; old accept cleanup retires shared flags only while its token still owns the run; resource snapshots are taken under `runLock`. |
| Final lifecycle review — initialization could leak after Stop/onDestroy or an exception | Run-local listener/transport/journal/pool/client/callback owners are released by an outer `finally`; global fields are cleared only by identity, and callback unregistration is identity-checked. |
| Final lifecycle review — transport/journal publication could race Stop/supersede | Transport and journal are published together under `runLock` only while the run token is still owned. |
| Final lifecycle review — accept could register a client after Stop's snapshot | Client registration and executor submission are token-checked and serialized under `runLock`; a losing accept closes only its own socket. |

## Explicit residuals / accepted limits

- The held-storm cap is a soft cap (`size` check then add), not an atomic hard cap.
- Collision policy holds its policy lock during bind/persist; this is a latency trade-off, not a
  claim of lock-free rotation.
- Route-decision coalescing is consecutive-duplicate based; per-second reject timestamps and the
  existing soft cap are informational limitations.
- An exported `MainActivity` can be asked to open the connect flow; this is the previously reviewed
  H7 hardening decision, not a new acceptance claim.
- A second failure result from listener cleanup remains possible as diagnostic noise.

## Verification at this revision

- `./scripts/test_local.sh`: Python **307/307**, mypy **31 source files**, JVM **511 tests, 0 failed,
  0 skipped**, closure **98 test files, 0 BROKEN**.
- Focused lifecycle/config/journal diagnostic: **80 tests, 0 failed, 0 skipped**.
- Android CI run **52521908106** passed for reviewed code commit `b02d14dc`. The release workflow
  separately requires a successful Android CI check for the exact rc2 tagged commit; its run is
  recorded in the repository checks. The manual API 35 emulator and diagnostics-publish jobs are
  not evidence for this RC unless separately dispatched and green.

## NOT RUN / remains open

Android instrumentation execution, hybrid-update and fresh-install drills, collision drills A24/A26,
physical-device validation, and real Telegram interoperability are **NOT RUN** in this sandbox.
The release is therefore an RC with the verification scope above, not a claim of full device
acceptance.
