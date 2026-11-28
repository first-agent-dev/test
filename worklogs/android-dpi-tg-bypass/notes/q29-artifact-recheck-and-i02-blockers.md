# Q29 raw-artifact recheck and I02 blocker remediation

## Provenance and verdict

I re-opened `android-q29-diagnostic-46123780041.zip` from the repository and verified its SHA-256 is `e0c28fc275c4248dbc30ccd5c2a3212fd054057a42f031cb998bbcb9c375fb87`. Evidence below comes from the archive itself, not from the earlier ledger interpretation:

- `app/build/outputs/androidTest-results/connected/debug/TEST-test(AVD) - 17.xml`
- `app/build/outputs/androidTest-results/connected/debug/test(AVD) - 17/logcat-dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest-engineReportsReadyAfterSocksGreetingAndStopReleasesPort.txt`
- `artifacts/instrumentation-logcat.txt`
- `artifacts/window-focus-diagnostics.txt`
- `artifacts/emulator-resource-pressure.txt`

The XML collected exactly 3 tests: AppLaunch PASS (10.097s), HEV JNI smoke PASS (0.001s), and the lifecycle selector failed as an instrumentation ERROR (16.332s) with `RootViewWithoutFocusException` at `DpiNativeLifecycleAcceptanceTest.kt:72`; Espresso recorded `has-window-focus=false`. The per-test logcat places AppLaunch at 08:10:56.359–08:11:06.478, lifecycle at 08:11:06.627–08:11:23.161, and HEV smoke at 08:11:23.227–08:11:23.278. This is a focused diagnostic outcome, not a VPN or I02 acceptance result.

## What the logs establish

`instrumentation-logcat.txt` contains nine `ActivityManager: ANR in ...` events, all naming system packages rather than this app. Their associated ANR CPU-report windows place them during emulator startup, from 08:04:26 through 08:07:53—before the first selector at 08:10:56:

| Approximate ANR window | Process | Logged reason | Relevant ANR-time evidence |
|---|---|---|---|
| 08:04:26 | `com.android.systemui` | `SystemUIService`, waited 20,071 ms | load 12.59 / 3.72 / 1.31; CPU PSI some avg10 83.43; memory some avg10 0.51; I/O some avg10 28.31 |
| 08:05:13 | `com.google.android.as` | process startup did not complete | CPU PSI some avg10 94.37 |
| 08:05:18 | `com.google.android.gms.persistent` | SIM_STATE_CHANGED broadcast | CPU PSI some avg10 94.39 |
| 08:05:32 | `com.android.phone` | SIM_STATE_CHANGED broadcast | CPU PSI some avg10 92.28 |
| 08:05:48 | `com.android.phone` | process startup did not complete | CPU PSI some avg10 94.96 |
| 08:06:47 | `com.google.android.gms.persistent` | fused-location service, waited 35,319 ms | CPU PSI some avg10 96.47 (peak in these nine records) |
| 08:06:47 | `com.android.phone` | process startup did not complete | CPU PSI some avg10 95.85 |
| 08:06:56 | `com.google.android.gms.persistent` | DOMAINS_NEED_VERIFICATION broadcast | CPU PSI some avg10 95.59 |
| 08:07:28 | `com.google.android.gms.persistent` | SIM_STATE_CHANGED broadcast | CPU PSI some avg10 93.13 |

Time windows are taken from the CPU-usage intervals printed as part of each raw ActivityManager ANR report; the logcat is `brief` format and does not add a wall-clock timestamp to each `ANR in` line itself. No ANR record names the app. The post-test window dump has `mCurrentFocus=Application Not Responding: com.android.systemui` / focused input window `SystemUI` ANR while `NexusLauncherActivity` is resumed. That is a teardown observation, not proof of what had focus at the selector failure instant.

The same archive also sets limits on interpretation:

- `dumpsys activity lastanr` says `<no ANR has occurred since boot>`, despite the nine ActivityManager ANR records in the captured logcat.
- CPU and memory PSI reads in the later resource snapshot are denied. Its readable I/O PSI (`some avg10=9.35`, `full avg10=0.14`), `top` (`189% idle` across two vCPUs), and `dumpsys cpuinfo` window (08:07:53.901–08:09:25.156) are after the ANRs and before/during neither selector failure; they are not ANR-time measurements.
- The archive contains no ANR thread stack and no system ANR correlated to 08:11:06–08:11:23.

Therefore system/emulator focus interference is plausible, but the evidence does **not** prove that startup ANRs caused the lifecycle focus ERROR. Keep it classified as a test-execution ERROR; do not weaken the lifecycle assertion, retry it into a PASS, or attribute it to the app. The independently recorded same-commit full 14-selector run `46122773966` passed this lifecycle selector (6.53s), a variable outcome that supports neither causal direction.

## Return to STEP-I02-2.0 and STEP-I02-2.1

### STEP-I02-2.0 — remaining evidence, not an HEV feature blocker

The exact runtime smoke selector passed in the archived diagnostic, and the recorded CI build packaged the app's configured `arm64-v8a` and `x86_64` variants. The smoke calls the immutable revision marker and upstream stats API; it does not test TUN operation. The planned runtime producer-removal and JNI caller/API-edge mutation witnesses remain unexecuted. They must be run in disposable copies, with successful exact-selector collection, and each mutation must make `hevNativeBridgeLoadsPinnedRevisionAndExposesStats` fail for the targeted reason; restore the unmodified tree and confirm the ordinary selector passes afterward. Do not mark STEP-I02-2.0 complete based on a source grep or the existing smoke alone.

### STEP-I02-2.1 — actual production blocker and safe remediation shape

The full acceptance selector `startHevVpnExcludeTelegramAndRelayAndRevoke` first queries the app package for an app-owned `VpnService`, then asserts it is present before it reaches UI, consent, TUN, traffic, or revoke. The current manifest has no such service, and the app UI has no VPN start/stop controls. `HevNativeBridge` currently exposes only `nativeRevision()` and `nativeStats()`; it has no runner start/stop/readiness API. The current test result is therefore expected product-red at the missing producer, not a consent/path result.

The implementation must add a real, app-owned `VpnService` and wire it into the explicit app UI/Android consent path. The safe architecture to carry into implementation is:

1. Obtain user consent via `VpnService.prepare`; only start after the returned consent flow succeeds. Declare the service with `BIND_VPN_SERVICE` and the platform service intent filter, with bounded foreground-service notification/state lifecycle as required by the target SDK.
2. Establish an Android TUN with explicit routes and retain its `ParcelFileDescriptor` for the complete native lifetime. Run the pinned HEV adapter against that fd and configure its SOCKS5 upstream to the existing ByeDPI listener at `127.0.0.1:1080` (the selected engine's current loopback listener), not a new proxy or shell command.
3. Exclude the ByeZapret app UID from the VPN and exclude official Telegram, so the app-owned ByeDPI/HEV sockets do not recursively re-enter the TUN and Telegram keeps direct relay egress. Do not guess a relay package: this checkout has no independent MTProto↔WS relay component/package to identify or test. Resolve the relay identity when that component is actually integrated, then preserve its direct egress and record device routing evidence.
4. Add a truthful app-owned native lifecycle seam. A worker-thread-created flag or successful `VpnService.Builder.establish()` is not HEV readiness. The service needs native start/stop plus an initialization/readiness/error result tied to the actual HEV initialization; retain/close the TUN fd in a single owner and make stop/revoke/process interruption converge on cleanup. The current stats call can remain an observation API but cannot stand in for readiness.
5. Drive visible VPN state from service callbacks. Keep Proxy mode independently controlled. Revoke must close the TUN, stop HEV, remove VPN transport and report stopped/error rather than leave stale-active UI.
6. Keep `TEST-I02-2.1` assertions intact: system consent, test-package UID HTTP request with the VPN transport, target app UID remaining non-VPN, exact fixture response body, Settings revoke, cleanup, stopped UI, and a still-working independently started Proxy. Follow with the required physical-device Telegram exclusion / relay route checks; emulator evidence is not that device evidence.

Do not add a manifest-only stub to satisfy the first assertion: it would only move the red test to consent/path and would create a false implementation signal. Do not check either step or I02 closed until exact acceptance and negative sensitivity evidence pass.

## Current execution limitation

This checkout has no `gradlew`, no system `gradle`, no Java executable, and no configured `ANDROID_HOME`/`ANDROID_SDK_ROOT`. Android/Kotlin/NDK compilation and instrumentation cannot be run from this workspace. Because the production VPN/native lifecycle changes are high-risk and depend on Android API/NDK behavior, I have not inserted an uncompiled service or changed the acceptance assertions. The next correct change set should be implemented in an environment with the pinned JDK 17, Gradle 9.6.0, API 37/NDK and emulator, then lint/build and full 14-selector gate must pass before Actions are started. The full gate—not the 3-selector diagnostic—remains mandatory and strict.

## Follow-up: run 46150685308 and next diagnostic step (2026-11-26)

The uploaded `android-emulator-reports-46150685308.zip` was inspected locally. Emulator startup completed (74.2s); `am wait-for-broadcast-idle` returned successfully because the acceptance wrapper proceeded to the mutation baseline. The baseline XML contains exactly one collected test, `DpiVpnAcceptanceTest#startHevVpnExcludeTelegramAndRelayAndRevoke`, and fails with `RootViewWithoutFocusException` (`has-window-focus=false`) at the first Espresso assertion after Activity launch. `view-op-error-1.png` shows MainActivity behind the Android-owned “System UI isn't responding” modal. The full 14-selector runner did not start; its `0/14` summary refers only to that unstarted suite. Mutations, VPN click/consent, TUN, HEV, routed fixture request, revoke, and Proxy-independence assertions were not reached. The fixture's host preflight GET/200 proves only fixture readiness, not the VPN path.

The artifact's `emulator-runtime-diagnostics.txt` records installation of the missing `libpulse0` runtime and Android Emulator 37.3.10.0. A bounded search of the selected testcase logcat for ANR/watchdog/monitor-contention markers returned no matches; this does not establish their absence elsewhere in the archive. Consequently the immediate UI/focus failure is established, while the framework cause and any causal effect from the broadcast-idle barrier remain unknown. The barrier helped the workflow reach the selector, but did not demonstrably prevent the focus failure.

A small diagnostics gap is now addressed in the VPN mutation harness: on an unexpected baseline Gradle/JUnit failure it captures bounded, timeout-limited logcat, `dumpsys activity lastanr`, window/activity/input focus snapshots, and CPU/memory/I/O pressure before the emulator action shuts down. Each command's exit/unavailable state is recorded; failure to collect diagnostics must not hide the original selector failure or obstruct mutation/source/fixture cleanup. Host E2E tests cover captured ANR/focus/pressure evidence and diagnostic-command failure. They use fakes and do not count as Android acceptance. Production VPN code, selectors, oracle, and mutation targets remain unchanged. The new capture can provide a useful live snapshot on a subsequent run; it cannot retroactively determine the cause of `46150685308`.

Serial host verification passed: VPN mutation harness 13/13, plan-consistency checks including ledger-append negative proofs, full host suite 58/58; a diagnostics-disabled mutation was killed. Python compilation, runner Bash syntax and `git diff --check` passed. Adversarial review found no change to production VPN code, selectors/oracles, mutation anchors, strict full-gate behavior, cleanup, or workflow wiring. After review, push run `46153402709` was immediately watched but cancelled by the separately requested full workflow dispatch; the dispatch run `46153413641` was then watched at 15-second intervals through exit 1. Its JVM/lint/build and VPN harness steps passed; API prebuild passed, but the VPN mutation baseline failed and the full selector suite did not start. The collector emitted its artifact-path notice. Both `gh run view --log-failed` and the single artifact download returned EOF, so the failure cause remains unclassified. To address that delivery gap, the runner now also appends the same bounded diagnostic report to `GITHUB_STEP_SUMMARY`, retaining the artifact copy; host tests cover summary content and unavailable-summary behavior. After this addition, serial host verification passes VPN mutation E2E 15/15, plan consistency 16/16, and full discovery 60/60; a summary-disabled sensitivity mutation is killed. I02 remains open.
