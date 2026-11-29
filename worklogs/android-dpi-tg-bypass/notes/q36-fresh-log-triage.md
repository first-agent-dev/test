# Q36 — Fresh Android failure bundles: evidence and next diagnostic pass

Bundles merged from the active branch's remote log-only commits (`d5db195` through `b72f9a7`): `20261129T190100Z-1858decffda1`, `20261129T190310Z-d5db19599b93`, `20261129T190429Z-b2eac3ecfc09`, and `20261129T190716Z-46080d660a2f`.

## Evidence established

- Recovery fails in `DpiRecoveryAcceptanceTest#restorePriorStateOnEveryTerminalPath` at the explicit-import last-good assertion. The two calls to the isolated native validator are both recorded as successful (`status=0`, response accepted), including the second call after `-s 4` / `next-start.example` was entered. This proves native validation was reached; it does **not** show whether the UI callback was discarded, whether `SharedPreferences.commit()` ran, or what was persisted after the second import. The current test failure message did not print those values.
- VPN baseline fails at the second negative probe call (`DpiVpnAcceptanceTest.kt:156`), after the positive probe at line 134. The HTTP fixture's test-UID evidence records two prior preflight requests (`/not-vpn-check` -> 404 and `/vpn-check` -> 200), then two `/vpn-check` -> 200 requests during the VPN baseline. No active-VPN `/not-vpn-check` request is recorded. Therefore, at minimum, the negative-path request did not reach the fixture as expected. The captured system log has two probe Activity display events, but no app-level request/intent/result traces; it does not establish whether `am start` reused an Activity with stale extras, whether the HTTP probe completed and broadcast, or whether the receiver got it.
- The baseline timeout is not evidence that broadcast delivery alone is broken: the expected negative request itself is absent, and the fixture saw a successful `/vpn-check` instead. A wrong-path request and a result-delivery timeout are distinct observations requiring correlation by request ID.
- The full I02 gate stopped at this baseline. Mutation checks were **not** reached or passed. No selector, oracle, or timeout has been weakened.

## Scope of this diagnostic patch

Only add bounded diagnostic evidence, with no change to runtime behavior or acceptance thresholds:

1. Debug-only import traces identify stale callback discard vs validation completion and whether the last-good preferences commit succeeded. They log no argv contents.
2. The recovery assertion reports the prior/current string-set and JSON snapshot plus active/preview/validation UI text while keeping the existing assertion and deadline.
3. The test-only VPN Activity reports request ID/path on creation/reuse/foreground lifecycle, probe start/result publication, and completion metadata; it never logs the HTTP response body.
4. The VPN test reports requested path/request ID, shell launch output, receiver deliveries, and timeout cleanup. These correlate the test's expected request to the Activity and fixture logs without relaxing the oracle.

## Diagnostic checkpoint implemented

The diagnostic-only changes add `PresetImport` debug traces for callback-discard/completion/commit outcome, richer recovery failure state (both persisted representations and relevant UI labels), and `VpnTrafficProbe` / `VpnAcceptanceProbe` request-ID/path/lifecycle/result correlation. No acceptance selector, oracle, timeout, mutation target, or production behavior was changed; the only production-source difference is debug-build logging with no argv values.

Local verification: `python3 -m unittest discover -s worklogs/android-dpi-tg-bypass/acceptance/tests -p 'test_*.py' -v` passed 99/99; `python3 -m compileall -q .github/scripts worklogs/android-dpi-tg-bypass/acceptance` and `git diff --check` passed. Android/Gradle compilation could not run in this sandbox because neither `JAVA_HOME` nor a `java` executable is present. This diagnostic patch still needs Android compilation and fresh device execution from the user's Windows runner.

## Fresh run `20261129T193013Z-59bdad3d5bb5`

The new request-ID/lifecycle traces show the test-UID Activity receives the correct `/not-vpn-check` extras on the negative VPN path, sends an HTTP 404 result for the matching request ID in 578 ms, and the instrumentation receiver delivers that same ID. The active VPN baseline and restored-source selector both pass. The exact VPN producer-removal and start-caller-bypassed mutation checks are killed for their intended reason; the VPN mutation gate passes. This supersedes the earlier VPN timeout/path anomaly for this run. It does not validate a prior failing bundle retroactively.

The full JUnit XML collected 18/18 required selectors with 0 skipped/errors and 1 failure: `restorePriorStateOnEveryTerminalPath`. `PresetImport` logs show both imports returned `Accepted` and `last-good-commit committed=true`; the failure snapshot has previousSet equal to currentSet, both holding `-s 4` / `next-start.example`, and the UI says `split(offset=4)` accepted. Thus this is not a validator or SharedPreferences commit failure.

Root cause established: `startBaselineProxy()` waits only for the non-unique label `hostlist 1 domain(s)`. Since the preceding emulator run persisted a different config with the same one-domain label (`next-start.example`, split 4), the wait can complete immediately before the current `-s 2` / `baseline.example` Import finishes. The test snapshots that stale last-good as `initialLastGood`; later it explicitly imports `-s 4` / `next-start.example`, which correctly commits the same argv already in that snapshot, so the assertion expecting a change fails. This is a stale-state/synchronization defect in the acceptance setup, not a product persistence defect.

Correction applied in `DpiRecoveryAcceptanceTest`: wait for the unique `split(offset=2) · hostlist 1 domain(s)` baseline label, which is updated only after persistence, and assert that captured last-good argv contains the expected split and baseline hostlist before starting the Proxy. The subsequent `-s 4` explicit Import must still change the persisted argv, while existing runtime-vs-last-good independence and terminal recovery assertions remain unchanged. The acceptance assertions and timing limits are retained or made more specific; nothing is skipped or weakened.

After the correction, host-side acceptance tests pass 99/99, Python compile checks pass, `git diff --check` passes, and a focused static assertion verifies the unique baseline markers plus the existing explicit-import oracle. Android compilation/instrumentation cannot run in this sandbox (no Java runtime); the Windows runner must compile and exercise the correction.

The overall full gate is still **not green**: the 18-selector suite had one recovery failure. The VPN mutation gate passed, but recovery-specific mutation/edge-kill evidence is not present in this run. Emulator resource capture reported no ANR, substantial I/O pressure, and denied CPU/memory pressure reads; these are contextual and are not the identified recovery cause.

## Required next evidence

Run the full Windows I02 gate after this targeted synchronization fix. Confirm all 18 selectors pass; verify the wrapper reaches and passes its configured mutation stages. Keep Q34/Q35 contracts, all oracles and deadlines unchanged. This checkpoint does not claim the full I02 gate or any unrun recovery mutation gate has passed.
