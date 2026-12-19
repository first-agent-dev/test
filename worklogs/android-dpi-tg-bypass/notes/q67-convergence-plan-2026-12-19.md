# Q67 convergence plan — адаптация design-элементов ветки `arena/eada209d-test` (2026-12-19)

- **Роль:** рабочая заметка фокуса этой сессии (`arena/1a6b86a9-test`). Нормативные контракты — в `invariants-and-contracts.md` (INV7), `open-questions.md` (Q64→SUPERSEDED, Q67), ADR v1.4 и активном I06 (CT-I06-2.13). Этот файл — карта решений и порядок работ; при конфликте нормативные файлы главнее.
- **Основание:** пользовательское целевая модель (пул стратегий; Next = шаг по кругу #N→#N+1→#1; тап по строке = выбор любой; цель — state machine, не ломаемая никакой комбинацией нажатий; UI/уведомление = проекция SSOT). Q67 авторизован product owner'ом 2026-12-19; Q64 и мой промежуточный Q64-v2 (bounded canary) — исторические, не нормативные.

## 1. Что берём из их работы (источник: диф `6f20d98..8a2745a`)

| Элемент | Статус адаптации |
|---|---|
| INV7-абзацы «Switch owner and rollback handoff» + «Projection SSOT» | **Берём почти дословно** (в `invariants-and-contracts.md`) |
| Q64 → SUPERSEDED, новый вопрос Q67 (state/render/stop/failure/proof) | **Берём** (в `open-questions.md`), с пометкой моего промежуточного Q64-v2 в исторической части |
| ADR v1.4 (Q67 §6.3: handoff + render projection) | **Берём** (версия/хронология + два §-абзаца, с моими уточнениями gap-окна) |
| CT-I06-2.13 + обновлённый KILL-лист CT-I06-2.1 + STEP-I06-2.1 (handoff-матрица) | **Берём** (в increment-06) |
| `selectStrategy(target)` — единый owner API для тапов (stopped → staged; running → тот же проверяемый переход) | **Берём как ядро Phase C** (улучшенная версия: без дубля полей, см. §3) |
| `explicitSwitchTarget` — отказ валидации явного выбора НЕ шагает автоматически по лестнице | **Берём** |
| `switchTargetReceiptMatches` — поздний READY incumbent не промотает новый target | **Берём** (fence; мой F-B класс) |
| Stopped-selection staging: без перезаписи подтверждённого `SessionState`; commit только после matching READY + dispatch proof | **Берём** (E447-семантика) |
| Рендер-текст «Активна / Выбрана для следующего запуска / Переключение…» | **Берём** |
| `StrategySnapshot.verifiedRunId` + `capture(state, catalog)` (runId только при matching verified attribution) | **Берём** |
| Телеметрия handoff: `CANCELLED` c `reason=EXPLICIT_SUPERSESSION` | **Берём** (вместо моего `SETTLED via=advance`) |
| Их тесты: `repeatedNextAcrossPoolCyclesKeepsOneVerifiedOwnerAtEachStep`, `selectedPoolRowUsesOwnerAndBusyTapHasNoSideEffect`, wrap `pool-1..pool-12`, staged-not-last-good, duplicate-incumbent-READY fence | **Берём как пины** (переименовав под мои фикстуры) |
| `setPreset` с guard'ами (молча return) | **НЕ берём как есть** — см. фидбек #5; заменить typed-результатом |
| `stagedSessionState` + `pendingStartSessionState` (два параллельных SessionState-поля) | **НЕ берём как есть** — см. фидбек #3; консолидация в одну immutable-модель |
| Их run-logs коммиты | **НЕ берём** (у нас run-logs вне дерева) |

## 2. Семантика Q67 в моей реализации (что меняется против моего Q64-v2)

1. **Handoff вместо retire+settle.** Пока `switchActive && switchPromoted` (watch вооружён), новый явный Next/тап **атомарно** передаёт владение: `CANCELLED(EXPLICIT_SUPERSESSION)` → новый transaction snapshot (incumbent = текущий verified READY run) → обычная транзакция. Gate не освобождается между ними (single-flight owner живёт через handoff).
2. **Без таймера на watch.** `settleSwitchSuccess("timer")` + `onSwitchGuardWindowElapsed` **удаляются** (Q67: «No timer or implicit supersession»). Watch снимается только: handoff, Stop (CANCELLED + владение через cleanup), rollback-complete, engine-down final. Сохраняется F-01: terminal промотнутого run до handoff → ровно один rollback к incumbent.
3. **Gap-окно (CT-I05-3.2) возвращается к исходному контракту**: GAP_OPEN при stop-dispatch → закрывается на promote (COMMITTED payload `expectedGapOpen=false`) → **переоткрывается на rollback** («F-01 post-READY rollback reopen») → закрывается на settle/cancel. `gapTimeoutTask` (12с) остаётся bounds-ом именно health-gap (как в исходнике) и больше не трогает watch. Обоснование: `VoteGuard` режет голоса при GAP_OPEN — бесконечный watch не должен блокировать голоса; health-gap ≠ rollback-watch. Мои амбанды пинов `switchRuns…`/`switchStopTerminal…` **откатываются к исходным assert'ам** (assertFalse gap после ready).
4. **Телеметрия:** словарь фаз исходный + `CANCELLED(reason=EXPLICIT_SUPERSESSION)` для handoff. Мой `SETTLED`-словарь убирается; `q64v2*`-тесты заменяются Q67-пинами (см. §1).
5. **F-C/F-D остаются** (ортогональны): очистка dispatch-контекста на терминалах; материализация терминальных статус-снапшотов в render-state + authoritative re-render после restore.
6. `EngineResults`/`EngineDefaults` (чистые константы/дефолты) остаются.

## 3. Анализ 7-пунктового recon-фидбека → действия

| # | Тезис | Оценка | Действие (фаза) |
|---|---|---|---|
| 1 | `saveDomainSet` читает persisted SessionState в обход owner; staged-выбор теряется | Верно (в их коде частично исправлено через `selectStrategy`) | Порт роутинга `saveDomainSet`/импортов через owner select; SessionState-персист только из owner (Phase C) |
| 2 | Shade собирается из нескольких снимков (StrategySnapshot → uiState → shadeNotification) — возможен разнобой run/групп | Верно; их cross-check `verifiedRunId==runId` — пластырь | Один render-DTO (`ShadeRenderModel`) на проход композиции: feedback + verified identity + token строятся из одного чтения owner-projection (Phase D) |
| 3 | `stagedSessionState`+`pendingStartSessionState` дублируют конфиг; связи с `activeStrategy`/`selectedHostlistDomains` поддерживаются вручную | Верно; их код завёл дубль полей | Одна immutable `SelectedConfiguration` (= существующий `SwitchTarget`) + один `StartSnapshot` на admission (заморозка на момент допуска); ликвидирует `pendingStartArgs/pendingLine/pendingProfileKey/pendingStrategyId`+staged-поля (Phase C, он же LOC-выигрыш) |
| 4 | Дублированные проверки допуска Next (shade typed vs internal Boolean) | Верно | Один owner-mетод `admit(source, renderedRunId, target?) → NextAdmission`; `requestNext()` — тонкая Boolean-обёртка (Phase C) |
| 5 | `setPreset` молча ничего не делает | Верно | `setPreset` → typed результат (`PresetApplyResult`) либо вытесняется `restoreProjection()` для cold-restore; вызывающие обрабатывают отказ (Phase B) |
| 6 | `StrategySnapshot` — поверхностно immutable (ссылки на списки) | Верно | Защитные `toList()` на границе `capture` + в `DpiUiState`-копиях (Phase B, быстрый win) |
| 7 | `ContourShadeState` — volatile copy-update без атомарности | Верно (в их дифе даже минус строк) | `@Synchronized` на deposit-методах + фиксация main-thread confinement в KDoc (Phase B, быстрый win) |

## 4. Порядок работ (объединяет Q67-конвергенцию, LOC и релиз)

- **Phase A (эта заметка + доки):** INV7/Q64/Q67/ADR v1.4/CT-I06-2.13/findings-ledger — **✔ выполнено** (`e892585`, E448).
- **Phase B (семантика + quick wins):** фидбек #5/#6/#7; откат gap-контракта к promote+rollback-reopen; удаление таймера-settle; `CANCELLED(EXPLICIT_SUPERSESSION)`; `switchTargetReceiptMatches`; `selectStrategy` + staging (`stagedSessionState`/`pendingStartSessionState`, commit-on-READY); setPreset-гард. Тесты: Q64-v2 → Q67-пины (амбанды `switchRuns…`/`switchStopTerminal…` откачены), +4 CT-I06-2.13-пина. **✔ выполнено** (`f968887`, E449; harness 54/54, LOCAL GATE OK).
- **Ревью-триаж (второй агент, baseline `8a2745a`):** подтверждённые дефекты F-O..F-S исправлены + Android-контракты под staging (fault-seam удалён, S1 решён; S2/S3/S7 — needs-validation лиды). **✔ выполнено** (E450; harness 57/57, LOCAL GATE OK).
- **Phase C (ядро Q67):** ~~роутинг MainActivity (#1)~~ **✔ готов (E450)**; остаток — `SelectedConfiguration`-консолидация (#3, поверх staging), `admit()`-объединение (#4), рендер-текст состояний. Оставшиеся пины: wrap #10→#1 (ladder), staged-not-last-good на rollback (не наследовать queued selection).
- **Phase D (recon):** `ShadeRenderModel` (#2); инвентаризация остальных multi-read рендеров.
- **Phase E (LOC):** консолидации C–D уже режут код; добить целевые таргеты (EngineOrchestratorTest dedup, DpiTelemetryAcceptanceTest, VpnModeService, MainActivity, DiagnosticReportExporter, python). Честно отчитаться итоговым числом.
- **Phase F (выпуск):** `mutate.py` на критичные пины → `test_local.sh` → `git_actions_ci.sh` (полный эмуляторный прогон) → merge в PR #1 → versionCode 6 / `0.6.1` / tag.

## 5. Не терять

- Единственная ветка: `arena/1a6b86a9-test`; их ветка — только reference (никаких cherry-pick их коммитов целиком — их код не проходил мой harness и содержит дубли полей).
- Никогда не заявлять device-PASS без устройства пользователя. A18/RV-PI-01/F-E/F-G остаются открытыми лидами.
- Мета-пины: JVM @Test-инвентарь **312** (E450) и 27 android-селекторов — согласовать после Phase C; два mutation-witness мета-теста переписаны под staging-контракт (E450).
- I05 заморожен; инкрементные CT правятся только с записью в ledger.
