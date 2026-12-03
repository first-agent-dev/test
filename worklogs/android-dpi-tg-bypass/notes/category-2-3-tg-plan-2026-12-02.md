# TG: обновлённые рекомендации — категория 2, затем категория 3

Дата: 2026-12-02. Активный инкремент: I04. Основание: независимый аудит `adversarial-audit-tg-contour-2026-12-02.md`, категория 1 в SLICE-I04-5, обсуждение Wi-Fi/LTE. Это рекомендации и протокол, **не разрешение автоматически менять policy**: Q42/Q43/Q45/Q49 и соответствующие контракты требуют отдельного решения.

## Критерий приоритета — после повторной проверки ROI

**Категория 2:** высокая уверенность в конкретном дефекте корректности/ресурсов либо необходимая проверка уже сделанного; польза формулируется проверяемо. **Категория 3:** эффективность против carrier stall пока не доказана, ROI средний/стоимость велика или требуется product/security decision. «Есть в upstream» не доказывает высокий ROI на Android. Для категории 2 также нельзя обещать измеренный рост скорости до device-run.

Пересмотрены и мои прежние рекомендации: CF stickiness, WS splitting, автоматическая per-host demotion, watchdog и per-domain scheme-learning **перенесены в 3**, пока нет discriminating device evidence. Диагностические инструменты категории 2 — не лечение сети. Категория 1 остаётся без отката; ≥5 MB upload/download и continuity ещё требуют устройства. Применение рекомендаций всё равно требует CT/TEST-ID/DoD, ревизии затронутых Q/Deferred и mutation proof; этот документ не разрешает обходить нормативные gates.

## 1. Что дала сверка с upstream

Это не косметическое выравнивание чисел. Удаление `callTimeout(65s)` устраняет искусственный предел **общей длительности одного H2-запроса**: поток с постоянным прогрессом может идти дольше 65 секунд. `readTimeout(65s)` ограничивает ожидание операции чтения, а не всю загрузку; `writeTimeout(65s)` устраняет незаметно унаследованный 10-секундный предел записи. 65-секундное ожидание H2-слота и `LOCAL_CAPACITY` не дают принять локальную очередь за поломку сети. `CLIENT_GONE` отделяет разрыв со стороны Telegram от ошибки relay.

Практическая ценность: убран известный механизм обрыва медленных многомегабайтных передач и улучшена достоверность диагностики. **Не доказано**, что теперь любая передача ≥5 MB завершается: STEP-I04-5.3 остаётся открытым; нужны download и upload на Wi-Fi и LTE. Сверка не исправляет молчаливую остановку DIRECT_WS, выбор media-host, общий scheme-bit или отсутствие настоящего cancellation. Копировать H2 gate upstream без эксперимента нельзя: на гостевом Wi-Fi именно H2 дал почти весь downstream.

## 2. Категория 2 — текущий приоритет

| ID / порядок | Работа | Уверенность / ожидаемая отдача | Механизм и binary gate |
|---|---|---|---|
| C2-1 | Завершить проверку telemetry/pinning, затем LTE ABBA | Высокая ценность проверки; прирост throughput не заявляется | Host gate именно tip с `549c98e`, mutation checks, проверить режим в listener log; same DC/направление/сеть, CF/H2/TCP учитывать отдельно. ABBA NOT RUN |
| C2-2 | **Remote EOF → отмена активного setup**, P0.3/A-9/CT-I04-4.4(a) | Высокая уверенность в пробеле: локальные socket flags не наблюдают удалённый FIN; предотвращает ненужные dials после ухода клиента | Single reader/byte-preserving pre-read и отменяемый dial. Loopback remote client закрывается во время pending dial: ресурсы освобождены за согласованный срок, следующий rung не стартовал; живой сосед не затронут |
| C2-3 | **Interrupt-safe WS setup и typed cancellation**, уточнение C2-2 | Новый подтверждённый source-level gap; высокая отдача в cleanup/correctness, не обещание ускорения LTE | `connectSingle` создаёт WS до `openLatch.await`; при InterruptedException локального `ws.cancel()` нет, chain ловит Exception как обычный отказ и может продолжить fallback/health penalty. Отмена обязана закрыть незавершённый WS, сохранить interrupt semantics и не штрафовать сеть. JVM pending-WS interrupt + no-next-rung/resource assertions; upstream cleanup не считать доказательством нашего |
| C2-4 | Общий **setup deadline + счёт реальных sub-dials**, включая H2 preflight | Высокая уверенность: cap connector calls не ограничивает каждый host/scheme; latency bound полезен независимо от причины блокировки | Monotonic deadline, остаток передавать каждому dial; включить DNS/dispatcher wait/host/scheme/preflight. По истечении отменять текущий I/O. Сохранить plain fallback и его шанс в бюджете. Fake-clock + loopback: суммарная стоимость ограничена, healthy fallback успевает. Число/распределение ms согласовать по логам; 2.5→8 s автоматически не делать |
| C2-5 | Bounded **progress/gap telemetry**, Q43/Q45 | Высокая диагностическая ценность, не доказанный самостоятельный speed-up | Метаданные first-input/reply, last-RX/TX, max gap и **terminal silence**, send/write wait, close/route/network generation. Для H2 учитывать per-request progress: общий socket traffic может скрыть один зависший stream. Не хранить payload/домены. Fake-clock tests и censor/mutation checks; ограничить частоту логов |
| C2-6 | **Независимый oracle для затрагиваемого seam**, F-TG15 | Высокая ценность защиты от самосогласованных ошибок encode/decode; не переписывать весь upstream suite | Fixed vectors из pinned upstream/spec с provenance: init/CTR continuity; при работе с WS splitter — ciphertext byte conservation, partial headers, tail/passthrough. Negative tests для production caller, не только fake flag. FakeTLS HMAC vectors нужны лишь при выборе FakeTLS feature |

**Почему C2-3 — реальный дополнительный пункт:** проверены `TgWsTransport.connectSingle` (`newWebSocket` → `openLatch.await`, cleanup только в последующих timeout/error ветках), `TgTransportChain.tryAttempt` (`catch(Exception)` → failure/null), `TgRelayService.onDestroy` (`sessionExecutor.shutdownNow`). Service-wide cancelAll может убрать часть ресурсов при полном stop, но не исправляет локальную гарантию producer и интерпретацию interrupt. Полевой leak/инцидент **не измерен**; source gap и нужный failure-path test установлены, автоматического объявления любого IOException отменой быть не должно.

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

## 4. Категория 3 — условные улучшения и эксперименты

Здесь перечислены **кандидаты**, не доказанные средства от наших обрывов. Для повышения в категорию 2 нужны указанные evidence gates, а не только upstream parity. Верх таблицы — более дешёвые/релевантные кандидаты; это не разрешение реализовывать их до закрытия Q/Deferred.

| ID / исходная связь | Идея / оценка ROI сейчас | Что должно подтвердиться / safeguards |
|---|---|---|
| C3-1 / F-TG5, Q45 | **CF last-known-good stickiness**, ROI потенциально высокий, эффект пока не измерен | В пределах CF реально повторяются медленные неудачные домены, а победитель повторно жив; сравнить CF dial cost до/после. Не устраняет предшествующий DIRECT_WS timeout. Ключ generation/DC/transport, HEAD readiness отдельно от useful POST; cooled winner не блокирует fallback, caps/fairness остаются. Shuffle — отдельный, не обязательный компонент |
| C3-2 / Q50 | **Lossless WS splitter**, эффективность против EOF неизвестна | Oracle + byte-exact loopback, затем same-host A/B при остаточных stalls. H2 body framer не drop-in: сохранять transport header/padding/ciphertext/CTR, bounded partial buffering, EOF tail, passthrough. Не менять одновременно host/timeouts и не объединять с replay |
| C3-3 / Q42/Q45 | Per-host demotion и mid-stream feedback, ROI зависит от ABBA | Повторяемая разница A/B для одного DC/направления; distinguish ручную отмену и remote cut. Не штрафовать весь DC за один media host, CLIENT_GONE/LOCAL_CAPACITY не равны плохой сети. TTL/re-probe/network isolation обязательны |
| C3-4 / Q43 | Active-stall watchdog / CF-only keepalive, эффективность/батарея неизвестны | Progress metrics + controlled black-hole. Last outgoing byte не означает незавершённый запрос: MTProto payload зашифрован, idle messaging легитимен. Согласовать activity model; ping проверяет WS-peer, не доставку MTProto/здоровье origin. Не global ping и не session max-age=120 s |
| C3-5 / Q49/A-8/P2.2 | Reason-aware health, scheme learning и backoff policy, ROI пока условный | Typed transport causes, HTTP status и локальная cancellation/capacity отдельно; сравнить ложные cooling/flip на устройстве. Не копировать per-domain scheme в обход CT-I04-4.3(c): он сознательно shared для стоимости plain fallback; отдельное решение. DNS fail не повод plain downgrade. Не считать отсутствие HTTP response доказательством TLS failure |
| C3-6 / Q45 | Увеличение handshake budget, LTE re-probe/backoff | После C2-4 и измерений найти медленный, но живой endpoint; 7–8 s direct/(3,3,5,5,10) CF — reference, не patch. В upstream CF ladder индексируется timeout count, не всеми ошибками; five connector calls у нас могут быть >5 dials |
| C3-7 / F-TG6, roadmap | **Bounded background prober / warm pool**, I05+, средний–высокий потенциальный ROI | Доказанный foreground connect tail после budget/backoff; согласованные battery/radio/data/socket bounds, generation/cancellation. Это preconnect одной будущей сессии, не reuse использованного MTProto socket и не ротация активного потока. 24/7 pool остаётся отклонён |
| C3-8 / P2.8–10, Q39 | **H2 replay/quick-bit/framer parity**, высокая потенциальная польза, большая стоимость/риски | Остаточные H2 stalls после категории 1, per-request proof и контракты replay safety/ordering/памяти. Reconnect не равен безопасному replay. Отдельный от Q50 механизм; пока Telegram делает retry сам |
| C3-9 / F-TG4 | CF Worker rung, средний ROI/product scope | Пользовательский deploy/config, provider limits/429, INV2, отдельный end-to-end run. Не обходит блокировку самого CF и не является бесплатной локальной оптимизацией |
| C3-10 / F-TG8, Q52 | FakeTLS feature / guard, низкий текущий ROI | UI использует dd; входящий loopback не виден оператору и FakeTLS не меняет outgoing SNI/IP. nginx/PROXY optional. Guard/удаление dead field — только с решением config semantics, не тихо подменять ee→dd. Полная feature требует security review |
| C3-11 / Q49, F-TG5 | H2 gate upstream и manual CF-domain refresh, условный ROI | Не ломать полезный plain HTTP. Gate — pinned-route comparison; refresh — I06 manual, typed validation/last-known-good, не background polling |
| C3-12 / resource hardening | **Byte budgets на WS receive/очередь/совокупные сессии**, новый кандидат, средний ROI без pressure evidence | Frame-count queue не bound байтов сообщения; подтвердить pinned OkHttp allocation limits и device heap/pressure. Проверка onMessage может быть поздно, ограничение нужно до большого allocation. Не внедрять custom WS stack только ради неподтверждённого OOM |
| C3-13 / CT-I04-4.4(c), concurrency | **Дедупликация параллельных неудачных TCP probes и monotonic cooldown**, новый кандидат | В chain check-then-dial-then-backoff не атомарен; parallel callers могут стартовать вместе, `currentTimeMillis` зависит от коррекции часов. Нужны concurrency/fake-clock tests и данные о burst. Не разделять один живой MTProto connection между клиентами; local in-flight wait не штрафует сеть. Эффект на текущие медиа не доказан |
| C3-14 / F-TG13/14, P2.4 | Test-DC, autostart/update, backpressure/queue policy, socket buffers | Product requirements или pressure/perf evidence; существующие Deferred/Non-goals остаются. Не включать desktop completeness в carrier-fix. P2.5/P2.6 и production redirects уже сделаны, не повторять |

SNI-fronting (`check_hostname=False`) остаётся **REJECTED V1**, а не неявным кандидатом категории 3. Новых данных для пересмотра security tradeoff нет.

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
