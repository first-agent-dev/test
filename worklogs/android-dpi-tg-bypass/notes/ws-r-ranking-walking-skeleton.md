# WS-R — «Ранжирующий walking skeleton»: форма (решение владельца, 2026-12-21)

> **УДАЛЁН ЦЕЛИКОМ, 2026-12-24 (решение владельца, I09-3, CT-I09-3).** Дословно: «WS-R - убираем.
> это старый слой диагностики, что более не будет использоваться. аккуратно отключи его и удали вместе
> с кнопками». Из приложения убраны 19 файлов главного кода, 10 классов тестов, восемь кнопок и статусов
> на экране диагностики и 21 строка ресурса; `RankingSnapshot` больше не входит в `StrategySnapshot`,
> поэтому главный список всегда идёт в порядке каталога. Ниже — историческая записка, как слой был
> задуман и построен. Она сохранена как история решений и **не описывает текущее состояние кода**.
> Побочный эффект удаления, который стоит помнить: в отладочной сборке снимок WS-R переупорядочивал и
> перенумеровывал главный список, из-за чего «#4» в главном окне и «#4» в диагностике были разными
> строками. Это и была «странная нумерация» из E506; теперь такого источника расхождения нет (INV12.7).


**Статус:** форма авторизована владельцем продукта (4 развилки закрыты явными ответами); старт сборки Слоя 1 — JVM-only.
**Дельта к appendix v1.3 §1.2:** документный walking skeleton был «диагностика incumbent, Apply и поиск победителя отсутствуют». По фидбеку владельца цель скелета = **доказать жизнеспособность концепта лабы через ранжирование**: пул стратегий → замер → балл → метки рабочих → основной список по убыванию баллов. Измерительное ядро документа (arms, controls, typed outcomes, честная четвёрка C/A/E/Y+V) остаётся обязательным; ранжирование входит в скелет; Apply остаётся вне.

## Решения (2026-12-21)

| Развилка | Решение владельца |
|---|---|
| Платформа первого демо | **JVM-first**: lab-ядро + отчёт на машине (гоняется локально и в CI); Android-витрина вторым шагом |
| Ground truth | **Тестовый сервер с заранее заданным поведением**; acceptance-тест: ранжер восстанавливает известный порядок; шумные равные — в tie-band |
| Сортировка основного списка | **Только отображение** (порядок + метки); выбор и старт стратегии не меняются автоматически — красная черта Q50-B |
| Полные логи (privacy) | **Всё разрешено**: логировать, записывать и экспортировать без censoring/redaction/aliasing (INV3-приостановка для WS-R внесена в реестр) |

Дополнительно зафиксировано: Q50-B (auto-admission, production monitor/probes, degradation-triggered switch, periodic refresh, generator) — **за горизонтом MVP** («до MVP как до луны») и в скелете отсутствует физически.

## Карта слоёв и схождение с I06 (что далее по плану)

> Дельта к appendix: не только §1.2 («Apply и поиск победителя отсутствуют» — `lab-architecture-walking-skeleton-mvp.md:18`), но и к лестнице UI (там walking skeleton = кнопка диагностики, `:748`, `:793`): первый UI-слой WS-R — ранж-витрина по решению владельца 2026-12-21.

1. **L1 — JVM-ядро + фикстура: ✅ ГОТОВО** (`0dcf2a7`; CI run 50868686193 green; 7/7 acceptance; LOCAL GATE OK). Пул → парные прогоны → conservative score → ранж → метки → полный отчёт.
2. **L2 — встраивание в приложение: ▶ СЛЕДУЮЩИЙ СРЕЗ** (полная спека ниже): debug-only витрина основного списка (сортировка по убыванию + метки) поверх on-device прогона против синтетической фикстуры; display-only, без production-записей.
3. **L3 — реальность:** настоящий `ProbeCatalog` + калибровочные записи (агент готовит всё, пользователь проверяет на практике — Wi-Fi/LTE); fixture-target заменяется реальными пробами тем же runner'ом (почему в L2 заложен transport-seam).
4. **Схождение с производственной лестницей I06 (не WS-R):** `STEP-I06-2.0` (device LAB-S0 — остаётся под P0-LAB, не стартует) → `2.1` (OperationGate-матрица) → `2.2` (FGS) → `2.3` (Diagnose vertical + LabOutcomeStore) → `2.4` (LabActivity) → `2.5` (device-кампания) → SLICE-I06-3 (Search/Plan v2) → SLICE-I06-4 (Apply/Revert, R2) → S5/R3. **WS-R не закрывает и не заменяет ни один селектор I06.** Ядро L1 (runner/scorer/report) — кандидат на переиспользование в LAB-S2+ после замены синтетического скоринга на модель ADR §9.3 (utility/agreement gate).
5. **Релизные рельсы не меняются:** R1 = Diagnose, «Search/Apply отсутствуют» (ADR-0001:644); R2 = opt-in preview (`:645`); R3 = default-visible только после S5 (`:646`).

## Модель скоринга (детерминированная, объяснимая)

На стратегию: `n` валидных парных раундов, `k` — проходов кандидата, `m` — проходов neutral.

- `passRate = k/n`; `uplift = (k − m)/n` (paired uplift против neutral)
- `passRateLower = max(0, passRate − 1/(2n))`; `upliftLower = max(0, uplift − 1/(2n))` (штраф малой выборки)
- **`score = 100 · (0.6·passRateLower + 0.4·upliftLower)`** — баллы 0…100
- **Tie-band:** расхождение ≤ 5.0 балла → один ярус; внутри яруса порядок стабильный (по id), случайных победителей нет.
- Проход = HTTP 200 **и** полное тело ответа (200 сам по себе ничего не доказывает).

## Метки трудоспособности

| Метка | Условие |
|---|---|
| ✅ WORKING | `n ≥ 3`, `uplift ≥ 0.5`, `passRate ≥ 0.75` |
| ❌ NOT_WORKING | `n ≥ 3`, `uplift ≤ 0`, `passRate ≤ 0.25` |
| ⚠️ UNCONFIRMED | всё остальное (в т.ч. `n < 3` и пограничные случаи) |

## Фикстура ground truth (тестовый сервер)

Loopback HTTP (эфемерный порт): `/control?round=N` (контроль пути; ломается по сценарию для INVALID-раундов), `/probe?strategy=<id>` (счётчик аттемпов per strategy, детерминированные расписания).

| Профиль | Поведение |
|---|---|
| `WORKS` | всегда 200 + полное тело |
| `BROKEN` | всегда 502, 0 байт (блокировка) |
| `NOISY_HALF` | через раз (нечётные аттемпы — проход) |
| `TRUNCATED_BODY` | всегда 200, но короткое тело — «200 ≠ успех» |
| `NEUTRAL_LIKE` | в точности повторяет neutral |

Режимы neutral: `BLOCKED` (нейтральный трафик блокируется — ищем обход) и `OPEN` (блокировки нет — satisficing: никто не должен получить ✅ против neutral).

## Доказательные сценарии (acceptance Слоя 1)

1. `BLOCKED`: порядок ground truth восстановлен — WORKS > NOISY_HALF > BROKEN = TRUNCATED_BODY = NEUTRAL_LIKE (нижний ярус, 0 проходов).
2. Tie-band и детерминизм: одинаковые стратегии в одном ярусе; повторный прогон — идентичный отчёт.
3. INVALID-раунды (сломанный control) исключены из скоринга и видны в полном логе с причиной.
4. `OPEN`: никто не помечен ✅ (нет ложного победителя против neutral) — satisficing работает.
5. Полный лог: каждый аттемпт в отчёте, без redaction; «200 + короткое тело» не считается проходом.
6. Интеграция: реальные `StrategyPool.entries` ранжируются тем же контуром.

## Границы скелета (сознательно вне)

- Всё Q50-B (авто-допуск, production monitor/probes, авто-переключение, refresh, генератор) — за горизонтом MVP.
- Staged Apply/CONFIRM/canary — следующий шаг после скелета (Q50-M).
- Авто-выбор/старт стратегии из отсортированного списка — запрещено; сортировка = отображение.
- S5-redaction/aliasing/байтовые лимиты экспорта — отложены (решение о полных логах); вернутся на этапах Lab UI/Apply и релизных рельсах отдельным решением.
- Device LAB-S0 / STEP-I06-2.0 (native route proofs, one-shot worker, raw HTTPS classifier) — остаются под P0-LAB гейтом и **не стартуют**; WS-R — авторизованный первый шаг, JVM-only.

---

## Платформенные границы ядра (сверено с кодом и CI, 2026-12-21)

- `RankingGroundTruthServer` использует `com.sun.net.httpserver` — **JDK-only API, в android.jar/Android runtime его нет**. CI на `0dcf2a7` зелёный (run 50868686193: compile/dex проходят — подозрение о сломанной сборке опровергнуто), но любой on-device вызов упадёт с `NoClassDefFoundError`. Класс остаётся JVM-тестовой фикстурой, помечается KDoc «device-unreachable»; для устройства — `WsFixtureServer` на raw `ServerSocket` с теми же расписаниями (паритет-тест на JVM).
- `RankingTrialRunner` / `RankingScorer` / `RankingReport` — чистый Kotlin + `java.net.HttpURLConnection` / `java.util.Locale`, на Android работают как есть; единственная зашитая зависимость — тип фикстуры в конструкторе раннера (устраняется шагом 0 L2: `baseUrl: String`).
- Потоки — только `Handler` + single-thread `ExecutorService`, без coroutines/Room/Hilt/WorkManager (appendix §4.1 `lab-architecture-walking-skeleton-mvp.md:86`; P0-LAB условие «callback-owner без coroutines»).

## WS-R L2 — витрина в приложении (спека следующего среза)

**Цель (одна фраза):** на debug-сборке пользователь одним тапом запускает синтетический WS-R прогон в приложении и видит основной список стратегий, отсортированный по убыванию балла с метками ✅/⚠️/❌ и полный лог прогона — выбор/старт стратегии и production-конфигурация не меняются.

**Не-цели:** реальные пробы и `ProbeCatalog` (L3); Apply/CONFIRM/canary (Q50-M, SLICE-I06-4); авто-выбор/старт/переключение (Q50-B — запрещён); появление в release/R1-профиле («Search/Apply отсутствуют», ADR-0001:644); utility-score ADR §9.3 (WS-R скор синтетический); coroutines/WorkManager/новые зависимости.

**Контракты (обязательные):**

1. **Единственный render-seam:** ранж-данные входят только через `StrategySnapshot` («Single seam», `StrategySnapshot.kt:38-39`); view-слои ничего не читают сами.
2. **Тап-идентичность (ловушка L1-дизайна):** сегодня тап резолвится по display-индексу в каталог (`MainActivity.kt:583` → `StrategyPoolUi.stateForTap` `StrategyPoolUi.kt:30` → `entries.getOrNull(index)`), а first-run seed делает `onPoolRowTap(0)` = «первая стратегия КАТАЛОГА» (UX-контракт «first-run works immediately», `MainActivity.kt:1096-1102`). При сортировке display-индекс ≠ каталожный — обе точки обязаны перейти на резолюцию по entry (`sourceLine`/id): тап → `Row.entry` → `SessionState`; first-run → `catalog.first()` по идентичности. Мутация «сортировка без entry-маппинга» обязана падать отдельным witness-тестом.
3. **Нумерация D1:** `#N`-якорь списка и shade/status — одна нумерация (`StrategySnapshot.kt:25-31`); при активном рейтинге обе используют display-позицию, якорь сохраняет `sourceLine` после `#N` — текст остаётся однозначным. `activeNumber`/`statusAnchor` считаются от display-порядка.
4. **Синтетика-провенанс (V-05, ADR-0001:75):** каждая строка рейтинга, каждый бейдж и лог несут маркировку `SYNTHETIC (WS-R fixture)`; формулировки запрещают заявлять official-app capability («не обещание YouTube/VOD»). Метка ✅ = «проходит в синтетическом прогоне», никогда «улучшит …».
5. **Display-only (INV5, `invariants-and-contracts.md:59-61`):** сортировка/метки не влияют на выбор, старт, лестницу (`DpiStrategyLadder`), `last-good` («A laboratory run must not … replace its active strategy, or overwrite its persisted last-good»); production-записи = 0.
6. **Один прогон, fail-closed:** single-flight (повторный запуск → `Busy`, без очередей); терминальный атомарный коммит снапшота (tmp→rename) по паттерну `RunJournal` (`RunJournal.kt:36-40`); смерть процесса посреди прогона → частичных снапшотов не бывает; повреждённый стор → fail-closed пустой (каталожный порядок).
7. **Release-инвариант:** точка входа и создание снапшота возможны только при `BuildConfig.DEBUG`; в release-сборках список рендерится как сегодня (каталожный порядок, без бейджей, без входа) — R1-контракт ADR-0001:644 остаётся истинным; витрина не является R3 «default-visible Search» (`:646`).
8. **Полный лог (INV3-AMENDMENT, реестр `invariants-and-contracts.md:51`):** всё пишется без redaction; один файл на прогон (`filesDir/ws-r/ws-r-run-<seq>.log`), последовательность seq ограничена (перезапись старых) — это гигиена хранения, не цензура; share — через существующий FileProvider-механизм, отдельным файлом (не трогать Q65-бюджеты Diagnostics-отчёта).

**Минимальная архитектура и владение:**

| Компонент | Владение/тип | Статус |
|---|---|---|
| `WsFixtureServer` (raw `ServerSocket`, loopback, эфемерный порт, те же расписания) | новый, debug-путь | шаг 1 |
| `RankingTrialRunner` (seam `baseUrl: String`) | существующий, минимальный рефакторинг | шаг 0 |
| `RankingScorer` / `RankingReport` | существующие, без изменений | готово |
| `RankingRunController` (single-thread `ExecutorService` + main-`Handler`; состояния `Idle/Running/Busy/Done/Failed`) | новый | шаг 3 |
| `RankingSnapshotStore` (малый bounded JSON-store, fail-closed, атомарный терминальный коммит) | новый, паттерн `RunJournal` | шаг 2 |
| `StrategyPoolUi` / `StrategySnapshot` (display-order + бейджи + тап-по-entry) | расширение чистой логики | шаг 4 |
| `MainActivity.renderStrategyPool` (`MainActivity.kt:561-587`) + `DiagnosticsActivity` (debug-кнопка «WS-R: синтетический прогон») | тонкие view-правки | шаг 5 |

Ранжируются только каталог-записи с уникальными id (pool-пресеты); кастомные строки со `STRATEGY_ID_CUSTOM` (`RunJournal.kt:39`, `UserStrategyListStore.kt:26`) не ранжируются и рендерятся без бейджа в каталожном порядке ниже scored-строк.

**Затронутые файлы:** `app/src/main/kotlin/io/github/firstagentdev/byezapret/` — `RankingTrialRunner.kt`, `StrategyPoolUi.kt`, `StrategySnapshot.kt`, `MainActivity.kt`, `DiagnosticsActivity.kt`, новые `WsFixtureServer.kt`, `RankingRunController.kt`, `RankingSnapshotStore.kt`; `app/src/test/kotlin/dev/firstagent/androidbypass/acceptance/` — новые тесты ниже; пины `test_plan_consistency.py:634/:764` (356 → новое значение). **Не трогать:** `EngineOrchestrator`, `DpiStrategyLadder`, `PresetStore`/`SessionStateStore`, телеметрию, `DiagnosticReportExporter`.

**Порядок шагов (реализатор не гадает):**

0. **Транспорт-шов + маркировка:** `RankingTrialRunner(server)` → `RankingTrialRunner(baseUrl)`; KDoc «device-unreachable» на `RankingGroundTruthServer`; все 7 тестов L1 остаются зелёными.
1. `WsFixtureServer` + JVM-тест паритета расписаний с `RankingGroundTruthServer` (WORKS/BROKEN/NOISY_HALF/TRUNCATED_BODY/NEUTRAL_LIKE × BLOCKED/OPEN).
2. `RankingSnapshotStore` + JVM-тесты: round-trip, corrupt → fail-closed пусто, bounded seq-перезапись, атомарность терминального коммита.
3. `RankingRunController` (чистый редьюсер состояний + executor-обёртка) + JVM-тесты: single-flight `Busy`, cancel, терминальный коммит только при успехе, смерть до терминала → нет снапшота.
4. `StrategyPoolUi`/`StrategySnapshot`: display-order (score desc, tie-band из скорера; unscored ниже), тап-по-entry, first-run по идентичности, fallback (нет снапшота/не-DEBUG = сегодняшнее поведение) + JVM-тесты (все пункты контрактов 2-3).
5. `MainActivity` бейджи в `renderStrategyPool` + резолюция тапа по entry; `DiagnosticsActivity` debug-кнопка запуска и статус прогона.
6. Полный лог: writer `ws-r-run-<seq>.log` на терминале прогона + debug-share через существующий FileProvider.
7. Пересчёт пинов инвентаря, полный локальный гейт, CI green, ledger-запись; device-строки перечислены ниже как NOT RUN-обязательства.

**Поведение при отказах:** второй запуск во время прогона → `Busy` (без очереди); отмена/уничтожение Activity → прогон не переживает владелец-контроллер (Kill = терминал без коммита); сбой фикстуры/порта → `Failed` с причиной, список без изменений; повреждение снапшота → каталожный порядок (fail-closed); любые network/IO-исключения в runner'е → запись в полный лог с `status=-1`, стратегия не получает ложный ✅ (INVALID ≠ «плохая стратегия», INV5).

**Тесты:**

- **JVM (CI):** паритет фикстур; store (4 сценария); controller-редьюсер (4 сценария); display-order/тап-идентичность/first-run/fallback (контракты 2-3 + мутационный witness на «сортировка без entry-маппинга»); провенанс-маркировка в отчёте.
- **Android instrumentation (device-обязательства, статус NOT RUN до device-кампании):** debug-вход виден только в DEBUG; end-to-end прогон на устройстве → список отсортирован, тап выбирает ту же стратегию; kill mid-run → холодный старт без частичного снапшота; сборка release-варианта → входа и бейджей нет.

**Бинарный DoD:**

1. CI (`android-ci.yml`) green: lint + assembleDebug + полный unit-набор со счётчиком пинов, обновлённым под новые тесты.
2. Debug-сборка: один тап в Diagnostics → прогон → основной список пересортирован по убыванию балла с метками ✅/⚠️/❌; полный лог каждого аттемпта в файле.
3. Тап по любой отсортированной строке выбирает ту же стратегию (сверка по `sourceLine`), что и до сортировки; first-run seed выбирает первую каталожную стратегию.
4. Release-сборка ведёт себя как сегодня (каталожный порядок, 0 бейджей, 0 новых записей, входа нет) — fallback-тест + отсутствие не-DEBUG пути.
5. Повторный запуск во время прогона → `Busy`; параллельных прогонов нет.
6. Kill процесса во время прогона → после перезапуска нет частичного снапшота.
7. Провенанс `SYNTHETIC (WS-R)` присутствует в каждой строке рейтинга и в шапке лога.
8. Пины инвентаря обновлены, локальный гейт OK, `git diff --check` чистый, ledger-запись сделана; device-строки перечислены как NOT RUN.
