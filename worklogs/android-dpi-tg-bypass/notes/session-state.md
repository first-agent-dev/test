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

## СЛЕДУЮЩЕЕ: STEP-I06-5.5 (mutational audit + закрытие)

- Adversarial review round 3 ЗАВЕРШЁН (`notes/adversarial-test-review-round-3.md`, E479): R3-01…R3-07 исправлены с kill-witness (R3-02 count-guard `annotations=9 discovered=8`; R3-05 `rejectsPhantomRenamedMethod` → KILLED); S1–S8 закрыты.
- Гейты пройдены ПОСЛЕ ревью (owner order): локально `LOCAL GATE OK`; GA run **50659418986** на `f7d4f6e` = success (JVM tests, lint, debug APK). Run 50653565578 на `bd1812f` был RED (-Werror nullability в TestLayerHygieneTest) — исправлено `#REV-3-07-1`.
- Осталось для 5.5: mutational audit — свести kill-записи всех мутаций слайса в ledger (5.1: mutate_presets_compose_policy_kills ×2 + policy pin; 5.2: deferred-gate проверка PENDING → фактические witness'ы из E476; 5.3: DiagnosticsUiReducerTest `capabilityState NOT_RUN→MEASURED` KILLED; 5.4: TestLayerHygieneTest `captureProjectionWitness()` KILLED; rev-3: count-guard + row-target KILLED), затем закрыть STEP-I06-5.5 в ledger. Device/emulator-приёмка = пользовательский слой (workflow_dispatch lane=full).
- mutate.py: `python3 scripts/mutate.py --mut 'PATH|||OLD|||NEW' --cmd '...' --expect-failure-regex '...'` (scripts/, без --jvm-class). Формат пинов: `#REV-3-N-N: необходимость` в сообщениях коммитов.
