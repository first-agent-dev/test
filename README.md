# ByeZapret — Android DPI + Telegram bypass planning repository

Планируемое Android-приложение объединяет ByeByeDPI (DPI engine/VpnService), tg-ws-proxy (локальный MTProto→WebSocket relay) и hostlist/strategy methodology из zapret. Целевая схема — два независимо управляемых контура TG + DPI.

**Состояние:** Android project shell, acceptance tests и GitHub Actions workflow теперь добавлены. Arena не имеет стандартного Android SDK/emulator и pinned CI JDK 17 toolchain; Android build/test execution идут на GitHub-hosted Actions runner и USB-устройстве. Host Python/Markdown checks не заменяют JVM/Android/device evidence.

## Planning authority — AI-NATIVE-PLAN-V2

- **Roadmap:** [worklogs/android-dpi-tg-bypass/roadmap.md](worklogs/android-dpi-tg-bypass/roadmap.md)
- **Active increment I06:** [Local DPI/HEV Telemetry, Isolated Lab and Explicit Staged Apply](worklogs/android-dpi-tg-bypass/increments/increment-06-telemetry-lab-and-staged-apply.md)
- **Canonical Lab/telemetry ADR:** [ADR-0001 v1.2](worklogs/android-dpi-tg-bypass/notes/adr-0001-lab-strategy-search-and-telemetry.md)
- **Increment set:** [worklogs/android-dpi-tg-bypass/increments/](worklogs/android-dpi-tg-bypass/increments/)
- **Future-session memo:** [notes/agent-planning-v2.md](worklogs/android-dpi-tg-bypass/notes/agent-planning-v2.md)
- **Invariant registry:** [notes/invariants-and-contracts.md](worklogs/android-dpi-tg-bypass/notes/invariants-and-contracts.md)
- **Questions/decisions:** [notes/open-questions.md](worklogs/android-dpi-tg-bypass/notes/open-questions.md)
- **Acceptance status and test index:** [acceptance/tests/README.md](worklogs/android-dpi-tg-bypass/acceptance/tests/README.md)
- **Device E2E:** [e2e/parallel-contours.md](worklogs/android-dpi-tg-bypass/e2e/parallel-contours.md)
- **Append-only ledger:** [ledger.md](worklogs/android-dpi-tg-bypass/ledger.md)
- **GitHub runner skill:** [.github/skills/github-actions-runners/SKILL.md](.github/skills/github-actions-runners/SKILL.md) — exact process for dispatching CI, inspecting conclusions/logs, retrieving reports and safely editing runner configuration.
- **Android CI:** [.github/workflows/android-ci.yml](.github/workflows/android-ci.yml) — JVM checks run on push/PR; the full API 35 emulator acceptance gate is a separate manual `workflow_dispatch` run with `lane=full`. A skipped emulator job on push/PR is not an acceptance PASS.
- **Release/CD:** [.github/workflows/android-release.yml](.github/workflows/android-release.yml) — version-tag push or manual dispatch for an existing tag; verifies tag/versionName, runs the Gradle JVM unit-test task with exact-result summarization, then builds the APK and stages it with `SHA256SUMS` in a draft release. The workflow downloads both staged GitHub assets and verifies the APK against the checksum before publishing, then downloads and verifies the published assets again. With all release signing secrets configured it verifies the signed release APK; otherwise it publishes the debug APK as a prerelease. Full Android acceptance is separate and is not implied by a successful release. Never put keystore contents or passwords in git/chat.

## Product constraints to preserve

- Telegram acceptance is real official-app handoff + messages + upload/download on Nothing Phone (3a), over both Wi-Fi and cellular.
- TG relay egress defaults direct/independent from DPI. No-winner behavior is last-good, else neutral/no-desync TUN with “bypass unconfirmed” while bounded search continues.
- V1 YouTube oracle is manual playback in the official YouTube app; TLS/site/manifest probes do not prove playback.
- Safe test/search settings are editable in-app from V1 without APK rebuild; typed/validated settings are allowed, arbitrary executable remote configuration is not.
- Android build decisions: minSdk 29 (Android 10+; supersedes the earlier API 28 choice to match HEV's upstream AAR floor), release arm64-v8a, x86_64 CI/emulator, compileSdk/targetSdk 35 (Android 15 OSS/GitHub-APK baseline); applicationId is `io.github.firstagentdev.byezapret`. API 28/Android 9 is out of scope.

## Local Windows / VS Code build (no Android Studio required)

The repository includes the official Gradle Wrapper pinned to Gradle 9.6.0. Install JDK 17, Python 3.11+, and Android SDK command-line tools; set `ANDROID_HOME`/`ANDROID_SDK_ROOT`, accept SDK licenses, and install `platforms;android-35`, `build-tools;36.0.0`, `platform-tools`, `ndk;27.2.12479018`, `cmake;3.22.1`, plus an API 35 Google APIs x86_64 system image for emulator tests. Android Studio is optional; it is only a convenient SDK/AVD UI.

From PowerShell at the repository root, run the Windows local debug build and JVM/lint gates:

```powershell
.\gradlew.bat --no-daemon :app:lintDebug :app:assembleDebug :app:testDebugUnitTest :app:assembleDebugAndroidTest
```

This Gradle command does not need a running emulator: it builds APKs and runs JVM unit tests. The host-side Python acceptance-runner suite invokes Bash and Unix-style executable fixtures, so do not run it with native Windows Python. If WSL2 is installed and the repository is available at `/mnt/d/Github/test`, run that suite from its Linux environment:

```powershell
wsl bash -lc "cd /mnt/d/Github/test && python3 -m unittest discover -s worklogs/android-dpi-tg-bypass/acceptance/tests -v"
```

After the Gradle gates pass, boot the API 35 emulator and confirm it is `device` in `adb devices -l`. Then run the Android VPN baseline and mutation gates from PowerShell, explicitly using the SDK's Windows ADB executable:

```powershell
python .github/scripts/run_vpn_acceptance_mutations.py --adb "D:\Android\Sdk\platform-tools\adb.exe"
```

The mutation runner uses the running emulator and automatically selects `gradlew.bat` on Windows. Debug APK: `app\build\outputs\apk\debug\app-debug.apk`. Android reports are under `app\build\reports` and `app\build\outputs\androidTest-results`. The full strict Android acceptance script additionally needs Bash/Unix command-line tools; it prefers installed Gradle if present and otherwise uses the repository wrapper.

## Current status

ByeZapret identity is `io.github.firstagentdev.byezapret`; minSdk is 29 and compile/target SDK is 35. I01–I04 are complete. I05 is a product-owner-closed frozen baseline whose unfinished Slice 4 telemetry is explicitly **TRANSFERRED / NOT RUN** into I06. **I06 is the sole active increment** (ADR v1.1 staged P0 gates); I07 preserves the mechanically renamed former UX/release outline. Existing implementation and historical CI/device evidence are indexed in `worklogs/android-dpi-tg-bypass/ledger.md`; I06 activation itself is not a new JVM/Android/device PASS.
