# Android DPI + Telegram bypass — planning repository

Планируемое Android-приложение объединяет ByeByeDPI (DPI engine/VpnService), tg-ws-proxy (локальный MTProto→WebSocket relay) и hostlist/strategy methodology из zapret. Целевая схема — два независимо управляемых контура TG + DPI.

**Важно:** эта ветка сейчас содержит планировочные документы, а не Android app source. В checkout отсутствуют `gradlew`, Gradle-модули, manifest, production code и Android acceptance runner. Документированные app selectors являются планами, пока не проверены в настоящем app checkout; реализация заблокирована до acceptance admission.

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

## Product constraints to preserve

- Telegram acceptance is real official-app handoff + messages + upload/download on Nothing Phone (3a), over both Wi-Fi and cellular.
- TG relay egress defaults direct/independent from DPI. No-winner behavior is last-good, else neutral/no-desync TUN with “bypass unconfirmed” while bounded search continues.
- V1 YouTube oracle is manual playback in the official YouTube app; TLS/site/manifest probes do not prove playback.
- Safe test/search settings are editable in-app from V1 without APK rebuild; typed/validated settings are allowed, arbitrary executable remote configuration is not.
- Android build decisions: minSdk 28, release arm64-v8a, x86_64 CI/emulator, latest stable targetSdk at implementation/release; choose applicationId before scaffold.

## Current status

I01 is a completed historical docs/research milestone only. I02 is the next active increment, still PLANNED and **admission-blocked** pending the actual Android project, verified test selectors, acceptance closure and sensitivity evidence. I03–I05 are rolling-wave outlines. No Android build, product test or device test has run in this checkout.
