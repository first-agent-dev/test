# ByeZapret — Android DPI + Telegram bypass planning repository

Планируемое Android-приложение объединяет ByeByeDPI (DPI engine/VpnService), tg-ws-proxy (локальный MTProto→WebSocket relay) и hostlist/strategy methodology из zapret. Целевая схема — два независимо управляемых контура TG + DPI.

**Состояние:** Android project shell, acceptance tests и GitHub Actions workflow теперь добавлены. Arena не имеет стандартного Android SDK/emulator и pinned CI JDK 17 toolchain; Android build/test execution идут на GitHub-hosted Actions runner и USB-устройстве. Host Python/Markdown checks не заменяют JVM/Android/device evidence.

## Planning authority — AI-NATIVE-PLAN-V2

- **Roadmap:** [worklogs/android-dpi-tg-bypass/roadmap.md](worklogs/android-dpi-tg-bypass/roadmap.md)
- **Active increment I07:** [Релей, журнал соединений и проверка стратегий](worklogs/android-dpi-tg-bypass/increments/increment-07-relay-journal-and-strategy-check.md)
- **Canonical Lab/telemetry ADR:** [ADR-0001 v1.2](worklogs/android-dpi-tg-bypass/notes/adr-0001-lab-strategy-search-and-telemetry.md)
- **Increment set:** [worklogs/android-dpi-tg-bypass/increments/](worklogs/android-dpi-tg-bypass/increments/)
- **Future-session memo:** [notes/agent-planning-v2.md](worklogs/android-dpi-tg-bypass/notes/agent-planning-v2.md)
- **Invariant registry:** [notes/invariants-and-contracts.md](worklogs/android-dpi-tg-bypass/notes/invariants-and-contracts.md)
- **Questions/decisions:** [notes/open-questions.md](worklogs/android-dpi-tg-bypass/notes/open-questions.md)
- **Acceptance status and test index:** [acceptance/tests/README.md](worklogs/android-dpi-tg-bypass/acceptance/tests/README.md)
- **Device E2E:** [e2e/parallel-contours.md](worklogs/android-dpi-tg-bypass/e2e/parallel-contours.md)
- **Append-only ledger:** [ledger.md](worklogs/android-dpi-tg-bypass/ledger.md)
- **GitHub runner skill:** [.github/skills/github-actions-runners/SKILL.md](.github/skills/github-actions-runners/SKILL.md) — exact process for dispatching CI, inspecting conclusions/logs, retrieving reports and safely editing runner configuration.
- **Strategy lab skill:** [.github/skills/strategy-lab/SKILL.md](.github/skills/strategy-lab/SKILL.md) — bench, phone logs and how to draw conclusions from them; start here with a clean context.
- **Android CI:** [.github/workflows/android-ci.yml](.github/workflows/android-ci.yml) — JVM checks run on push/PR; the full API 35 emulator acceptance gate is a separate manual `workflow_dispatch` run with `lane=full`. A skipped emulator job on push/PR is not an acceptance PASS.
- **Release/CD:** [.github/workflows/android-release.yml](.github/workflows/android-release.yml) — version-tag push or manual dispatch for an existing tag; verifies tag/versionName, runs the Gradle JVM unit-test task with exact-result summarization, then builds the APK and stages it with `SHA256SUMS` in a draft release. The workflow downloads both staged GitHub assets and verifies the APK against the checksum before publishing, then downloads and verifies the published assets again. With all release signing secrets configured it verifies the signed release APK; otherwise it publishes the debug APK as a prerelease. Full Android acceptance is separate and is not implied by a successful release. Never put keystore contents or passwords in git/chat.

## Product constraints to preserve

- Telegram acceptance is real official-app handoff + messages + upload/download on Nothing Phone (3a), over both Wi-Fi and cellular.
- TG relay egress defaults direct/independent from DPI. No-winner behavior is last-good, else neutral/no-desync TUN with “bypass unconfirmed” while bounded search continues.
- V1 YouTube oracle is manual playback in the official YouTube app; TLS/site/manifest probes do not prove playback.
- Safe test/search settings are editable in-app from V1 without APK rebuild; typed/validated settings are allowed, arbitrary executable remote configuration is not.
- Android build decisions: minSdk 29 (Android 10+; supersedes the earlier API 28 choice to match HEV's upstream AAR floor), release arm64-v8a, x86_64 CI/emulator, compileSdk/targetSdk 35 (Android 15 OSS/GitHub-APK baseline); applicationId is `io.github.firstagentdev.byezapret`. API 28/Android 9 is out of scope.

## Local Windows / VS Code gates (no Android Studio required)

For the user's VS Code workflow, use `gradlew.bat` for the local build/JVM/lint gate, `.github/scripts/run_i02_hev_acceptance.ps1` for the full local I02 acceptance gate, and `.github/scripts/run_usb_dogfood.ps1` for USB dogfooding. The I02 PowerShell bootstrap orchestrates its Python and Git Bash child processes. The app compiles against SDK 35, while the documented full local I02 acceptance gate uses a booted API 37 emulator. See [WINDOWS_ANDROID_TEST_ENVIRONMENT.md](WINDOWS_ANDROID_TEST_ENVIRONMENT.md) for the exact JDK, Python, SDK, AVD and PowerShell setup. Android Studio is optional.

From a VS Code PowerShell terminal at the repository root, run the local Gradle build/JVM/lint gate:

```powershell
.\gradlew.bat --no-daemon :app:lintDebug :app:assembleDebug :app:testDebugUnitTest :app:assembleDebugAndroidTest
```

This builds the debug and instrumentation APKs, runs JVM unit tests and lint, but does not start an emulator or execute instrumentation tests.

For the **full local I02 acceptance gate**, start the API 37 AVD as described in `WINDOWS_ANDROID_TEST_ENVIRONMENT.md`, then run its PowerShell entrypoint:

```powershell
powershell.exe -NoLogo -NoProfile -ExecutionPolicy Bypass -File ".github/scripts/run_i02_hev_acceptance.ps1"
```

The bootstrap discovers and probes Python 3.10+, JDK 17+, the Android SDK/ADB and Git Bash, then runs the host fixture, VPN preflight/mutations, restored baseline and strict set of 26 instrumentation selectors. Git Bash is an internal dependency discovered by the PowerShell bootstrap; invoke the `.ps1` entrypoint rather than its internal `.sh` phases. By default the run publishes only a sanitized log bundle to the current branch, not source changes. Add `--no-publish-logs` to keep the bundle local:

```powershell
powershell.exe -NoLogo -NoProfile -ExecutionPolicy Bypass -File ".github/scripts/run_i02_hev_acceptance.ps1" --no-publish-logs
```

For a separate physical-phone USB install/launch/logcat session, use the existing PowerShell dogfood script (this is not the I02 acceptance gate):

```powershell
$Adb = Join-Path $env:ANDROID_HOME 'platform-tools\adb.exe'
.\.github\scripts\run_usb_dogfood.ps1 -Adb $Adb -Launch
```

It builds by default, validates the selected device, installs the APK and captures bounded logs. Pass `-Serial <id>` if multiple devices are ready; `-CommitLogs` is an explicit opt-in to commit/push the log bundle only. The debug APK is `app\build\outputs\apk\debug\app-debug.apk`. The Python-only host test command is documented in `WINDOWS_ANDROID_TEST_ENVIRONMENT.md` §6 and runs from native PowerShell.

## Current status

ByeZapret identity is `io.github.firstagentdev.byezapret`; minSdk is 29 and compile/target SDK is 35. I01–I04 are complete. I05 is a product-owner-closed frozen baseline whose unfinished Slice 4 telemetry is explicitly **TRANSFERRED / NOT RUN** into I06. I06 is closed by the product owner on 2026-12-23 (phone checks NOT RUN). **I07 is the sole active increment** (relay, connection journal, strategy checks); I08 preserves the mechanically renamed former UX/release outline. Existing implementation and historical CI/device evidence are indexed in `worklogs/android-dpi-tg-bypass/ledger.md`; activating an increment is not a new JVM/Android/device PASS.
