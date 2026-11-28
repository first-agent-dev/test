# ByeZapret — Android DPI + Telegram bypass planning repository

Планируемое Android-приложение объединяет ByeByeDPI (DPI engine/VpnService), tg-ws-proxy (локальный MTProto→WebSocket relay) и hostlist/strategy methodology из zapret. Целевая схема — два независимо управляемых контура TG + DPI.

**Состояние:** Android project shell, acceptance tests и GitHub Actions workflow теперь добавлены. Arena по-прежнему не имеет локального JDK/Gradle/Android SDK/emulator; сборка и test execution идут на выбранном GitHub-hosted Actions runner. Пока Actions run не подтвердит collection/setup и no-op sensitivity, DPI-engine production behavior остаётся admission-blocked.

## Planning authority — AI-NATIVE-PLAN-V2

- **Roadmap:** [worklogs/android-dpi-tg-bypass/roadmap.md](worklogs/android-dpi-tg-bypass/roadmap.md)
- **Active increment I02:** [DPI contour foundation](worklogs/android-dpi-tg-bypass/increments/increment-02-dpi-contour-foundation.md)
- **Increment set:** [worklogs/android-dpi-tg-bypass/increments/](worklogs/android-dpi-tg-bypass/increments/)
- **Future-session memo:** [notes/agent-planning-v2.md](worklogs/android-dpi-tg-bypass/notes/agent-planning-v2.md)
- **Invariant registry:** [notes/invariants-and-contracts.md](worklogs/android-dpi-tg-bypass/notes/invariants-and-contracts.md)
- **Questions/decisions:** [notes/open-questions.md](worklogs/android-dpi-tg-bypass/notes/open-questions.md)
- **Acceptance status and test index:** [acceptance/tests/README.md](worklogs/android-dpi-tg-bypass/acceptance/tests/README.md)
- **Device E2E:** [e2e/parallel-contours.md](worklogs/android-dpi-tg-bypass/e2e/parallel-contours.md)
- **Append-only ledger:** [ledger.md](worklogs/android-dpi-tg-bypass/ledger.md)
- **GitHub runner skill:** [.github/skills/github-actions-runners/SKILL.md](.github/skills/github-actions-runners/SKILL.md) — exact process for dispatching CI, inspecting conclusions/logs, retrieving reports and safely editing runner configuration.
- **Android CI:** [.github/workflows/android-ci.yml](.github/workflows/android-ci.yml) — JDK/Gradle/SDK 37 JVM + emulator checks on push/PR.
- **Release/CD:** [.github/workflows/android-release.yml](.github/workflows/android-release.yml) — version tags only; requires repo secrets `ANDROID_RELEASE_KEYSTORE_BASE64`, `ANDROID_RELEASE_KEYSTORE_PASSWORD`, `ANDROID_RELEASE_KEY_ALIAS`, `ANDROID_RELEASE_KEY_PASSWORD`; runs tests, verifies signature and publishes APK + SHA256 to GitHub Releases. Never put keystore contents or passwords in git/chat.

## Product constraints to preserve

- Telegram acceptance is real official-app handoff + messages + upload/download on Nothing Phone (3a), over both Wi-Fi and cellular.
- TG relay egress defaults direct/independent from DPI. No-winner behavior is last-good, else neutral/no-desync TUN with “bypass unconfirmed” while bounded search continues.
- V1 YouTube oracle is manual playback in the official YouTube app; TLS/site/manifest probes do not prove playback.
- Safe test/search settings are editable in-app from V1 without APK rebuild; typed/validated settings are allowed, arbitrary executable remote configuration is not.
- Android build decisions: minSdk 29 (Android 10+; supersedes the earlier API 28 choice to match HEV's upstream AAR floor), release arm64-v8a, x86_64 CI/emulator, latest stable targetSdk at implementation/release; applicationId is `io.github.firstagentdev.byezapret`. API 28/Android 9 is out of scope.

## Local Windows / VS Code build (no Android Studio required)

The repository includes the official Gradle Wrapper pinned to Gradle 9.6.0. Install JDK 17, Python 3.11+, and Android SDK command-line tools; set `ANDROID_HOME`/`ANDROID_SDK_ROOT`, accept SDK licenses, and install `platforms;android-37.0`, `build-tools;37.0.0`, `platform-tools`, `ndk;27.2.12479018`, `cmake;3.22.1`, plus an API 37 Google APIs x86_64 system image for emulator tests. Android Studio is optional; it is only a convenient SDK/AVD UI.

From PowerShell at the repository root, run the host gates and local debug build:

```powershell
python -m unittest discover -s worklogs/android-dpi-tg-bypass/acceptance/tests -v
.\gradlew.bat --no-daemon :app:lintDebug :app:assembleDebug :app:testDebugUnitTest :app:assembleDebugAndroidTest
```

The Gradle wrapper downloads the pinned Gradle distribution on first use, so a system-wide Gradle installation is not needed. Once an API 37 emulator is booted and visible in `adb devices -l`, run `python .github/scripts/run_vpn_acceptance_mutations.py`; it automatically selects `gradlew.bat` on Windows and performs the baseline before mutation gates. Debug APK: `app\build\outputs\apk\debug\app-debug.apk`. Android reports are under `app\build\reports` and `app\build\outputs\androidTest-results`. The full strict Android acceptance script additionally needs Bash/Unix command-line tools; it prefers installed Gradle if present and otherwise uses the repository wrapper.

## Current status

ByeZapret identity is fixed to `io.github.firstagentdev.byezapret`; target API is 37. I01 is complete and I02 is the sole active increment; I03 must wait until I02 closes. The Android app, ByeDPI engine and HEV-backed VPN path are implemented and compile in the hosted JVM/lint/APK gate. I02 is not accepted: API 37 instrumentation repeatedly loses window focus to a SystemUI “isn't responding” dialog before the VPN interaction, so test-UID routed traffic, revoke, Proxy independence, mutations and the full 14-selector gate remain unverified. See the latest run record in `worklogs/android-dpi-tg-bypass/ledger.md`. I03–I05 remain sequential rolling-wave outlines.
