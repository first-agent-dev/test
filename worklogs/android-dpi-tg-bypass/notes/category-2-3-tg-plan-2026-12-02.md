# TG: обновлённые рекомендации — категория 2, затем категория 3

Дата: 2026-12-02. Активный инкремент: I04. Основание: независимый аудит `adversarial-audit-tg-contour-2026-12-02.md`, категория 1 в SLICE-I04-5, обсуждение Wi-Fi/LTE. Это рекомендации и протокол, **не разрешение автоматически менять policy**: Q42/Q43/Q45/Q49 и соответствующие контракты требуют отдельного решения.

## Ревизия после нового ресёрча (тот же день, после `549c98e` / `76ffdf7`)

**Текущий cross-reference:** `adversarial-cross-reference-research-2026-12-02.md`, CR-01–CR-15. Эта ревизия имеет приоритет над первоначальным порядком таблицы ниже; это рекомендации, а не изменение нормативных CT/Deferred без решения.

- Категория 1 остаётся: код интегрирован, проверка ≥5 MB upload/download на обеих сетях и continuity открыта.
- Начало категории 2: (1) host gate debug pinning + LTE ABBA; (2) независимые upstream/spec oracle-векторы для затрагиваемых crypto/framing/cancellation seams и bounded progress/gap telemetry; (3) CF last-known-good stickiness как отдельный кандидат по Q45/F-TG5, не смешивать со shuffle или глобальным health; затем deadlines/backoff, настоящий remote-EOF cancellation, feedback/watchdog и scheme policy по измерениям.
- Для gaps учитывать не только интервалы между полученными чанками, но и terminal silence до закрытия/отмены. Не хранить payload. Idle messaging не равен active stalled transfer.
- CF stickiness не убирает предшествующий DIRECT_WS dial. Ключ preferred-domain должен учитывать network generation/DC/transport; охлаждённый preferred endpoint не блокирует fallback. HEAD-ready не равен доказанному POST progress. Safety caps сохраняются.
- Q50 разделён с H2 replay: **lossless WS splitter** — ограниченный category-2 experiment candidate после oracle и отдельного CT/решения по Deferred; **H2 replay/quick-bit** остаётся категорией 3. `MtprotoPacketFramer.readPacket` удаляет transport header/padding для HTTP body и не является готовым WS splitter. Требуются byte-exact сохранение ciphertext, partial tail, bounded buffering и passthrough, как в upstream.
- FakeTLS guard/hygiene по Q52 ниже срочности: обычный UI выдаёт dd, достижимого ee-сценария пользователь не наблюдал. Полный FakeTLS остаётся отдельным category-3/product решением: он маскирует входящий loopback, не исходящий трафик. nginx/PROXY protocol — optional deployment, не обязательная зависимость алгоритма.
- В category 3 явно числятся F-TG4 CF Worker (деплой/конфиг/провайдерские ограничения), test-DC и autostart/update product decisions; bounded prober, keepalive и domain refresh сохраняют ранее согласованные gates. Обновление списка — **I06 manual**, не background polling.
- P2.5/P2.6 и запрет redirect уже отражены в producers/плане; не реализовывать повторно. Cancellation только PARTIAL: polling callback между попытками не обнаруживает remote FIN и не отменяет текущий dial.

## 1. Что дала сверка с upstream

Это не косметическое выравнивание чисел. Удаление `callTimeout(65s)` устраняет искусственный предел **общей длительности одного H2-запроса**: поток с постоянным прогрессом может идти дольше 65 секунд. `readTimeout(65s)` ограничивает ожидание операции чтения, а не всю загрузку; `writeTimeout(65s)` устраняет незаметно унаследованный 10-секундный предел записи. 65-секундное ожидание H2-слота и `LOCAL_CAPACITY` не дают принять локальную очередь за поломку сети. `CLIENT_GONE` отделяет разрыв со стороны Telegram от ошибки relay.

Практическая ценность: убран известный механизм обрыва медленных многомегабайтных передач и улучшена достоверность диагностики. **Не доказано**, что теперь любая передача ≥5 MB завершается: STEP-I04-5.3 остаётся открытым; нужны download и upload на Wi-Fi и LTE. Сверка не исправляет молчаливую остановку DIRECT_WS, выбор media-host, общий scheme-bit или отсутствие настоящего cancellation. Копировать H2 gate upstream без эксперимента нельзя: на гостевом Wi-Fi именно H2 дал почти весь downstream.

## 2. Категория 2 — текущий приоритет

| Порядок | Работа | Рекомендация / условие | Проверка результата |
|---|---|---|---|
| 1 | Телеметрия отдельных попыток | SLICE-I04-6: `elapsedMs`, `stage`, безопасный `route`, `TgSessionSummary.attempts`; сначала host gate, затем новый APK | JVM, mutation checks и реальные строки `attempts=` на обеих сетях |
| 2 | LTE media-host A/B | Проверить `kws{dc}-1` против `kws{dc}` по протоколу ниже; пока не менять production default | Повторяемая разница для одного DC, одной сети и одного направления передачи |
| 3 | Бюджеты handshake и всей лестницы | Рассматривать direct 7–8 s и CF (3,3,5,5,10) s как отправные upstream значения, **не готовый патч**; одновременно ограничить суммарный DIRECT_WS/media-host и session-connect budget | Медленный живой endpoint успевает; мёртвый не умножает задержку; cancellation и остаток бюджета покрыты fake-clock тестами |
| 4 | Reason-aware backoff/cooldown | Разделить DNS, connect timeout, TLS, ответ HTTP и локальную ёмкость; ошибка одного маршрута не блокирует другой; ограниченная TTL и сброс по network generation | Матрица ошибок/маршрутов; отсутствие охлаждения на CLIENT_GONE/LOCAL_CAPACITY |
| 5 | Mid-stream feedback по `(dcIdx, host)` | Только после A/B и решения Q42/Q45; не охлаждать весь DC за один media-host; успех handshake не стирает плохую историю потока | Корреляционный guard, TTL, повторная проба, изоляция host/DC, отсутствие глобальной деградации |
| 6 | Watchdog отсутствия прогресса | Q43: наблюдать активный запрос/передачу, не убивать просто idle messaging socket; учитывать направление и время последнего прогресса | Black-hole на устройстве; idle messaging живёт; активный stall завершается в согласованный срок |
| 7 | Общий H2 preflight budget | Ограничить суммарную стоимость domain × scheme; сохранять шанс живого маршрута, проверять отмену между попытками | Недоступные endpoints не дают 3 × 2 × 8 s задержки; healthy fallback укладывается в остаток |
| 8 | Ограниченный LTE backoff с re-probe | После подтверждённой серии отказов, с верхним пределом и восстановлением; не бессрочный запрет DIRECT_WS | Восстановившийся маршрут снова используется, смена сети не наследует старый запрет |
| 9 | Реальный cancellation во время connect | `socket.isClosed/isInputShutdown` не обнаруживает удалённый FIN без чтения. Нужны владелец чтения init/payload и явный сигнал отмены, без второго конкурирующего reader | Клиент уходит во время зависшего dial: dial отменён, новые rungs не стартуют, ресурсы освобождены |
| 10 | Scheme-state и route health | Разнести хотя бы по route family/domain и network generation; учёт успехов; сохранить независимость DIRECT_WS | H2 fail не портит здоровый CF_WS; успех другого маршрута не обнуляет cooldown |
| 11 | Остальные подтверждённые дефекты | Reject неподдерживаемого `fakeTlsDomain` вместо выдачи неработающего `ee` (отдельная ревизия Q44/тестов); исправить семантику cooling CF согласно решению по причинам | Негативные config/link тесты, typed ошибки и матрица причин |

### Уточнения к прежним выводам

- Wi-Fi пауза 5.1–5.2 s совместима с **двумя локальными ожиданиями по 2.5 s**. Это не доказательство, что DIRECT_WS мёртв или TLS занимает пять секунд.
- Поднять каждому media-host timeout до 7–8 s без общего бюджета означает получить около 14–16 s ожидания вместо пяти. Поэтому «выравнивание с upstream» здесь нельзя делать заменой одной константы.
- В SLICE-I04-6 WebSocket stage выводится консервативно из исключения/HTTP status. OkHttp 4.12.0 отключает EventListener внутри `newWebSocket`: голый timeout будет `UNKNOWN`, а не выдуманный `TCP`/`TLS`. Для H2 preflight доступны реальные EventListener события. `elapsedMs` — общая длительность dial, **не отдельные длительности DNS/TCP/TLS**.
- H2 preflight, принятый из endpoint cache, не делает сетевой dial; ~0 ms READY запись отражает создание канала, не измерение скорости сети. HEAD preflight также не доказывает успех последующих POST.
- Фильтр только по `UPSTREAM_ERROR` пропускает LTE-сигнатуру 11–17 s с CLIENT_EOF/CLIENT_GONE. Но такой close сам по себе не доказывает сетевой сбой: нужны повторяемость, отсутствие прогресса и связь с host. Автоматически штрафовать любой клиентский EOF нельзя.
- Backoff без фонового prober экономит повторные неудачные попытки, но не создаёт готового соединения: первый foreground connect после паузы всё ещё платит dial cost. Фоновый prober/warm pool явно отложен в roadmap, не входит в I04.

## 3. LTE эксперимент: `kws{dc}-1` против `kws{dc}`

### Гипотеза и ограничение

H1: при сопоставимых условиях LTE media-stream на `KWS_MEDIA_1` чаще останавливается примерно через 11–17 s, чем на `KWS_MEDIA`. Альтернатива: причина общая для сети/DC/Telegram, а не host. Перестановка host — дешёвый диагностический эксперимент, но успешный dial ещё не доказывает живую передачу.

**После интеграции `549c98e` pinning реализован:** `DEFAULT`, `PIN_A_MEDIA_1`, `PIN_B_MEDIA_BASE`; release service принудительно использует DEFAULT. Debug service читает app-private `debug_tg_media_host_mode.txt` при старте TG. ABBA пока **NOT RUN**. Для этой версии сначала пройти host gate и проверить выбранный режим в listener log; значения файла: `PIN_A`, `PIN_B`, `DEFAULT` (app-private files directory, доступ через adb run-as в debug). После изменения нужен Stop/Start TG; в release файл игнорируется. Не выдавать последовательные A→B fallback-сессии за рандомизированный A/B: B там выбирается только после отказа A. Для сильного причинного вывода предпочтительны debug-only pin A / pin B без скрытого перехода на другой host; существующие CF/TCP fallback записывать отдельно и исключать из host-сравнения, не из общего отчёта.

### Порядок

1. Пройти host gate SLICE-I04-6 и установить **новый** debug APK. Обновление `adb install -r`, не uninstall: сохранить secret/config. После установки нажать «Подключить Telegram», если Telegram использует устаревший proxy secret.
2. LTE only: Wi-Fi выключен, устройство/место/оператор/режим DPI фиксированы. Зафиксировать Telegram version, Android build/API, commit, APK SHA-256 и чистоту дерева. Не переключать DPI внутри A/B; continuity — отдельная проверка.
3. Baseline A→B: messaging, затем известный файл ≥5 MB download и другой ≥5 MB upload. Исключить cache hit Telegram: проверять фактические relay bytes, не только анимацию UI. Сохранить полную bounded logcat-запись, не только строки ошибок. На остановившейся передаче отметить время вручную; не ждать бесконечно (заранее согласовать предел, например 120 s без прогресса).
4. Для ABBA использовать уже интегрированный debug-only pinning (`549c98e`); проверить режим по listener log и перезапустить TG relay после каждого изменения файла. Не менять одновременно budgets, ping, cooldown, H2 gate или default routing.
5. Выполнить блоки **A–B–B–A**, повторить минимум три раза: по шесть возможностей на host для каждого направления. Использовать один media DC в сравниваемых парах; если Telegram выбрал другой DC, пометить пару несопоставимой. Перед блоками закрыть старые Telegram соединения и перезапустить TG relay, одинаково для A/B: иначе живой socket и cooldown загрязняют результат. Не удалять данные Telegram.
6. Для каждого блока: завершённость, фактические bytes, setup/duration, время первого/последнего видимого прогресса, число stalls/retries, winner route и все attempts. CF/H2/TCP winner — fallback outcome, а не успех исследуемого host.
7. Повторить короткий контроль на Wi-Fi. Если проблема только LTE и только A, обоснована ограниченная per-host policy с TTL/re-probe, но ещё не глобальный запрет host. Если оба одинаково плохи — не внедрять per-host demotion по этой гипотезе; проверять stall/watchdog и CF путь.

### Обязательный комплект логов

- `run-manifest.json`: branch/commit/tree cleanliness, APK hash, serial/model/OS/API; версия Telegram, сеть (без SSID/персональных данных), состояние DPI и номер A/B блока в `summary.md`.
- `logcat-tgrelay.txt`: полные session lines с `dc`, `via`, `close`, `up`, `down`, `setupMs`, `dur`, `error`, **`attempts`**. Победитель DIRECT_WS — последняя успешная соответствующая запись: `kws_media_1` либо `kws_media`.
- `TG stats summary` после Stop TG, чтобы получить накопленные counters; до остановки дождаться записи исхода/отметить незавершённые sessions.
- Сводка по каждой попытке передачи: направление/размер, DC, host, завершена или нет, время остановки/ручной отмены и retry. CLIENT_GONE после ручной отмены помечать явно.
- `AndroidRuntime`/service lifecycle и network generation события; причины разрыва по всем категориям, не только UPSTREAM_ERROR.
- Хранение: `acceptance/run-logs/<timestamp>-<sha>/`; перед публикацией проверить INV3, отсутствие proxy URI/secret, IP/доменных утечек и личных данных. Результат устройства записать также в `ledger.md` и `e2e/parallel-contours.md`. Последние 500 строк могут не покрыть длинный A/B: сохранять отдельный bounded dump после каждого блока.

## 4. Категория 3 — ниже текущего критического пути

1. **Background prober / warm pool.** I05+, отдельный владелец generation/cancellation, ограниченная конкуренция, backoff/jitter, TTL; измерить radio/battery/data cost. Это вторая половина идеи backoff, а не обещание, что foreground ждать больше не будет.
2. **CF-only keepalive.** Сначала доказать idle-related cut; отдельный клиент для CF. Не включать ping глобально: отсутствие pong создаёт новый способ разрыва, особенно в фоне. Измерить battery и поведение Doze.
3. **Replay/recovery engine.** Только после контрактов идемпотентности, границ подтверждённых данных и ограничений памяти; reconnect не равен безопасному replay произвольного MTProto потока. До этого честно завершать сессию, предоставляя retry Telegram.
4. **H2 gate по TLS preference upstream.** Не копировать вслепую: наш plain-H2 уже показал полезный трафик. Сравнить pinned routes на Wi-Fi/LTE и сети с блокировкой 443, затем решить Q49.
5. **Удалённое обновление списка доменов.** Версионирование, проверка формата/доверия, last-known-good и bounded refresh. Не подменяет исправление timeout/policy.
6. **Расширение fake-TLS.** Полная реализация серверной стороны — отдельная feature/security review; сейчас предпочтительнее честно отклонять неподдерживаемую конфигурацию.
7. **Протокольные/очередные оптимизации.** Quick bit, минимальная длина, reply queue overflow policy, маскирование доменов и Check domains UI — отдельные CT/RED tests и решения из roadmap, не добавлять попутно к измерениям.

## 5. Статус и ближайший gate

Для telemetry до pinning опубликованы host PASS bundles `20261202T183237Z-648c2f56f184`, `20261202T183307Z-e08e7620f6ae`, `20261202T184322Z-a879923335e6`, `20261202T184339Z-a503a50b0d1c` (manifest result PASS / exit 0). Они **предшествуют `549c98e` pinning**, поэтому его сборку/тесты не доказывают. В текущей среде JVM и mutation checks не запускались. Новый debug APK: **да, нужен**. Старый APK не может вывести новые поля. Ни категория 2 целиком, ни I04 не завершены.

PowerShell из корня репозитория (не продолжать после FAIL):

```powershell
& {
    .\gradlew.bat :app:testDebugUnitTest --tests 'dev.firstagent.androidbypass.acceptance.TgAttemptTelemetryTest.*'
    if ($LASTEXITCODE -ne 0) { throw 'Telemetry tests failed' }
    .\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
    if ($LASTEXITCODE -ne 0) { throw 'Full host gate failed' }
}
```

После GREEN и mutation checks из STEP-I04-6.2:

```powershell
.\.github\scripts\run_usb_dogfood.ps1 -ExpectBranch arena/19a8d30c-test -Launch
```

Скрипт устанавливает APK и делает начальный dump; это **не** завершённая проверка Telegram. Выполнить baseline, затем сохранить новые логи после действий. Pinning теперь входит в исходники (`549c98e`); требуется APK именно с этим коммитом или потомком, host gate и проверка режима на устройстве. Следующее решение принимаем по baseline, а не по предположению, что telemetry уже решила network defect.
