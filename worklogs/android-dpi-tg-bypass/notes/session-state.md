# Session state (2026-12-24, E501 — I07: первая группа проверена на LTE целиком; ищем запасной метод, ждём Wi-Fi)

Ветка `arena/4c83a3ed-test`, база `8257c06`. План: [`increment-07`](../increments/increment-07-relay-journal-and-strategy-check.md).

- **Сделано:** срез 1; срез 2 — STEP-I07-2.1…2.4 и 2.6: «Следующая» без перезапуска движка, обход только для выбранных сервисов, их QUIC закрыт, список сгруппирован по методу.
- **Следующее:** STEP-I07-2.5 — телефон, Wi-Fi и LTE. Срез 3 не начинать до него: лаборатория использует те же копии.
- **LTE разобран (E497, E498):** YouTube нужны OOB в начале, TLS-запись, разрезанная внутри `googlevideo`, и разрез внутри `youtubei`. Разбор — [`phone-log-lte`](phone-log-lte-2026-12-23.md).
- **Проверено на LTE (E499):** pool-29 работает целиком. Первые минуты сеть не пускала к Google ни с какой строкой, а pool-12 получила 👍 за чужие соединения.
- **Видео на LTE решает одно правило (E501):** 184 из 184 против 0 из 576. Ранний OOB нужен: `-r-6+se -s3+s` дала 0 из 36. Все рабочие строки — один метод, запасного нет.
- **Проверить на телефоне первым:** три кандидата в запасной метод на LTE своими строками (журнал LTE, пятый замер), весь список на Wi-Fi. Прошедшую добавить в список с новым id.
- **При следующей правке списка:** убрать pool-25 и pool-06 — портят ClientHello.
- **Ждёт решения владельца:** шкала оценок (Q68). Q69 — соединения не закрываем. Q70 — открытых запросов в проверке нет, повторов до 10 за 60 с.
- **Ждёт телефона и от среза 1:** остаток STEP-I07-1.5 — частный DNS, сутки использования. Отдельно проверить картинки Instagram при закрытом QUIC.
- **DEVICE GATE:** OPEN.

---

Ниже — история до 2026-12-21.

# Session state (2026-12-21, E488 — device 7/8: Q67-handoff гонка теста закрыта)

Branch `arena/1a6b86a9-test`, HEAD = `39d54bd` + E488-изменения: `DpiVpnAcceptanceTest.kt` (awaitPromotedWatch перед supersession-нажатием), `run_acceptance.ps1` (`-Suite method:<Class#method>` + нота про баннер BUILD FAILED).

## ТЕКУЩЕЕ (E488): device-20261221T055114Z @ `39d54bd` = 7/8; последний FAIL разобран до корня

- **Прогресс:** engine-only шторка (E487-fix-2), VPN, пробы, каскад, ревок — всё PASS. FAIL только `startHevVpn…` на Q67-handoff assert (:429).
- **Корень = ГОНКА ТЕСТА:** первый Next → switch 5→6 («Starting isolated engine run=6» в handoff-tail); action-ре-рендер на DISPATCH; второй Next жмётся ДО промоушена → контрактный `Busy(OPERATION_IN_PROGRESS)` («never supersedes in-flight work»). Продукт корректен.
- **E488:** `awaitPromotedWatch` (READY + activeRunId==stableRunId + VERIFIED + !pending + !gap) перед вторым нажатием; `-Suite method:Class#name` в run_acceptance.ps1 для быстрых циклов; нота «BUILD FAILED = любой упавший task, не только сборка».
- **СЛЕДУЮЩЕЕ:** пользователь прогоняет `-Suite method:dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest#startHevVpnWithRoutedProbeStopCascadeAndSystemRevoke`; параллельно `gh workflow run android-ci.yml --ref arena/1a6b86a9-test -f lane=full` до зелёного (аннотации: `gh api /repos/first-agent-dev/test/check-runs/<job-id>/annotations`). После зелёного и GO: witness R4-01, DEVICE GATE `--ExpectSha <FULL_SHA>`, релиз 0.6.1/Q67 (версия отдельным release-коммитом).

Branch `arena/1a6b86a9-test`, HEAD = `dfcf8fa` (E486) + E487-изменения (3 файла): `run_android_acceptance.sh` (run_gradle_phase — per-selector connectedDebugAndroidTest + per-selector `pm grant`), `test_android_acceptance_runner.py` (per-selector expected_calls), `DpiVpnAcceptanceTest.kt` (SHARED_NOTIFICATION_TIMEOUT_MS=30s + таймаут-диагностика в тексте AssertionError).

## ТЕКУЩЕЕ (E487): GA full-гейт 50728863761 — скрипт УСТАРЕЛ, фикс готов

- **Доказано:** `run_gradle_phase` слал CSV `Class#m1,…,Class#m7` одним `-P…class=` → AndroidJUnitRunner исполнял только ПОСЛЕДНЮЮ пару (collected=1 = startHevVpn = A18, missing=6). Идентично в 50537926912 (@ `194b03a`) — не регрессия, механика никогда не была зелёной. Мета-гейт был слеп (фейковый gradle разворачивал CSV). Рабочий эталон — `run_vpn_acceptance_mutations.py:613-617` (один селектор на вызов).
- **E487-фикс:** per-selector инвокации, XML вынос `TEST-sel<i>-` после каждой, продолжение после падений; per-selector `pm grant POST_NOTIFICATIONS` (E373-эскалация); `SHARED_NOTIFICATION_TIMEOUT_MS=30s` только для shared-surface ожиданий (ATD-лаг); диагностика таймаута (postNotifications/channel/seenStates/appOp) В тексте assert — самодиагностика через CI-аннотации (логи GA не скачать, blob вне egress).
- **СЛЕДУЮЩЕЕ:** commit+push E487 → `gh workflow run android-ci.yml --ref arena/1a6b86a9-test -f lane=full` → poll (`gh run view`, НЕ `gh run watch`) до зелёного. Если engine-only assert снова красный — причина НЕ в гранте, а в шторке/канале: читать диагностику из assert-текста в `gh api /repos/first-agent-dev/test/check-runs/<job-id>/annotations`.
- После зелёного и GO: witness R4-01, DEVICE GATE (`run_acceptance.ps1 --ExpectSha <FULL_SHA>`), релиз 0.6.1/Q67 (версия — отдельным release-коммитом). Пользователь тесты пока не запускает.

Ключевые артефакты: `reports/20261221-switch-source-audit-and-r4-05-06-fix.md` (E486), ledger E487.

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

## СЛЕДУЮЩЕЕ: SLICE-I06-5 ЗАКРЫТ (E480) — следующие вехи

- **STEP-I06-5.5 DONE (E480):** mutational audit — 9 kill-записей (MA-1…MA-9), все KILLED с assertion-witness + restore green; MA-5 (deferred-gate `SharedShadeCoalescer`) добавлен аудитом как закрытие зазора E476 R2. DoD: `LOCAL GATE OK` + GA run 50659418986 @ `f7d4f6e` (lint+assembleDebug+testDebugUnitTest + **assembleDebugAndroidTest** «Compile instrumentation APKs» + strict 321-саммарайзер) — матрица гейтов закрыта. DEVICE GATE: OPEN (8 смоков — на пользовательском прогоне).
- План increment-06: шаги 5.1–5.5 помечены DONE с номерами ledger (E474/E475/E477/E478/E480).
- Дальше по roadmap: device-приёмка восьми смоков (когда пользователь решит), остановочные проверки фаз, релизная цепочка v0.6.1 (versionCode 6 / tag / PR), Q67 shade backlog. Тег `v0.6.1` пользователь ставит руками.
- mutate.py: `python3 scripts/mutate.py --mut 'PATH|||OLD|||NEW' --cmd 'bash scripts/test_local.sh --jvm-class X' --expect-failure-regex '...'` (kill только с assertion-witness; «M1: KILLED by the expected assertion-failure witness» в stdout). GA-гейты: push lane = JVM job (включая «Compile instrumentation APKs»); эмуляторные lanes — workflow_dispatch (пользовательский слой).

## СЛЕДУЮЩЕЕ: source audit round 2 (E481, задача 22) — статус

- **Методичный adversarial source audit ВСЕГО production-кода (скилл android-adversarial-review, 5 фаз) ВЫПОЛНЕН.** Полный отчёт: `notes/adversarial-source-audit-round-2.md`.
- Findings (продукт НЕ трогали, патчи предложены текстом): R4-01 (Medium/Probable/P2 — pre-33 спуф SHADE_SYNC-ресиверов: подмена shade/FGS-уведомления, leak стратегии, crash через malformed Parcelable; фикс = signature-permission 6 сайтов; witness = `am broadcast` из shell на API 29–32); R4-02 (Low/Hardening/P3 — SOCKS thread-per-connection без капа); R4-03 (Low/Hardening/P3 — глобальный cleartext → NetworkSecurityConfig loopback-only); R4-04 (Info/Hardening/P4 — контент уведомления в logcat).
- Cleared 7 швов (Not a defect): кросс-процессные prefs (intent+digest/AtomicFile), PendingIntent-идентичность (data-URI run-binding), TLS-fronting (system CA + kws*-verifier), изол. валидатор, FileProvider, экспортная поверхность, Gson/scratch.
- Тесты к R4-xx намеренно НЕ добавлены (каждый пин идёт со своим патчем после апрува владельца — иначе красный suite); спеки тестов в отчёте.
- Гейты строго после ревью: `test_local.sh` = LOCAL GATE OK; GA run 50659418986 @ `f7d4f6e` зелёный. DEVICE GATE: OPEN (8 смоков).
- Дальше: апрув патчей R4-xx владельцем; device-приёмка (п. 18, опц. witness R4-01 на API 29–32); релиз 0.6.1; Q67.

## СЛЕДУЮЩЕЕ: R4-01/R4-02 ПРИМЕНЕНЫ (E482) — ожидание пользовательских тестов

- По апруву «R4-01, 02 - в работу» применены: signature-permission SHADE_SYNC (манифест + ContourShadeSync.kt + 6 сайтов + runCatching-mirror) и слот-кап Socks5ProxyServer (maxClients=64 + rejected-счётчик).
- Пины: ContourShadeSyncSecurityTest (5) + Socks5ProxyServerConnectionCapTest (2); инвентарь 321→328 (test_plan_consistency оба сайта). MA-10/MA-11 = M1: KILLED с assertion-witness + restore green. LOCAL GATE OK.
- R4-03/R4-04 — предложены, не применены (ждут апрува). DEVICE GATE OPEN: 8 смоков + witness R4-01 (`am broadcast` spoof на API 29–32) — пользователь проводит тесты; дальше релиз 0.6.1/Q67.
- GA push lane: run 50667934729 @ `9ceb109` = success (328-инвентарь + lint/assemble/assembleDebugAndroidTest); первый ран 50667167428 @ `d3cb3e1` упал на `-Werror` (`parentFile: File?` — повтор урока R3-07, fix=elvis). Ключевой урок: **любой `File.parentFile`/platform-nullable в тестах = elvis немедленно**, локальный стаб-гейт -Werror не ловит.

## СЛЕДУЮЩЕЕ: E483 — повторный device-прогон после фикса наблюдателя

- Прогон 2026-12-20 (2 ПК, i02-api37 AVD) падал на :229 «engine-only shared notification» — НЕ регрессия E482: dumpsys держит id=3108, а `getActiveNotifications()` на API 37 AVD слеп к своей записи. Правка факта: прошлые прогоны шли преимущественно на этом же эмуляторе (не «первый выход»); просто этот engine-only assert (пост-5.4) на девайсе раньше не исполнялся; механизм слепоты не подтверждён.
- Фиксы: E483-1 dual-surface await (менеджер + `dumpsys notification --noredact` shell-оракул со stand-in'ом); E483-2 `run_acceptance.ps1` ест `--adb/--run-id/--expect-sha/...` и `-Флаги` (PositionalBinding=$false; мусор — громкая ошибка). LOCAL GATE OK.
- Остаточный риск: action-оракулы merged/restarted (nextActionPendingIntent/identity) — если менеджер слеп везде, упадут с точным сообщением → следующий шаг FLAG_NO_CREATE/allow_listener. Дальше: пользователь повторяет прогон; затем DEVICE GATE (8 смоков + witness R4-01), релиз 0.6.1.

## СЛЕДУЮЩЕЕ: E484 — повторный прогон run_acceptance.ps1 после environment-parity фикса

- device-20261220T201011Z: 3 PASS / 5 FAIL — две причины: диалог POST_NOTIFICATIONS (нет pre-grant, есть у i02 как E373) убил UI-смоуки (NoActivityResumedException), host-фикстура :18080 не была запущена (ECONNREFUSED у preflight). Плюс парсер XML давал items=[].
- Фикс в run_acceptance.ps1: pre-grant pm grant + старт/остановка vpn_http_fixture.py (reuse по probe) + XPath-парсер //testsuite/testcase. LOCAL GATE OK. GA 50672907284 @ 8f7778a = success.
- Дальше: пользователь повторяет run_acceptance.ps1; ожидание — 8 смоков зелёные (или точечные остатки), затем DEVICE GATE CLOSED (E485), witness R4-01, релиз 0.6.1.

## СЛЕДУЮЩЕЕ: E485 запушен — повторный device-прогон + решение по R4-05/R4-06

- device-20261220T202305Z: 6/8, остатки РАЗОБРАНЫ: (1) DpiProxy-фикстура убита fake-сидом pool-01 (каждый прогон = свежие данные, AGP удаляет APK; seed `onPoolRowTap(0)` от 2026-12-14); (2) startHevVpn — switch-deadlock оркестратора на identity-less «Stop in IDLE» после stale-READY (raw-стоп предыдущего теста в cleanup).
- E485 (тест-слой): stream-safe pool-02 пин в DpiProxyAcceptanceTest + cleanup через orchestrator.requestStop при живом :1080. R4-05/R4-06 (продукт) задокументированы с патч-предложениями — НЕ тронуты, ждут вердикта пользователя.
- Дальше: пользователь перегоняет run_acceptance.ps1 (ожидание 8/8) + witness R4-01; пользователь решает: патчить R4-05/R4-06 в продукте или doc-only. Релиз 0.6.1/Q67 — после DEVICE GATE.
