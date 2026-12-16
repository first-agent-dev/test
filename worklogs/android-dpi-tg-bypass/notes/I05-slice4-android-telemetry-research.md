# I05 / SLICE-I05-4 — исследование Android-телеметрии для будущего подбора DPI-стратегий

**База исследования:** `first-agent-dev/test`, ветка `arena/b475b162-test`, HEAD `b2d7b5445d67c469d0a6d1b1ee14c1fe0e77913a`.  
**Метод:** read-only аудит Kotlin/C/JNI-кода ветки, плана I05 и существующих research notes; сверка с Android API, RFC и техническими публикациями.  
**Что не выполнялось:** запуск APK, замеры на Nothing Phone (3a), реальные DPI/Wi-Fi/LTE-эксперименты. Поэтому численные пороги ниже — гипотезы для калибровки, а не измеренные product defaults. Репозиторий не изменялся.

---

## 1. Главный вывод

Текущий замысел slice4 — **правильный как безопасный первый шаг** (shadow mode, bounded local journal, 1-tap export, никаких автоматических рестартов), но предложенная в HEAD реализация `5 s nativeStats + 3 × Δrx==0 + join с текущими 👍/👎` **не сможет сама по себе подготовить надёжный автоподбор для YouTube, Instagram, WhatsApp и браузеров**.

Причина не в формате JSON, а в наблюдаемости:

1. Четыре HEV-счётчика измеряют **весь TUN сразу**, включая TCP, UDP, DNS и фон других приложений. Они не отвечают, чей это трафик и применился ли к нему desync.
2. `Δrx==0` — это **тишина aggregate TUN**, а не stall приложения. Idle, пауза, буферизованное видео, upload и sleeping device дают ложные срабатывания; фоновая загрузка другого приложения маскирует реальный обрыв цели.
3. Нулевой RX не ловит главный случай DPI-throttling: `rx > 0`, но данных недостаточно для воспроизведения или нормального ответа.
4. Один engine `runId` — не единица эксперимента. За один run пользователь может последовательно проверить несколько приложений и capabilities; один HEV lifetime переживает много engine runs; run может пересечь смену сети.
5. Пассивный VPN без root и без TLS/QUIC termination **не видит** HTTP status, размер буфера YouTube, rebuffering, качество Reels, WhatsApp message ack или одностороннее аудио. Эти положительные outcomes нужно получать из tester-сценария, управляемой пробы или явной отметки пользователя.

**Реалистичная архитектура продукта:**

> **Пассивный симптом → ограниченное подтверждение target + controls → оценка кандидатов в изолированной lab → один защищённый canary → rollback.**

Полностью пассивный, универсальный и одновременно безошибочный автопереключатель для произвольных Android-приложений из одних `VpnService`-наблюдений не идентифицируем. Полезный автоматизм возможен, но как **консервативная система с явными capability-specific правилами, `INCONCLUSIVE` и запретом переключения при недостатке данных**.

Перед массовым сбором tester-логов нужно немного расширить `CT-I05-4.1`. Иначе проект рискует получить много правдоподобных, но плохо атрибутированных и статистически смещённых записей.

---

## 2. Какую задачу на самом деле решает телеметрия

Нужно разделить три разные задачи. Их смешение порождает неправильные метрики.

| Задача | Вопрос | Единица анализа | Допустимое решение |
|---|---|---|---|
| **A. Production health** | Ухудшилась ли конкретная capability у пользователя прямо сейчас? | `episode`: app × capability × workload на одном run и network epoch | `HEALTHY / SUSPECT / DEGRADED / INCONCLUSIVE` |
| **B. Candidate evaluation** | Лучше ли кандидат контрольной конфигурации в том же контексте и сверх шума? | Повторные interleaved trials кандидата и baseline | `ELIGIBLE / TIE / NO_WINNER / INVALID / INCONCLUSIVE` |
| **C. Safe actuation** | Можно ли сейчас применить победителя без неприемлемого вреда другим приложениям? | Операция switch/canary с guard-условиями | canary, отказ от переключения или rollback |

Для будущего обучения/ранжирования нужна честная четвёрка:

- **Контекст `C`:** устройство/app build, фактический underlay и opaque network profile, network epoch, IP/QUIC/DNS/route policy, engine revision, запрошенная пользователем область, app + capability.
- **Действие `A`:** не только `strategyHash` исходной строки, но materialized config, effective scope, route/QUIC policy и engine revision.
- **Exposure `E`:** попал ли целевой поток действительно под обработку этой стратегии (`DESYNC_APPLIED`), прошёл ли мимо (`PASSTHROUGH`) или это неизвестно.
- **Outcome `Y` + validity `V`:** capability-specific результат, покрытие измерений, причины недействительности и censoring (`NETWORK_CHANGED`, `PROCESS_DIED`, `IDLE_UNKNOWN` и т. п.).

Без `E` стратегия может получить 👍 за трафик, который вообще шёл напрямую. Без `V` отсутствие измерения превращается в ложный ноль или ложный плохой результат.

### Важное различие: App, Capability и Domain Group — разные оси

- **App/UID:** кто открыл socket (`YouTube`, `Instagram`, `WhatsApp`, `Chrome`).
- **Capability:** что именно делает пользователь (`VOD playback`, `feed refresh`, `media upload`, `message RTT`, `voice call`, `navigation`).
- **Domain Group:** какие TLS SNI / HTTP Host попадают в hostlist ByeDPI.

Браузер — это UID-контейнер для многих сайтов. YouTube app и YouTube в Chrome имеют один Domain Group, но разные UID и сетевые стеки. WhatsApp chat вообще не сводится к обычному SNI-hostlist случаю (§5.3).

---

## 3. Фактический путь трафика в текущей ветке

```text
YouTube / Instagram / WhatsApp / Browser / другие apps
  (кроме ByeZapret package и официального Telegram — они hard-excluded)
          │ Android VpnService TUN, IPv4 + IPv6
          ▼
HEV + lwIP  ── aggregate tx/rx counters + mapdns
          │ SOCKS5 127.0.0.1:1080; UDP = SOCKS5 UDP associate
          ▼
ByeDPI :engine
  ├─ TCP, TLS SNI / HTTP Host совпал с --hosts → desync-группа стратегии
  ├─ TCP, host не совпал или SNI/Host отсутствует → пустая fallback-группа, passthrough
  ├─ --hosts отсутствует (пустой effective DomainSet) → первая группа без host-фильтра,
  │                                                   стратегия применяется широко ко всему TCP
  └─ UDP → relay; seeded presets имеют udp-fake=0 и не дают DomainSet-scoped QUIC bypass
          │
          ▼
Физический underlay (Wi-Fi / cellular / other)
```

Следствия:

1. **DomainSet не маршрутизирует TUN.** Трафик браузера вне DomainSet всё равно попадает в HEV counters, хотя ByeDPI может пропустить его без desync.
2. **Пустой список enabled groups ≠ “ничего не обрабатывать”.** `ByedpiHostlist.toNativeArgv()` тогда не передаёт `--hosts`; сохраняется pre-I05 поведение широкой обработки TCP. В журнале обязателен явный `scopeMode=ALL_TCP`.
3. **Strategy-owned `-H` из slice5 заменяет session scope.** Это третий режим: `STRATEGY_HOSTLIST`.
4. **Собственный пакет исключён из TUN.** Probe самого ByeZapret через `127.0.0.1:1080` проверяет ByeDPI→WAN, но **не воспроизводит путь app→TUN→HEV→ByeDPI**. Полный production-path probe требует отдельного test UID/companion app либо доказанной переработки self-exclusion без loop.
5. Один production listener и одна глобальная стратегия обслуживают все routed apps. Android per-app include/exclude в будущем выберет, **кому входить в TUN**, но сам по себе не назначит разным приложениям разные ByeDPI-стратегии. Для одновременных per-app стратегий понадобится UID-aware dispatcher из HEV к разным local engines/listeners либо эквивалентный механизм.

---

## 4. Adversarial audit текущего STEP-I05-4.1 note и кода

### 4.1. Что в черновике стоит сохранить

- Использовать существующий 5-секундный monitor tick, не создавая новых периодических wakeups.
- Не писать каждый tick на диск; держать текущие окна в памяти и сохранять границы/сводки/события.
- Исправить C data race до включения production sampling.
- Считать четыре поля приближёнными per-field cumulative counters, не обещая кросс-полевую атомарность.
- Ограничить хранение, экспортировать только по действию пользователя, не делать фоновую отправку.
- Сохранить строгий Shadow Mode.

### 4.2. Проблемы, которые нужно закрыть до/в STEP-I05-4.2

| # | Что предполагает note / CT | Что показывает код и измерительная задача | Требуемое исправление |
|---|---|---|---|
| 1 | `rx==0` ≥3 ticks как stall | Это aggregate TUN downlink silence. Он не принадлежит приложению/группе; idle и upload выглядят так же; чужой RX маскирует целевой stall; маленький keepalive сбрасывает окно; throttling с `rx>0` не ловится | Называть поле `tunRxSilent`, хранить `demandKnown`; для app-health использовать только внутри target episode + UID/flow demand и отдельно измерять low-goodput |
| 2 | «3 ticks = 15 s» | `scheduleWithFixedDelay`, probe до 400 ms, main-handler hop, CPU suspend/Doze делают интервал переменным | Хранить фактический `dt` и contiguous `silentMs` по `elapsedRealtime`; длинный sleep gap делает окно invalid, а не stall |
| 3 | `nativeStats` даёт tx/rx туннеля | Верно по направлению: `tx` — прочитано из TUN (`hev-socks5-tunnel.c:436-441`), `rx` — успешно записано в TUN (`:95-107`). Но tx инкрементируется до `netif->input`; это не WAN bytes и не число fake/split-пакетов ByeDPI. UDP тоже включён | Документировать точку измерения; не использовать для cellular billing/fake amplification; добавить TCP/UDP split для следующего этапа |
| 4 | Counters reset в `init` | Фактически обнуление находится в `hev_socks5_tunnel_fini()` (`:849-870`) | Исправить note; учесть потерю последнего интервала при неожиданном HEV exit |
| 5 | READY-gating исключает init/fini races | `cancel(false)` не останавливает уже выполняющийся monitor task; native thread может завершиться до обработки `onNativeReturned`; чтение в worker может пересечь `fini` | Атомарные read/write/reset обязательны независимо от READY; проверять tunnel/run/network generation до и после чтения; stale snapshot отбрасывать |
| 6 | `_Atomic size_t` = lock-free | C11 не гарантирует lock-free для всякого `_Atomic`; приложение собирает только `arm64-v8a` и `x86_64` (`abiFilters`), поэтому 32-bit tear сейчас не основной риск, но C data race/UB реален | Использовать C11 atomic load/fetch_add/store с `relaxed`; подтвердить `atomic_is_lock_free` на поддерживаемых ABI либо явно зафиксировать допустимый fallback |
| 7 | Rebase по отрицательной delta | Нужен, но недостаточен при stale cross-lifetime sample/ABA; локальный `startupGeneration: Int` после process recreation снова начинается с малого числа | Ключ lifetime — persisted HEV `runId`/opaque `vpnLifetimeId`; delta считать только внутри него; negative delta = reset/invalid, не трафик |
| 8 | Один sample привязан к `sessionRunId` | HEV живёт через много ByeDPI restarts. Во время expected switch gap bytes продолжают идти, а monitor tick может пересечь старый и новый run | Boundary-sample перед stop и после target READY/promote; gap учитывать отдельно как `SWITCH_TRANSITION`; target run начинается с нового baseline |
| 9 | `RunJournal.startedAt→endedAt` = switch latency | `runStartedAt` ставится только в `persistAndStartSwitch()` (`EngineOrchestrator.kt:680`), уже после validation, stop и exit-wait. Полный tap-to-promote начинается в `requestNext()` (`:309`) | Записывать monotonic `switchRequested`, `stopSent`, `oldExited`, `targetStarted`, `targetReady/promoted`, `rollbackFinished`; считать этапы и total отдельно |
| 10 | RunJournal хранит «terminal run» | Один чистый run обычно порождает и `READY`, и позднее `STOPPED` (`:445`, `:449`). Cap 100 — это 100 **записей**, не 100 runs | В telemetry моделировать run как объект с transitions; bounded eviction выполнять связанным bundle, не оставляя orphan events |
| 11 | Exit code уже доступен через result/lifecycle | `RunJournal` хранит только `READY/FAILED/STOPPED`. Native code в основном форматируется в строку; после READY неожиданный nonzero exit может потерять сам код (`ByedpiEngineService.kt:168-179`) | Добавить structured `nativeExitCode: Int?`, `terminalStage`, typed `failureClass`; не парсить русский UI text |
| 12 | Durations/time-to-vote по `currentTimeMillis` | Wall clock может прыгать вперёд/назад. Android прямо рекомендует `elapsedRealtime` для интервалов [1](https://developer.android.com/reference/android/os/SystemClock) | Wall time оставить для отображения; все latency/window/label-delay считать по monotonic clock + boot/process marker |
| 13 | Join с `DpiFeedbackStore` по `(strategyHash, group)` | Store — **текущая UI-проекция**: один row на пару, toggle удаляет, новый голос перезаписывает старый context/run (`DpiFeedbackStore.kt:36-58`). Прошлые Wi-Fi/LTE/DomainSet observations исчезают | В момент действия атомарно писать immutable telemetry `VOTE_SET / VOTE_CHANGED / VOTE_CLEARED`; при export не восстанавливать историю из текущей проекции |
| 14 | `time-to-vote = vote - run.startedAt` как характеристика run | Это в основном label delay/поведение пользователя, не качество стратегии; быстрый 👎 может относиться к старому буферу/соединению | Хранить `readyToVoteMs` и `episodeStartToVoteMs` как provenance; reward привязывать к свежему demand episode |
| 15 | Network generation «не нужен, если 4.2 не попросит» | `CT-I05-4.1` явно требует `networkType/generation`. Без callback смена сети внутри run смешает несопоставимые выборки | Persistent underlying-network callback обязателен; episode при смене epoch завершается как `NETWORK_CHANGED`, не как failure кандидата |
| 16 | `currentNetworkType()` — фактический underlay | Функция обходит **все** `allNetworks`, выкидывает VPN и даёт Wi-Fi приоритет (`ByeZapretApplication.kt:295-305`). Наличие local/unvalidated Wi-Fi может дать `WIFI`, когда фактический default — cellular | Наблюдать default network собственного (disallowed от VPN) UID и `INTERNET/VALIDATED`; сверить на OEM. Не вызывать sync CM из callback для «согласованного» прошлого состояния — использовать аргументы callback [7](https://developer.android.com/develop/connectivity/network-ops/reading-network-state) |
| 17 | `WIFI`/`CELLULAR` достаточно для network profile | `WIFI` объединяет дом, офис и разных ISP. `networkGeneration` говорит лишь «что-то изменилось», но не «какую старую статистику переиспользовать». LTE handover вообще может не менять Android Network | Разделить `networkEpoch` (invalidation) и opaque `networkProfileId` (history bucket). Для I05 допустим tester alias `wifi-A`/`lte-A`; никаких SSID/cell ID |
| 18 | IDs, hashes, timestamps безопасны для export | `RunJournal.line` содержит literal `-n` и может содержать пользовательский `-H:…`; error strings могут содержать host/path/detail. Unsalted hash маленького custom DomainSet допускает dictionary guessing | Export строить allowlist-ом из typed fields, никогда не копировать `line`/raw exception; public catalog hashes отделить от private custom scope token/HMAC; clipboard пометить sensitive на поддерживаемых API |
| 19 | Ring ≤256 достаточно | Event ring может вытеснить `run.start` раньше его vote/summary, оставив бессвязный export; 3 ticks во время flapping быстро заполнят ring | Хранить bounded run/episode bundles + byte cap + `droppedCounts/truncated`; eviction целым bundle. Disk writes вне data/main path, telemetry failure не должна ломать engine |
| 20 | Process death неявно покрыт rebase | Пропадают sampler state, открытый episode, monotonic baseline; `:engine` и main process имеют разные lifecycles | На cold start закрывать старые открытые записи как `INTERRUPTED/UNKNOWN`, фиксировать telemetry gap; не присваивать им 👎 |

Дополнительно подтверждено по каталогу и eligibility:

- Built-in Domain Groups сейчас только **YouTube, Instagram, Discord, Cloudflare, General**; отдельной WhatsApp-группы нет, и простое её добавление не решило бы Noise TCP-случай (§5.4).
- Все 10 seed-строк — TCP-oriented и без `-a`; активный SOCKS5 UDP association сам по себе не включает UDP fake/desync и не делает TCP split/fake/TLSREC обработкой QUIC.
- `pool-10` содержит white-SNI `youtube.com` (`-n youtube.com`). При включённой YouTube-группе он должен отклоняться step-time проверкой `CT-I05-3.4`. Поэтому в разных профилях разные candidate sets; журналировать нужно `eligibleCandidates` и `skipped{strategyId, reason}`, а не считать все 10 строк проверенными/сравнимыми arms.

### 4.3. Отдельный branch-specific дефект: strategy-owned `-H` при живом switch

Этот путь появился после объединения slice5 и slice6 и напрямую влияет на telemetry provenance.

1. `PoolLadderPort.nextTarget()` выбирает `line` кандидата, но проверяет `whiteSniConflict(line, scopeProvider())` против `activeScope()` (`PoolLadderPort.kt:49-55`).
2. `activeScope()` читает `strategyLine` из **текущей persisted SessionState** (`ByeZapretApplication.kt:105-113`) — то есть старой активной стратегии, а не кандидата.
3. В `persistAndStartSwitch()` `runProfileKey = profileKeyProvider?.invoke()` снимается до запуска target и до `promoteSwitch()` (`EngineOrchestrator.kt:668-696`). Провайдер снова вызывает `activeScope()` и поэтому может получить **scope hash предыдущей стратегии**.
4. При `RESULT_READY` сначала происходит `promoteSwitch()`, затем `journalTerminal()` использует уже сохранённый старый `runProfileKey`.

Для bundled pool без `-H` дефект скрыт общим session scope. Для imported/user-list стратегий с собственным `-H` возможны:

- target READY/FAILED записан с чужим `activeDomainSetHash`;
- vote после promote содержит правильный effective hash target и не совпадает с RunJournal;
- white-SNI conflict кандидата проверен не против его effective scope;
- cursor derivation для custom active смешивает разные strategy-owned профили.

**Рекомендация до slice4 wiring:** вводить immutable `RunContext`, вычисленный из **target** `SessionState` + session scope и передаваемый вместе с `SwitchTarget`; provider не должен обратно читать старую SessionState. Добавить mutation/regression tests для переходов `session → -H`, `-H(A) → -H(B)`, `-H → session`, включая FAILED и rollback.

Есть и концептуальное следствие: для стратегии с собственным `-H` её scope — **часть действия `A`**, а не неизменный внешний контекст `C`. В записи нужны одновременно:

- `sessionDomainSetHash` — что запросил пользователь;
- `effectiveScopeHash` + `scopeOrigin` — что реально исполнял кандидат;
- `targetGroup/capability` — на каком пересечении областей вообще корректно сравнивать кандидатов.

Нельзя безоговорочно сравнивать два кандидата, один из которых вообще не обрабатывает тестируемую группу.

---

## 5. Что доступно на Android без root и без расшифровки TLS/QUIC

### 5.1. Матрица API и источников

| Источник | Что реально даёт | Ограничения / роль в проекте |
|---|---|---|
| **`VpnService` TUN FD** | IP-пакеты routed apps: L3/L4 tuple, protocol, TCP flags, packet sizes/timing; downstream injection | Не даёт UID в заголовке IP-пакета, plaintext HTTPS/QUIC, HTTP status или player state. Только один активный VPN; excluded apps невидимы [1](https://developer.android.com/reference/android/net/VpnService) |
| **HEV/lwIP instrumentation** | Per-flow TCP/UDP bytes/packets, first/last activity, SYN/FIN/RST-like symptoms, retransmission-like patterns, IP family, DNS fake-IP mapping | Требует аккуратного native lifecycle и бюджета CPU/memory. Локальный TCP stack видит симптомы своего соединения с app, что не тождественно WAN loss/RTT ByeDPI |
| **`ConnectivityManager.getConnectionOwnerUid()`** | Active `VpnService` может по исходному TCP/UDP tuple получить owner UID. В проекте `minSdk=29`, поэтому базовый API-барьер уже закрыт [2](https://developer.android.com/reference/android/net/ConnectivityManager) | Вызывать один раз при создании flow, не на каждый пакет и не блокируя tunnel loop. Возможны `INVALID_UID`, закрывшийся socket, shared/system UID, work profile; UID→packages не всегда однозначен. AOSP подтверждает active-VPN enforcement и kernel lookup особенности [7](https://android.googlesource.com/platform/frameworks/base/+/0ac2c0945b00d7716319bc5aa86ce0b249f14cea%5E!/) |
| **`NetworkCallback`** | Ordered `onAvailable/onLost/onCapabilitiesChanged/onLinkPropertiesChanged`; transports, `VALIDATED`, metered, bandwidth estimate, смена маршрута/свойств | Не гарантирует событие на LTE cell handover, смену DPI-политики ISP или деградацию при неизменном Network object [7](https://developer.android.com/develop/connectivity/network-ops/reading-network-state) |
| **`NetworkStatsManager`** | Per-UID исторические buckets при пользовательском Usage Access (`PACKAGE_USAGE_STATS`) | Документация прямо предупреждает: bucket length порядка часов, не для fine-grained time scale; вызовы могут занимать секунды [5](https://developer.android.com/reference/android/app/usage/NetworkStatsManager). Не подходит для 5–60-секундного stall detector |
| **`UsageStatsManager`** | Foreground/resume/pause events и usage history при отдельном пользовательском разрешении | Foreground ≠ playback/call/request demand; на locked device часть запросов пуста; чувствительное разрешение [1](https://developer.android.com/reference/android/app/usage/UsageStatsManager). Максимум optional intent hint в tester mode |
| **Собственные DNS/TCP/TLS/HTTP/HTTP3 probes** | Точный outcome собственного запроса: stage, error class, status, expected/received bytes, completion, timing | Это активное вмешательство, трафик/battery/rate-limit budget; app networking ≠ официальный client; self-probe через 1080 не проходит HEV TUN |
| **ByeDPI engine counters** | Уже есть `dp->calls` (`extend.c:661`, печать в `main.c:1343`); можно добавить typed per-run counts selected group, desync success/error, fallback passthrough, UDP path | Лучший источник **treatment exposure**: движок знает, какую группу выбрал. Нужен безопасный snapshot до уничтожения `:engine` state |
| **Explicit tester/user marker** | «Начал YouTube VOD», «отправил WA test», «было buffering», 👍/👎, стандартный workload ID | Не бесплатно по UX, но единственный практичный ground truth для ряда app-layer outcomes без intrusive hooks |
| **Accessibility / notification listener / MediaSession** | Фрагментарные UI/playback hints | Нет надёжного buffer/rebuffer/message-ack oracle; высокая приватностная и policy-стоимость. Не делать скрытой production-зависимостью |

**Важно:** read-only UID attribution не равна per-app TUN routing. Её можно добавить технически без root уже сейчас, не включая `addAllowedApplication` и не меняя маршруты. Вопрос I05 vs early-I06 здесь — плановый scope, а не ограничение Android.

### 5.2. QUIC, TLS SNI, ECH и DNS

- QUIC Initial защищён ключами, выводимыми из открытого Destination Connection ID; RFC 9001 прямо указывает, что Initial не имеет конфиденциальности против on-path observer [1](https://www.rfc-editor.org/rfc/rfc9001.html). Поэтому passive parser иногда может извлечь TLS ClientHello/SNI без session keys.
- Но это **не универсальный domain oracle**: ClientHello может занимать несколько datagrams, существуют QUIC versions/migration/0-RTT, а ECH шифрует настоящий inner ClientHello. RFC 9849 подчёркивает, что ECH скрывает SNI и ALPN, хотя DNS/IP/provider всё ещё могут выдавать назначение [3](https://www.rfc-editor.org/rfc/rfc9849.html).
- Приложения с Private/Secure DNS (DoH/DoT/DoQ) могут миновать видимый plain DNS и HEV mapdns. CDN IP совместно используются многими доменами.
- Поэтому не нужно строить хрупкий «угадыватель посещённых сайтов». На устройстве допустимо сопоставить известный flow с известным `groupId` и **отбросить hostname**; при неуверенности писать `GROUP_UNKNOWN`/`AMBIGUOUS`.
- Для стратегии важнее дешёвый и надёжный **protocol split**: `TCP / UDP443-QUIC-like / other UDP / UNKNOWN`, плюс фактический выбор группы в самом ByeDPI.

### 5.3. Специфика целевых приложений

| Цель / capability | Полезные наблюдения без MITM | Главные ловушки | Что считать outcome |
|---|---|---|---|
| **YouTube: cold start + VOD + seek** | UID YouTube; declared `youtube` group; TCP/UDP split; first target downlink progress после Play; active-window goodput; new-flow/retry/RST symptoms; tester fixture ID | ABR buffer позволяет играть при `rx=0`; отдельные audio/video flows; prefetch/ads/cache; медленный `rx>0` всё равно даёт buffering; QUIC→TCP fallback может занять время | Start success/time-to-first-frame (tester/controlled harness), sustained 60–120 s, seek success, visible stall count/duration, 👍/👎. TLS/HTTP 200 недостаточно |
| **Instagram: API/feed, media/Reels, upload, Live отдельно** | UID Instagram; разделение upload/download; protocol split; время первого feed/media progress; API-vs-CDN group confidence | Aggressive prefetch/cache маскирует API failure; для upload `rx==0` нормален; один 👍 смешивает разные subsystems; QUIC меняет число/timing запросов | Отдельные verdicts: feed refresh, image/story, Reels sustained playback, upload completion, Live. Meta документирует QUIC/TCP racing и взаимное влияние GraphQL/static media [2](https://engineering.fb.com/2020/10/21/networking-traffic/how-facebook-is-bringing-quic-to-billions/) |
| **WhatsApp: text/media** | **UID обязателен**; долгоживущий TCP Noise channel; connect/reconnect; в явном send-trial — request→response timing; media up/down отдельно; exposure `DESYNC` vs `PASSTHROUGH` | Idle с нулевым RX нормален; keepalive сбрасывает aggregate silence; нет полезного TLS SNI для Noise; content/acks скрыты E2EE | Paired tester send→receive/ack time, repeated delivery success, media completion. Не журналировать текст, контакты или payload |
| **WhatsApp: voice/video** | UID + двунаправленный UDP/relay flow, setup/silence/drop heuristics во время declared call; user report | Media plane отличен от chat TCP; динамические relay endpoints; silence suppression; TCP-only preset не лечит UDP media; глобальный QUIC/UDP block может навредить | Call setup, sustained two-way audio, drops/one-way audio по paired scenario. Official proxy FAQ отдельно указывает chat TCP 80/443/5222 и отсутствие VoIP support в том TCP proxy [1](https://github.com/whatsapp/proxy/blob/main/FAQ.md) |
| **Browser: navigation/download/web-video** | Browser UID + declared site fixture + optional confident group mapping; IP/protocol mode; fresh-profile/cache-controlled trial | UID ≠ сайт; другие tabs и background traffic; Service Worker/cache; DoH/ECH/HTTP3; WebView принадлежит UID host app | Navigation completed, known-size download completed, web playback отдельно от native YouTube. Не выдавать WebView probe за Chrome/native app proof |

Google подтверждает использование QUIC в Android YouTube [4](https://research.google.com/pubs/archive/46403.pdf); исследование реального YouTube показывает adaptive buffering и QUIC/TCP fallback, влияющий на stalls/QoE [2](https://ar5iv.labs.arxiv.org/html/2203.11977). Meta также продолжает развивать QUIC-транспорты — например, Instagram Live ingest перешёл на MoQ с TCP fallback; это относится именно к ingest, не доказывает устройство playback-стека, но показывает нестационарность протоколов [1](https://engineering.fb.com/2026/10/12/video-engineering/shipping-media-over-quic-at-meta-scale-for-instagram-live-ingest/).

### 5.4. Особый вывод по WhatsApp в текущем ByeDPI

WhatsApp whitepaper описывает Noise Pipes для долгоживущих Android client↔chat-server соединений [1](https://community.sinch.com/sybase/attachments/sybase/WhatsApp/43/1/WhatsApp%20Encryption%20Overview%20WhitePaper.pdf).

В pinned ByeDPI:

1. `check_host()` вызывает только `parse_tls()` и `parse_http()` (`extend.c:225-238`).
2. Для Noise-потока без TLS ClientHello/HTTP Host результат host check — false.
3. При наличии `--hosts` `all_limited` остаётся true, поэтому после разбора аргументов добавляется пустая группа (`main.c:1323-1327`).
4. `find_dp()` пропускает host-scoped группу и выбирает пустую fallback-группу без desync operations (`extend.c:566-580`).

**Следствие:** добавление `whatsapp.net` в DomainSet может помочь HTTPS/media endpoints, но не означает применения стратегии к основному Noise chat socket. При `scopeMode=ALL_TCP` первая группа без host filter наоборот может применить TCP operations к Noise и всему остальному TCP — уже с риском collateral effects.

Для WhatsApp нужна отдельная product/gap-гипотеза: наблюдается ли вообще блокировка/деградация, которую способен устранить TCP desync pinned ByeDPI, или нужна иная L3/L4/UDP/relay стратегия. Телеметрия должна сначала ответить на этот вопрос, а не предполагать положительный ответ.

### 5.5. Обобщение на «другие приложения»

Не стоит писать бесконечные app-specific magic thresholds. Достаточно четырёх capability archetypes:

1. **Interactive request/response:** явный request burst → ожидаемый response progress/deadline.
2. **Buffered streaming/download:** demand marker → first progress → sustained/periodic downlink или полное получение известного объёма; пауза/buffer — отдельные состояния.
3. **Upload:** uplink progress + completion ack; отсутствие downlink само по себе не симптом.
4. **Real-time duplex:** declared call/live episode → двунаправленная активность, continuity/drop symptoms; молчание одной стороны не равно обрыву.

Новые приложения сначала отображаются в archetype + явный tester scenario; персональные модели плееров добавляются только при реальной пользе.

---

## 6. Модель данных: какие сущности нужны

`sessionRunId = engine runId` следует сохранить как correlation spine, как требует I05. Но вокруг него нужны разные lifecycles:

```text
boot/process instance
  └─ vpnLifetimeId (persisted HEV runId; counters reset boundary)
       ├─ networkEpoch N ─┐
       │   └─ engineRunId 41 ─ episode E1 (YouTube VOD)
       │                    └─ episode E2 (Instagram feed)
       ├─ switchOperation S1 (gap, target start, promote/rollback)
       └─ networkEpoch N+1
           └─ engineRunId 42 ─ episode E3 (WhatsApp message RTT)
```

- **`vpnLifetimeId`:** граница cumulative HEV counters; не путать с engine runId или локальным `startupGeneration`.
- **`engineRunId` (`sessionRunId`):** граница одной запущенной materialized strategy config.
- **`switchOperationId`:** связывает old run, target run, rollback и полные stage timings.
- **`networkEpoch`:** opaque persisted/monotonic generation наблюдаемого underlay; любое изменение разрывает trial.
- **`networkProfileId`:** opaque history bucket. Не SSID/BSSID/cell ID; в tester V1 — безопасный user alias/random ID.
- **`episodeId`:** короткая явная tester/probe сессия одной app+capability+workload. Это не замена `sessionRunId`, а дочерняя единица измерения.

### Обязательные состояния вместо ложного бинарного результата

- `HEALTHY`, `DEGRADED` — только при достаточном ground truth;
- `SUSPECT` — есть пассивный симптом, нужна проверка;
- `INCONCLUSIVE` — сеть/controls/attribution/server liveness не позволяют сделать вывод;
- `UNSUPPORTED` — кандидат/движок не покрывает capability (например, TCP-only vs UDP call);
- `INTERRUPTED` — network change, process death, cancel, reboot;
- `UNTESTED` — нет измерения; это не 0 и не failure.

Каждая запись должна содержать **`coverage`** и **`invalidReasons`**. `null` означает «не измерено», `0` — «измерен ноль».

---

## 7. Что делать в I05 slice4, а что действительно оставить I06

### 7.1. Минимум для формального CT-I05-4.1

Можно оставить четыре aggregate HEV counters и 5 s cadence, но обязательно:

1. Исправить F-07 и точную lifecycle/reset семантику.
2. Ввести monotonic timing, persisted `vpnLifetimeId` и настоящий `networkEpoch`.
3. Делать boundary samples и исключать switch gap из target-run quality.
4. Записывать immutable vote events в момент голосования.
5. Добавить structured full-switch timings и native exit code.
6. Хранить `scopeMode`, session/effective scope hashes, enabled group IDs, catalog/schema revision и materialized config hash.
7. Сделать allowlist export без `RunJournal.line`, raw hostlists и raw exception messages.
8. Сохранять связанные bounded bundles с явным truncation/gap marker.

Это даст полезный диагностический журнал и позволит **опровергнуть** слабые сигналы. Но aggregate-only датасет нельзя представлять как достаточную основу per-app автопереключателя.

### 7.2. Минимум, который стоит добавить **до большой tester-кампании**

Это по-прежнему пассивный shadow instrumentation, без автоматических рестартов:

- Кнопки/notification actions **«Начать проверку» / «Завершить»** с выбором `targetApp`, `capability`, `workloadId`; опционально 1-tap симптом (`BUFFERING`, `NOT_SENDING`, `ONE_WAY_AUDIO`, `SLOW`).
- **Per-flow UID attribution** через `getConnectionOwnerUid` на создании TCP/UDP flow; export только coarse target class (`YOUTUBE`, `WHATSAPP`, `BROWSER`, `OTHER`, `UNKNOWN`), не список установленных пакетов.
- **TCP/UDP/IP-family + target-flow aggregate counters** в HEV, без сохранения tuple/IP/hostname.
- **ByeDPI exposure summary per run:** сколько connections выбрали desync group, сколько fallback passthrough, сколько desync errors, отдельно UDP relay/fake. Сырой hostname не нужен.
- Явная фиксация `selectionReason` и `cohort`: `SCRIPTED_INTERLEAVED`, `NATURAL_MANUAL`, `USER_AFTER_FAILURE`; для scripted — `candidateSetHash`, `orderIndex`/randomization seed policy.

Если эти четыре native/UX пункта не входят в оставшийся бюджет I05, их разумно сделать **первым shadow-only подэтапом I06**, а дорогой массовый сбор перенести после них. Иначе стоимость повторного тестирования будет выше стоимости instrumentation.

### 7.3. Что принципиально относится к I06 по текущей границе проекта

- Изолированный `:lab` worker на `127.0.0.1:1081`, доказательство independent native state, cancellation/crash cleanup и no-TUN-loop на физическом underlay.
- Активные bounded target/control probes и media-capability oracle.
- Candidate generator/typed mutations, повторное interleaved ranking, background refresh с бюджетами.
- QUIC-block/UDP policy, с оценкой collateral damage для WhatsApp/Discord/real-time apps.
- Per-app route policy и, если нужен одновременный разный bypass per app, UID-aware dispatcher к разным стратегиям.
- Автоматический production canary/rollback, cooldown/hysteresis, kill switch и пользовательское согласие.

### 7.4. Что **не нужно** делать ни в I05, ни как стартовый I06

- MITM/свой root CA, расшифровка чужих TLS/QUIC/Noise payload.
- Сырые per-packet/per-domain history exports.
- Скрытые Accessibility/notification-listener зависимости.
- Генетический/ML-поиск до построения надёжного oracle.
- Одна скалярная формула `0.5 × bytes + 0.3 × votes + …`, скрывающая unsupported capabilities и регрессии других приложений.

---

## 8. Точный sampling и F-07 протокол

### 8.1. Native snapshot

1. Четыре counters сделать C11 atomic; data path использует `atomic_fetch_add_explicit(..., memory_order_relaxed)`, JNI — `atomic_load_explicit`, `fini` — `atomic_store_explicit`.
2. Проверить lock-free свойство на двух фактически поставляемых 64-bit ABI. Не называть `_Atomic` lock-free только по синтаксису.
3. Cross-field snapshot остаётся approximate: не вычислять из него «точный средний размер пакета» или строгие tx/rx соотношения на границе.
4. Добавить native monotonically changing `statsLifetime` либо передавать persisted HEV runId в слой sampler, чтобы stale read не склеил два TUN lifetimes.
5. Для полного terminal accounting сохранять final HEV snapshot до обнуления в `fini` либо явно признать потерянный последний sub-5s хвост как `coverageGap`.

### 8.2. Kotlin sampler

- Сохранить существующий **5 s** tick (≤12 reads/min), без дополнительных wake alarms. JNI allocation здесь не главный battery cost; реальный incremental CPU/wakelock измерять отдельно на устройстве.
- Каждый in-memory sample содержит:
  `{monoMs, wallMs, vpnLifetimeId, engineRunId, networkEpoch, switchState, counters[4], actualDtMs}`.
- Читать counters дёшево, но привязку проверять строго: если во время чтения/post изменились `vpnLifetimeId`, `engineRunId`, `networkEpoch` или открылся switch gap — sample относится к transition либо отбрасывается, **не приписывается автоматически новому run**.
- Делать дополнительные boundary reads:
  - перед stop старого engine;
  - после target `RESULT_READY` + promote (новый baseline);
  - на `episodeStart/episodeEnd/vote`;
  - на network epoch change и контролируемом stop.
- Держать в памяти короткое окно агрегатов (например, последние 5–10 минут), а на диск писать run/episode summaries и события. Не делать синхронный growing-JSON `SharedPreferences.commit()` на каждом событии в main/data path.

### 8.3. Как трактовать `rx` окна

Для aggregate I05 поле следует называть **`tunRxSilentWindow`**, а не `appStall`:

| Δtx target/TUN | Δrx target/TUN | Что можно сказать |
|---|---|---|
| `0` | `0` | Нет наблюдаемого demand. Без episode/intent это **UNINFORMATIVE**, не DPI |
| `> demand threshold` | `0` | `NO_RESPONSE_PROGRESS` — полезный suspect только при известной активной цели и healthy controls |
| мало | `>0` | Push/downlink возможен; не доказывает целевое воспроизведение |
| `>0` | `>0`, но ниже capability baseline | `LOW_PROGRESS` — кандидат на throttling/congestion/ABR; требует повторов и контекста |

Правила contiguous silence:

- один и тот же `(vpnLifetimeId, engineRunId, networkEpoch, episodeId)`;
- `READY`, нет switch/rollback/process gap;
- фактический `dt` в допустимом диапазоне; после deep sleep — `SUSPEND_GAP`, а не 15-секундный stall;
- `demandActive=true`; screen-off допустим только для явно объявленного background playback/call/download episode;
- tiny ACK/DNS/keepalive не должны считаться медийным progress — для target-flow учитывать data bytes/пороги, калибруемые на метках;
- порог `15 s` оставить лишь стартовой гипотезой для отдельных capabilities, не универсальным правилом.

---

## 9. Предлагаемая INV3-безопасная схема экспорта

Ниже — **целевая форма**, а не утверждение, что все optional metrics уже доступны. Недоступное представлено через `coverage`, а не нулями.

```json
{
  "schemaVersion": 2,
  "redactionVersion": 1,
  "event": "episode.summary",
  "episodeId": "ep_7f3a",
  "sessionRunId": 42,
  "vpnLifetimeId": "vpn_19",
  "switchOperationId": null,
  "time": {
    "wallMs": 1781500000000,
    "startMonoMs": 91234000,
    "endMonoMs": 91294000,
    "bootSeq": 4
  },
  "cohort": {
    "kind": "SCRIPTED_INTERLEAVED",
    "selectionReason": "RANDOMIZED_PAIR",
    "candidateSetHash": "set_…",
    "orderIndex": 2
  },
  "network": {
    "type": "CELLULAR",
    "profileId": "net_local_B",
    "epoch": 27,
    "validated": true,
    "ipFamilies": "V4_V6"
  },
  "action": {
    "strategyId": "pool-03",
    "strategyHash": "sha256:…",
    "materializedConfigHash": "cfg_…",
    "engineRevision": "e2684772…",
    "routePolicyHash": "route_…",
    "quicPolicy": "PASS"
  },
  "scope": {
    "mode": "SESSION_HOSTLIST",
    "sessionDomainSetHash": "scope_…",
    "effectiveScopeHash": "scope_…",
    "origin": "SESSION",
    "enabledGroups": ["youtube"],
    "catalogRevision": "domain-v1"
  },
  "target": {
    "appClass": "YOUTUBE",
    "surface": "OFFICIAL_APP",
    "domainGroup": "youtube",
    "capability": "VOD_PLAYBACK",
    "workloadId": "public-fixture-yt-v1",
    "attribution": "UID_CONFIRMED",
    "exposure": "DESYNC_GROUP_SELECTED"
  },
  "window": {
    "demandMs": 55000,
    "validity": "VALID",
    "invalidReasons": []
  },
  "coverage": {
    "tunAggregate": true,
    "targetUid": true,
    "protocolSplit": true,
    "engineExposure": true,
    "playerQoe": "USER_REPORT_ONLY"
  },
  "metrics": {
    "tunDelta": {"txBytes": 120000, "rxBytes": 4800000, "txPackets": 900, "rxPackets": 3900},
    "targetDelta": {"tcpRxBytes": 4600000, "udpRxBytes": 0, "newFlows": 3, "rstLike": 0},
    "firstProgressMs": 1800,
    "activeGoodputKbpsP10": 820,
    "targetRxSilent": {"count": 0, "maxMs": 0},
    "tunRxSilentUnconditioned": {"count": 0, "maxMs": 0}
  },
  "outcome": {
    "source": "USER",
    "verdict": "HEALTHY",
    "vote": "CONFIRMED",
    "symptoms": [],
    "episodeStartToVoteMs": 61000
  }
}
```

Дополнительные типы записей:

- `run.transition` — immutable RunContext + `STARTING/READY/STOPPING/STOPPED/FAILED`, structured `nativeExitCode`, `failureClass`;
- `switch.summary` — from/to hashes и полные monotonic stage durations, включая skipped candidates и rollback;
- `network.transition` — old/new epoch и безопасная битовая маска изменившихся свойств, без IP/DNS/SSID;
- `feedback.event` — immutable `SET/CHANGE/CLEAR` с `sessionRunId`, `episodeId?`, context snapshot;
- `telemetry.gap` / export metadata — dropped bundles, write failure, process death, truncation.

`time-to-vote` остаётся provenance. Не использовать его как самостоятельный reward.

---

## 10. Controls: как не перепутать DPI, сбой сети и вред самой стратегии

Нужно минимум три разных роли, а не один абстрактный «control»:

1. **`UNDERLAY_DIRECT_CONTROL`** — собственный защищённый/direct socket ByeZapret по тому же физическому underlay к независимой uncensored цели. Проверяет общий Internet/DNS/маршрут вне ByeDPI. Для UDP-проблем нужен отдельный UDP/QUIC control; healthy TCP не доказывает healthy UDP.
2. **`THROUGH_PATH_UNCENSORED_CONTROL`** — uncensored цель через текущий ByeDPI production/lab path. Особенно важен при `ALL_TCP`: сама desync-стратегия может ломать обычные сайты.
3. **`STRATEGIC_BASELINE`** — тот же target/workload через incumbent/last-known-good или явно выбранный baseline, чередуемый с кандидатом.

Интерпретация:

| Direct underlay control | Through-path control | Target | Вывод |
|---|---|---|---|
| FAIL | любой | любой | `NETWORK/CONTROL FAILURE → INCONCLUSIVE`, не штрафовать кандидата |
| OK | FAIL | любой | Engine/path или collateral regression стратегии; не называть это доказательством DPI |
| OK | OK | FAIL повторно | Подтверждённая **target-path degradation**; DPI вероятен по контексту, но server/CDN outage полностью не исключён без независимого target-liveness oracle |
| OK | OK | OK | Capability работает на этом trial; sustained/quality criteria всё равно отдельно |

**Уточнение к более раннему project research:** механически переносить правило dpifuzz «исключить target, если он не работает без стратегии» нельзя. Для реально цензурированного target **direct/no-desync failure — ожидаемый baseline блокировки**, а не доказательство мёртвого сервера. Liveness цели и censorship baseline — разные вопросы. Если независимого способа проверить, жив ли именно заблокированный origin/CDN, нет, часть случаев честно остаётся `INCONCLUSIVE`.

Для DNS/IP дополнительно разделять IPv4/IPv6 и Happy Eyeballs; одна healthy v4-цель не исключает сломанный v6 target path.

---

## 11. Протокол tester-сессий и анализа

### 11.1. Сначала adversarial confounder suite

До оценки стратегий проверить сам детектор на заведомо не-DPI и заведомо проблемных состояниях:

1. VPN READY, screen on/off, 10–15 минут idle → ни одного app degradation verdict.
2. YouTube paused и playing from уже наполненного buffer → не путать с network stall.
3. Instagram/WhatsApp upload → `rx` silence не считается failure.
4. Целевой YouTube заблокирован/поставлен на паузу, а браузер параллельно скачивает файл → показать, что aggregate RX маскирует target; проверить, что UID-aware версия решает проблему.
5. WhatsApp idle и входящие keepalives → отсутствие ложных переключений.
6. Airplane mode, потеря `VALIDATED`, captive portal, DNS outage, общий bandwidth shaping на тестовом роутере → `INCONCLUSIVE`/network class, не candidate 👎.
7. Wi-Fi↔LTE во время playback → закрытие episode как `NETWORK_CHANGED`.
8. Manual switch во время видео/звонка → отдельный `switchCost` и warmup/carryover, не steady-state failure новой стратегии.
9. Process death/reboot/VPN revoke/orphan `:engine` → `INTERRUPTED` + telemetry gap, без фантомных голосов и counter deltas.
10. QUIC-heavy и TCP-fallback условия (на контролируемом стенде/после появления I06 policy) → протокол виден в журнале, TCP-only candidate не получает unsupported verdict как обычный network 👎.

### 11.2. Scripted capability trials

- Wi-Fi и cellular проводить отдельно; разные Wi-Fi/ISP получают разные opaque aliases.
- Зафиксировать app build, engine revision, target app version, DomainSet catalog revision, route/QUIC/DNS policy.
- Для causal per-group оценки включать **одну целевую группу за эксперимент**. Если включены несколько групп с union hostlist, это уже global multi-group treatment.
- Ограничить посторонний фон в scripted cohort и записывать `backgroundControl=CONTROLLED/UNCONTROLLED`. Natural usage собирать отдельно.
- После target READY начинать **свежий demand** (новый playback/seek/refresh/send), а не оценивать старый buffer/connection.
- Кандидатов и incumbent чередовать и рандомизировать/уравновешивать порядок, например `B–A–C–B–C–A`, а не «все A утром, все B вечером». Стартовые 3–5 paired trials нужны лишь для оценки variance; финалисты подтверждаются дальше до выхода из noise band.
- Включать current/incumbent в каждый batch. Разрешить `TIE/NO_WINNER` и «direct уже работает».
- Записывать `candidateSet`, `orderIndex`, `selectionReason`. Естественные ручные логи смещены: пользователь нажимает «Следующая» чаще именно после сбоя. Их нельзя напрямую усреднять со случайными trials в один leaderboard.

**Конкретные сценарии:**

- **YouTube:** холодный запуск фиксированного публичного fixture → старт → 90–120 s воспроизведения → seek в небуферизованную точку; отметить time-to-first-frame, stalls count/duration, заметное падение качества. В export попадает fixture ID, не история пользователя/URL.
- **Instagram:** отдельно cold feed refresh, открытие стандартного media/Reels и 60–90 s playback; upload тестового неперсонального файла на tester account — другой trial. Live и звонки не смешивать с feed verdict.
- **WhatsApp:** два согласованных tester device/account: send→receive/ack стандартного тестового сообщения (сам текст не логируется), повторы; отдельно media up/down; отдельно 60–120 s call с речью в обе стороны и паузами, отметки setup/drop/one-way audio. Не записывать сообщения, контакты или звук.
- **Browser:** отдельный browser family/mode, fresh guest/test profile или контролируемый cache policy; navigation fixture, known-size download, YouTube web как отдельная capability. Фиксировать DoH/QUIC/ECH mode на уровне настроек/наблюдаемого протокола.

### 11.3. Как анализировать shadow logs

Метрики считать **отдельно для app × capability × transport/network profile**, не одним общим AUC:

1. **Coverage:** доля trials с подтверждённым UID, известным protocol, exposure и monotonic-complete window; доля `UNKNOWN`.
2. **Signal quality:** false-suspect/false-action rate и recall против замороженного ground truth для `tunRxSilent15`, `targetNoProgress`, `lowActiveGoodput`, reconnect/RST bursts.
3. **Latency:** время от `demandStart` до обнаружения, а не просто число ticks; отдельно switch/stop/exit-wait/ready/rollback latency.
4. **Paired uplift:** разница candidate−incumbent по capability pass, first progress, stalls и resource cost с доверительным интервалом/noise band; holdout-повтор финалистов против winner's curse.
5. **Guard outcomes:** регрессии остальных enabled groups/apps и uncensored controls; глобальный QUIC/UDP lever обязан проходить collateral suite.
6. **Temporal validation:** калибровать пороги на одних днях/сессиях и проверять на последующих held-out днях/сетях. Не подгонять порог и не объявлять победу на том же маленьком наборе.
7. **Единица независимости:** отдельный episode/trial, а не 12 пятисекундных samples одной и той же минутной поломки.

Пример масштаба доказательства: если на `n` независимых негативных episodes получено 0 ложных действий, грубая 95% one-sided верхняя оценка вероятности — `≈3/n`. Для утверждения «ложное действие реже 1%» при нуле наблюдений нужно порядка **300 независимых confounder episodes**, а не 300 ticks и не три ручных прогона. Это иллюстрация того, почему первый rollout должен быть узким и opt-in.

---

## 12. Когда телеметрия НЕ должна запускать переключение

Переключение запрещено, если выполняется хотя бы одно условие:

### Недостаточна атрибуция или спрос

- Есть только aggregate TUN counters, а решение per-app/per-group.
- Нет свежего `demandActive` episode; приложение idle/paused/screen-off без declared background activity.
- `UID/GROUP/EXPOSURE = UNKNOWN`, либо целевой поток прошёл `PASSTHROUGH` и стратегия к нему не применялась.
- Trial пересёк engine run, `networkEpoch`, TUN lifetime или clock/process gap.

### Не доказана локальная и сетевая валидность

- Engine/HEV не стабильно READY, идёт switch/rollback/cascade, не закончился post-switch warmup/carryover window.
- Direct underlay controls failed, `VALIDATED=false`, captive portal/DNS failure/общий UDP failure.
- Target liveness и симптом неразличимы, поэтому честный статус — `INCONCLUSIVE`.
- Capability не поддерживается действием: TCP-only candidate против UDP call/QUIC-only path без доказанного fallback.

### Не доказан выигрыш и безопасность действия

- Мало независимых trials, противоречивые votes/outcomes, разница внутри noise band.
- Нет current-epoch lab revalidation финалиста или не доказана изоляция lab/no-TUN-loop.
- Кандидат улучшает одну группу, но есть непроверенный/выявленный вред другим активным groups/apps.
- Обнаружен вероятный активный real-time flow/call/критичная передача, а switch неатомарен и рвёт соединения.
- Нет валидного `last-good`/rollback, исчерпан switch/data/battery budget, включён cooldown после recovery, пользователь не дал opt-in.
- Текущий production здоров: **никогда не вращать стратегии по таймеру или ради фонового exploration на live users**.

При отсутствии победителя правильный путь — оставить incumbent/last-good (или явный neutral + «bypass unconfirmed» по принятой Q3-политике), а не случайно перебирать production.

---

## 13. Как выбирать кандидатов после сбора честных данных

Стартовый алгоритм должен быть детерминированным и объяснимым:

1. **Hard filter:** engine/CLI compatibility, DomainSet/target coverage, protocol capability, route/QUIC policy, valid recent launch, отсутствие known collateral failure.
2. **Per-context evidence:** отдельная статистика по `(networkProfile/transport, app, capability, effective scope class, engineRevision)` с TTL/decay после изменения окружения.
3. **Conservative score:** нижняя доверительная граница/Bayesian conservative estimate вероятности capability pass + paired uplift против incumbent. Latency, число переключений и стоимость — tie-breakers только среди прошедших capability gates.
4. **Vector, не один скаляр:** хранить capability vector и guard outcomes. Стратегия, чинящая YouTube ценой WhatsApp/General, не является глобальным победителем.
5. **Small exploration:** история выбирает порядок проверки в lab, а не заставляет production постоянно пробовать новые флаги. После подтверждённой degradation — revalidate лучшего, максимум один bounded canary, затем cooldown.
6. **Отдельные cohorts:** scripted paired experiments — для ranking; natural logs — для drift/signal discovery. Если позднее понадобится off-policy оценка обучающей политики, необходимо уже сейчас логировать logging policy, доступный candidate set и вероятности выбора действия; детерминированные «пользователь дошёл до плохого run и нажал Next» логи не дают полного support для несмещённой contextual-bandit оценки [2](https://arxiv.org/pdf/1503.02834).

**Практичный порядок включения автоматики:**

1. Сначала одна узкая capability с хорошим oracle: например, YouTube VOD / controlled browser media при известном TCP/QUIC режиме.
2. Затем Instagram feed/media и WhatsApp text/media — только после UID + exposure validation.
3. WhatsApp/Discord calls и другие real-time UDP — отдельный transport/policy проект, не побочный эффект TCP ladder.
4. Одновременный per-app strategy choice — только после UID-aware dispatch architecture; до этого ранкер выбирает одну глобальную стратегию с multi-app guard.

---

## 14. Рекомендуемая правка плана STEP-I05-4.1 → 4.3

### P0 — до реализации sampler/export

- [ ] Переименовать/определить aggregate `rx==0` как `tunRxSilent`, не app stall.
- [ ] Добавить в контракт monotonic clock, `vpnLifetimeId`, настоящий `networkEpoch`, boundary samples и switch-gap exclusion.
- [ ] Добавить immutable `feedback.event`; запретить retrospective join только к текущему `DpiFeedbackStore`.
- [ ] Добавить full-switch timestamps и structured native exit code/failure class.
- [ ] Добавить `scopeMode`, session/effective scope identity, `materializedConfigHash`, `coverage`, `validity`.
- [ ] Исправить target-scope snapshot в `PoolLadderPort`/`EngineOrchestrator` для strategy-owned `-H` и покрыть переходы тестами.
- [ ] Закрепить allowlist export: никаких `line`, `-H`, `-n` values, raw errors, URLs, tuples, SSID/cell IDs; учесть dictionary attacks на custom hashes.
- [ ] Исправить F-07 note: reset в `fini`, только 64-bit ABI, atomic reset/loads/stores, lock-free verification, lifetime token.

### P1 — до массового tester data collection

- [ ] Явные `episode` markers с `appClass + capability + workloadId` и symptom tags.
- [ ] Shadow-only UID attribution + target TCP/UDP/IP-family counters.
- [ ] ByeDPI per-run exposure counters (`DESYNC_SELECTED`, `FALLBACK_PASSTHROUGH`, error/UDP classes).
- [ ] Scripted interleaved cohort + selection provenance; natural logs хранить отдельно.
- [ ] Bundle-based bounded persistence, truncation/gap reporting, off-main-path writes.

### Gate к I06 automation

- [ ] Adversarial confounder suite и held-out shadow replay показывают измеренные error bounds по каждой поддерживаемой capability.
- [ ] Нет действий на `IDLE/INCONCLUSIVE/NETWORK_CHANGED/UNKNOWN_ATTRIBUTION/UNSUPPORTED`.
- [ ] Доказаны lab isolation/underlay/no-loop, paired superiority сверх шума и guard non-regression.
- [ ] Доказаны canary cost, rollback, cooldown/no-flapping, resource budgets, INV3/policy disclosure и пользовательский kill switch.

Если эти gates не закрыты, полезный результат I05 всё равно остаётся ценным: проект получит диагностику, измеренные negative results и доказательство, какие сигналы **не работают**. Но это не основание включать автопереключение.

---

## 15. Основные внешние источники

- Android `VpnService` — TUN semantics, underlying networks, lifecycle: [1](https://developer.android.com/reference/android/net/VpnService).
- Android `ConnectivityManager` / `getConnectionOwnerUid`: [2](https://developer.android.com/reference/android/net/ConnectivityManager); исходный AOSP change с enforcement и lookup details: [7](https://android.googlesource.com/platform/frameworks/base/+/0ac2c0945b00d7716319bc5aa86ce0b249f14cea%5E!/).
- Android network state / `NetworkCallback`: [7](https://developer.android.com/develop/connectivity/network-ops/reading-network-state).
- Android `NetworkStatsManager` (coarse buckets) и `UsageStatsManager`: [5](https://developer.android.com/reference/android/app/usage/NetworkStatsManager), [1](https://developer.android.com/reference/android/app/usage/UsageStatsManager).
- Android `SystemClock` (monotonic intervals): [1](https://developer.android.com/reference/android/os/SystemClock).
- Google QUIC deployment / Android YouTube: [4](https://research.google.com/pubs/archive/46403.pdf); YouTube ABR/QUIC fallback study: [2](https://ar5iv.labs.arxiv.org/html/2203.11977).
- Meta QUIC rollout и Instagram behavior: [2](https://engineering.fb.com/2020/10/21/networking-traffic/how-facebook-is-bringing-quic-to-billions/); Instagram Live MoQ ingest: [1](https://engineering.fb.com/2026/10/12/video-engineering/shipping-media-over-quic-at-meta-scale-for-instagram-live-ingest/).
- WhatsApp Encryption Overview (Noise Pipes): [1](https://community.sinch.com/sybase/attachments/sybase/WhatsApp/43/1/WhatsApp%20Encryption%20Overview%20WhitePaper.pdf); official WhatsApp proxy FAQ (chat TCP vs VoIP): [1](https://github.com/whatsapp/proxy/blob/main/FAQ.md).
- RFC 9001 (QUIC Initial visibility): [1](https://www.rfc-editor.org/rfc/rfc9001.html); RFC 9849 (ECH): [3](https://www.rfc-editor.org/rfc/rfc9849.html).
- Google Play `VpnService` policy — disclosure/consent при сборе данных через VPN: [2](https://support.google.com/googleplay/android-developer/answer/12564964?hl=en). Даже при local-only архитектуре и user-initiated clipboard export UI должен ясно объяснять, какие метаданные обрабатываются и что именно копируется.
