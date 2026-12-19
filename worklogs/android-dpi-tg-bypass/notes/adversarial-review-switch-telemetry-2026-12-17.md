# Adversarial review — переключение стратегий и предложение об отчёте до 1000 событий

- **Дата:** 2026-12-17
- **Проверенный checkout:** ветка `arena/a2930438-test`, HEAD `4617004` (`release: prepare v0.6.1-rc-1`), рабочее дерево до review чистое.
- **Статус:** source-based review / предложения; **не** нормативное изменение I06 и не разрешение на реализацию.
- **Объём:** ранее предложенная политика `1 Accepted + Busy для повторов без очереди`, foreground/background lifecycle, новый счётчик до 1000 строк отчёта и подробная телеметрия попыток Next.
- **Границы:** I05 остаётся закрытым и byte-frozen; его single-flight и отсутствие очереди сохраняются. Shadow telemetry не управляет runtime и не запускает автоматические переключения. Telegram остаётся вне switch path.

## Краткий вердикт

Направление верное: один владелец операции, явный `Busy`, отсутствие скрытой очереди, состояние для Activity и уведомления из одного источника. Но предложенную архитектуру нельзя безопасно реализовывать без уточнения транзакционной границы переключения и поведения status-query. В текущем исходнике есть два высокорисковых сочетания, которые особенно подходят под описанный сценарий с быстрыми нажатиями и повторным открытием Activity:

1. На `RESULT_READY` single-flight gate освобождается, хотя внутреннее состояние прежнего switch остаётся активным для F-01 rollback. Новый Next может перезаписать контекст этой незавершённой rollback-защиты.
2. `onResume()` отправляет engine status-query во время многих фаз switch, а ответ запроса проходит через тот же `onEngineResult`, что и реальный lifecycle callback. Status snapshot поэтому может запустить переходную ветку или exit-wait второй раз.

Это **подтверждённые source-level interleavings/контрактные риски**, а не доказанные причины конкретного пользовательского сбоя: в приложенном отчёте нет попыток Next и их результатов. Для F-01/F-02/F-04/F-05 нужно доказать наблюдаемый эффект acceptance-тестом; сам факт перезаписи/повторного входа — основание тестировать, не диагноз инцидента. Текущий путь уведомления достоверно теряет ответ `Busy`, из-за чего отказ может выглядеть как сломанная кнопка.

## Что позволяют заключить имеющиеся отчёты

- Один ранее присланный отчёт содержит 8 `COMMITTED`, хотя в сообщении пользователя было указано 20+ переключений; второй содержит 102 события и 12 `COMMITTED`.
- Во втором нет отдельных `NEXT_REQUESTED`/admission/rejection rows, а все события имеют одинаковый `timestampCoarse` (hour bucket). Размер файла — 17 256 B.
- Поэтому нельзя отличить недоставленный shade action от `Busy`/не-READY отказа, неуспешного switch, пропуска в producer или потери/обрезки telemetry; одинаковый час не даёт порядка 50-ms burst. Ни один из найденных source-level рисков сам по себе не устанавливает причину исходного сбоя.

## Сохранить как контракт

1. Ни одна точка (Tap, Shade action, Activity resume, notification action) не создаёт параллельную транзакцию; явный отказ должен дойти до UI/уведомления.
2. Gate принадлежит общему owner и освобождается только после terminal + cleanup; stale token не освобождает новую транзакцию.
3. Status-query — read-only snapshot, не команда и не повтор lifecycle edge.
4. Engine echo, пользовательский commit/last-good promotion и recovery/adoption — разные факты.
5. Persisted Attempt/Admission rows описывают только запрос, полученный app; они не могут доказать, что Android доставил action, если app его не увидел.
6. Один accepted engine operation и его результат не могут быть подсчитаны по одному лишь числу notification taps.

## F-01 — [P0] READY освобождает gate, rollback window ещё активен

### Кодовый путь

`EngineOrchestrator.onEngineResult(READY)` при `switchActive && !switchPromoted && switchTarget != null` вызывает `promoteSwitch()`, затем **в любом случае** `startGate.finish()`, `setOpState(READY)`. `promoteSwitch()` выставляет `switchPromoted = true` и `expectedGapOpen = false`, записывает `COMMITTED`, но не вызывает `clearSwitchState()`. Таким образом, UI и gate говорят «READY/свободно», а `switchActive`, incumbent args/state и target context всё ещё принадлежат старому switch.

Если в это окно приходит `requestNext()`, `startGate.tryBegin("switch")` успешен, после чего `requestNext()` обнуляет старые `switchPromoted/Target/txId/...` поля. При следующем позднем `RESULT_STOPPED/FAILED` для того же READY run код больше не знает, что это promoted switch, и не вызывает предусмотренный F-01 `beginRollback()`. Это source-level race установлен; не установлено, что он совпал с показанной пользователем последовательностью.

Существующий тест `stoppedAfterReadyDuringActiveSwitchAlsoRollsBack` покрывает только один активный switch + late terminal → rollback. Он не посылает вторую Next-команду до terminal, поэтому не может опровергнуть перезапись полей.

### Что измерять

- Старый/новый `operationId`, `dispatchId`, `runId`, target/incumbent config identity; точка release gate; фазы callback; terminal owner; `expectedGapOpen`.
- Late terminal для исходного run должен быть применён к исходному operation, открыть rollback gap и запустить исходный incumbent ровно один раз.
- Ответ на новую Next-команду должен соответствовать отдельному owner policy; нельзя выводить его из поведения `LatestOnly`.

### Рекомендация в момент ревью (историческая)

Задать продуктовый вопрос о пост-READY rollback watch до изменения кода. Не закрывать watch произвольным таймером и не заменять проверку supersession-трюком; тестировать оба поздних terminal результата `STOPPED/FAILED`. После выбора — один owner + typed admission и multi-event trace.

## F-02 — [P1] status-query обрабатывается как lifecycle event

### Кодовый путь

`requestStatusQuery()` отправляет `QUERY_STATUS`; `onEngineResult()` принимает опциональный `queryId`, но после базовой identity проверки dispatch/run некоторые ветви выглядят как обычные lifecycle transitions. В `onResume()` есть query после engine READY; системный callback и query snapshot могут прийти в любом порядке. Для `STOPPED` путь очищает attribution/markers, может запускать `awaitExit`; `FAILED` вызывает rollback/failure; повторная доставка snapshot может повторить side-effect, если owner/phase fences недостаточны.

Это доказательство interleaving, не доказательство фактического дубля в пользовательском incident. `queryId` сам по себе недостаточен — нужен режим `snapshotOnly` либо отдельный read-only handler и сравнение наблюдения с текущим owner state.

### Required oracle

| Sequence | Expected |
|---|---|
| callback → same `READY` snapshot | одно READY/commit, один gate release |
| snapshot → matching callback | callback performs transition once; snapshot no-op |
| snapshot says `STOPPED`, callback says `STOPPED` | только matching lifecycle callback запускает cleanup/rollback; один `awaitExit` |
| stale query for old dispatch | no state, attribution, telemetry, marker or gate mutation |
| status query during owned work | render sticky owner state; no transition re-entry |

Проверять вызовы `stop/awaitExit/start`, terminal persistence, UI sequence и event count, а не только итоговый `READY`.

## F-03 — [P1] Shade caller игнорирует boolean admission

`VpnModeService` вызывает `orchestrator.requestNext()` и не использует Boolean. Если запрос отклонён из-за `opState`, маркера или занятого gate, notification action остаётся видимо «немой». Это подтверждённое поведение caller; причина конкретного внешнего ощущения неизвестна. Решение — typed `Accepted|Busy|NotReady|StaleAction`, sticky notice в общей state-модели Activity/notification и no queue.

## F-04 — [P1] PendingIntent action identity не содержит generation

`PendingIntent.FLAG_UPDATE_CURRENT` + тот же action/requestCode может обновлять extras существующего notification token, но ещё живой старый token сам по себе нельзя всегда отличить по extras. Нужны per-render action identity/requestCode or data URI, owner-side validation и Android boundary test: сохранить старый object, обновить notification, send старый token и проверить `StaleAction`, не новую команду.

## F-05 — [P1] Shade intent может затереть `ResultReceiver`

Общий `pendingStartResultReceiver` хранится полем service и присваивается из lifecycle intents. Shade intent без receiver может присвоить `null` во время `STARTING`, что ломает обещанный callback start/cascade. Нужен отдельный typed lifecycle-command context и проверка real service result boundary, а не только router/unit.

## F-06 — [P1] Ticket echo не означает commit

`DispatchTicket` создаётся до target dispatch. Его echo доказывает, какой config/dispatch запущен, но не факт, что main process успел сохранить/promote target `SessionState`/Plan. Main может погибнуть после target READY и до commit. Для cold adoption нужен соответствующий durable commit marker/receipt; без него — `ATTRIBUTION_UNVERIFIED`, без auto-adopt/rollback и без votes/run telemetry.

## F-07 — [P1] 1000 строк нельзя гарантировать одним изменением MAX_EVENTS

### Проверенные limits в review checkout

- ring: `MAX_EVENTS=256`, `MAX_RING_BYTES=256 KiB`, `MAX_AGE_MS=30 days`, `MAX_EVENT_BYTES=2 KiB`, payload read/write `MAX_PAYLOAD_BYTES=384 KiB`;
- file export: `MAX_FILE_BYTES=512 KiB`, clipboard: `MAX_CLIPBOARD_BYTES=64 KiB`;
- exporter принимает только `List<TelemetryEvent>`, принимает rows в порядке списка и прекращает добавление после оценки байтов. `DiagnosticReport` не содержит `fileEventsIncluded/fileEventsOmitted` либо независимый `clipboardEventsIncluded/clipboardEventsOmitted`.

Эти значения описывают состояние кода **на review snapshot**, а не предписывают будущую политику. В review sample было 102 rows / 17,256 B, и средний порядок размера не доказывает worst-case границу. Count limit сам по себе не гарантирует byte limit; поднять только `MAX_EVENTS` недостаточно.

## F-08 — [P1] Экспорт не показывает полноту/пersistence из той же snapshot

### Несовпадение плана с текущим кодом

ADR требует:

- если начало run/segment вытеснено → `historyComplete=false` + `oldestAvailableSeq`;
- при disk failure — экспортировать текущий memory ring, но явно не заявлять, что он сохранён;
- один `JournalSnapshot(events, health, sequence/coverage range, retention floor, flush outcome)` как консистентную точку чтения.

Фактический exporter сейчас принимает только `List<TelemetryEvent>` и не сериализует history/persistence/coverage/sequences/flush result. Activity отдельно делает `journal.flush()`, затем читает events/health. Это установленный plan/code gap; внешний вред и конкретный пропавший ряд не установлены. Свежие F-09/F-10 checks дали: router всегда применяет VoteGuard (NONE/null attribution→`Drop`, current tests cover); `DiagnosticsActivity` соблюдает Boolean clear; `DpiTelemetryJournalTest` покрывает clear с удержанным in-flight writer; `RxZeroWindowDetector` классифицирует по `rxBytes==0`.

## F-09 — [P2] Нет отдельных attempt/admission rows

Существующие `ENGINE_RUN_DISPATCHED`/`SWITCH_TRANSITION` — операции, а не taps. В экспортируемом `TelemetryEventType` отсутствуют `NEXT_REQUESTED` и rejection/admission event, нет request ID/source/outcome/reason. Из sample report нельзя узнать, поступил ли shade action в app, был ли `Busy/NotReady`, начался ли переход, или запись потерялась. Не утверждать «20 taps должны быть 20 COMMITTED» — это разные единицы счёта.

### Предложение ревью (историческое; далее принято как направление, но детализация закреплена Q66)

- `NEXT_REQUESTED`: один row на action, реально полученный process, с process-local `requestId`, `SHADE|IN_APP`, caller/source и owner phase; не придумывать запись для action, не доставленного app.
- `NEXT_ADMISSION`: ровно один owner result по request ID: `ACCEPTED|BUSY|NOT_READY|STALE_ACTION`, plus typed reason. `ACCEPTED` означает enqueue/admission, не `ENGINE_RUN_DISPATCHED` и не успешный switch.
- `requestId` process-local / report-local alias, no stable cross-report identity; never raw Intent, strategy line, arg list, hostlist, URL, exception or device ID.
- Развести `request/admission counts` и `operation/dispatch/commit counts`; source `SHADE|IN_APP` — только то, что действительно передал app boundary.

Все новые `type/source/reason/phase` должны быть в export allowlist и покрыты тестом, иначе «подробный» event сохранится локально, но исчезнет из отчёта. Держать payload typed/коротким; не писать raw strategy line/argv, hostlist/domain, URL, IP, SSID, exception text или стабильный пользовательский ID. Явно повысить payload/report schema version и сохранить совместимое чтение старого payload; сейчас `TelemetryEventType.valueOf()` при неизвестном type может сделать весь payload recovery path.

**Durability note:** `TelemetrySink.offer()` — admission в bounded async queue, а не fsync. Нельзя трактовать `ACCEPTED` как гарантированное сохранение; для request/decision rows задать краткий coalesced persistence SLA без блокировки main thread. Если очередь/диск/процесс теряет запись, health в следующем отчёте обязан сообщить неполноту.

### F-10 — [P1] Один логический gate, но не два независимых gate

`I06 CT-I06-2.1` правильно планирует capability-token gate, а текущий `LatestOnly.finish()` не принимает owner token; `requestStop()`, `fail()` и lifecycle callbacks могут вызывать ownerless `finish()`. При переходе нельзя оставить одновременно внешний `DpiRuntimeSupervisor.OperationGate` и независимый внутренний `EngineOrchestrator.LatestOnly`: возможны двойной Busy, расхождение busy state и release одного gate при оставшемся занятом втором.

**Предложение:** один injected gate/operation token для Start/Next/Apply/Lab; `EngineOrchestrator` получает admission capability и не заводит второй gate. Stop/Cancel имеет приоритет, но инвалидирует старую операцию и переводит владельца в `CLEANUP`; gate не становится свободным для нового Start до authoritative cleanup. Чужой/устаревший token — no-op. Status-query не должен маскироваться под операцию или lifecycle callback.

**Проверка:** stale token A не освобождает B; Stop в каждой фазе Next; новая команда до cleanup получает Busy; после cleanup gate освобождается ровно один раз.

## Рекомендованный целевой контракт отчёта

- **Полный Save/Share JSON:** до 1000 событий; `eventCount`, `eventsIncluded`, `eventsOmitted`, `sequenceRange`, `coverageWindow`, отдельные причины eviction/export, `historyComplete`, `persisted|memory-only`.
- **Clipboard:** оставить 64 KiB как быстрый компактный отчёт/последние полезные switch rows; добавить точные счётчики включённых и опущенных строк и указать, что полный 1000-row отчёт нужно сохранить/поделиться как файл. Не сливать `file omissions` и `clipboard omissions` в один общий список: сейчас `DiagnosticReport.omissions` их объединяет, хотя JSON-варианты отличаются.
- **1000 — count cap, не обещание без byte/age условий:** в отчёте указать фактическое число и диапазон. Для текущего профиля целевой `MAX_EVENTS=1000`; byte/payload пределы должны быть согласованы по сериализованному размеру новых событий до закрепления.
- **Свежесть важнее длинного старого префикса:** при budget truncation сохранять последние диагностические операции и все их request/admission/terminal ряды; event sequence задаёт неизменный порядок.
- **Сначала attempt logging, потом рост cap:** 1000 записей старых event types не заполнит отсутствующие `NEXT_REQUESTED/BUSY`. Для этой неисправности критично добавить event producer на admission ingress; count cap — отдельная потребность.

## Минимальная acceptance-матрица до реализации

1. **Пять Next за 50 ms:** controlled clock + удерживаемый fake switch; 1 `Accepted`, 4 `Busy`, 5 различных request IDs в report snapshot, 1 operation/dispatch/commit, после завершения нет queued Next.
2. **Admission matrix:** `READY`, `VALIDATING`, `STOPPING`, `AWAITING_EXIT`, cascade pending, stale rendered run, no active run; каждый отказ typed и виден/записан с reason.
3. **Resume interleavings:** Activity resume/status-query на каждой фазе, query/result и lifecycle callback в обоих порядках; для каждой пары максимум один terminal/stop/exit-wait/promote effect и он принадлежит текущему operation/run. Проверить реальный `MainActivity.onResume` caller и Android `ResultReceiver` wiring.
4. **Ready then second Next then late terminal:** F-01 watch не перезаписывается новым op; правильный incumbent/rollback сохраняется.
5. **Stale notification token:** token старого run отвергается даже после обновления Notification/PendingIntent.
6. **VPN callback isolation:** pending VPN start/stop result переживает shade Next/Vote без потери callback.
7. **Main-process death:** crash matrix вокруг stop, target dispatch, READY, promotion, rollback; engine process может пережить main process. Diagnostic journal не используется как recovery truth.
8. **Report budget:** 1000 типовых новых event rows, byte cap, 30-day expiry, file 512 KiB, clipboard 64 KiB, newest-row selection, alias projection и точные counts; ничего не обрезается посередине строки.
9. **History truth:** eviction требуемого начала run/segment, queue rejection, oversize event, write failure, corrupt read, restart с сохранённой неполнотой; каждый потерянный required range экспортируется как incomplete с sequence floor/причиной, тогда как самодостаточные retained summaries не маркируются неполными без основания.
10. **Schema/privacy:** planted raw line/domain/URL/exception/IDs отсутствуют; новые source/reason/phase проходят allowlist; неизвестное поле явно учитывается как omission без потери остальных допустимых строк.
11. **Кросс-контурная регрессия:** switch/rollback оставляют VPN/TUN и Telegram в ожидаемом состоянии; никаких автоматических переключений от telemetry/vote.

Тесты state-machine/report остаются JVM TDD; Android/PendingIntent, service callback и process-death границы требуют Android adapter acceptance. Ни один тест не должен полагаться на fixed sleeps: callbacks и clocks управляются fake/seam’ами.

## Решение по дальнейшему движению

1. Сохранить этот файл как review; не менять I05.
2. До production-кода закрыть F-01/F-02 и выбрать recovery contract для main-process death. Для текущего user-facing дефекта также закрыть F-03/F-04.
3. В active I06 оформить отдельное явное изменение `CT-I06-1.7`/report contract: до 1000 строк полного file report, byte/age/payload bounds, persisted health и новые request/admission events. Обновить allowlists, schema version и selector map синхронно.
4. Только после этого идти RED → минимальная реализация → mutation/bypass tests. Никакие device-проверки пользователя для этого review не запрашивались.

**В этой review-сессии:** исходники/планы прочитаны; код, I05 и I06 не менялись; product tests и device tests не запускались. Внесён только этот анализ и его ссылка в индекс notes.

## Последующие продуктовые решения (2026-12-17)

Этот раздел фиксирует, что последовало за историческим review; исходные наблюдения и предложения выше не переписываются и не трактуются как диагноз инцидента.

- **Q64 — DECIDED WAIT/BUSY:** удерживать единственный operation token пока matching promoted switch owner хранит rollback watch. Next получает `Busy(POST_READY_ROLLBACK_WATCH_ACTIVE)` без queue/replay. Watch закрывается только matching rollback READY/owner clear, explicit Stop cancellation, либо truthful terminal rollback failure; Stop держит token до cleanup, failure/process death остаются NotReady до fresh verified READY. Timeout/supersession не используются.
- **Q65 — DECIDED:** ring ≤1000 events, ≤2 MiB serialized rows, ≤30 days; per-event ≤2 KiB; payload/read cap ≤2 MiB including envelope. Full Save/Share JSON ≤1000 whole rows and **strictly <256 KiB**; clipboard ≤64 KiB. Per-variant counts are exact. The count cap does not guarantee 1000 rows under arbitrary valid byte load.
- **Q66 — DECIDED YES:** distinct `NEXT_REQUESTED` and `NEXT_ADMISSION` rows are approved with opaque process-local request identity, closed typed source/outcome/reason, report-local alias and backward schema migration. Existing async durability remains unchanged; Accepted is not fsync.
- The normative source is active I06 + ADR v1.3 + E2E-14/15. Product decisions are recorded; at the time of this decision note, runtime implementation, RED/GREEN, mutation sensitivity, Android and device evidence remained open/NOT RUN. I05 remains frozen. The review's source findings remain **observations, not incident cause**.

## Implementation follow-up (2026-12-17; ledger E430)

- The Q64 owner path now rejects target callbacks after rollback begins unless the rollback ticket is current. A rollback READY without successful incumbent persistence or durable matching commit proof keeps the owner/token and expected gap open; explicit Stop transfers the token through VPN and engine cleanup. Nonterminal/ambiguous rollback failure is recorded as `ROLLBACK_PENDING`, distinct from terminal `FAILED` so transaction-phase idempotency does not coalesce the unresolved state with a later engine-down result. The exporter allowlists these typed Boolean proofs.
- Focused local-stub Kotlin/JVM compile + `EngineOrchestratorTest` and `DiagnosticReportExporterTest`: **45/45 PASS**. Source inventory: **300 unique JVM selectors**. Full `scripts/test_local.sh`: **206 Python / PASS**, **mypy 26 files / PASS**, journal JVM subset **3/3 PASS**, `LOCAL GATE OK`; `git diff --check` PASS.
- Sensitivity mutations: premature gate release at promoted READY and accepting target READY as rollback proof were each killed by their named JVM assertions; the mutation runner restored the source and verified GREEN after each.
- This is partial local evidence only: full TEST-I06-2.1 (typed Busy/admission, status-query/callback matrix and service/notification boundaries), Gradle/Android compilation, instrumentation and device evidence remain OPEN/NOT RUN. `LatestOnly.activeOperation` thread confinement and early service-refusal attribution remain review questions. No I05 changes or release action.

### E431 addendum — stale STOPPING receipt fence

- Continued the owner-path audit and found a gap not covered by role-only fencing: after a rollback ticket was installed, a late target `STOPPING` callback could still set `opState=STOPPING`, which rejects the later matching rollback READY under `STOP_DOMAIN`. Added exact rollback ticket/context identity admission for rollback-phase STOPPING callbacks; mismatches now return before mutating state.
- `failedCheckedCommitCannotPublishTargetOrRollbackAttribution` was RED before the fix and GREEN after; it verifies that a matching rollback READY remains processable (while the durable-proof assertions still keep attribution unverified in that fixture). The specific stale-STOPPING mutation was killed; premature gate release and pre-ticket target READY mutations were rerun and killed as well. Full local gate remains green; see ledger E431 for results and limitations.
