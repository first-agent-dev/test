# Adversarial review, раунд 4 — TG-контур и непокрытые швы (2026-12-25)

- **Mode:** `/android-adversarial-review`, **review-only**. Продукционный код в этом раунде не менялся;
  документ правки — только этот файл. Решение о фиксах — за владельцем (см. «Открытые вопросы»).
- **Branch/SHA:** `arena/22cb3c11-test`, HEAD = `6fa3d95` («docs(review): adversarial round 3 …»),
  рабочее дерево чистое. Клон shallow (`git rev-list --count HEAD` = 1), поэтому раунд идёт **по состоянию
  дерева на `6fa3d95`**, а не по diff; «изменённый коммит» для находок указать нельзя, кроме базового
  `344826dc`.
- **Область раунда (новое, не пересекается с раундами 1–3):** `TgRelayService`, `TgRelaySession`,
  `TgController`/`TgUiState`, `TgRelayConfig`/`TgRelayConfigCodec`, `TgLogCensor`, `TgUpstreamTransport`,
  `TgH2MediaTransport` (вызовы), `TgWsPool`, `SaveVote`, `FeedbackHistoryLog`, `LatestOnly`,
  `ByedpiEngineClient`/`ByedpiEngineService` (стоп/статус/диспетчерский тикет), `ByedpiValidatorClient`/
  `ByedpiValidatorService`, `HevVpnConfig`/`HevTunnelSupervisor`, `VpnStartGate`, `VpnLifecycleTransition`,
  `EngineStopTransition`, `EngineStatusProjection`, `EngineResults`, `EngineDefaults`, `DispatchTicket`,
  `LifecycleOutcomeStore`, `ContourShadeSync`/`ShadeRenderGate`/`ShadeSettle`/`ShadeActionRouter`,
  `VpnModeService` (установка туннеля, onRevoke, голос из шторки, рендер шторки, companion),
  `AndroidManifest.xml`, `app/src/main/cpp/tcp_sockets.c`,
  тесты `TgControllerTest`, `TgRelayServiceInstrumentationTest`, `Socks5ProxyServerConnectionCapTest`,
  `HevVpnConfigTest`.
- **Contracts:** INV1/INV3/INV6/INV7 (независимость TG-контура, никаких доменов и секретов в выводе,
  FGS-жизнь при смахивании из Recents), CT-I04-1.3/6.1/4.5b, CT-I05-3.2/3.5/2.2, CT-I06-6.3,
  INV13 (история голосов), прецедент SLICE-I07-12 (журнал лаборатории убран с main-потока).
- **Логика подтверждения:** каждая находка прошла два фильтра — (1) senior Android SWE: реальный
  вызывающий путь, контракт платформы, процессы/потоки/жизненный цикл; (2) product owner: что увидит
  владелец, согласуется ли это с принятыми решениями, и не выдаётся ли догадка за факт (INV10).
- **Слои доказательств:** локальный JVM-гейт (мой прогон, таблица ниже), трассировка исходников,
  контракты Android-платформы (FGS, single-thread executor, `isActive`-реконсиляция).
  **Устройство/эмулятор/линт/APK/CI: NOT RUN** — в песочнице нет Android SDK. Доля срабатывания
  гонки F8 на железе не измерена и здесь не оценивается.

## Вердикт раунда

Найдено **два подтверждённых дефекта продакшена** в TG-контуре (F8, F9), **одна слабость
доказательной базы** (F10 — существующий инструментальный тест не может упасть по существу F8) и
**один дефект того же класса, который уже признан и вылечен в другом месте** (F11 — запись на main-потоке).
Оба дефекта прода включаются **одним и тем же действием владельца** — «Сохранить» в настройках TG при
работающем прокси (`MainActivity.kt:468-473`), — и оба не сопровождаются ни одним сообщением об ошибке.
P0/P1 нет: краха, потери данных и тихой утечки нет; цена F8 — «Telegram перестал работать без причины»,
цена F9 — «панель навсегда показывает „Останавливается…“». Удаление мёртвого `Socks5ProxyServer`
вынесено как H14 (нужно решение владельца: это удаление прод-кода).

---

## Findings

### F8 — [P2 · Confirmed (исходники) · Open] Быстрое «Стоп→Старт» TG-релея поднимает порт и сразу его закрывает, отчитавшись «активен»

- **Где:** `TgRelayService.kt:45` (`startingOrRunning`), `:96-103` (CAS в `startRelay`), `:104-110`
  (сброс `stopRequested` + постановка задачи), `:216` (условие цикла), `:261` (`finally` задачи цикла; снятие флага — `:287`),
  `:308-338` (`closeSocketsAndResourcesAsync`), `:341-350` (`stopRelay`), `:358-365` (`onDestroy`); вызывающий путь —
  `MainActivity.kt:468-473` (`saveTgSettings`, ветка «релей активен»). Проверено на `6fa3d95`.
- **Что происходит на самом деле.** Жизнь слушателя держится на одном флаге:
  ```kotlin
  while (!stopRequested && startingOrRunning.get() && !socket.isClosed) { ... }   // :216
  ```
  Флаг **поднимает только вызывающая сторона** (`startRelay`, main-поток, `:97`), а **снимает хвост
  `finally` задачи цикла** (`:287`) — без проверки поколения. Задача цикла исполняется на
  `acceptExecutor` (single-thread, `:39`), поэтому порядок при «Стоп→Старт» такой:
  1. main: `stopRelay` → `stopRequested = true`, `startingOrRunning.set(false)`,
     `closeSocketsAndResourcesAsync()` (сокет закрыт синхронно, `:308-317`).
  2. main: **в том же блоке** `MainActivity.kt:469-472` вызывает `startRelay` → CAS(`false→true`)
     успешен, `stopRequested = false`, задача цикла поставлена в очередь.
  3. старая задача: `accept()` бросает `SocketException` → `finally` → **`startingOrRunning.set(false)`**.
  4. новая задача (гарантированно после шага 3, тот же однопоточный executor) → поколение совпадает,
     `stopRequested == false` → bind успешен → `Log.i("TG local listener bound …")` → `isActive = true` →
     `sendResult(RESULT_READY, …)` → **первая же проверка `while` даёт `false`** →
     `finally` → `socket.close()`, `isActive = false`.
  Порт открывается и закрывается в пределах одного прохода; вызывающий к этому моменту уже получил
  `RESULT_READY`, уведомление уже переписано в «TG-прокси активен: 127.0.0.1:1443» (`:210-213`).
  Ни в одном слое нет ни ошибки, ни таймаута, ни реконсиляции по порту.
- **Почему это не спекуляция, а гонка с известным исходом.** Если шаг 2 не успевает до шага 3 —
  всё хорошо. Но если main-поток выигрывает (а он свободен: он только что обработал STOP, и оба интента
  лежат в одной очереди), то исход **обязателен**: `startingOrRunning` остаётся `false`, потому что
  после `finally` старой задачи его больше **никто не поднимает** — в самой задаче `set(true)` нет
  (проверено: все вхождения флага — `45, 97, 112, 128, 142, 216, 287, 345, 362`). Комментарий авторов у
  `closeSocketsAndResourcesAsync` («Snapshot active clients … so an old teardown can never close sockets
  belonging to a subsequent `startRelay()` run», `:318-320`) показывает, что этот класс гонки уже
  осознан, — но защита сделана только для сокетов, не для флага цикла.
- **Предусловия:** TG-релей активен и владелец нажимает «Сохранить» в настройках TG (любое изменение:
  порт, секрет, fake-TLS, CF-домены), либо «Стоп» и «Старт» подряд. Ничего экзотического.
- **Продуктовое последствие.** Telegram перестаёт подключаться (MTProto-прокси не отвечает на
  127.0.0.1:1443), при этом: уведомление утверждает «активен», сервис остаётся foreground (не
  `stopSelf`), а панель одновременно залипает в «Останавливается…» из-за F9. Единственный способ
  вернуть работу — снова «Стоп»/«Старт» (и не менять настройки). Причину владелец не узнает ниоткуда:
  `TgController.syncWithServiceActive` знает только `isActive`, не порт, и после resume покажет
  «остановлен» без объяснения.
- **Уверенность:** высокая в механике (детерминированный исход при выигрыше main-потока), не измерена
  в частоте (нужен device-прогон, см. F10).
- **Priority P2 + rationale:** каждый «Сохранить» в настройках TG при активном релее; последствие —
  неработающий Telegram без сообщения об ошибке; обход DPI при этом не рушится (`VpnModeService`
  не затронут) и есть путь восстановления руками. Не P1: нет краха, потери данных и необратимости.
- **Правка (предложение, не выполнялась):** поднимать флаг **внутри** задачи цикла первым действием
  (`startingOrRunning.set(true)` сразу после входа в `execute {}`) — этого достаточно, потому что старая
  задача всегда завершается раньше новой; дополнительно проверять `activeGeneration == generation` в
  `finally` перед снятием общих полей (`isActive`, `transportResources`, `networkCallback`) и
  предпочесть вынос в чистый шов `TgListenerRun(generation)` (см. вопрос 2).
- **Регрессионный тест:** `CT-I04-7.1` *(ID предлагается, в реестре не существует)* —
  уровень «чистый JVM»: `TgListenerRun` с реальным loopback-`ServerSocket` и двумя поколениями;
  плюс инструментальный (см. F10) — после READY#2 обязательны `TgRelayService.isActive == true`
  и успешный `Socket().connect(127.0.0.1:port)`.

### F9 — [P3 · Confirmed · Open] После «Сохранить» панель TG навсегда остаётся в «Останавливается…», хотя релей работает

- **Где:** `TgController.kt:42-47` (`beginStart` при `STOPPING` не меняет фазу, только выдаёт
  поколение), `:66-78` (`onServiceState`: фильтр `STOPPING` глушит `STARTING`/`RUNNING` **после** проверки
  поколения), `:58-64` (`syncWithServiceActive` не лечит `STOPPING`); вызывающий —
  `MainActivity.kt:468-473` (`beginStop()` и `beginStart(updated.port)` в одном блоке), приёмник —
  `MainActivity.kt:367-383` (`tgCallback` → `onServiceState(..., callbackGeneration = gen)`).
- **Что происходит на самом деле (детерминированно, без гонок):**
  1. `beginStop()` → `phase = STOPPING`, `generation = N`.
  2. `beginStart(updated.port)` → `generation = N+1`, `phase` **остаётся `STOPPING`** (`:44`).
  3. сервис штатно стартует и посылает `RESULT_READY(gen = N+1)`;
     `onServiceState(RUNNING, port, callbackGeneration = N+1)` — поколение совпадает, но фильтр
     `state.phase == STOPPING && phase in {STARTING, RUNNING}` → `return false` (`:73-77`).
  4. `RESULT_STOPPED(gen = N)` от команды «Стоп» отброшен раньше, по поколению (`:72`).
  Итог: сервис слушает, а `TgUiState.phase` навсегда `STOPPING`. Реконсиляция при resume не помогает:
  `syncWithServiceActive(true)` требует `phase != RUNNING && phase != STOPPING` (`:59`), а
  `syncWithServiceActive(false)` срабатывает только для `RUNNING` (`:61`). Выход — только успешный
  «Стоп» (тогда `RESULT_STOPPED` проходит фильтр) или `FAILED`.
- **Продуктовое последствие.** Владелец сохраняет настройки TG и видит «Останавливается…» +
  «Настройки TG сохранены (N доменов)» (`MainActivity.kt:467`) — навсегда, через все resume.
  Переключатель/кнопки в состоянии «переход», статус не сообщает, работает ли прокси. Если при этом
  сработал F8 — прокси мёртв, и интерфейс тоже не даёт это понять; если F8 не сработал — прокси
  работает, а интерфейс врёт. Оба исхода одинаково плохи для решения «включить/выключить обход».
- **Почему фильтр вообще есть и почему он здесь неверен.** Он защищает от **устаревшего** READY после
  «Стоп» — это закреплено тестом `TgControllerTest.kt:41-51`
  (`startingOrRunningNeverOverwritesActiveStopping`). Но проверка поколения (`:72`) уже отсекает
  устаревшие ответы; фазовый фильтр дополнительно глушит **свежий** ответ и превращает «переход» в
  терминальное состояние. Тест при этом зелёный: он вызывает `onServiceState` без `callbackGeneration`
  и никогда не проходит путь «`beginStop` → `beginStart` → свежий READY» — типичная для этого раунда
  форма «зелёный тест при ослабленном селекторе».
- **Уверенность:** высокая — путь чисто вычислимый, проверяется JVM-тестом без Android.
- **Priority P3 + rationale:** интерфейс врёт о состоянии контура, но данные не теряются, Telegram
  либо работает, либо восстанавливается «Стоп→Старт»; срабатывает на конкретном, но обычном действии.
- **Правка (предложение):** (a) `beginStart` при `STOPPING` переводит фазу в `STARTING` (намерение
  пользователя новее перехода) **или** (b) применять фазовый фильтр только к ответам без поколения
  (`callbackGeneration == null`). Рекомендую (a) + (b) вместе.
- **Регрессионный тест:** `CT-I04-7.2` *(ID предлагается)* — `TgControllerTest`:
  `beginStop(); beginStart(p); onServiceState(RUNNING, p, callbackGeneration = gen)` ⇒ `RUNNING`;
  и `syncWithServiceActive(true)` из `STOPPING` не должен оставлять `STOPPING`.

### F10 — [P3 · Confirmed · Open] Инструментальный тест «rapid Stop→Start» не может упасть по существу F8

- **Где:** `app/src/androidTest/kotlin/io/github/firstagentdev/byezapret/TgRelayServiceInstrumentationTest.kt:73-84`
  (шаг 4 «Rapid restart on the exact same port»), шапка файла `:22-25` обещает «loopback TCP bind,
  rapid Stop->Start reuseAddress».
- **Что проверяется и что нет:** после рестарта тест ждёт `RESULT_READY #2` и на этом заканчивается.
  Проверка живой службы — `TgRelayService.isActive` (:53) и `Socket().connect(...)` (:56-59) — стоит
  **только до** рестарта. Поскольку `RESULT_READY` отправляется до первой проверки условия цикла
  (`TgRelayService.kt:209-215` против `:216`), сценарий F8 проходит этот тест зелёным: тест
  подтверждает приём команды, а не работающую службу. Заголовок обещает больше, чем проверяет.
- **Продуктовое последствие:** ровно тот случай, ради которого адверсариальный аудит тестов и нужен —
  «зелёный тест при снятом производителе»: удаление/поломка цикла `accept` не валит ни один тест,
  пока жив `sendResult`.
- **Priority P3:** само по себе не дефект продукта, но это единственный device-свидетель TG-контура, и
  он слеп к дефекту P2.
- **Правка:** после `RESULT_READY #2` повторить `assertTrue(TgRelayService.isActive)` и
  `Socket().connect(127.0.0.1:port, 3000)`, затем `close()`. Плюс симметрично assert после `READY #1`.

### F11 — [P4 · Confirmed · Open] Голос и история голосов пишутся на главном потоке общего процесса

- **Где:** `FeedbackHistoryLog.kt:24-27` (`accept`), `:47-73` (`append`: `mkdirs` + `writeText(HEADER)` +
  `appendText(row)`, при переполнении `dropOldest()`), `:75-85` (`dropOldest`: `readLines()` + перезапись
  `.tmp` + `renameTo`), `:30-32` (`text()` читает файл целиком до 512 КБ); `SaveVote.kt:13-20`.
  Вызывающие: `VpnModeService.kt:742-760` (`recordShadeVote` из `onStartCommand` → main-поток
  `VpnModeService`, он же процесс приложения), `MainActivity.kt:729-767` (`toggleFeedback`),
  `MainActivity.kt:765+` (`shareFeedbackHistory`).
- **Что происходит:** каждый тап «👍/👎» (из панели или из шторки) синхронно пишет файл: `mkdirs`,
  при первом запуске — `writeText` шапки, затем `appendText` строки; `accept` при этом ещё и
  переключает голос в `SharedPreferences` (`SharedPrefsFeedbackPersistence`). Тап из шторки приходит
  через `onStartCommand` → main-поток общего процесса → блокируется и UI Activity.
- **Почему это дефект, а не стиль:** этот класс уже признан командой и вылечен в другом месте —
  SLICE-I07-12 увёл запись журнала лаборатории с main-потока (`LabService.leave()`). Здесь тот же
  класс остался: файл истории голосов + `dropOldest()` (чтение и перезапись 512 КБ) в main-потоке.
  Худший случай редкий (нужны тысячи голосов, чтобы файл превысил `MAX_BYTES`), но именно он
  превращает «мгновение» в сотни миллисекунд на дешёвом флеше.
- **Priority P4 + rationale:** эффект — джанк/StrictMode-нарушение, ANR не достигается; воспроизводится
  только на «долго живущем» устройстве. Дефект подтверждён кодом, приоритет низкий из-за цены.
- **Правка:** `saveVote`/`feedbackHistory().text()` — на dedicated single-thread executor или
  `Dispatchers.IO`, результат (успех/тост/перерисовка) возвращать через `mainHandler.post`.
- **Регрессионный тест:** `CT-I06-6.4` *(ID предлагается)* — тест на шов «запись выполняется вне
  вызывающего потока» (перехват потока в `FeedbackHistoryLog`-обёртке).

---

## Подозрения, проверенные и отклонённые (с причиной)

| # | Подозрение | Итог | Чем закрыто |
|---|---|---|---|
| S1 | `ByedpiEngineClient.isEngineProcessRunning` (`ActivityManager.runningAppProcesses`, `:64-66`) может не увидеть `:engine` на новых Android ⇒ `switchTo` молча не отправит команду, а `queryStatus` ответит из `LifecycleOutcomeStore` | **Rejected** | Платформа возвращает собственные процессы приложения; `null` трактуется как «движка нет» (fail-closed) и совпадает с инвариантом «нет процесса — нет прогона»; аномалия OEM даёт максимум пропущенный `switchTo`, за которым следит rollback-watch (`NextAdmission.POST_READY_ROLLBACK_WATCH_ACTIVE`) |
| S2 | `ByedpiValidatorService`: `stopSelfResult` → `callback.send` → безусловный `Process.killProcess` может убить клиента до доставки результата | **Rejected** | Сервис в изолированном процессе: `AndroidManifest.xml:98-101` (`android:isolatedProcess="true"`, `android:process=":validator"`); `killProcess` своего pid после завершённого binder-вызова клиента не задевает |
| S3 | `ShadeSettle` может вернуть снятое уведомление через 1 с после остановки | **Rejected** | `releaseShadeForeground()` (`VpnModeService.kt:964-965`) и `onDestroy` (`:574`) зовут `shadeSettle.cancel()`; комментарий `:964` фиксирует именно этот риск |
| S4 | `HevVpnConfig`: жёсткий `MTU = 1500` на LTE-канале ⇒ фрагментация/чёрные дыры | **Rejected** | Туннель userspace (hev + socks); MTU задаёт размер чтения TUN, а не фрагментацию нижнего TCP; доказательств проблемы нет, `HevVpnConfigTest` проверяет только текст — но и продукт ничего не обещает сверх этого |
| S5 | `addDisallowedApplication(packageName)` + Telegram-пакеты в VPN-builder (`VpnModeService.kt:338-360`) | **Rejected** | Самоприменение исключает собственный трафик (движок/релей) — это INV-дизайн; Telegram исключён отдельно, закреплено `TgControllerTest.vpnModeServiceExcludesBothPlayAndDirectTelegramPackages` |
| S6 | Логи TG-контура могут унести домен/секрет (INV3) | **Rejected** | Все внешние строки проходят `TgLogCensor` (`TgRelayService.kt:121-126, 229-247, 259-266, 277-283`); в лог попадают порт, enum и отцензуренные строки; `modeSuffix` — enum `TgDirectMediaHostMode`, не домен |
| S7 | Гонка `ContourShadeState.sections` (read-modify-write из трёх сервисов) | **Rejected** | `@Volatile sections` + все три `deposit*` помечены `@Synchronized` на объекте (`ContourShade.kt:96-114`) — RMW атомарен |
| S8 | `LatestOnly` без синхронизации, а объявлен «process-wide» | **Rejected** | Владелец — один поток: все входы оркестратора идут через `Handler(mainLooper)`/`ResultReceiver` с main-handler'ом; класс документирует однопоточный контракт (`LatestOnly.kt:5-9`) |
| S9 | `ShadeRenderGate` (begin/shouldRender/markRendered) может пропустить рендер при двух эмиттерах | **Rejected** | Это ровно тот фикс F2 от 2026-12-21 (`VpnModeService.kt:74-75`): атомарный latest-wins, вызовы `begin/shouldRender/markRendered` — на main-потоке (`:826, :848, :1103`) |

---

## Hardening (не дефекты, отдельным списком)

- **H10 — `ByedpiValidatorClient` держит `synchronized(requestLock)` и `CountDownLatch` до 8 с**
  (`ByedpiValidatorClient.kt:36+`), а ответ приходит через `ResultReceiver` на **main looper**. Оба
  текущих вызывающих стоят на выделенных executor'ах (`ByeZapretApplication.kt:203-215`,
  `MainActivity.kt:1067-1071`), поэтому дефекта нет. Но шов ничем не защищён от будущего вызова с
  main-потока — это гарантированный `NetworkOnMainThread`-класс ANR. Предложение: `check(Looper.myLooper() != Looper.getMainLooper())`.
- **H11 — `nativeTcpSockets` сканирует весь каталог fd процесса на relay-потоке.** `app/src/main/cpp/tcp_sockets.c`:
  `opendir("/proc/self/fd")` + `getpeername` на каждый дескриптор + `getsockopt(TCP_INFO)` на совпавших;
  вызов идёт на каждое соединение до 5 раз. При 300 соединениях это ~600 fd ⇒ до нескольких тысяч
  syscalls на одну пробу — на общем relay-потоке, то есть задерживает все соединения. Ограничитель —
  `MAX_SOCKETS 32`. На железе не измерялось; кандидат в замер, не в фикс.
- **H12 — `startRelay` при неудачном CAS и другом порту не отвечает вызывающему**
  (`TgRelayService.kt:97-103`): ветка `isActive && activeConfig?.port == config.port` только
  переотправляет `RESULT_READY`, иначе — тихий `return`. `TgController` остаётся в `STARTING` до resume.
  Само по себе маловероятно (STOP идёт первым в той же очереди), но это та же «молчаливая ветка», что
  делает F8 невидимым.
- **H13 — `FeedbackHistoryLog.dropOldest` предполагает шапку** (`readLines().drop(1)`): файл без шапки
  (обрезанный при аварии/старой версией) теряет первую настоящую строку. Информационно.
- **H14 — мёртвый прод-код: `Socks5ProxyServer` (188 строк) + `Socks5ProxyServerConnectionCapTest`
  (108 строк).** `git grep` показывает: в `app/src/main` нет ни одной ссылки, кроме объявления класса
  (`Socks5ProxyServer.kt:16`). Компонент компилируется в APK и охраняется 205-зелёным JVM-гейтом,
  хотя в контуре его нет (INV9: единственный локальный прокси — релей). Риск продуктовый: тесты и
  ревью считают компонент живым. Удаление прод-кода — решение владельца.

---

## Что проверено и чем (verification evidence)

| Слой | Что | Результат |
|---|---|---|
| Локальный JVM-гейт | `./scripts/test_local.sh`, прогон в этом раунде на `6fa3d95` (дерево не менялось) | **PASS**: `TOTAL tests=205 failed=0 skipped=0`; closure gate: 78 test files, `0 BROKEN`; `LOCAL GATE OK (JVM: a subset)` |
| JVM-тесты по теме раунда | `TgControllerTest` (5 тестов) — часть зелёных 205 | проходят; путь `beginStop → beginStart → свежий READY` не покрыт (F9) |
| Трассировка исходников | `TgRelayService`, `TgController`, `MainActivity` (TG-ветки), `FeedbackHistoryLog`/`SaveVote`, `ByedpiEngineClient`/`ByedpiValidatorClient`/`ByedpiValidatorService`, `HevVpnConfig`/`HevTunnelSupervisor`, `VpnModeService` (туннель/шторка/голос), `tcp_sockets.c`, манифест | F8–F11 + S1–S9 + H10–H14 |
| Покрытие тестами по файлам | 101 файл прода; 11 не упомянуты ни одним тестом (`ByeZapretApplication`, `ByedpiNativeBridge`, `ByedpiValidatorService`, `EngineRelay`, `LatestOnly`, `NextOnPhone`, `RelayTcpLink`, `RelayUdpLink`, `RelayWire`, `SaveVote`, `TgUpstreamTransport`) | использовано для выбора швов; ни один из них не дал нового подтверждённого дефекта |
| Android instrumentation (`TgRelayServiceInstrumentationTest`) | **NOT RUN** (нет SDK/устройства в песочнице) | F10 выведен из чтения теста, не из прогона |
| Устройство/эмулятор, lint, APK, CI | **NOT RUN** | см. hand-over ниже |

**Hand-over для машины владельца (Windows), на `6fa3d95`:**

```bat
.\gradlew.bat --no-daemon :app:lintDebug :app:assembleDebug :app:testDebugUnitTest :app:assembleDebugAndroidTest
.\gradlew.bat --no-daemon :app:connectedDebugAndroidTest --tests "*TgRelayServiceInstrumentationTest*"
adb shell am force-stop io.github.firstagentdev.byezapret
```

Воспроизведение F9 (без правок кода, руками на телефоне): включить TG-прокси → «Сохранить» в настройках
TG (изменить порт) → панель должна показать «Останавливается…» и не выйти из него ни через resume, ни
через повторное открытие; `adb logcat -s TgRelayService` покажет `TG local listener bound on 127.0.0.1:<port>`
при залипшем UI. Воспроизведение F8: тот же сценарий + `adb shell "cat /proc/net/tcp | grep -i 05A3"`
(0x05A3 = 1443) — при мёртвом слушателе строки `0A` (LISTEN) на этом порту не будет, тогда как
уведомление покажет «активен». Частота — предмет измерения, а не рассуждения.

---

## Открытые вопросы и следующий шаг

1. **Разрешение `review+fix` для F8/F9/F10.** F10 — правка теста, F9 — правка `TgController` + тест,
   F8 — правка `TgRelayService` + тест. Все три — один атомарный инкремент (один и тот же сценарий
   владельца). Нужно явное «да» владельца, как и с F3/F4 раунда 3.
2. **Форма фикса F8 (выбор владельца):** (a) `startingOrRunning.set(true)` внутри задачи цикла +
   generation-guard в `finally` — минимальная правка, 6 строк; (b) вынести `TgListenerRun(generation)`
   в чистый шов (JVM-тестируемый, но это новый файл и `ALLOWED FILES`); (c) оба. Рекомендация — (c),
   приоритет (a).
3. **F11:** выносить ли `saveVote`/`feedbackHistory().text()` на IO-исполнитель? Это меняет порядок
   «голос → перерисовка панели» (сейчас перерисовка видит уже записанный голос). Если порядок важен для
   INV13 — фикс должен возвращать результат через `mainHandler.post`, а не молча.
4. **H14:** удалять ли `Socks5ProxyServer` + `Socks5ProxyServerConnectionCapTest`? Это удаление прод-кода
   и минус 4 теста из 205 — нужно продуктовое решение, не правка ревьюера.
5. **Продуктовый вопрос F8/F9 (INV7/UX):** каким владелец хочет видеть переход при «Сохранить» с
   активным релеем — «Останавливается… → Запускается… → Активен» (двухшаговый, честный) или сразу
   «Активен» (если релей переиспользуется без перезапуска)? Сейчас в коде нет ни того, ни другого:
   фаза не выходит из `STOPPING`, а служба перезапускается. Пока политика не выбрана, F9 чинится
   минимально (переход в `STARTING`), а не «по вкусу».

**Следующий шаг после ответов:** один инкремент `review+fix` — F8 (правка + `CT-I04-7.1`), F9 (правка +
`CT-I04-7.2`), F10 (усиление существующего инструментального теста, без новых селекторов), прогон
JVM-гейта и device-команды из hand-over; отдельным решением — F11 и H14.
