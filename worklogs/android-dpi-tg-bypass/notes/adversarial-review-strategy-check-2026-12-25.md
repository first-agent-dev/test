# Adversarial review — система проверки стратегий (2026-12-25)

Режим: **review+fix**. Скилл: `android-adversarial-review`.

## Область и ревизия

- **Ветка:** `arena/4c83a3ed-test`.
- **База ревью:** `3f98b2dc9ef66cdf533acd8569bc313521c56109` (вершина ветки, сразу после `v0.6.4-rc1`).
- **Объект:** модули системы проверки стратегий, созданные целиком в диапазоне `8257c06a…3f98b2dc` — то есть в тех самых «последних релизах», когда вся система и появилась. `v0.6.3-rc1` предком не является: общий предок с веткой — ровно `8257c06a`.
- **Затронутые продуктовые пути:** `CheckRun`, `CheckSchedule`, `CheckTargets`, `StrategyChecks`, `Lab`, `LabEngine`, `LabHello`, `LabService`, `LabDisclosure` (`LabDisclosure` + `LabCheckBody`), `DiagnosticsActivity`, `NextShortlist`, `ServiceHealth`, `LiveTraffic`, `Proposal`, `ConnectionJournal`/`ConnectionRecord`/`ConnectionSummary`, `EnginePorts`, `NativeEngineCopy`, `RelayTcpLink`/`RelayUdpLink`, `TcpState`, `AndroidManifest.xml`, `strings.xml`, `activity_diagnostics.xml`. Плюс новый код этого захода: `LabStatus`, `LabReport`.
- **Сохранено без изменений:** вся pre-existing работа ветки; незакоммиченные правки статуса и отчёта, сделанные ранее в этом же заходе, — они часть ревью, а не посторонний шум.
- **Инварианты, по которым судим:** `notes/invariants-and-contracts.md` INV9–INV13.

## Находки (по убыванию приоритета)

### E509 / F1 — прогон, которому нечего проверять, обвиняет сеть. **Confirmed production defect. P2.**

- **Impact:** Medium. Пользователю сообщается неправда о его сети. Владелец в письменном виде принял такую надпись за поломку и переустановил исправное приложение (2026-12-24); тот же класс ошибки повторился 2026-12-25.
- **Reachability:** «Диагностика» → «Проверить стратегии», при списке, где движок не принимает ни одной строки (пользователь вставил свой список — функция «вставить список целиком» существует), либо при включённой группе, у которой нет ни журнала, ни `probeTargets`. Достижимо на любом устройстве и любой сети.
- **Confidence:** High — воспроизведено прямым замером на JVM.
- **Нарушенный контракт:** INV10 («не выдаёт догадки за факты») и INV13.7 («ни одна стратегия не помогла — так и пишем»).
- **Поведение и причина:** `CheckRun.run()` при пустом `strategies` или пустом `services` не задаёт ни одного вопроса, `learned` остаётся `false`, и прогон возвращает `NO_ANSWER`. Экран говорит «Проверить не удалось: ни один сервер не ответил». Причина — «нечего проверять» и «никто не ответил» слиты в одно состояние.
- **Доказательство:** JVM-проба на нетронутом коде: `стратегий 0 -> state=NO_ANSWER, спрошено=0`; `сервисов 0 -> state=NO_ANSWER, спрошено=0`.
- **Исправление:** новое состояние `CheckState.NOTHING_TO_CHECK`; страховка в начале `CheckRun.run()`; свои формулировки в `LabStatus` и `LabReport`; `LabService` не запускает такой прогон вовсе; `LabDisclosure.of(..., checkable)` считает только те строки, которые движок примет.
- **Регрессионный тест:** `CheckRunTest#aRunThatHadNothingToAskDoesNotBlameTheNetwork`, `CheckRunTest#aServerThatReallySaysNothingIsStillNoAnswer`, `LabStatusTest#nothingToCheckAndABrokenRunAreToldApartFromASilentNetwork`, `LabReportTest#aReportOfARunThatHadNothingToAskSaysExactlyThat`. Чувствительность доказана тремя мутациями (см. «Проверка»).

### E510 / F2 — уведомление проверки утверждает, что обход работает. **Confirmed production defect. P3.**

- **Impact:** Low/Medium. Уведомление в шторке — то, что владелец читает буквально.
- **Reachability:** любое нажатие «Проверить стратегии», в том числе при выключенном обходе. Лаборатория намеренно работает и без обхода (`LabService`: «Our package is outside the VPN, so it works with and without it»), поэтому уведомление «Обход продолжает работать» прямо неверно.
- **Confidence:** High — строка и место показа найдены в исходниках.
- **Нарушенный контракт:** INV10.
- **Исправление:** `lab_notification_text` → «Проверка идёт, обход не прерывается»: верно при любом состоянии обхода.

### E511 / F3 — сорвавшийся прогон показан как «остановлен». **Confirmed production defect. P3.**

- **Impact:** Low/Medium. Пользователю приписывается его же действие, которого он не совершал.
- **Reachability:** любое исключение в потоке `:lab` (`LabService.begin`, `catch (failure: Exception)`).
- **Confidence:** High — `lab?.end()` вызывается с состоянием по умолчанию `CheckState.STOPPED`, а это «Проверка остановлена».
- **Нарушенный контракт:** INV10.
- **Исправление:** новое состояние `CheckState.BROKEN`; `lab?.end(CheckState.BROKEN)`; свои формулировки на экране и в отчёте. Совместимость в обе стороны обеспечена существующим правилом `StrategyChecks.status()`: неизвестное состояние стоит только состояния, результаты остаются (тест `aStateThisVersionDoesNotKnowCostsOnlyTheState`).

### E512 / F4 — гейт `versionCode` блокировал вообще любой релиз. **Confirmed production defect. P1, релиз-блокирующий.**

Найден не чтением кода, а самим выпуском `v0.6.4-rc2`: релизный прогон `51734298573` упал на шаге
«Refuse a versionCode that a published release already owns».

- **Impact:** Critical для процесса выпуска — опубликовать новый релиз невозможно в принципе.
- **Reachability:** каждый запуск `android-release.yml`. Задета вся популяция релизов.
- **Confidence:** High — аннотация прогона и воспроизведение на настоящих тегах.
- **Нарушенный контракт:** собственный контракт скрипта «could not verify must never be reported as
  verified» — он подменён на «нет такого пути в этом релизе», что не одно и то же.
- **Поведение и причина:** `version_code_at_tag()` читал `git show "$tag:$VERSION_CODE_FILE"` и **любую**
  неудачу трактовал как «не смог прочитать → отказаться публиковать». Но опубликованные релизы
  `v0.4.0-rc2` и `v0.5` выпущены **до появления модуля `app/`** — в `v0.5` лежит только `README.md`.
  Отсутствие пути в теге — это известный факт об этом релизе, а не отказ проверки. Из-за подмены
  гейт отказывался сравнивать и блокировал выпуск.
- **Почему не поймали раньше:** гейт добавлен в `b65c813b` **после** `v0.6.4-rc1`, то есть ни разу не
  отработал на успешном релизе. Первый же настоящий выпуск его и вскрыл.
- **Доказательство:** аннотация `Cannot read app/build.gradle.kts at published tag v0.5`; на настоящих
  тегах после исправления — `::notice::Published release v0.5 carries no app/build.gradle.kts…`,
  `versionCode 19 exceeds 18 (published by v0.6.4-rc1); 16 published release(s) compared`, exit 0.
- **Исправление:** `release_carries_build_file()` различает три исхода: релиз несёт файл (сравниваем),
  релиз выпущен до появления файла (`::notice::`, версию не владеет, пропускаем), тег не удалось
  получить (`::error::`, отказ публиковать). Fail-closed сохранён: нечитаемый файл и нечисловой
  `versionCode` по-прежнему останавливают релиз.
- **Регрессионный тест:** `test_a_release_published_before_the_build_file_existed_owns_no_version_code`,
  `test_skipping_a_release_that_predates_the_build_file_still_compares_the_rest`,
  `test_a_release_that_predates_the_build_file_does_not_excuse_a_reused_version_code`. Мутация,
  возвращающая старое поведение, убивает все три.

### S1 — `no-tcp` убирает имя сервера из прогона. **Needs product clarification. Не исправлялось.**

- `CheckRun.select()`: `if (answer?.outcome != Outcome.DNS && answer?.outcome != Outcome.NO_TCP) break` → `target.names.removeAt(0)`; когда имена кончились, `if (target.names.isEmpty()) return` бросает весь отбор.
- Сломанного **действующего** инварианта здесь нет: INV10.5 («сбой DNS, сбой TCP и пропавшая сеть стратегии не засчитываются») соблюдено — `NO_TCP("no-tcp", false)`. Ни один из INV11.1–11.10 прямо не запрещает убирать имя.
- **Решение владельца не принято** (2026-12-25: «Я не уверен, что проверка в принципе должна уметь отключать сервера»). По правилу скилла §4 это `Needs clarification`, а не дефект: политика не угадана и не реализована. Вынесено в вопросы ниже.

### S2 — проверка запускается сама ровно тогда, когда сервис работает. **Needs product clarification. Не исправлялось.**

- `EngineRelay` → `onSelectedTraffic()` по завершении соединения к выбранному сервису → `CheckSchedule.traffic()` → через 60 с `LabService.bind`, если 3 часа не было.
- Это **действующий, осознанный контракт** CT-I07-3.1 / INV11.2, а не дефект кода. Но ресерч `research-dpi-bypass-architecture-2026-12-23.md` §3.1 и TSPU-дайджест ему противоречат: слабая стратегия к YouTube и частые ClientHello сами вызывают наказание сети. Менять контракт без владельца нельзя. Вынесено в вопросы ниже.

## Отклонённые подозрения (закрыты доказательством, не «атмосферой ревью»)

- **S3** «лаборатория долбит один и тот же адрес вместо следующего» — **не дефект.** Смена адресов реализована и работает: `RelayTcpLink.canTryNextAddress()` / `addressIndex++` / `redial()`. В логе 14 `youtubei.googleapis.com` честно чередует `172.217.118.4` и `172.217.113.4`; у `redirector.googlevideo.com` на LTE DNS дал ровно один адрес, чередовать было нечего.
- **S4** «запись журнала может прийти без попыток, и `attempts.last()` уронит проверку» — **не дефект.** `RelayTcpLink:422` перед записью делает `if (attempts.isEmpty()) attempted(Outcome.UNKNOWN)`; `RelayUdpLink` всегда кладёт ровно одну попытку.
- **S5** «`confirm()` падает на `target.passed.getValue(strategy)`» — **не дефект.** Множество кандидатов только сужается по цепочке целей, поэтому `best` содержится в `passed` каждой цели.
- **S6** «проверка удаляет стратегии из списка пользователя» — **не дефект.** INV13.5 соблюдён: список только читается (`load()` во всех местах), никто его автоматически не пишет и не чистит.
- **S7** «манифест: `LabService` без типа переднего плана» — **не дефект.** Есть и `FOREGROUND_SERVICE_SPECIAL_USE`, и `foregroundServiceType="specialUse"`, и `PROPERTY_SPECIAL_USE_FGS_SUBTYPE`.
- **S8** «проверка пишет файл статуса каждую секунду во время ожидания лимита» — **не дефект, а заявленный режим.** `CheckStatus`: «A run writes down every step, and once a second while it waits». Объём ограничен `MAX_RUN_MS`.
- **S9** «`leave()` блокирует главный поток до 1 с на `journal.close()`» — **Hardening, P4.** Реальный, но ограничен `CLOSE_WAIT_MS` и происходит только при остановке.

## Проверка

| Слой | Команда | Результат |
|---|---|---|
| JVM (подмножество) | `./scripts/test_local.sh` | **PASS** — `TOTAL tests=177 failed=0 skipped=0`, `LOCAL GATE OK (JVM: a subset)` |
| Closure gate | шаг 4/4 тех же ворот | **PASS** — `76 test files checked, 0 are BROKEN` |
| Python-приёмка | `python -m unittest discover -s worklogs/android-dpi-tg-bypass/acceptance/tests` | **PASS** — `Ran 279 tests, OK` |
| Гейт версии на настоящих тегах | `assert_release_version_code.sh` против 18 опубликованных релизов | **PASS** — `versionCode 19 exceeds 18; 16 published release(s) compared`; отрицательная проверка на 18 — отказ, как и должно быть |
| mypy | `python -m mypy` | **PASS** — `Success: no issues found in 31 source files` |
| Мутации (чувствительность) | `M-A`, `M-B`, `M-C`, `M-D` | **4 из 4 убиты**, каждая с свидетелем-утверждением, не ошибкой компиляции |
| Android instrumentation | — | **NOT RUN** — в песочнице нет Gradle/SDK |
| Физическое устройство | — | **NOT RUN** |
| CI | — | **NOT RUN** на момент записи; запускается после лендинга |

Оговорка честности: `DiagnosticsActivity`, `LabService` и строки проверяются только компиляцией в CI и устройством — локальный JVM-стенд их не собирает.

## Открытые вопросы владельцу

1. **S1.** Запретить проверке убирать имена серверов вообще, или разрешить после N отказов подряд? Ресерч §3.1 и TSPU-дайджест говорят, что `no-tcp` на `*.googlevideo.com` не приговаривает ни имя, ни стратегию.
2. **S2.** Оставить INV11.2 как есть или запускать проверку, только когда живой трафик уже показал беду?
