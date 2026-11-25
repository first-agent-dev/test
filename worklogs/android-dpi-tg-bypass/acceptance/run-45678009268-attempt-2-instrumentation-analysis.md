---
Run: 45678009268
Attempt: 2
Analyzed-Commit: 992de95568a2c6f1bc2d34e996f47abb3682aae7
Analysis-Date: 2026-11-25
Branch-At-Analysis: arena/908d0864-test
Artifact: android-emulator-reports-45678009268 (archived at repo root, commit f31bfd3)
Verdict: NO harness/CI/emulator defects — 2 expected-red feature failures on the inert shell; gate remains (correctly) red until SLICE-I02-1
---

# ByeZapret — Android instrumentation acceptance failure analysis
Run `45678009268`, attempt 2 (GitHub Actions, `android-ci.yml` job `emulator-acceptance`)

## 1. Context and sources

- **Artifact under analysis:** `android-emulator-reports-45678009268.zip` (added to branch
  `arena/d6f170bf-test`, commit `f31bfd3`; present in checkout). Contains Gradle's
  `app/build/reports/androidTests/connected/debug/index.html` + per-class HTML reports,
  `app/build/outputs/androidTest-results/connected/debug/TEST-test(AVD) - 17.xml`,
  `test-result.pb`, `test-result-exit-code.txt`, `device-info.pb`, per-test `logcat-*.txt`,
  and `connected_android_test_additional_output/.../view-op-error-1.png` (Espresso failure screenshot).
- **Commit under CI analysis** (per task context): `992de95568a2c6f1bc2d34e996f47abb3682aae7`.
  CI configuration, app sources and test sources in this checkout (`f31bfd3` ancestry) are
  the same files CI checked out and built.
- **Workflow:** `.github/workflows/android-ci.yml`, job `emulator-acceptance`
  (`reactivecircus/android-emulator-runner@a421e438...`, `api-level: "37.0"`, `target: google_apis`,
  `arch: x86_64`, `profile: pixel_2`, `cores: 4`, `disable-animations: true`,
  emulator options `-no-window -gpu swiftshader_indirect -no-snapshot -noaudio -no-boot-anim -no-metrics`,
  KVM udev rule + `chmod 0666 /dev/kvm` step).
- **Toolchain:** JDK 17 (temurin), Gradle 9.6.0, AGP 9.5.1, `compileSdk = 37`, `compileSdkMinor = 0`,
  Build Tools 37.0.0, `minSdk = 28`, `targetSdk = 37`, `applicationId = io.github.firstagentdev.byezapret`,
  `testInstrumentationRunner = androidx.test.runner.AndroidJUnitRunner`, `testOptions.animationsDisabled = true`.
- **Device:** `emulator-5554`, AVD folder `test(AVD) - 17`, Android 17 (API 37.0).
- **Exact declared selectors (workflow, attempt 2):**
  `-Pandroid.testInstrumentationRunnerArguments.class=dev.firstagent.androidbypass.acceptance.AppLaunchAcceptanceTest#mainActivityLaunchesAndShowsProductName,dev.firstagent.androidbypass.acceptance.DpiProxyAcceptanceTest#startProxyAndCompleteRealSocksRequest,dev.firstagent.androidbypass.acceptance.DpiConfigAcceptanceTest#rejectInvalidStrategyAndKeepLastGood`
- **Environment facts:** JVM/lint/debug-APK job green (user-reported); `ApplicationIdentityTest` present
  at `app/src/test/kotlin/dev/firstagent/androidbypass/acceptance/ApplicationIdentityTest.kt`;
  `connectedDebugAndroidTest` ran on the emulator; XML timestamp `2026-11-25T19:03:33`;
  HTML generated `2026-11-25 19:03:36` ("Nov 25, 2026, 7:03:36 PM"); `test-result-exit-code.txt` = **1**.

## 2. Exactly the three declared methods were collected and executed

The XML `<testsuites>` contains precisely three `<testsuite>` elements, one per declared class,
each with exactly one `<testcase>` whose `classname#name` equals the declared selector. No extra
tests, no missing tests, no skipped tests, no parameterized expansion:

| Declared selector | Collected in XML | Result |
|---|---|---|
| `AppLaunchAcceptanceTest#mainActivityLaunchesAndShowsProductName` | yes — time 5.571s | PASS |
| `DpiProxyAcceptanceTest#startProxyAndCompleteRealSocksRequest` | yes — time 8.761s | FAIL (assertion) |
| `DpiConfigAcceptanceTest#rejectInvalidStrategyAndKeepLastGood` | yes — time 4.946s | FAIL (assertion) |

This confirms the comma-separated `Class#method` instrumentation-argument interface
(`-Pandroid.testInstrumentationRunnerArguments.class=...`) is honored by
`androidx.test.runner.AndroidJUnitRunner` in this toolchain — the defect class
"connectedDebugAndroidTest does not accept `--tests`" is closed. **No selector mismatch. No zero-test collection.**

## 3. Test-by-test analysis (XML ↔ source ↔ logcat ↔ screenshot)

### 3.1 AppLaunchAcceptanceTest.mainActivityLaunchesAndShowsProductName — PASS

- XML: `<testcase name="mainActivityLaunchesAndShowsProductName" classname="dev.firstagent.androidbypass.acceptance.AppLaunchAcceptanceTest" time="5.571" />` — no failure node.
- Assertions in source: `assertEquals("ByeZapret", activity.title.toString())` (MainActivity sets
  `setTitle(R.string.app_name)` with `app_name = "ByeZapret"`) and `assertNotNull(findViewById(R.id.start_proxy_button))`.
- Logcat confirms the full lifecycle `PRE_ON_CREATE → CREATED → STARTED → RESUMED → STOPPED → DESTROYED`,
  `ActivityScenario` events normal, `TestRunner: finished:` with no exception. No app crash, no ANR.
- Proves only: app launches, title equals `ByeZapret`, `start_proxy_button` exists/visible. Nothing about DPI behavior.

### 3.2 DpiProxyAcceptanceTest.startProxyAndCompleteRealSocksRequest — FAIL (expected-red, inert shell)

- XML failure:
  `java.lang.AssertionError: Tapping Start Proxy must create a SOCKS5 path that completes a real HTTP request`
  at `org.junit.Assert.fail(Assert.java:89)` ← `assertTrue(Assert.java:42)` ← `assertNotNull(Assert.java:713)`
  ← `DpiProxyAcceptanceTest.kt:40`.
- Source: line 29 clicks `R.id.start_proxy_button` via Espresso; lines 35–39 call
  `Socks5Client.get("127.0.0.1", 1080, fixture.port)` and map any `IOException` to `null`;
  line 40 `assertNotNull` fails.
- Semantics of the failure: `Socks5Client.connectEventually` polls `127.0.0.1:1080` for ~4 s
  (200 ms connect timeout, 75 ms backoff) and then throws `IOException`; the HTTP fixture itself
  never receives a connection. The app shell has **no** click handler on `start_proxy_button`
  (`MainActivity` only calls `setContentView`), so no SOCKS5 listener ever appears. Duration
  8.761 s ≈ process launch + Espresso click + the 4 s connect deadline — fully consistent.
- Logcat: `TestRunner: started:` ... `E TestRunner: failed:` with the same stack; **no**
  `FATAL EXCEPTION`, no ANR, no app-side exception. Espresso did not fail on view matching
  (a view/selector problem would surface as `NoMatchingViewException` at line 33).
- Classification: **expected-red acceptance assertion against the intentionally inert shell**
  (contract `CT-I02-S1.1`, invariant INV1). Not a harness, emulator, selector or CI defect.
- Note: the failure is assertion-level and says nothing about selector collection; it also does NOT
  prove the DPI engine exists or is wired — only that the expected listener is absent.

### 3.3 DpiConfigAcceptanceTest.rejectInvalidStrategyAndKeepLastGood — FAIL (expected-red, inert shell)

- XML failure (Espresso `AssertionFailedWithCauseError`):
  `'an instance of android.widget.TextView and view.getText() equals string from resource id: <2130903044>' doesn't match the selected view.`
  `Expected: ... [invalid_strategy_format] value: Стратегия отклонена: неверный формат`
  `Got: view.getText() was ""`
  `View Details: TextView{id=2130771976, res-name=validation_error, visibility=VISIBLE, width=954, height=51, ... x=63.0, y=982.0, text=, ...}`
  at `DpiConfigAcceptanceTest.kt:30` (+32 trimmed frames; Caused by `junit.framework.AssertionFailedError`).
- Source: line 22–23 first checks `active_strategy_label` equals `R.string.active_strategy_default`
  (`Текущая конфигурация: neutral-default`) — **this check passed**; lines 25–27 `replaceText("{ malformed")`
  + `closeSoftKeyboard()` + click on `R.id.import_strategy_button` — all consumed by Espresso without
  error; line 29–30 checks `R.id.validation_error` equals `R.string.invalid_strategy_format` — failed.
- Resource `2130903044` = `invalid_strategy_format` (verified in `strings.xml`); `validation_error`
  TextView is declared with `@string/validation_error_empty` (empty string) and `MainActivity` has no
  import/validation logic, so after the click the view remains empty.
- Espresso screenshot `view-op-error-1.png` corroborates the device state at failure: app shell with
  `Прокси остановлен`, `ЗАПУСТИТЬ ПРОКСИ` / `ОСТАНОВИТЬ ПРОКСИ`, input containing `{ malformed`,
  `Текущая конфигурация: neutral-default`, and the `validation_error` area empty.
- Classification: **expected-red acceptance assertion against the inert shell**
  (contract `CT-I02-S1.2`, invariant INV4). Selector matched exactly one VISIBLE view; failure is
  the assertion on text content, not a view/harness problem. **Not a harness/CI/emulator defect.**

## 4. Aggregate counts (from XML; cross-checked against HTML)

| Metric | Value |
|---|---|
| Collected / executed | **3** |
| Passed | **1** (`AppLaunchAcceptanceTest.mainActivityLaunchesAndShowsProductName`) |
| Failed | **2** (`DpiProxyAcceptanceTest`, `DpiConfigAcceptanceTest`) |
| Errors | **0** |
| Skipped | **0** |
| HTML success rate | 33% (19.278 s; Gradle 9.6.0) |
| Gradle exit code | **1** (`test-result-exit-code.txt`) |
| AndroidTest APK/tests | built; emulator booted; both APKs installed and launched |

Cosmetic observation, **not** a signal: the root `<testsuites>` carries `time="0.000"` — Gradle
writes 0 on the aggregate element; per-testsuite times are correct and sum to 19.278 s (matches HTML).

## 5. Direct answers to the review questions

1. **Per-test PASS/FAIL → cause → class:** see Section 3 (1 PASS; 2 assertion-red; both expected-red feature failures).
2. **Counts:** 3 collected / 1 passed / 2 failed / 0 skipped / 0 errors (Section 4).
3. **Selector mismatch?** No. **Zero tests?** No. **Emulator/setup error?** No.
   Command path works end-to-end: APKs built → AVD booted via KVM → instrumentation executed →
   reports uploaded → exit code 1 (correct semantics for assertion-red). No `ddmlib`/`adb`/boot/`No tests found`
   signatures anywhere; per-test logcat files exist for all three tests.
4. **Minimal CI/test-setup recommendations:** see Section 7. No defect requires CI changes; only
   hygiene items (artifact naming by attempt) were applied; gate semantics were deliberately **not** changed.
5. **Not PASS / missing evidence:** see Section 8.

## 6. Findings and problems (full list)

- **F1 — Harness integrity confirmed.** Launch/click/text-input actions all reached the app; Espresso
  and ActivityScenario pipelines worked; selector collection exact; emulator stable across 3 test runs
  (19:03:13 → 19:03:32). No flakiness observed in this attempt (but only attempt 2 was analyzed).
- **F2 — Root cause of both failures is the inert shell, by design.** No button handlers, no import
  validation, no SOCKS listener, empty `validation_error` by construction. Consistent with
  `SLICE-I02-0` admission rule ("feature acceptance tests may be assertion-red against the inert shell;
  collection/setup/runner errors are not acceptable").
- **F3 (process/policy) — Required gate is red until SLICE-I02-1.** `connectedDebugAndroidTest` exits 1,
  so `emulator-acceptance` fails and blocks required checks. This is *correct acceptance-first semantics*,
  but the team must decide consciously: keep required-red until I02-1 (current behavior), or split the
  gate (required = launch/CI contract; feature tests informational until I02-1). Decision is **not**
  taken or encoded in this change; it belongs to the maintainer.
- **F4 (minor/fixed here) — Report artifacts not attempt-qualified.** `android-jvm-and-debug-<run_id>`
  and `android-emulator-reports-<run_id>` collide across attempts; this change adds
  `-<github.run_attempt>` to both artifact names. Does not alter gate semantics or any test.
- **F5 (doc drift, fixed here) — `acceptance/tests/README.md` "Current state" was stale**
  (claimed no Android tests had ever been collected/executed). Updated with the attempt-2 record;
  original text preserved under History.
- **F6 (minor) — XML aggregate `time="0.000"`** (Gradle quirk). Do not chase; not a defect.
- **F7 (evidence gap, open) — No kill-target/sensitivity witness yet.** Per admission policy, an
  expected-red classification is corroborated here by source + logcat + screenshot, but formal
  sensitivity proof (remove producer → red; bypass caller/edge → red) must be executed and recorded
  when admitting SLICE-I02-1 — not synthesized after the fact.
- **F8 (scope note) — Attempt 1 not analyzed.** Only attempt 2 evidence is on hand; attempt 1
  outcome remains unknown and is not used for any classification here.
- **F9 (observation) — `validation_error_empty` empty string** renders an empty VISIBLE TextView by
  design (shell); lint passes (`abortOnError = true` did not block); no change needed pre-I02-1.
- **F10 (observation) — DpiProxy failure latency.** ~4 s connect-deadline poll dominates test
  duration on the inert shell; when SLICE-I02-1 lands, the same test flips to green with zero edits.
  No timeout tuning should be applied now.

## 7. Minimal recommendations (CI/test setup only)

1. **Keep** `-Pandroid.testInstrumentationRunnerArguments.class=Class#method[,...]` for instrumentation;
   never revert to `--tests` there. JVM unit test keeps `--tests` (supported by `testDebugUnitTest`).
2. **Do not** add retries/flaky-quarantine to `connectedDebugAndroidTest`; current red is deterministic.
3. **Do not** make tests pass by implementing the DPI engine inside this analysis task or by
   weakening assertions — explicitly out of scope.
4. **Do not** change gate semantics silently; if split-gate is chosen, do it as an explicit PR with
   plan/README update and ledger entry (decision pending maintainer — see F3).
5. **Keep** `if: always()` artifact upload incl. additional-output screenshot and `test-result-exit-code.txt`
   — all three proved useful in this analysis. Artifact naming now includes `github.run_attempt` (F4).
6. **Record** this run in ledger (E65, done) and acceptance README (done); keep expected-red vs
   setup-error distinction explicit in all future records.
7. **When SLICE-I02-1/2 lands:** expect all three tests green with **zero** test-source edits; if
   DpiProxy/DpiConfig stay red, debug engine/validation wiring, never the selectors or assertions.
8. **Ledger hygiene:** this report + E65 close the "selector collection unverified" admission gap,
   but SLICE-I02-0 exit-check `CHECK-I02-CI.1` still requires recorded reviewer/verdict — this
   document is the analyst input, not the reviewer sign-off.

## 8. What may NOT be counted as PASS; missing evidence

- The two feature tests are **not** PASS, not waived, not "expected-green": `CT-I02-S1.1` /
  `CT-I02-S1.2` remain **open**; INV1/INV4 unimplemented. Exit code 1 is the designed gate state.
- `AppLaunchAcceptanceTest` PASS ≠ feature progress; it only proves launch + title + button presence.
- No **sensitivity/kill-target** evidence recorded yet (F7) — admission of SLICE-I02-1 stays blocked.
- Evidence is limited to **API 37.0 google_apis x86_64 pixel_2 emulator, attempt 2** — not `arm64-v8a`
  target hardware, not release build, not VPN/TUN (`TEST-I02-2.1` not built/run), not hostlist
  (`3.1/3.2`) or recovery (`3.3/3.4`).
- `skipped=0` reflects the three selected methods only, not the planned suite (DpiVpn/DpiData/DpiRecovery
  classes do not exist yet).
- No Telegram or YouTube playback claims are supported by any artifact analyzed here; ordinary HTTP/TLS
  success via SOCKS must never be reported as playback capability (per increment-02 rules).
- Attempt-1 outcome unknown (F8); ledger records attempt 2 only.
- No proof of stability across runs (single attempt analyzed); no claim of determinism beyond this run.

## 9. Changes applied alongside this report (no app code, no tests, no assertions)

- New: this report.
- `worklogs/android-dpi-tg-bypass/acceptance/tests/README.md` — "Current state" updated to the
  attempt-2 verification; original text preserved under History.
- `worklogs/android-dpi-tg-bypass/ledger.md` — appended `E65` (FACT, append-only).
- `increment-02-dpi-contour-foundation.md` — Admission section dated note: collection verified,
  expected-red confirmed; admission remains BLOCKED (F7 + gate decision F3 pending).
- `.github/workflows/android-ci.yml` — artifact names now include `${{ github.run_attempt }}` (F4);
  **no** changes to selectors, steps, job graph, KVM, or gate semantics.
- **Not changed:** app source, MainActivity, layout/strings/manifest, androidTest sources, assertions,
  selectors, JVM job, emulator job steps/policy, `testOptions`, signing.
- **Tests were NOT run** in this analysis (per explicit instruction). Pushing this branch triggers
  `Android CI` on `arena/**`; the `emulator-acceptance` job will remain red until SLICE-I02-1 —
  expected and by design.

## 10. Decision required from maintainer (not taken here)

F3 gate policy:
- (a) keep emulator-acceptance required-red until SLICE-I02-1 (max signal; PRs blocked) — **current state, default**;
- (b) split: required = `AppLaunchAcceptanceTest` (CT-I02-CI.2); feature tests informational until I02-1, then return to required;
- (c) hold CI unchanged and only track SLICE-I02-1 to green.
Option (b)/(c) must ship as an explicit PR updating the plan, README and ledger — never silently.

## Provenance

- XML: `app/build/outputs/androidTest-results/connected/debug/TEST-test(AVD) - 17.xml`
- HTML: `app/build/reports/androidTests/connected/debug/index.html` (+ per-class pages)
- `test-result-exit-code.txt` = 1; per-test logcats (started/finished pairs); Espresso screenshot
  `view-op-error-1.png`; source files and workflow at this branch.
