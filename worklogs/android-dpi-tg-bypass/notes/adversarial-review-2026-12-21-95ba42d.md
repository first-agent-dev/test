# Adversarial review: 95ba42d — two-state engine projection + apply+hello sync step

- **Review date:** 2026-12-21
- **Reviewed SHA:** `95ba42dba0dad2de0b8c53360826d26a84fb726c` (task-28 commit, parent `d5fd7a2`)
- **Reviewer mode:** review-only (санкция на production-фиксы не получена → изменения не вносились)
- **Scope:** весь дифф `d5fd7a2..95ba42d` (15 файлов, +285/−233) + результаты GA-прогона
- **GA run:** `50784475395` — https://github.com/first-agent-dev/test/actions/runs/50784475395
- **Playbook:** `.github/skills/android-adversarial-review/`
- **Verification used:** чтение кода/тестов/скриптов/CI; `git diff --check`; полный локальный гейт; GA-прогон; попытка мутационных проб (`scripts/mutate.py`) — заблокирована F1

## GA results (run 50784475395)

- **Conclusion: success**, SHA прогона = точное совпадение с `95ba42d`.
- Job «JVM tests, lint, debug APK» (4m29s): JVM unit tests ✓, lint ✓, debug APK ✓. Строгий summarizer (inventory-vs-results, red on incomplete) прошёл на 342 селекторах — значит все 8 новых тестов EngineStatusProjectionTest реально выполнились в Gradle-прогоне (локально они не запускаются — см. F1).
- Q29 diagnostic job (non-gating) и API-35 emulator acceptance — не запускались (триггеры push-прогона), ожидаемо.
- Аннотации: рутина (prebuilt-APK pre-grant skip в emulator-джобе, bounded ANR/window/pressure captures) — продуктовых доказательств не добавляют.

## Findings summary

| ID | Severity | Confidence | Class | Short description |
|----|----------|------------|-------|-------------------|
| F1 | P2 | Probable | Tests/Gates (harness regression) | `nextAdmissionEvent` размещён в Android-файле DpiTelemetry.kt → heuristic closure локального `--jvm-class`-харнеса/мутатора не компилируется: падают и новый `EngineStatusProjectionTest`, и существующий `EngineOrchestratorTest` (`unresolved reference 'nextAdmissionEvent'`) |
| F2 | P3 | Possible | Concurrency | Lost-update гонка `lastShadeFingerprint` (compare-then-act на @Volatile из двух потоков): stale-рендер может перетереть свежий в steady state |
| F3 | P3 | Possible | User-visible claims/UX | На границах start/stop одиночная transition-эмиссия несёт фазовый лейбл «Переключение стратегии» вместо целевого состояния («Остановлен»/«Работает») — одно-эмиссионная вспышка неверной строки |
| F4 | P4 | Hardening | Tests | Нет JVM-покрытия триггера синхро-шага (fingerprint-гейт живёт в Android-сервисе); DiagnosticReportExporterTest не пинит новые ENUM_VALUES/SAFE_PHASES/NEXT_ADMISSION строки |
| F5 | P4 | Hardening | Correctness (ids) | txId `admit-$ts-$hash` коллизионноопасен в пределах миллисекунды; `hashCode` не стабилен между процессами |
| F6 | P4 | Observation | UX/perf | После удаления coalescer каденс рендеров уведомления ограничен только частотой событий движка (~1/s) — мониторить на hammer-прогонах (OEM rate-limit) |
| N1 | Needs clarification | — | User-facing completeness | Подтверждённая модель пользователя — «всего 2 глобальных состояния»; в поставке contour-строки уведомления сохранены (acceptance-пины) — если владелец хочет полный вывод в 2 строки, это отдельный шаг |

Нет P0/P1: производственного краша, неверного ветвления state machine, регрессии контракта, ослабления гейта в диффе или ошибки локализации не найдено. Требования задачи 28 выполнены: уведомление = проекция движка, синхро-шаг apply+hello (`publishStableAttribution`), заявки (claims) вынесены в телеметрию диагностики, верхняя строка = та же модель (change-driven рендеры).

## Detailed findings

### F1 — харнес-регрессия: `nextAdmissionEvent` в Android-файле ломает JVM-class closure
- **Status:** Open — fix required
- **Severity:** P2
- **Confidence:** Probable — воспроизводится локально командой из документированного workflow
- **Component/area:** tests/gates — `scripts/test_local.sh --jvm-class`, `scripts/mutate.py`; файл `DpiTelemetry.kt` / точка вызова `EngineOrchestrator.reportShadeNextAdmission`
- **User-visible claim:** пользователь напрямую не затронут; разработчик теряет локальную диагностику и мутационные пробы для core-наборов (включая Основной `EngineOrchestratorTest` и новый `EngineStatusProjectionTest`)
- **Exact trigger:** `bash scripts/test_local.sh --jvm-class EngineOrchestratorTest` (и `--jvm-class EngineStatusProjectionTest`) на `95ba42d`
- **Observed evidence:** `closure stalled; remaining errors: EngineOrchestrator.kt:677:30: error: unresolved reference 'nextAdmissionEvent'` → `JVM CLASS DIAGNOSTIC FAILED`; база `mutate.py` отказывает (`BASELINE RED/INCOMPLETE`) — мутационные пробы невозможны
- **Expected behavior:** локальный class-diagnostic/mutation-харнес должен компилировать чистые тесты, как до коммита (его heuristic closure тянет только Android-free файлы и не разрешает lowercase-символы из файлов вне замыкания)
- **Root-cause hypothesis:** фабрика события `nextAdmissionEvent` (pure Kotlin) физически размещена в `DpiTelemetry.kt` — Android-tainted файле (android.content/annotations импорты), который closure не включает; чистый `EngineOrchestrator` ссылается на функцию из него → замыкание не компилируется
- **Related test coverage:** паттерн репозитория — pure-фабрики событий живут в Android-free файлах (сам `TelemetryEvent.kt` включается в closure); миграция фабрики в `TelemetryEvent.kt` чинит оба замыкания
- **Exact suggested fix:** перенести `nextAdmissionEvent` (и при желании `acceptedUserVoteEvent` — см. риск) из `DpiTelemetry.kt` в чистый `TelemetryEvent.kt`; точка вызова `reportShadeNextAdmission` не меняется
- **Exact test plan:** (1) `bash scripts/test_local.sh --jvm-class EngineOrchestratorTest` → green; (2) `--jvm-class EngineStatusProjectionTest` → green; (3) мутационные пробы kill-power (см. «Verification» ниже) — обе обязаны KILLED с ожидаемыми именами тестов; (4) полный `./scripts/test_local.sh`; (5) GA.

### F2 — lost-update гонка `lastShadeFingerprint`
- **Status:** Open — fix requested
- **Severity:** P3
- **Confidence:** Possible — механика подтверждена чтением кода, симптом узкооконный
- **Component/area:** production — `VpnModeService` (render-gate: updateUi / onAiimsState)
- **User-visible claim:** «уведомление и верхняя строка всегда показывают актуальную проекцию движка» — в узком окне возможен показ устаревшей строки до следующей эмиссии
- **Exact trigger:** параллельные потоки UI-обновлений: `applyUpdate` (engine-events thread через `onAiimsState`) и `mainHandler.post`-колбэки (`updateUi`) одновременно проходят `shadeFingerprintOf(content) != lastShadeFingerprint` и оба пишут `lastShadeFingerprint`/`ShadeRenderModel`
- **Observed evidence:** чтение кода: `@Volatile`-поле используется как «check-then-act» без атомарного guard (в старом coalescer-прототипе та же механика была замкнута на один UI-поток; после перехода на два эмиттера guard размазан)
- **Expected behavior:** правило «newest content wins» должно быть атомарным: если свежий рендер уже выставлен, устаревший не должен его перетирать
- **Root-cause hypothesis:** отсутствие единого атомарного keepNewest/guard на границе fingerprint→ShadeRenderModel
- **Related test coverage:** отсутствует (VpnModeService — Android-сервис; паттерн репо — выносить такое в pure-хелпер с тестом, как было у удалённого SharedShadeCoalescer)
- **Exact suggested fix:** семантика — атомарный «обновляй только если моё содержимое новее последнего записанного» (однопоточный guard/latest-wins примитив на общем gate для обоих эмиттеров); удалённый `SharedShadeCoalescerTest.keepNewest` был бы естественным местом такого теста
- **Exact test plan:** вынести gate в pure-хелпер + юнит-тест на интерливинг (два конкурентных вызова → ровно один рендер, содержимое последнего); мутация порядка → KILLED.

### F3 — одно-эмиссионный неверный лейбл на границах start/stop
- **Status:** Open — fix requested
- **Severity:** P3
- **Confidence:** Possible
- **Component/area:** production — `EngineStatusProjection.engineStatusProjection` + transition-эмиссии `transformShadeForOtpMutation` / `pollAiims`
- **User-visible claim:** строка статуса/уведомления = текущая фаза; на границе стопа/старта одна эмиссия показывает «Переключение стратегии» (или «Остановлен» на старте) вместо целевого состояния
- **Exact trigger:** stop-каскад: `setOpState(Switching(target=STOPPED))` + операторная транзакция эмитят рендер ДО `setOpState(STOPPED)` → одна эмиссия «Переключение стратегии», затем «Остановлен» (окно ≈ 1.0–1.3s по данным диагностики; на старте зеркально — вспышка «Остановлен» вместо «Работает»)
- **Observed evidence:** `engineStatusProjection` отдаёт Switching при `pendingTransition != null` независимо от того, является ли переход «переключением стратегии» в UX-смысле (стоп/старт-границы им не являются)
- **Expected behavior:** на границах стопа/старта лейбл сразу целевой: «Остановлен» при остановке, фазовый («Работает»/«Переключение») при старте
- **Root-cause hypothesis:** проекция смешивает «идёт транзакция» (движковый факт) и «переключение стратегии» (UX-состояние)
- **Related test coverage:** EngineStatusProjectionTest покрывает pendingTransition→Switching как ТРЕБОВАНИЕ (синхронизация) — порядок ветвей/порядок эмиссий не покрыт
- **Exact suggested fix:** семантика — различать транзакции, приводящие к стопу/старту, и mid-switch транзакции: на стоп-границе проекция не должна «мелькать» переходом; вариант — порядок эмиссий (терминальный setOpState раньше рендера) либо фазово-зависимый лейбл в transition-эмиссии
- **Exact test plan:** расширить EngineStatusProjectionTest кортежами границ (target=STOPPED при pendingTransition; start-edge) — ожидаемый лейбл = целевое состояние; мутация порядка ветвей → KILLED.

### F4 — слабое покрытие нового механизма (Hardening)
- **Status:** Open
- **Severity:** P4
- **Confidence:** Hardening
- **Component/area:** tests — `VpnModeService` fingerprint-гейт (без JVM-теста), `DiagnosticReportExporterTest` (не пинит новые строки)
- **User-visible claim:** нет прямой; риск регрессии без свидетеля
- **Exact trigger:** мутация условия триггера синхро-шага (`fingerprint != lastFingerprint`) или allowlist-строк ENUM_VALUES/SAFE_PHASES пройдёт незамеченной
- **Observed evidence:** в диффе новые прогоны только для проекции; exporter-тесты не расширены под NEXT_ADMISSION
- **Expected behavior:** каждый новый проверяемый механизм имеет убиваемый тест (skill 3.2)
- **Root-cause hypothesis:** логика триггера живёт внутри Android-сервиса (не вынесена в pure-хелпер); строки exporter'а не запинены
- **Related test coverage:** DiagnosticReportExporterTest существует (можно расширить), SharedShadeCoalescerTest удалён (паттерн pure-хелпер+тест утрачен)
- **Exact suggested fix:** вынести решение «нужен ли синхро-шаг» в pure-хелпер (паттерн репо) + тест; расширить DiagnosticReportExporterTest пинами ENUM_VALUES/SAFE_PHASES и NEXT_ADMISSION-событий
- **Exact test plan:** мутации условия и allowlist-строк → KILLED именами новых тестов.

### F5 — txId admission-событий коллизионноопасен и нестабилен
- **Status:** Open
- **Severity:** P4
- **Confidence:** Hardening
- **Component/area:** production — `EngineOrchestrator.requestNextFromShade` (txId `admit-$ts-$hash`)
- **User-visible claim:** нет прямой; дедуп журнала по txId может потерять вердикт при коллизии
- **Exact trigger:** два admission-решения в одну миллисекунду с равным `hashCode` (hash строк в пределах процесса детерминирован, но НЕ между процессами: JVM/ART различаются)
- **Observed evidence:** `admit-${System.currentTimeMillis()}-${text.hashCode()}`; в событии уже есть `engineRevision` — естественный дискриминатор
- **Expected behavior:** txId уникален в пределах сервиса и стабилен между процессами
- **Root-cause hypothesis:** время+не-стабильный hash вместо монотонного счётчика/движковой ревизии
- **Related test coverage:** EngineOrchestratorTest пины nextActionAdmission (было сохранено); формат txId не пинен
- **Exact suggested fix:** включить в txId engineRevision и монотонный счётчик; hash — только стабильный (например, длины/хеш строки через фиксированный алгоритм) либо убрать
- **Exact test plan:** юнит-тест на генерацию id (уникальность в пределах мс, стабильность между запусками) + пин формата.

### F6 — каденс рендеров уведомления после удаления coalescer (Observation)
- **Status:** Monitor
- **Severity:** P4
- **Confidence:** Observation
- **Component/area:** production — `VpnModeService` render path
- **User-visible claim:** нет прямой; риск OEM-лимитов на частоту обновлений уведомлений
- **Exact trigger:** hammer-прогон с высокой частотой событий движка
- **Observed evidence:** coalescer удалён по требованиям задачи; каденс ограничен частотой событий (~1/s в наблюдаемых сессиях); контент change-driven (не перерисовывается без изменений)
- **Expected behavior:** при превышении OEM-лимитов уведомление не должно «отставать» молча
- **Root-cause hypothesis:** отсутствие искусственного rate-limit (признано допустимым для модели «новейший контент»)
- **Related test coverage:** —
- **Exact suggested fix:** на данном этапе — только мониторинг hammer-прогонов; при симптомах — восстановить сглаживание как чистый latest-wins throttle БЕЗ очередей (новейший контент всегда выигрывает)
- **Exact test plan:** hammer-прогон на устройстве с наблюдением частоты обновлений и OEM-логов.

### N1 — «2 глобальных состояния» vs сохранённые contour-строки (Needs clarification)
- **Status:** Needs clarification (владелец)
- **Severity:** UX-completeness (не дефект по текущим acceptance-пинам)
- **Component/area:** notification content — `ContourShade`/strings; acceptance-пины `:222`/`:241`/`:333` фиксируют «ByeDPI работает…»/«VPN активен…» как обязательный контент EXTRA_TEXT
- **Conflict:** пользователь подтвердил «в комменте всего 2 глобальных состояния: стратегия #N или фаза»; поставка сохраняет контур-строки и системную строку (якорь = проекция). Строгое чтение модели потребует полного вывода шторки в 2 строки — это ломает три acceptance-пина (нельзя делать молча)
- **Exact next action:** владелец подтверждает: (а) текущее поведение (якорь-проекция + контур-строки как детали) закрепить в acceptance, или (б) заказать отдельный шаг с переписыванием оракулов `:222`/`:241`/`:333` и полным 2-строчным выводом.

## Verification status

- `git diff --check d5fd7a2..95ba42d` — clean ✓
- `./scripts/test_local.sh` (полный локальный гейт) — LOCAL GATE OK (230 python + mypy + journal subset) ✓ (на момент коммита задачи 28)
- GA `50784475395` — success, SHA exact ✓; строгий JVM-summarizer прошёл (342 селектора)
- **Мутационные пробы kill-power — НЕ ВЫПОЛНЕНЫ (заблокированы F1):** baseline `--jvm-class` не компилируется. Готовые команды после фикса F1:
  - `python3 scripts/mutate.py --mut 'app/src/main/kotlin/io/github/firstagentdev/byezapret/EngineStatusProjection.kt|||-> EngineStatusProjection.Switching|||-> EngineStatusProjection.Running' --cmd 'bash scripts/test_local.sh --jvm-class EngineStatusProjectionTest' --expect-failure-regex 'pendingTransitionIsSwitchingEvenWhilePhaseStillRunning|startPhasesAreSwitching'`
  - `python3 scripts/mutate.py --mut 'app/src/main/kotlin/io/github/firstagentdev/byezapret/EngineStatusProjection.kt|||-> EngineStatusProjection.Stopped|||-> EngineStatusProjection.Running' --cmd 'bash scripts/test_local.sh --jvm-class EngineStatusProjectionTest' --expect-failure-regex 'stoppingBeatsTransitionsAndIsStopped|stoppedFailedAndUnknownAreStopped'`

## Examine-and-reject records

- **Content-hash fingerprint как триггер синхро-шага:** отвергнуто — «same content, different emit» (повторный пост того же контента) не различим по хешу, а синхро-шаг обязан покрывать именно повторную привязку после hello (runId меняется). Оставлен уникальный ключ снапшота + change-driven рендер.
- **Сохранение coalescer/urgent для rate-limit и newest-wins:** отвергнуто — в новой модели очередь отложенных постов не нужна (новейший контент эмитится событийно), остаточный риск каденса зафиксирован как F6 (мониторинг).
- **Потеря мониторинг-статуса «заявка принята/отклонена» в статусной строке:** отвергнуто как дефект — пользователь явно развёл слои: статусы заявок = отладочная информация в диагностике (закрыто NEXT_ADMISSION-телеметрией + allowlist exporter'а), не UI.

## Handoff

- **Next action:** владелец/автор задачи — санкция на фиксы F1 (обязательный, P2) и F2/F3 (рекомендуемые); после фикса F1 — догнать мутационные пробы (команды выше) и полный гейт + GA. N1 — решение владельца по форме уведомления.
- **Recommended order:** F1 (3 строки, чинит харнес) → мутационные пробы → F2 (pure-хелпер gate + тест) → F3 (порядок/лейбл границ) → F4/F5 (hardening) → N1 (по решению владельца).

## Resolution (2026-12-21 — владелец санкционировал фиксы; всё ниже доставлено)

- **N1 — закрыта владельцем:** «2 глобальных состояния» реализованы как проекция-анкер (блок со стратегией), контур-строки («ByeDPI работает…», «VPN активен…») остаются — **принято как утверждённая модель**. Акцептансы `:222`/`:241`/`:333` не трогались.
- **F1 — FIXED:** `nextAdmissionEvent` перенесён из Android-файла `DpiTelemetry.kt` в чистый `EngineOrchestrator.kt` (рядом с `NextAdmission`; в `TelemetryEvent.kt` не проходит — фиксированный journal-subset closure его не компилирует). Свидетельства: `--jvm-class EngineStatusProjectionTest ShadeRenderGateTest` = 12/12 OK (25 main + 2 test compiled), `--jvm-class EngineOrchestratorTest` = 61/61 OK, `--jvm-class DiagnosticReportExporterTest` = 1/1 OK.
- **F2 — FIXED:** новый pure-хелпер `ShadeRenderGate` (atomic latest-wins: `begin()` на входе эмиссии → `shouldRender(attempt, key)` → `markRendered`/`reset`) вместо compare-then-act на @Volatile в `VpnModeService`; `ShadeRenderGateTest` (4 теста, включая детерминированный интерливинг «stale-commit-later проигрывает»).
- **F3 — FIXED (порядок эмиссий, паттерн D56):** `setOpState` (VALIDATING/AWAITING_EXIT / AWAITING_VPN_TERMINAL) теперь эмитится ДО `pendingTransition=true` рендера в requestStart/requestStop; проекция не менялась (контракт «Stopped beats transitions» сохранён). Свидетели: `EngineOrchestratorTest#stopRequestNeverRendersPendingTransitionWhilePhaseStillRunning`, `#startRequestNeverRendersPendingTransitionWhilePhaseStillStopped`.
- **F4 — FIXED (частично, hardening):** `DiagnosticReportExporterTest` пинит NEXT_ADMISSION-строку на экспортной границе (phase BUSY + ENUM_VALUES `admissionReason=OPERATION_IN_PROGRESS` + fail-closed канареечный payload-ключ). Триггер синхро-шага покрыт семантикой gate-тестов (F2). Выделение отдельного pure-хелпера триггера не потребовалось.
- **F5 — FIXED:** txId admission-вердиктов = `admit-<ms>-<runId>-<sequence>` (монотонный `AtomicLong` в оркестраторе, без `hashCode`); свидетель `EngineOrchestratorTest#admissionTxIdsStayUniqueWithinTheSameMillisecond` (формат-пин `admit-\d+-\d+-\d+`).
- **F6 — Monitor (без изменений):** каденс рендеров наблюдается на hammer-прогонах.
- **Мутационные пробы kill-power (ранее заблокированы F1) — ВЫПОЛНЕНЫ, все KILLED со свидетелями:**
  - `Switching→Running` в `EngineStatusProjection.kt` → свидетели `pendingTransitionIsSwitchingEvenWhilePhaseStillRunning|startPhasesAreSwitching`;
  - `Stopped→Running` → свидетели `stoppingBeatsTransitionsAndIsStopped|stoppedFailedAndUnknownAreStopped`;
  - txId `admit-$timestampMs-$runId-$sequence → admit-$timestampMs` в `EngineOrchestrator.kt` → свидетель `admissionTxIdsStayUniqueWithinTheSameMillisecond`.
- **Интеграция чужой ветки `arena/45855de1-test` (по запросу владельца):** взяты 5 содержательных коммитов cherry-pick'ом с сохранением авторства: `c501c90`←69940dc (attempt-journal + Gradle fallback + checksum-pin wrapper + capture-quality оракул «усечённый захват ≠ отсутствие»), `5896d3a`←a393e4a, `2c6f9ea`←567285f (утечка GITHUB_ENV), `54163ce`←b47483d, `8549ed7`←c00bb8d (честный KDoc: тест не жмёт старый токен). cf7de66 — контент уже был в дереве (через E489-merge) — пропущен; CI «test logs»-коммиты — сгенерированные артефакты, не брались. Ревью: summarizer стал строже (не ослаблен), механика E487/E489 сохранена, wrapper получил `distributionSha256Sum`. Их tip зелёный в их CI (run 50777510710).
- **Пины:** инвентарь @Test **342→349** (+2 F3 + 4 gate + 1 F5); `test_plan_consistency.py:634/:764`. Полный локальный гейт LOCAL GATE OK, `git diff --check` clean.
