# Session state (2026-12-20, STEP-I06-5.4 DONE)

Branch `arena/1a6b86a9-test`, HEAD `bd1812f` (pushed).

## Гейт-исполнение (БЕЗОПАСНО)

`bash scripts/test_local.sh` (python suites + JVM-class diagnostics; harness = self-contained,
Java/gradle в песочнице НЕТ — androidTest компилирует только CI) → `LOCAL GATE OK`
→ `git commit` → `git push origin arena/1a6b86a9-test`. `&&`-цепочка от `tail` СКРЫВАЕТ exit —
гейт всегда отдельной командой с `echo exit=$?`. Саммариз юнитов:
`python3 -m unittest discover 2>&1 | grep -E "^(FAIL|ERROR):|Ran |^OK$|FAILED"`.

## 5.4 ВЫПОЛНЕНО (`bd1812f`, +128/−504)

- device = ровно 8 смоков (DpiNativeLifecycle 3 + DpiProxy 1 + DpiVpn 3 + TgRelay 1);
  удалены 9 JVM-дублей + witness-механика (collectVisibleText СОХРАНЁН для
  awaitSharedNotification — вырезался ошибочно, восстановлен, fix label #I06-5-4-2);
  остаточные висячие `@Test` вычищены (#I06-5-4-1 — cut_method режет тело, НЕ аннотацию!).
- Новый `app/src/test/kotlin/dev/firstagent/androidbypass/acceptance/TestLayerHygieneTest.kt`
  (TEST-I06-5.2): allowlist 8 имён + запрет captureProjectionWitness/screenWatcher/
  ProjectionWitness/Sampler + walk-up до app/src/androidTest с fail-loud (`fail()`).
- Мутация шага: `captureProjectionWitness()` в DpiProxyAcceptanceTest → **KILLED**
  ("sampler/witness machinery must stay deleted"), RESTORE GREEN.
- Манифест 14→7 (A01,A07,A08,A10,A15,A17,A18; q29 A08/A15 целы).
- increment-02: 8 строк на JVM-твины (1.5/CI.2→PresetStoreTest#roundTripsValidVersionedPresetWithMatchingRevision;
  1.17/1.19/1.20/1.21/1.22/1.27→EngineStopTransitionTest/VpnLifecycleTransitionTest по именам в командах).
- Пины: test_plan_consistency (tuple 7, len 7, native-count 3, E383 bounded-ids пин ретирован
  с dispatchEngineResult, oracle fixture count 2→1, cleanup-checks сокращены);
  test_android_test_manifest (len 7, A18.test_ids-пин); test_plan_consistency_android_manifest
  (7/7/7, CI.2/1.5 assert ретирован); test_android_acceptance_runner (SELECTORS 7 + «exactly 7»/
  «Merged 7»); rc_release (A18/TEST-I02-2.1 + A07/A08 swap → TEST-I02-1.14).
- Инвентарь @Test **321** (TestLayerHygieneTest). increment-06 §8 stale «, N-A» вычищено (7).
- discover 226/226, LOCAL GATE OK. ledger E478.

## mutate.py контракт

`python3 scripts/mutate.py --mut 'PATH|||OLD|||NEW' --cmd 'bash scripts/test_local.sh --jvm-class X'
--expect-failure-regex '...'` (НЕ .github/scripts/ и БЕЗ --jvm-class у mutate). Вывод: падение
мутанта → restore → "RESTORE GREEN"; kill-свидетельство = первый блок с AssertionError/regex.

## СЛЕДУЮЩЕЕ: STEP-I06-5.5

- Финальные гейты: `bash scripts/test_local.sh` + полный Gradle-гейт
  (`./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest`
  — на стенде пользователя/CI; в песочнице java нет).
- Mutational audit: собрать kill-записи мутаций всех подшагов в ledger с kill-witness.
- Затем: остановочные проверки фаз, релизная цепочка, приёмка на устройстве (когда пользователь
  решит), Q67 shade backlog. План SLICE-I06-5 = increment-06 :406-425.
