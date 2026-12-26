# Аудит вне-TG контура (§2 реестра дефектов) — adversarial review, review-only

## Scope and reviewed revision

- **Mode:** review-only (продовый код не менялся; фиксы — по решению владельца, см. «Open questions»).
- **Branch and SHA:** `arena/4c83a3ed-test` @ `8de3cc0` (код — `fc9d011`, 0.6.5-rc4; docs-коммиты
  `3c68b7b`/`8de3cc0` — забранные заметки другого агента, источник утверждений §2).
- **Task/contracts/invariants:** независимая перепроверка§2 «Часть I. Вне TG-контура» из
  `notes/defect-register-and-tg-audit-2026-12-26.md` по скиллу `android-adversarial-review`:
  11 «закрыто», CZ-15 частично, CZ-16 вопрос, R-1 процессный, H-05 решение, остаток H-06.
  Контракты: INV11.24 (CZ-01), INV13.11 (CZ-02), INV9.13 (CZ-05, CZ-10), INV13.13 (CZ-06/07, H-08),
  INV13.4 (CZ-08), INV11.25 (CZ-11), INV13.9 (CZ-13), INV6 (H-03), INV14.4 (H-06), INV11.3/11.22 (CZ-15),
  INV13.14/13.15 (CZ-15/CZ-16).
- **Files and production paths reviewed:** `LabCheckBinding.kt`, `ByedpiEngineService.kt` (bind/unbind),
  `LabSettings.kt` (`SettingsDraft`), `DiagnosticsActivity.kt` (draft, экран проверки, conclusion),
  `DomainSetStore.kt` (`DomainSaveAdmission`), `MainActivity.kt` (`saveDomainSet`),
  `Proposal.kt`, `NextShortlist.kt`, `PoolLadderPort.kt`, `LiveTraffic.kt`, `EngineOrchestrator.kt`
  (`liveStrategyLine`), `StrategySnapshot.kt` (`presetForSession`), `LabEngine.kt` (`through`),
  `LabReport.kt` (`of`/`conclusion`), `TgRelayService.kt` (CAS-fail ветка H-03),
  `FeedbackHistoryLog.kt` (append/prune/dropOldest), `CheckRun.kt` + `LabService.kt` (probe/controlPoint),
  `scripts/_local_jvm_run.py` (`GATE_CLASSES`), `Socks5ProxyServer.kt` + его тест, `android-ci.yml`.
- **Pre-existing work preserved:** забранные по ветке `arena/22cb3c11-test` заметки не правились;
  прод-код не тронут ни в одной строке.

## Findings (ranked)

### A1 — CZ-15 остаток: `controlPoint` обрывает прогон на первом OFFLINE, игнорируя измеренное и увиденные ответы

- **Impact:** Medium (ядровая ценность лаборатории: на целевых сетях прогон систематически обесценен).
- **Reachability:** каждый прогон проверки на сети, где прямой путь фильтруется (ровно целевая среда
  продукта); также при смерти сети посреди прогона.
- **Confidence:** High (код + полевой журнал поезда, разобранный в `field-analysis-train-lte-2026-12-26.md`).
- **Production status:** Confirmed (поведение) + **Needs clarification** (политика — см. ниже).
- **Priority:** P2 — достижимость на целевой среде высокая, остаток съедает результат прогона; цена фикса мала.
- **Exact behavior and root cause:** `CheckRun.run()` зовёт `controlPoint()` до первого сервиса (`:144`)
  и после каждого (`:154`). `controlPoint()` (`:170-172`) на `Probe.OFFLINE` безусловно бросает
  `Interrupted(NO_CONTROL)` — флаги `learned` (`:145,152`) и `sawAnswer` (`:139,211`) в этой ветке не
  участвуют. Зонд (`LabService.probe():148-153`) — прямой HTTPS к example.com ×2 **без обхода**: на сети,
  где прямой путь режется, а обход работает, OFFLINE детерминирован. Итог: прогон умирает до/после первых
  сервисов; измеренное сохраняется (CZ-15 часть 1, `onResults` до контроля, `:153`), заголовки честны
  (INV13.14), но остальные сервисы не проверяются, а финальный `DONE if learned` (`:158`) недостижим.
- **Source location:** `CheckRun.kt:139-172`, `LabService.kt:148-165`; ревизия `fc9d011`.
- **Affected path:** кнопка проверки/автопроверка → `LabService` (процесс `:lab`) → `CheckRun.run` →
  `controlPoint` → бросок → состояние `NO_CONTROL` в сторе → отчёт/экран.
- **Concrete impact:** на фильтруемых сетях проверка почти всегда заканчивается «не было интернета»,
  даже когда обход уже доказал работоспособность (поле: Instagram измерен, прогон 9 минут — итог NO_CONTROL).
- **Evidence/reproduction:** трассировка по коду выше; полевой журнал поезда (`field-analysis-train-lte`).
  Runtime-воспроизведение на устройстве — NOT RUN.
- **Proposed correction (варианты владельцу):**
  1. **OR-контроль (рекомендую):** OFFLINE обрывает прогон только если ещё ничего не learned и не sawAnswer;
     если обход уже ответил — прогон продолжается, GOOGLE_SILENT-страйки как есть. Смерть сети посреди
     прогона при этом ловится отсутствием ответов попыток (честные FAILS) и бюджетом времени прогона.
  2. Зонд через копию движка (проверять именно путь обхода) — точнее, но тяжелее и меняет смысл контрольной точки.
  3. Статус-кво + переименование исхода — честно, но бесполезно на целевых сетях.
- **Regression test:** новый кейс `CheckRunTest` — зонд OFFLINE после learned → прогон доходит до конца,
  состояние DONE; мутация: вернуть безусловный бросок → тест краснеет.
- **Disposition:** Open, ожидает выбора политики (вопрос Q-A1 ниже). Открыт с 2026-12-26 (остаток CZ-15).

### A2 — CZ-16 экран: указатель «предыдущих запусков» есть в отчёте, но отсутствует на экране диагностики

- **Impact:** Low (визуальная честность одного экрана; отчёт уже честен).
- **Reachability:** экран диагностики после пустого/оборванного запуска в сети с прежними результатами.
- **Confidence:** High (grep по коду).
- **Production status:** Confirmed (асимметрия) + **Needs clarification** (одинаково ли это показывает экран).
- **Priority:** P4.
- **Exact behavior and root cause:** `previousNote` («Ниже — результаты предыдущих запусков…») строится
  только в `LabReport.of` (`LabReport.kt:50-60`). Экран (`DiagnosticsActivity`, композиция checkBody:
  head + conclusion + describe) тот же текст не показывает: `grep previousNote|предыдущих запусков` по
  `DiagnosticsActivity.kt`/`LabStatus.kt` пуст. Таблицы прошлого запуска на экране читаются как результат
  текущего (заголовок NO_CONTROL частично смягчает, но не называет таблицы предыдущими).
- **Source location:** `LabReport.kt:50-60` (есть), `DiagnosticsActivity.kt`/`LabStatus.kt` (нет).
- **Proposed correction:** тот же указатель на экране при том же условии (все показанные сервисы раньше
  старта последнего запуска сети), тем же текстом — одна формулировка в обоих местах (вынести условие/текст
  в чистую функцию рядом с `LabReport`, экран подаёт свои `services`/`starts`).
- **Regression test:** чистый предикат + JVM-кейс (все сервисы < runStart → строка есть; свежий сервис → нет).
- **Disposition:** Open-question; рекомендация — зеркалить.

### A3 — R-1: локальный гейт не исполняет свидетелей TG и швов I07-16/17 (объём шире реестра)

- **Impact:** Medium (процессный: локальные зелёные прогоны молчат о регрессиях именно закрытых дефектов).
- **Reachability:** каждый локальный прогон `./scripts/test_local.sh` без устройства.
- **Confidence:** High (прямой дифф списка, прогон ниже).
- **Production status:** Confirmed (процессный дефект гейта).
- **Priority:** P3 — прод-код не ломает, но единственный без-устройственный слой доказательств слепнет.
- **Exact behavior and root cause:** `scripts/_local_jvm_run.py:37-43` `GATE_CLASSES` — 21 класс из 74
  acceptance-классов. Отсутствуют **53**, включая все 14 классов `Tg*` (`TgControllerTest`, `TgJournalTest`,
  `TgDialBudgetTest`, …), свидетели швов `LabCheckBindingTest`, `LabSettingsTest`, `DomainSetStoreTest`,
  `PoolLadderPortTest`, `StrategySnapshotTest`, `FeedbackHistoryLogTest` и ещё 38. Реестр называл 6 — объём
  больше. CI гоняет весь набор (`android-ci.yml:153` `:app:testDebugUnitTest` — проверено), поэтому дыра
  именно локальная — ровно та форма, из которой выросли CZ-02/CZ-09.
- **Proposed correction:** добавить в `GATE_CLASSES` минимум все `Tg*` + свидетелей закрытых CZ/H
  (20 классов; время гейта вырастет с ~2 до ~3 мин) и пин: каждый `*Test` обязан быть в гейте либо в явном
  списке-исключении с причиной. Вариант «все 74» — дороже по времени, честнее по покрытию; выбор владельца
  по бюджету времени гейта.
- **Regression test:** python-пин полноты `GATE_CLASSES` против листинга тестовых классов.
- **Disposition:** Open; рекомендуется witnesses-вариант в ближайшем срезе.

### A4 — H-05: мёртвый `Socks5ProxyServer` охраняется тестом, но никем не используется

- **Impact:** Informational/Low (поверхность обзора; риск — ревьюер принимает его за живой путь).
- **Reachability:** недостижим из продакшна.
- **Confidence:** High (grep по всему дереву).
- **Production status:** **Hardening** (не дефект).
- **Priority:** P4.
- **Exact behavior:** `Socks5ProxyServer.kt` (188 строк) ссылается только сам на себя и на
  `Socks5ProxyServerConnectionCapTest` (`app/src/test/kotlin/io/github/firstagentdev/byezapret/`);
  ссылок из `app/src/main`, манифеста, билда, скриптов и CI нет (совпадения `Socks5` в HEV C-заголовках —
  чужая нативная библиотека). Тест гоняется CI в составе `testDebugUnitTest`, т.е. мёртвый код имеет
  зелёного стража — классическая ловушка «покрыто тестом ⇒ живо».
- **Proposed correction:** удалить оба файла (решение владельца). Если вдруг планировалось воскрешение
  SOCKS-стыка — тогда наоборот, пометить как библиотеку; сейчас оснований нет.
- **Disposition:** Open-decision (удаление).

### A5 — H-06 остаток: дозапись строки голоса синхронна под локом в потоке вызывающего

- **Impact:** Low (мс-блокировки на main при совпадении с обрезкой).
- **Confidence:** High (код).
- **Production status:** **Hardening**.
- **Priority:** P4.
- **Exact behavior:** обрезка уже в пуле (`FeedbackHistoryLog.kt:25,72-73,98`). Осталось: сам
  `appendText(row)` + `file.length()` под `synchronized(LOCK)` в потоке нажатия (`:65-72`). Пока пул-поток
  переписывает файл под тем же локом (≤512 КБ чтение+запись), тап голоса ждёт лок. Реестр называет это
  «не дефект, но и не ноль» — согласен.
- **Proposed correction (только если трогать):** одна очередь на **один** поток (append+prune) — порядок
  строк сохранён; cached pool для дозаписи нельзя (переупорядочивание голосов).
- **Disposition:** Open-hardening, можно оставить как есть.

## Re-verification: «закрыто» §2.1 подтверждено по коду (не по сообщениям коммитов)

| ID | Механизм (проверено чтением) | Свидетель | Итог |
|---|---|---|---|
| CZ-01 | `LabCheckBinding` (`claim/bound/end`: failed bind снимает claim, `end()` истинен только после успешной привязки); проводка `ByedpiEngineService:477-483` — `unbind` только при `end()` | `LabCheckBindingTest#failedBindNeverReachesUnbind` | PASS; мутации: две одиночные пережили (два независимых гарда), составная убита — слоистая защита доказана |
| CZ-02 | `SettingsDraft` (`LabSettings.kt:151-159`); экран: `untouched` на resume-пути (`DiagnosticsActivity:78`), `show` ×2 (`:101,126`) | `LabSettingsTest` | PASS |
| CZ-05 | `DomainSaveAdmission.persist` (`DomainSetStore.kt:717-719`); порядок в `saveDomainSet`: допуск владельца → persist → `domainSetStore.save(draft)` (`MainActivity.kt:1087-1101`) | `DomainSetStoreTest` + python-пин порядка (I07-16) | PASS |
| CZ-06 | `Proposal.of` исключает активную (`Proposal.kt:18-26`, `excludeHash`), фильтр в `NextShortlist.replacement:64-68` | `ProposalTest#proposalNeverProposesTheActiveLine` | PASS; **свежая мутация убита** (снятие exclude → тест красный) |
| CZ-07 | `PoolLadderPort:52-54` — активная строка пропускается в walk | `PoolLadderPortTest` | PASS |
| CZ-08 | `NextShortlist:92` (`timestamp <= nowMs`), `LiveTraffic:51` (`time <= now`) | `NextShortlistTest` | PASS |
| CZ-10 | `EngineOrchestrator.liveStrategyLine:338-340` (staged → активная при выбранных доменах); `MainActivity:1050` передаёт в `presetForSession` | `StrategySnapshotTest` | PASS |
| CZ-11 | `LabEngine.through:85-95` дренаж очереди в журнал до разговора; `:106` фильтр `record.time < startedAt` | `LabEngineTest#lateRecordIsLoggedOnceAndNeverCreditedToTheNextAttempt` | PASS |
| CZ-13 | `LabReport.conclusion` `fullCoverage` (`:101-110`); экран подаёт `view.startedAt` (`DiagnosticsActivity:184`) | `LabReportTest#universalWordOnlyWhenEveryShownServiceWasMeasuredInThisRun` | PASS (мутация убита в I07-18) |
| H-03 | `TgRelayService:100-127`: тот же порт → adoption поколения, другой порт → честный `FAILED`; владение — токен `runToken` | `A22` (device) | код PASS чтением; устройство NOT RUN |
| H-04 | `dropOldest`: суффикс ≤ `maxBytes/2` при срабатывании только на файле > `maxBytes` ⇒ шапка (offset 0) в суффикс попасть не может; переписывается константной `HEADER` | `FeedbackHistoryLogTest` | PASS; доказательство держится |
| H-06 (осн.) | обрезка в общий пул (`:25,72-73,98`), вызывающий только ставит в очередь | `FeedbackHistoryLogTest#pruneRunsOffTheCallerThread` | PASS (остаток — A5) |
| H-08 | `Proposal:21-26` — `checked` про предлагаемую строку | `ProposalTest` | PASS |

Подозрения, разобранные и снятые в этом проходе:

- **S1 (CZ-11, та же миллисекунда):** `record.time` — момент старта соединения в релее; запись предыдущей
  попытки старше `startedAt` следующей на длительность разговора. Равная миллисекунда требует совпадения
  хоста и стратегии и прихода записи точно в окно дренажа — в продовом пути недостижимо; в тестах очередь
  сидируется явно. **Rejected.**
- **S2 (CZ-05, `persist` — тождественная функция):** механизм — порядок вызовов, а не гейт; порядок
  проверен чтением + пином I07-16. **Not a defect.**
- **S3 (H-04, `readLines()` целиком):** файл ограничен trigger-ом ≤ ~512 КБ; память/время пренебрежимы.
  **Rejected.**

## Changes made

- Только документация: этот файл + запись `E535` в `ledger.md`. Продовый код, тесты и гейты не менялись.
- Коммит: см. коммит с этим файлом (review-only; ветка `arena/4c83a3ed-test`, запушен).

## Verification evidence

| Layer | Exact command/run/device/API/SHA | Result | Evidence and limitations |
|---|---|---|---|
| JVM | `./scripts/restore.sh --env-only` → TOOLCHAIN OK; `./scripts/test_local.sh --jvm-class LabCheckBindingTest LabSettingsTest DomainSetStoreTest PoolLadderPortTest StrategySnapshotTest NextShortlistTest ProposalTest LabEngineTest LabReportTest FeedbackHistoryLogTest TgControllerTest TgJournalTest` на `8de3cc0` | **PASS** — TOTAL tests=108 failed=0 | Свидетели закрытых пунктов живы и зелёны на HEAD. Полный локальный гейт (215) не перегонялся — код не менялся |
| Mutation | CZ-06: снятие `excludeHash` → `proposalNeverProposesTheActiveLine` красный; CZ-01: одиночные мутации пережили, составная (`registered=true` + не снимать `checking`) убита | **KILLED ×2** (CZ-01 — слоистая защита, ожидаемо) | Мутации откачены, дерево чистое |
| Android instrumentation | — | **NOT RUN** | A21/A22 требуют устройства/эмулятора |
| Physical device | — | **NOT RUN** | CZ-15 полевой сценарий подтверждён чужим журналом, не воспроизведением |
| Build/lint/release artifact | — | **NOT RUN** | Документный коммит; CI по push — не доказательство по коду |
| CI | push docs-коммита | не заявляется | Нужный SHA совпадает тривиально (код не менялся) |

## Open questions and next action

- **Q-A1 (CZ-15, решение владельца):** политика контрольной точки при OFFLINE после learned/sawAnswer —
  варианты в карточке A1; рекомендую (1) OR-контроль.
- **Q-A2 (CZ-16):** зеркалить ли указатель «предыдущих запусков» на экран — рекомендую да, тем же текстом.
- **Q-A3 (R-1):** объём расширения `GATE_CLASSES` — свидетели+Tg* (20 классов) или все 74; рекомендую
  первый + пин полноты.
- **Q-A4 (H-05):** удалить `Socks5ProxyServer` + тест — рекомендую да.
- **Остаток A5 (H-06):** без решения — оставить как hardening-запись.
- **Remaining gates:** устройство (A21/A22, CZ-15 сценарий на фильтруемой сети), полный локальный гейт
  после любых будущих правок кода.
