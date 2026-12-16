# SSOT стратегий — контракт рефакторинга (SLICE-I05-6)

Статус: **HISTORICAL POINT-IN-TIME CONTRACT (2026-12-14)**. Фразы ниже «реализация не начата», «Q63 OPEN», «STEP-I05-6.3 выполняется» и временный `StrategyPoolStore` описывают момент принятия решения, а не текущее состояние HEAD. Актуальные факты — frozen I05 + append-only ledger; дальнейшая телеметрия/Plan v2 — активный I06 и [ADR-0001 v1.1](adr-0001-lab-strategy-search-and-telemetry.md). После I06 Slice 3 runtime plan SSOT — `EnginePlanStore`; одного `DpiUiState.activeRunId` недостаточно для run attribution, обязательны immutable `EngineRunContext` + `stableAttribution`.
Источник: скриншоты-фидбек 2026-12-14 — уведомление и настройки одновременно показали **4 разных «активных» стратегии** (поле «Выбранная» = #5, bold-строка = #6, якорь шторки = #6, «Активна: #7») → 3 раунда анализа кода (senior-SWE, surface reduction).

## Модель: 6 сущностей + производные

| Сущность | Роль | Хранение |
|---|---|---|
| **Catalog** | список стратегий: `id`, `sourceLine`, provenance | `UserStrategyListStore` (seed = `StrategyPool` — константа, не runtime-сущность) |
| **Selection** | «что выбрано / будет запущено» | `SessionState(line, hostlist)`, persisted |
| **Run** | «что выполняется»: runId, фазы, `ActiveStrategy` | `DpiUiState` sticky (`EngineOrchestrator`) |
| **Vote** | оценки `(strategyHash, group)` + provenance | `DpiFeedbackStore` |
| **Scope** | доменный скоуп | `DomainSetStore` (ортогонален) |
| **Cursor** | позиция шага профиля | `StrategyPoolStore` — временно; судьба = Q63 (lab) |

**Производные (не сущности):** `label = f(line, argv, hostlist)`; `#N = позиция в Catalog`; `strategyHash = SHA-256(line)`.
**Phase C:** append-only **RunJournal** `{runId, strategyId, hash, line, profileKey, startedAt, endedAt, result}` поглощает cursor/last-good и служит базой телеметрии (4.1/4.2). **Q63 DECIDED (A) 2026-12-14** → выполняется как `STEP-I05-6.3` (increment-05) ДО SLICE-I05-4; `lastGood*` уже удалены в Phase A/B (E354), `StrategyPoolStore` удаляется в Phase C.

## Инварианты SSOT (закреплены в increment-05)

- **R1:** ровно одна Selection, один путь записи (tap / import / promote-on-READY).
- **R2:** ровно один Run в полёте; SSOT идентичности запуска = `DpiUiState.activeRunId`.
- **R3:** все view (поле «Выбранная», bold, «Активна: #N», описание, feedback-панель, якорь шторки + строки голосов) рендерятся из **одного снимка** `(Selection, Run, Catalog-проекция)` — ноль локальных снапшотов в Activity/Service.
- **R4:** label — производная; вычисляется в **единственном шве записи** и хранится атомарной тройкой `ActiveStrategy(line, label, arguments)`.
- **R5:** `#N` и `strategyId` — только из Catalog; pinned `StrategyPool` = seed + тестовые фикстуры.

## Причины расхождения (почему слайс существует) — все 10

| # | Причина | Где |
|---|---|---|
| 1 | Promote пишет session+sticky, но не зовёт `renderSessionState` → поле «Выбранная» отстаёт | `EngineOrchestrator.promoteSwitch` vs `MainActivity:1018` |
| 2 | bold-список перерисовывается только при навигации, статус — на каждый sticky-tick | `MainActivity:432` vs `:247` |
| 3 | тап не перерисовывает список (только status) | `onPoolRowTap:556` |
| 4 | шторка-якорь — снимок: gate `vpnPhase else-return` + `notificationVisible` пропускают смену session | `VpnModeService:683` |
| 5 | описание (`strategy_preview_label`) безусловно перезаписывается engine-меткой → внутри блока строка и описание — разные стратегии | `MainActivity:210` |
| 6 | две нумерации: шторка — pinned `poolIndexFor`, настройки — user list | `VpnModeService:728` vs `MainActivity:507` |
| 7 | голос: runId из engine + line из session + id из pinned = склейка чужих сущностей | `VpnModeService:618` |
| 8 | feedback-панель: подпись = engine label, голоса = hash(session) | `MainActivity:571-583` |
| 9 | «Следующая» не повод перерисовать bold (см. 2) | promote → `:247` |
| 10 | ±1-арифметика в 4 местах вместо `id` записи | `StrategyPoolUi:11`, `FeedbackNotificationContent:46` |

## Решения (user feedback 2026-12-14)

- **D1 — #N в шторке остаётся**, но строка шторки получает **проекцию SSOT-объекта** (реальная привязка к Catalog), не pinned-lookup. В UI — всё от SSOT (цитата: «все идет от ssot»).
- **D2 — traceability:** для выбранной стратегии при её применении фиксируются инфа и оценки; оценки висят на `(strategyHash, group)`, provenance = пара `(line, runId)` **из одного снимка**.
- **D3 — label: атомарная тройка `ActiveStrategy(line, label, arguments)`, вычисляемая на записи** (выбор как в senior production team для VPN-клиента с шторкой: шторке нужны готовые строки при каждом перерендере; label содержит hostlist → считается там, где line+argv+hostlist вместе; единственный писатель структурно убивает класс рассинхонов label/line/args).
- **D4 — судьба `StrategyPoolStore`:** «в зависимости от того, нужно ли нам это в будущем для lab» → **Q63 OPEN**; не блокирует Phase A (cursor остаётся, удаляется только write-only `lastGood*`).
- **D5 — фазы закреплены новым слайсом** `SLICE-I05-6` в increment-05 по правилам скилла.

## Фазы

- **Phase A + B-пара = STEP-I05-6.1/6.2:** единый render-seam (снимок), derived label, catalog identity (#N/id), склейка пары line/runId в голосах, удаление мёртвого (`lastGood*`, pinned-runtime-дефолты, watcher-ветки read-only поля). Убивает причины 1–10. **0 миграций данных** (удаление полей обратно-совместимо: `optString` → default).
- **Phase C = RunJournal:** поглощение cursor/last-good — Q63 DECIDED (A) 2026-12-14 → **STEP-I05-6.3** (increment-05), выполняется ДО SLICE-I05-4 (user sequencing); 4.1/4.2 потребляет журнал как базу. `LifecycleOutcomeStore` НЕ поглощает (write-ahead crash-safety — другой контракт).

## Traceability

`CT-I05-6.1/6.2/6.3` + `TEST-I05-6.1/6.2/6.3` → increment-05 (TDD-таблица + слайс + STEPS). Устройство: device-bulk («все поверхности одновременно одну стратегию» после «Следующая»/тапа; шторка свежая).

## Дополнения после adversarial review плана (2026-12-14)

1. **Имя и форма: `ActiveStrategy(line, label, arguments)`** — вложено в `DpiUiState.activeStrategy` (переименовано из ActivePreset: коллизия с `ByeDpiPreset` и `MainActivity.activePreset`). Раздельных полей label/arguments в DpiUiState больше нет.
2. **Удаление локального функционального дублёра MainActivity:** `activeArguments` (чтение `startProxy:1163` = локальный список + чужой `uiState.activeArgumentsValidated` — dual-source) и `composedPreset: ByeDpiPreset?`. **Баг C2 (подтверждён):** `composedPreset` не обновляется в `promoteSwitch:654` → после shade-переключения `saveDomainSet` композит против старого presetа и переписывает `SessionState` обратно на старую строку (`MainActivity:944`). Фикс: preset переполучается `SessionStateStore.materialize`-ем из свежего session на site-of-use; кэш не хранится.
3. **Баг C3 (подтверждён):** `beginRollback:666` персистит previous-сессию, но тройка uiState остаётся target на всё async-окно exit-wait (секунды) → `beginRollback` выставляет тройку previous немедленно (`switchPreviousState`/`switchPreviousLabel` уже доступны); `completeRollback` — без изменений.
4. **Ровно два pinned-site** (вместо «везде где poolIndexFor»): `VpnModeService:728` (якорь шторки) и `DpiFeedbackStore:148` (`feedbackRecordFor` → `StrategyPool.entries[index].id`). `PoolLadderPort` уже читает combinedUserList через `entriesProvider` (`ByeZapretApplication:73`). Default-параметры `= StrategyPool.entries` в `DpiStrategyLadder.poolIndexFor/lineAt/cursorAfter` удаляются — явный `entries` обязателен у всех вызывающих, включая тесты.
5. **`renderedStrategyLine`/`renderedHostlistText` НЕ удалять** (план первоначальной редакции ошибался): это базисы `previewInvalidatingWatcher:62-69` (детектор незавёршённой правки hostlist) и подавление self-trigger у программного `setText` — базисы записываются ДО `setText` (`renderSessionState:1019-1020`, порядок обязателен). Роль — edit-detection, не display-snapshot.
6. **Правила tick-render против затирания:** поле строки (read-only) — всегда; hostlist-поле и preview-label — только при равенстве input и committed-базиса; list/status/feedback/anchor — всегда. Без этого правила пересадка seam затирает незавершённую правку hostlist или очистит только что записанный label.
7. **Гейты — method-level:** `EXPECTED` = множество кортежей `(class, method)`; workflow = явные `--tests 'class.method'` (сейчас 127). КАЖДЫЙ новый @Test-метод добавляется в ОБА файла; итоговое число фиксируется в ledger при GREEN.
8. **Known limitations (вне слайса):** (a) голоса в окне switch-gap (engine стартовал target, promote ещё не случился) получают `(old line, new runId)` — опциональный харденинг: отбрасывать голос при `switchActive` (решить при реализации, не блокирует); (b) persist-fail при promote: uiState=NEW, session=OLD — допустимая деградация с видимой `validationError` (status показывает ошибку вместо якоря).
9. **Слайс 4:** STEP-I05-4.2 (телеметрия) пишет `strategyId` по CT-I05-6.3 (каталожный id), не через pinned-pool.
