# Adversarial cross-reference: новый ресёрч против категорий 1/2/3

Дата: 2026-12-02. Анализ, не implementation slice. Production-код в этом проходе не менялся.

## 0. Интеграция и метод

В session branch `arena/19a8d30c-test` включены:

- merge `463071a`: ветка `arena/7f2363ac-test` до `549c98e`, включая `648c2f5` (Socket.getPort shadowing в loopback helper), опубликованные host bundles и debug-only `TgDirectMediaHostMode`;
- merge `a206b24`: четыре research-коммита из `arena/30be8868-test` до `76ffdf7` (`aaab6c0`, `e5ae3e5`, `157f8cf`, `76ffdf7`).

Полностью прочитаны `research-telegram-transport-and-blocking-2026-12-02.md` (1015 строк) и `root-cause-upstream-parity-gap-2026-12-02.md` (228 строк), cross-index README; сопоставлены F-TG1–15 (§2.1–2.3 research-three-projects), §0/§2/§5 и последовательность старого adversary-review, Q42–Q52, Deferred Items, I04 и текущий category-2-3 план. Проверены релевантные producers и tests. Заново скачан тег Flowseal/tg-ws-proxy v1.12.0 из codeload; сравнение с `proxy/pool.py`, `event_loop.py`, `bridge.py`, `config.py`, `balancer.py`, `cf_websocket.py`, `tg_ws_proxy.py`, `utils.py`, `raw_websocket.py`, `tests/test_bridge.py`.

Во время восстановления среды локальный HEAD был на base, сохранённые файлы — от нашей опубликованной ветки. После сравнения tracked изменений с origin выполнен `reset --mixed origin/arena/19a8d30c-test`, затем восстановлены отсутствовавшие tracked build-артефакты **только** внутри опубликованных run-logs. Их удаления не включались в merge. Рабочая ветка не переключалась.

Граница доказательств: исходник доказывает наличие механизма, не эффективность против конкретного оператора. Новых device измерений нет. ABBA **NOT RUN**, как сообщил пользователь. Здесь JVM/Android не запускались.

## 1. Главный вывод

Категорию 1 не откатывать. Категории 2/3 нужно уточнить, но не расширять I04 до полного desktop upstream:

1. В категорию 2 поднять **progress/gap telemetry** и **независимые oracle-векторы для затрагиваемых механизмов**.
2. CF last-known-good stickiness и WS splitting оставить **в категории 3** до discriminating device evidence; ранняя рекомендация отнести их к 2 была слишком уверенной.
3. Сохранить реальный cancellation как незакрытый дефект; новое утверждение «всё уже эквивалентно client_setup» неверно.
4. Разделить **WS lossless splitting (Q50)** и **H2 replay/quick-bit/body framing**: это разные преобразования, риски и тесты. Не подключать существующий H2 framer к WS напрямую.
5. FakeTLS для localhost — низкий приоритет отдельного продукта, а не лекарство от блокировки исходящего WS. CF Worker — новая deploy/config surface, не бесплатная локальная оптимизация.
6. Вместо процента «половина upstream» вести состояния отдельных механизмов: DONE / PARTIAL / DEFERRED / REJECTED / OPEN. Число неоднородных строк не измеряет пользовательскую надёжность.

## 2. Что подтвердилось и что не выдержало проверки

| ID | Утверждение новых документов | Вердикт и основание | Следствие |
|---|---|---|---|
| CR-01 | Потеря traceability между F-TG, P, CT, Deferred, Q реальна | **Подтверждено как процессный риск.** CF stickiness есть в F-TG5 и старой рекомендации §6.4.4, но нет реализованного preferred-domain состояния. «Вообще нигде не упоминалась» — сильнее фактов | Ссылаться на исходное решение и проверять producer/test, а не только grep статусов |
| CR-02 | `client_setup` уже полноценно перенесён | **Опровергнуто.** Kotlin caller `TgRelaySession.handle` передаёт `clientSocket.isClosed || isInputShutdown`; это локальные флаги, удалённый FIN сам их не ставит. Chain опрашивает сигнал между dials. `TgDialBudgetTest` сам ставит AtomicBoolean внутри fake connector: реальный remote EOF не проверяет. Upstream `event_loop.py:13–52` получает transport EOF/connection_lost и вызывает `task.cancel()` | Сохраняем category-2 cancellation: отдельно detection и отмена активного dial. Wiring DONE, end-to-end PARTIAL |
| CR-03 | Наш WS следует redirect, пункт потерян | **Устарело.** `TgTransportResources.httpClient` уже задаёт `followRedirects(false)` и `followSslRedirects(false)`; H2 наследует. Это production path. У произвольно инъецированного клиента могут быть другие настройки | Не добавлять повторный fix. При необходимости отдельный WS 302 regression test: существующий H2 301 тест не доказывает WS caller |
| CR-04 | P2.5 и P2.6 без статуса/контракта | **Опровергнуто.** STEP-I04-4.1 прямо называет P2.5 и clear-then-offer; STEP-I04-4.2 — P2.6. `TgH2ValidationTest.preflight405IsAcceptedWhilePost405FailsAndHttp11PlainReplyIsAcceptedAndCounted` закрепляет разные семантики HEAD и POST. В обоих transports close очищает очередь перед EOF | Исправить индекс, не создавать новые Q. Это не доказательство отсутствия всех возможных queue races: для нового race нужен отдельный trace/test |
| CR-05 | H2 framer уже является нужным WS splitter | **Опасное упрощение.** `MtprotoPacketFramer.readPacket` расшифровывает, удаляет length header и padded padding, возвращает body для POST. Upstream `MsgSplitter.split` хранит plain+cipher параллельно и возвращает исходные cipher-отрезки **вместе с** transport header/padding. `flush()` сохраняет tail, некорректная длина включает passthrough | Отдельный lossless incremental seam для Q50; не reuse readPacket/encodeReply как готового решения |
| CR-06 | «Каждый WS frame — ровно пакет» без исключений | **Нужна оговорка.** Upstream `bridge.py:46–140`: partial packet буферизуется; invalid length отключает splitting, EOF flush отдаёт неполный хвост. Один send/message также не всегда равен одному wire frame при library fragmentation | Проверять границы WS messages и byte conservation, не вводить более строгий reject, чем upstream |
| CR-07 | Pool sockets переиспользуются между клиентами; 120 s retire лечит active idle cuts | **Опровергнуто.** `_WsPool.get` удаляет socket через `bucket.popleft`, отдаёт сессии и планирует refill. Возврата в idle после obf2-сессии нет. Ротация смотрит idle buckets. Уже переданный bridge socket не закрывается по этому pool age | Warm pool = preconnect, не reuse MTProto-сессии. 120 s не переносить на активные потоки и не считать лечением CF cut на 94 s |
| CR-08 | Прямой upstream WS чередует TLS/plain; FAILURE_COOLDOWN=60 относится к нему | **Перепутаны классы pool.py.** `_WsPool._connect_one:173–194` чередует normal/fronted TLS, secure по умолчанию True. `modes=(try_secure_first,...)` и FAILURE_COOLDOWN — `_CfWorkerPool`, не `_WsPool` | Не добавлять DIRECT_WS plain downgrade под видом паритета. Вводить его можно только отдельным решением |
| CR-09 | Upstream прямой pool имеет статические IP для всех DC, наш DNS — потеря parity | **Только условно.** `_WsPool.get:34–36` требует `dc_redirects[dc]`; default `ProxyConfig.dc_redirects` содержит **только 2/4**, не весь DC_DEFAULT_IPS. Наш TelegramWsDns также pin 2/4; другие DC имеют дополнительный on-demand маршрут через DNS. Для main DC1/3/5 upstream default pool вообще возвращает None | Зафиксировать topology difference. Статический pin всех DC — не очевидное исправление DNS; адреса стареют, SNI/Host/verifier сохранять |
| CR-10 | OkHttp делает socket opts недоступными; на WS нет TCP_NODELAY | **Не доказано новыми документами.** Отсутствие setter в wrapper не означает отсутствие library default; SocketFactory — доступная extension seam. ConnectionPool также не равен готовому pool открытых WebSocket | Не писать custom networking из-за этого тезиса. Проверить запиненный OkHttp source перед perf fix; оптимизации только по measurement |
| CR-11 | FakeTLS требует nginx/PROXY protocol; это настоящее TLS-шифрование | **Некорректно как обязательное условие/описание.** `_read_client_init` отдельно проверяет optional proxy_protocol, затем при TLS first-byte + masking обрабатывает FakeTLS. nginx — deployment option, не зависимость самого алгоритма. Это TLS-shaped маскировка/HMAC, не обычная TLS-сессия с нормальной certificate/record crypto защитой | Q52 нельзя отклонять только «на Android нет nginx». Реальная причина низкого ROI: listener loopback, оператор не видит этот участок; исходящий SNI/IP не меняется |
| CR-12 | Наблюдения доказывают ТСПУ, не таймер, redirect — перехват | **Не доказано.** Разные сети и отсутствие кластера +25 s опровергают конкретную ping-гипотезу, но не все таймеры. EOF не указывает виновника, 302 не указывает автора, TLS скрывает HTTP Host/path; DNS/SNI/IP и traffic shape могут раскрывать назначение CF | Сохранять гипотезы конкурирующих причин; не выбирать обход по одному close/error |
| CR-13 | CF sticky исправит 88.1 s налога на пробы | **Механизм реален, величина эффекта не доказана.** Балансер upstream предпочитает победителя на DC; наш CF_WS round-robin, H2 имеет отдельный cursor. Но sticky на CF не устраняет предшествующий DIRECT_WS dial/cooldown re-probe. HEAD success не доказывает полезный media POST | Отдельно измерять время каждой ступени и post-open progress; не обещать устранить весь tail |
| CR-14 | В obf2 prekey 16 байт, DC203 тестовый | **Фактические ошибки.** Upstream `utils.py:19` PREKEY_LEN=32; prekey=init[8:40], IV=init[40:56]. Test DC — отдельный namespace dc>=10000; production 203 не синоним test DC | Исправить объяснение, не менять правильно работающий Kotlin вслед за ошибочной схемой |
| CR-15 | 5 MB в логе доказывает WS framing совместимость целого файла | **Недостаточно.** bytes одной session не равны completed transfer; в известном Wi-Fi run большие числа были у H2, а не обязательно WS. Есть факт полезного DIRECT_WS трафика, нет строгого proof отсутствия packet-boundary sensitivity | Q50 остаётся гипотезой, нужен pinned-route опыт и packet-level tests |

Дополнительно: upstream CF `(3,3,5,5,10)` индексируется **числом timeout**, а не каждой ошибкой/доменом (`cf_websocket.py`). Это не общий five-dial cap. Наш cap пяти connector calls — намеренный safety bound, не буквальная копия upstream. 62–86 s из прежнего аудита — оценка нашей текущей лестницы при принятых ограничениях, не измеренный операторский timeout и не обещание жёсткого дедлайна wall clock.

## 3. Изменения категорий — cross-reference

| Тема / исходный ID | Категория до | Рекомендация после чтения | Статус / условие |
|---|---|---|---|
| R1/Q47, A-1/A-2, CT-I04-5.1 | 1 | Оставить: без whole-call cap, 65 s read/write и slot; не возвращать callTimeout как watchdog | CODE + host evidence; device ≥5 MB оба направления ещё открыт |
| R6/Q48 CT-I04-5.2 | 1 | Оставить CLIENT_GONE/LOCAL_CAPACITY; не превращать их автоматически в штраф маршруту | Broad SocketException classifier заслуживает отдельного review, не основание отката |
| CT-I04-6.1/6.2 + debug pin `549c98e` | 2 | Сначала host gate именно pinning tip, затем LTE ABBA | Host PASS до pinning не доказывает pinning; ABBA NOT RUN |
| F-TG15 | Неявно / отсутствовал в category-plan | Поднять в начало 2 как verification work для каждого затрагиваемого механизма | Independent fixed vectors из upstream/spec; не только encode→decode нашего producer. FakeTLS vectors нужны лишь если выбран FakeTLS |
| Q43/Q45 / WsActivity | Неявно при watchdog | Поднять в 2 **до** watchdog/ping | first_input/reply, last_rx/tx, max gap включая terminal silence, time in send/write. Только метаданные; без payload retention |
| F-TG5 / R3 / Q45 | Не было явного пункта | Категория 3: last-known-good CF до измеренной экономии CF setup | key минимум network generation/DC/transport; cooled winner не блокирует fallback; bounded attempts, fairness; HEAD-ready отдельно от полезного POST |
| Q45 connect budgets / A-4 | 2 | Сохранить, но совместно с общим deadline и active cancellation; не увеличивать каждый timeout отдельно | Проверить лестницу fake clock и loopback, пользовательский tail на устройстве |
| CT-I04-4.4(a) / P0.3 / A-9 | 2 | **Не закрывать.** Detection remote EOF + cancel текущего dial | Loopback client FIN while connector pending; гарантировать single reader и byte preservation |
| Q42/Q45 | 2 | Категория 3 до повторяемого ABBA; per-host feedback после evidence; sticky CF не замена этому | Не штрафовать все main/media DC за один host; TTL/re-probe/network isolation |
| Q49 / P2.2 / A-8 | 2 | Категория 3 до typed-cause baseline и решения по policy | Не менять global scheme вслепую; current CT требует отдельной ревизии |
| Q50 / P2.8–10 | Объединены в 3 | **Разделить**: lossless WS splitter — категория 3 до oracle/остаточных WS stalls и controlled A/B; H2 replay остаётся 3 | Q50 и Deferred всё ещё gates. Перенос категории — рекомендация, не разрешение кодить до CT/TEST-ID/DoD |
| P2.5 / P2.6 / redirects | Возможные незакрытые дефекты | DONE по существующим изменениям/контрактам, детали coverage отдельно | Не тратить новый slice на повторную реализацию. WS 302 negative proof можно добавить к oracle work |
| F-TG8 / Q52 | 2 guard + 3 feature | Guard/hygiene ниже срочности; feature оставить в 3/open decision | Normal UI даёт dd. Не объявлять ee достижимым у текущего пользователя; не выбрасывать поле без выбора migration semantics |
| F-TG4 Worker | Не было | Явный 3 candidate / решение по scope | Пользовательский deployment/config, ограничения провайдера, INV2; нужен end-to-end тест, не гарантия обхода CF block |
| F-TG6 bounded prober | 3 | Оставить Deferred I05+ | Battery/data/socket bounds и доказанный connect tail; не смешивать с active session max-age |
| F-TG13 test-DC / F-TG14 autostart-update | Выпали из списка | Явный 3/product backlog, не I04 blocker | Иные пользовательские требования; не часть текущего carrier defect |
| SNI fronting idea 6/Q51 | Rejected | Сохранить отказ V1 | Новые документы не дают device evidence или принятого security tradeoff |
| H2 gate, keepalive, windows, domain refresh | 3 | Оставить условными экспериментами / существующим Deferred | Не ломать device-proven plain HTTP; manual refresh согласно I06, не background polling |

## 4. Рекомендуемый порядок ближайших действий

1. **Не менять production routing до LTE ABBA.** Проверить pinning build (выходные host bundles 18:43 относятся к более раннему tip), установить APK с `549c98e` или потомком; выполнить существующий протокол с режимом в listener log. Только DIRECT_WS winner идёт в host comparison; CF/H2/TCP — fallback outcome.
2. До следующего policy slice зафиксировать CT/TEST-ID и oracle для byte conservation, cancellation и metadata censor. Добавить bounded progress/gap telemetry отдельным slice. Она не должна удерживать payload или вводить watchdog скрыто.
3. По baseline разделить затраты: direct dial, H2 preflight, CF dial, post-open stall. Только после этого выбирать sticky CF, deadline/backoff или per-host demotion. Нельзя выводить из общей суммы setupMs, что самая дешёвая в реализации мера даст самый большой эффект.
4. Если ABBA не разделит hosts, Q50 заслуживает **отдельного** контролируемого опыта: same host/budgets, меняется только splitting. До device опыта — oracle и encrypted byte-exact loopback. Проверки: header/packet пересекает несколько read, несколько пакетов в read, padded/abridged quick bit, incomplete tail, disable passthrough, размерный bound, CTR continuity. Нельзя одновременно включать replay.
5. Для cancellation: клиент подключается, пишет init, upstream dial зависает; **клиентская сторона** закрывает socket, а не server-side setter/AtomicBoolean в fake. Проверить, что текущий dial освобождён за согласованный deadline, fallback не стартует, payload не потерян, отдельный healthy client работает. Реальные EOF и explicit stop — разные triggers.
6. Категория 1: отдельный slow-link upload/download ≥5 MB и DPI stop/start continuity на Wi-Fi/LTE остаются обязательными. Успешный ABBA не закрывает их автоматически.

## 5. Изменения документации и остающиеся gates

Исследовательские документы исправлены in place по запросу пользователя; история в ledger не переписывалась. Текущие приоритеты — таблицы C2/C3 category-plan, а не прежняя рекомендация раннего sticky/splitter. В category-plan таблицы заменены согласованными C2/C3 с оценкой уверенности; добавлен source-confirmed C2-3 interrupt cleanup, см. Q53; обновлён порядок и исправлен статус pinning; в README обновлены ошибочные строки cross-index и добавлена ссылка; к Q50/Q52 добавлены уточнения, которые не закрывают решения за пользователя.

Новые CT/production implementation не вводились. Результатов ABBA/новой сборки здесь нет. `git diff --check` используется как документационный static gate, не как JVM proof. Ни один вопрос policy автоматически не объявляется решённым.
