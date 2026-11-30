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

## Required next evidence

Use the new bundle's request IDs and `VpnTrafficProbe` / `VpnAcceptanceProbe` / `PresetImport` lines to determine whether the Activity received `/not-vpn-check`, whether it published a result for the expected ID, and whether the target receiver delivered it. For recovery, distinguish callback discard, commit failure, persisted JSON/set mismatch, and UI state. Fix only after that evidence identifies the cause. Continue preserving Q34/Q35 contracts; keep all VPN/recovery mutation gates blocking. This checkpoint does not prove either acceptance failure fixed and does not claim any mutation gate passed.
