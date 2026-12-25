# 2026-12-21 — Повторный source audit «системы переключения стратегий кнопкой» + R4-05/R4-06: фикс и архитектура

- **Основание (task 25, уточнение пользователя):** последний зелёный прогон = релиз 0.6.1-rc1; гейт пропустил СТАРЫЙ баг в системе переключения стратегий кнопкой. Пользователь: «Не смысла это смотреть, работай от сегодняшнего кода» (исторический diff-поиск отменён) и «Не выдумывай… Новые падения - твои» (seed-нарратив E485 отвергнут). Пункт 2 (провал `startHevVpnWithRoutedProbeStopCascadeAndSystemRevoke`) + R4-05/R4-06 — «бери в работу»: цель — чистая и надёжная архитектура; продуктовые правки санкционированы.
- **Метод:** сплошной обход сегодняшнего кода `d418b66` (EngineOrchestrator 1985 строк целиком, ByedpiEngineService stop-путь, ByedpiEngineClient, ByeZapretApplication receiver, EngineStopTransition) против нормативных контрактов INV7 (Switch owner / Callback lifecycle / Lifecycle retention / Persistence) и Q67 (owner-handoff, Projection SSOT). Скиллы `.github/skills/android-increment-workflow` (AI-NATIVE-PLAN-V2: INV-сначала, пирамида тестов, append-only ledger) и `android-adversarial-review` (убедись, что каждый тест умирает без проверяемого механизма).

## 1. Вопрос «почему `startHevVpn…` превращается в проверку переключения стратегий кнопкой»

Один владелец на все команды (INV7 «Switch owner»): и кнопка «Следующая стратегия», и тап по строке пула (`selectStrategy`), и Start проходят через один single-flight owner в `EngineOrchestrator` (`requestNextInternal`/`requestStart` → `startGate`). Тестовый флоу впервые выбирает стратегию (посев пула) и через тот же owner стартует движок. Если switch-транзакция зависает, `startGate` остаётся занятым — и старт возвращает «UI start not admitted by orchestrator». Тест падает на переключении, потому что переключение — общий владелец всех команд: любой баг этой системы валит обе кнопки сразу.

## 2. Находки (обе подтверждены на сегодняшнем коде)

### R4-06 — deadlock switch/stop-каскада на identity-less терминале (это и есть «старый баг кнопки»)

Цепочка на сегодняшнем коде:

1. Строка/Next → `selectStrategy`/`requestNextInternal` → `advanceSwitch` → `engineClient.stop()` (:1599 до правки) без request-идентичности.
2. Ответ сервиса на stop от **свежего/изолированного процесса** (`ByedpiEngineService.stopEngine`, ветка `IDLE`): код терминала из `LifecycleOutcomeStore` (retained outcome) и `runId` старого рана, **без** `dispatchId/argsDigest` (эхо живёт в полях процесса).
3. `onEngineResult` отбрасывает такой ответ заборами «старых вотчей»: `terminalIdentityMatches` (требует dispatch-echo) и `shouldApplyEngineCallback` (`callbackRunId < activeRunId`). **Заборы применяются к командному подтверждению собственной остановки.**
4. Владелец не получает «fresh acknowledgement» (нарушение INV7 Callback lifecycle) → `switchStopDispatched` не продвигается к exit-wait → транзакция зависает → `startGate` держится → Busy на всё; приложение лечится только перезапуском процесса.

Вариант для обычного Stop: ack формы `NoPriorRun` (`runId=0`) режется `shouldApplyEngineCallback` (`0 < activeRunId`) → `stopCleanupPending` залипает, маркеры каскада живут до coldStart.

### R4-05 — stale READY/FAILED после смерти движка без владельца

После out-of-band смерти `:engine` (crash/LMK/kill-fallback) стейт навсегда остаётся READY+VERIFIED: `applyStatusSnapshot` (F-D) была read-only даже когда никакой операции нет. INV7: «The UI cannot report healthy when the service/TUN has stopped», «on failure or process death, no unverified run is treated as READY; require explicit verified recovery». Дополнительно: терминал не сбрасывал статус атрибуции `PENDING`/`UNVERIFIED` (гвард `stableAttribution?.engine?.runId == runId` пропускал null-attribution) — проекция врала «активна» мёртвому рану.

## 3. Архитектура фикса (чистое разделение слоёв)

**Командные подтверждения ≠ run-колбэки.** Run-колбэки (STARTING/READY/терминалы ранов) и дальше фенсятся по run/dispatch identity — «старый вотч не мутирует новую транзакцию» (INV7). Командные подтверждения (stop-ack) коррелируются по **request id** — тому же паттерну, что уже есть у `queryStatus(queryId)`:

1. `EngineClientPort.stop(requestId: Long)` (default-delegate на `stop()` — фейки не тронуты); `ByedpiEngineClient.stop(…, requestId)` кладёт `EXTRA_STOP_REQUEST_ID`; `ByedpiEngineService` запоминает его полем `ackStopRequestId` и эхоит в каждом ack (свежий процесс отвечает коррелированно, даже не помня ран).
2. `EngineOrchestrator.onEngineResult(…, stopRequestId)`: коррелированный терминал **одним** редьюсером `applyEngineTerminal` (извлечён из старых веток — поведение идентично) сеттлит stop-край независимо от run-echo. Коррелированный `RESULT_STOPPING` армит второй settling-edge: `armStopExitFallback` — авторитетный exit процесса (kill-fallback сервиса шлёт никакого терминала; таймаут по INV7 не терминал). Оба ребра one-shot гасятся внутри редьюсера.
3. R4-05: `applyStatusSnapshot` при **отсутствии владельца** и ответе про **текущий** run сеттлит жизненный цикл (IDLE/FAILED + честная атрибуция). Защита F-D «не красить поверх in-flight» сохранена (отдельный пин); ответ про чужой/более старый run — только рендер.
4. Атрибуция снимается на любом применимом терминале (`stableAttribution == null || runId match || runId <= 0`).

Инвариант: **каждый владелец заканчивается событием** — коррелированным ack'ом, авторитетным exit'ом процесса, или авторитетным snapshot'ом; мёртвый движок больше не может держать gate.

## 4. Доказательства

- `app/src/test/.../EngineStopAckCorrelationTest.kt` — 8 пинов: switch-ack без run-identity промотывает переключение до promote (jvm-двойник device-провала), plain-stop-ack формы NoPriorRun сеттлит каскад, uncorrelated identity-less терминал отклонён (fencing сохранён), deadline-exit без терминала доводит switch, stale READY и stale FAILED сеттлятся на авторитетном snapshot, snapshot не сеттлит in-flight и чужой run.
- F-D-пин `statusSnapshotMaterializesTerminalFailureDetailAndSettlesStaleRun` (переименован; read-only-клауза для no-owner-случая суперседена R4-05, in-flight-клауза остаётся).
- Мета-пины @Test-инвентаря 328→336 (оба места `test_plan_consistency.py`); source-пины мета-гейта держатся.
- **Mutation witnesses:** выключение корреляции → 3 пина падают на своём оракуле; выключение settle → 2 пина падают; восстановлено → 90/90 (EngineStopAckCorrelationTest + EngineOrchestratorTest + PoolLadderPortTest + StrategySnapshotTest + EngineStopTransitionTest). LOCAL GATE OK (227 python + mypy + 3 journal).
- Device-прогон НЕ проводился (пользователь: «Пока не буду запускать») — все свидетельства локальные/JVM.

## 5. Что дальше (после решения пользователя запускать)

1. `run_acceptance.ps1 --adb … -ExpectSha <FULL_SHA>` — целевые смоуки `startHevVpnWithRoutedProbeStopCascadeAndSystemRevoke` и `startProxyAndCompleteRealSocksRequest` (pool#2 pin E485 остаётся в тест-слое).
2. Witness R4-01 (`SHADE_SYNC` broadcast → шторка без изменений, `logcat -b crash` пуст) — уже описан в аудите 20261220.
3. DEVICE GATE → релиз 0.6.1/Q67 (версия трогается отдельным release-коммитом).
4. Открытым остаётся F-E (исчезающая кнопка шторки — нужен device/UI renderer trace), A18/RV-PI-01/F-G; R4-03/R4-04 — doc-only.
