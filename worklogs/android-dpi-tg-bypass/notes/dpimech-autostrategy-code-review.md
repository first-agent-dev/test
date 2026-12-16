# DPIMech Android: как устроен автоподбор стратегий и что он меняет в нашем I05/I06 research

**Проверенный upstream:** `halilkhrmn/dpimech-android`, `main`, commit [`6b25a094a99a5f90b2ca263963444af60e3d5671`](https://github.com/halilkhrmn/dpimech-android/tree/6b25a094a99a5f90b2ca263963444af60e3d5671) (2026-12-09).  
**Наш baseline:** `first-agent-dev/test @ b2d7b5445d67c469d0a6d1b1ee14c1fe0e77913a`.  
**Связанный наш документ:** `I05-slice4-android-telemetry-research.md`.

> В HEAD нашего репозитория отдельного tracked-файла `research-dpimech-android.md` нет. В `notes/review-i05-plan-readiness-zapret-byedpi-2026-12-10.md`, §4 он назван **приложенным** документом; там сохранены его главные выводы и выборочная проверка. Тот review ссылается ровно на тот же upstream commit `6b25a094…`, который проверен теперь непосредственно по полному checkout.

## Уровень доказанности

- **КОД ПРОСМОТРЕН:** production auto-strategy path, `LabRunner`, `SiteCheck`, `QuickCheck`, `Watchdog`, `NetworkIdentity`/`NetworkInfo`, per-network/per-site profile model, command builder, process launcher, persistence, unit/integration tests и CI.
- **ЛОКАЛЬНЫЙ HOST-ЭКСПЕРИМЕНТ ВЫПОЛНЕН:** поведение `SSLSocket` без hostname verification на JDK 21 (§5.2).
- **ТЕСТЫ UPSTREAM ПРОЧИТАНЫ, НО ЛОКАЛЬНО НЕ ЗАВЕРШЕНЫ:** Gradle-попытка была остановлена по timeout через 300 s ещё во время Kotlin DSL configuration `:app`; тестовые задачи не запускались. Это не failure тестов проекта.
- **НЕ ПРОВЕРЯЛОСЬ НА ANDROID/ТЕЛЕФОНЕ:** APK, Nothing Phone (3a), реальные DPI, смена Wi-Fi/LTE во время auto-run, YouTube/Instagram/WhatsApp QoE.
- Ниже возможные race-conditions выведены из control flow в исходниках и помечены именно как **code-derived defects**, а не наблюдённые на устройстве сбои.

---

## 1. Короткий вердикт

У DPIMech действительно есть production-контур автоматического выбора стратегии, и по умолчанию `autoStrategy=true`.

Но это **не пассивный детектор деградации приложений** и не адаптивный контроллер, который замечает, что YouTube «закрутил колёсико», и подбирает другой bypass.

Это более простая и практичная схема:

> **Новый/неизвестный provider key → активный synthetic HTTPS Lab в отдельных временных ByeDPI-процессах → повторные раунды для top-5 → запоминание победителя для сети → restart production engine на том же SOCKS5-порту.**

Это одновременно:

1. **Подтверждает наш I06 research:** без root реально организовать out-of-band Lab вне TUN, оставив текущий bypass работать во время испытаний.
2. **Подтверждает критику aggregate `Δrx==0`:** DPIMech использует HEV counters только для графика/уведомления и не принимает по ним решений о смене стратегии.
3. **Не снимает проблему app-level oracle:** их «сайт открылся» означает собственный Java TLS + HTTP/1.1 `GET /`, а не YouTube playback, Instagram Reels, WhatsApp Noise/call или Chrome QUIC.
4. **Даёт важное дополнение к моему предыдущему отчёту:** DPIMech умеет компоновать **разные стратегии для разных сайтов в одном ByeDPI-процессе** через host-scoped groups и `-A n`. Для YouTube/Instagram/браузерных доменов это промежуточная архитектура, которая может отложить сложный per-UID dispatcher. Для Noise/QUIC/одинаковых доменов у разных UID она не решает проблему.
5. **Показывает, почему нельзя сразу копировать auto-actuation:** у их state machine нет network/profile generation token, controls не управляют допуском результата, post-switch ping не делает rollback, а TLS probe не включает hostname verification.

Правильное отношение: **взять архитектурный каркас и несколько хороших инженерных решений, но не переносить их evaluator и actuation без усиления.**

---

## 2. Три разных механизма, которые легко перепутать

| Механизм | Что проверяет | Что делает при сбое | Выбирает ли новую стратегию |
|---|---|---|---|
| **Watchdog** | Child process жив; раз в 20 s локальный SOCKS5 greeting на `127.0.0.1` | После 2 неудач перезапускает **тот же** `ciadpi` с теми же args; >5 restart за 10 min → give up | **Нет** |
| **Периодический Ping** | До 6 profile probes через production SOCKS5; первый через 3 s, далее раз в 5 min | Только обновляет `EngineStats.ping`, notification и log | **Нет** |
| **Automatic strategy** | До 6 probes через временные candidate `ciadpi` на новой сети | Запускает Lab, сохраняет best confirmed и переключает production | **Да** |

Источники: [`Watchdog.kt`](https://github.com/halilkhrmn/dpimech-android/blob/6b25a094a99a5f90b2ca263963444af60e3d5671/core/src/main/kotlin/io/github/halilkhrmn/dpimech/core/Watchdog.kt#L10-L47), [`Socks5.greets()`](https://github.com/halilkhrmn/dpimech-android/blob/6b25a094a99a5f90b2ca263963444af60e3d5671/core/src/main/kotlin/io/github/halilkhrmn/dpimech/core/Socks5.kt#L12-L23), [`startWatchdog()`](https://github.com/halilkhrmn/dpimech-android/blob/6b25a094a99a5f90b2ca263963444af60e3d5671/engine/src/main/kotlin/io/github/halilkhrmn/dpimech/engine/BypassVpnService.kt#L238-L267), [`pingNow()`](https://github.com/halilkhrmn/dpimech-android/blob/6b25a094a99a5f90b2ca263963444af60e3d5671/engine/src/main/kotlin/io/github/halilkhrmn/dpimech/engine/BypassVpnService.kt#L588-L625), [`maybeAutoStrategy()`](https://github.com/halilkhrmn/dpimech-android/blob/6b25a094a99a5f90b2ca263963444af60e3d5671/engine/src/main/kotlin/io/github/halilkhrmn/dpimech/engine/BypassVpnService.kt#L449-L496).

Следствие: **деградация на уже известной сети сама по себе автоподбор не запускает**. Даже если периодический ping стал `0/6`, код лишь запишет это в UI/log. Watchdog при живом SOCKS5 event loop тоже ничего не сделает: greeting вообще не открывает удалённое соединение.

---

## 3. Полный путь автоподбора

```text
ConnectivityManager.registerDefaultNetworkCallback
  └─ NetworkIdentity observes DPIMech UID's non-VPN default network
       ├─ cellular: key = mobile:<MCC+MNC> immediately
       └─ after optional ipwho.is: key = AS<asn> (or name:<provider>)
            │
            ▼
BypassVpnService.watchNetwork()
  ├─ switchStrategyFor(key)
  │    └─ if Profile.perNetwork[key] exists → restart engine with remembered entry
  └─ maybeAutoStrategy(key, knownIsp)
       │ gates: p.bypass && autoStrategy && !stopping
       │        && key !in p.perNetwork && autoTested.add(key)
       │        && probes.nonEmpty && no living autoRun
       ▼
LabRunner.run(repeats = 1, parallel = 4)
  1. Direct baseline: 1 HTTPS probe per host (result is stored/shown, not an admission gate)
  2. Quick round: standard ByeDPI set, up to 4 fresh child engines concurrently,
     1 fresh SOCKS5h → TCP → TLS → HTTP/1.1 request per host per strategy
  3. Rank quick results: confirmed=false for all, then success rate, then lower avgMs
  4. Take top 5; for each start another fresh engine and do 3 more rounds per host
  5. confirmed=true iff every quick and every extra request succeeded
  6. Final rank: confirmed → success rate → lower avgMs
       │ auto accepts ONLY best.confirmed
       ▼
profile.withStrategy(winner, key)
  ├─ changes profile's default strategy AND perNetwork[key]
  ├─ EngineEvents.StrategyLearned → DpimechApp saves profiles.json
  └─ switchStrategyFor(key)
       ├─ stops old ciadpi, starts new one on same port (TUN stays open)
       └─ schedules Ping after 3 s — observation only, no rollback
```

Ключевые участки: [`watchNetwork()` / `switchStrategyFor()`](https://github.com/halilkhrmn/dpimech-android/blob/6b25a094a99a5f90b2ca263963444af60e3d5671/engine/src/main/kotlin/io/github/halilkhrmn/dpimech/engine/BypassVpnService.kt#L403-L447), [`maybeAutoStrategy()`](https://github.com/halilkhrmn/dpimech-android/blob/6b25a094a99a5f90b2ca263963444af60e3d5671/engine/src/main/kotlin/io/github/halilkhrmn/dpimech/engine/BypassVpnService.kt#L454-L496), [`LabRunner.run()`](https://github.com/halilkhrmn/dpimech-android/blob/6b25a094a99a5f90b2ca263963444af60e3d5671/core/src/main/kotlin/io/github/halilkhrmn/dpimech/core/LabRunner.kt#L45-L104), [`Profile.withStrategy()`](https://github.com/halilkhrmn/dpimech-android/blob/6b25a094a99a5f90b2ca263963444af60e3d5671/core/src/main/kotlin/io/github/halilkhrmn/dpimech/core/Profile.kt#L87-L94), [`DpimechApp` persistence](https://github.com/halilkhrmn/dpimech-android/blob/6b25a094a99a5f90b2ca263963444af60e3d5671/app/src/main/kotlin/io/github/halilkhrmn/dpimech/DpimechApp.kt#L72-L78).

### 3.1. Размер эксперимента

Во встроенном snapshot стандартный ByeDPI-пул содержит **12 стратегий**; community list в auto-run не используется. Кэшированный обновляемый standard list может отличаться.

При `N=12`, `P≤6`, auto `repeats=1`, `CONFIRM_TOP=5`, `CONFIRM_ROUNDS=3`:

- baseline: `P` запросов — до 6;
- quick: `N × P` — до 72;
- confirmation: `5 × P × 3` — до 90;
- **максимум 168 HTTPS-запросов** за один auto-run, плюс до 17 запусков `ciadpi` (12 quick + 5 confirm), причём одновременно работают до 4 candidate engines.

В ручной Lab `repeats=2`: до **246 запросов** на один набор probes; режим «Each site separately» повторяет полный Lab для каждого сайта.

Каждая проба читает ответ до 16 KiB или EOF (плюс возможный последний 4 KiB buffer). Жёсткого общего monotonic deadline у одной `SiteCheck` нет: есть 5 s connect/per-read timeout, а `LabRunner` ждёт host future до 10 минут.

### 3.2. Тонкость ранжирования

Комментарий говорит: `confirmed → success rate → speed`. Но для любого `confirmed=true` по определению `ok == total`, то есть `rate == 1000`.

**Поэтому среди confirmed finalists победителя фактически выбирает только минимальный `avgMs`.** Success rate различает лишь неподтверждённые/частично успешные результаты; auto такие результаты вообще не принимает.

ISP recommendation не даёт score bonus: [`IspLookup.markRecommended()`](https://github.com/halilkhrmn/dpimech-android/blob/6b25a094a99a5f90b2ca263963444af60e3d5671/core/src/main/kotlin/io/github/halilkhrmn/dpimech/core/IspLookup.kt#L45-L48) только переставляет named presets в начало очереди.

---

## 4. Что сделано хорошо и стоит перенять концептуально

### 4.1. Разделение process liveness и strategy fitness

Watchdog проверяет только живость event loop и делает bounded restart той же конфигурации, сохраняя TUN и порт. Это правильное разделение:

- «engine завис» ≠ «стратегия больше не обходит DPI»;
- локальный restart не должен записываться как 👎 кандидата;
- restart loop ограничен circuit breaker `5 / 10 min`.

### 4.2. Изолированные short-lived candidate engines

[`Ciadpi`](https://github.com/halilkhrmn/dpimech-android/blob/6b25a094a99a5f90b2ca263963444af60e3d5671/engine/src/main/kotlin/io/github/halilkhrmn/dpimech/engine/Ciadpi.kt#L14-L67) запускает упакованный `libciadpi.so` как отдельный child process из `nativeLibraryDir`:

- глобальные переменные ByeDPI не делятся между production и кандидатами;
- crash кандидата не роняет VPN process;
- каждый quick/confirmation round получает чистый engine state/cache;
- listener создаётся на ephemeral local port и закрывается через `AutoCloseable`;
- собственный UID DPIMech исключён из его VPN, поэтому сокеты production/lab engines не зацикливаются через TUN;
- во время Lab production продолжает обслуживать пользователя на incumbent.

Это прямое инженерное подтверждение предложенного в нашем research изолированного lab path. Для нашего проекта способ запуска нескольких processes нужно отдельно проверить на Nothing Phone (3a), SELinux/16 KiB page configuration и нашей packaging model — у нас другая engine ownership architecture.

### 4.3. Проба глубже, чем один TLS handshake

[`SiteCheck`](https://github.com/halilkhrmn/dpimech-android/blob/6b25a094a99a5f90b2ca263963444af60e3d5671/core/src/main/kotlin/io/github/halilkhrmn/dpimech/core/SiteCheck.kt#L31-L77):

- каждый раз создаёт новое TCP/TLS-соединение — важно для ByeDPI `-R`, который по умолчанию может обрабатывать только первый request на соединении;
- передаёт hostname в SOCKS5 как domain (`socks5h`), а не заранее resolved IP;
- явно задаёт SNI;
- отправляет HTTP request;
- читает до 16 KiB/EOF, чтобы поймать DPI, который пропускает ClientHello, но режет соединение на первых килобайтах ответа;
- отбрасывает ответ, не начинающийся с `HTTP/`.

Это разумный **TCP/HTTPS reachability probe** для первичного отсева заведомо неработающих стратегий.

### 4.4. Двухстадийная проверка и запрет «lucky one-shot» для auto

Сначала дешёвый quick round всех кандидатов, затем три дополнительных round только для top-5. Auto требует 100% успехов на quick + confirmation. Это не статистическое доказательство превосходства, но лучше, чем переключаться после единственного удачного TLS handshake.

Одновременно `autoTested` и `perNetwork` не дают крутить полный Lab бесконечно на каждом callback.

### 4.5. Per-site composition внутри одного ByeDPI

Это наиболее интересное **дополнение** к предыдущему сравнению.

[`ByeDpiCommand.build()`](https://github.com/halilkhrmn/dpimech-android/blob/6b25a094a99a5f90b2ca263963444af60e3d5671/core/src/main/kotlin/io/github/halilkhrmn/dpimech/core/ByeDpiCommand.kt#L57-L100) материализует:

```text
--hosts site-A.txt <strategy A groups> -A n
--hosts site-B.txt <strategy B groups> -A n
<default profile strategy, optionally scoped to profile hostlist>
[implicit empty catch-all if every group is host-limited]
```

ByeDPI выбирает первую группу, чей hostlist совпал. Поэтому YouTube и Instagram могут получить разные стратегии в одном engine без второго listener и без UID dispatcher.

Ограничения:

- в DPIMech этот результат создаёт **ручная** Lab «Each site separately»; background auto меняет только profile default, не `siteStrategies`;
- работает только там, где ByeDPI способен классифицировать поток по TLS SNI/HTTP Host;
- не решает WhatsApp Noise, ECH без видимого inner SNI, QUIC/UDP media и различие двух UID на одном домене;
- overlapping packs, лимиты argv/групп, strategy-owned `-H` и engine-auto triggers требуют typed composition contract.

Наш pinned ByeDPI `e2684772…` поддерживает `--hosts` и разделение групп `-A n` (`main.c:897-944`), так что **сама идея совместима**, хотя реализацию DPIMech под их более новый gitlink `97bdf6b…` нельзя копировать как drop-in.

---

## 5. Где их механизм не доказывает то, что обещает

### 5.1. Oracle измеряет свой HTTPS client, не целевое приложение

Пробы берутся из [`domains.json`](https://github.com/halilkhrmn/dpimech-android/blob/6b25a094a99a5f90b2ca263963444af60e3d5671/core/src/main/resources/strategies/domains.json):

| Профиль | Что реально проверяется | Чего это не доказывает |
|---|---|---|
| **YouTube** | Pack probes: `www.youtube.com`, `youtube.com`, `youtu.be`, `i.ytimg.com`, `yt3.ggpht.com`, `youtubei.googleapis.com`, `redirector.googlevideo.com`. Auto делает `.take(6)` и **отбрасывает `redirector.googlevideo.com`** ([lines 42–63](https://github.com/halilkhrmn/dpimech-android/blob/6b25a094a99a5f90b2ca263963444af60e3d5671/core/src/main/resources/strategies/domains.json#L42-L63)) | Не проверяет `googlevideo` media sustained throughput, cold player start, ABR stalls, seek/quality. Java HTTP/1.1 ≠ native app QUIC/HTTP stack. `blockQuic=false` по умолчанию, поэтому production app может остаться на QUIC, который TCP-стратегия не обрабатывает |
| **Instagram** | Только `GET /` на `www.instagram.com` и `instagram.com` ([lines 122–139](https://github.com/halilkhrmn/dpimech-android/blob/6b25a094a99a5f90b2ca263963444af60e3d5671/core/src/main/resources/strategies/domains.json#L122-L139)) | Не проверяет GraphQL/API fresh feed, `cdninstagram.com` media, Reels playback, upload, Live/QUIC |
| **WhatsApp** | Только `www.whatsapp.com` и `web.whatsapp.com` ([lines 245–260](https://github.com/halilkhrmn/dpimech-android/blob/6b25a094a99a5f90b2ca263963444af60e3d5671/core/src/main/resources/strategies/domains.json#L245-L260)) | Не проверяет Noise chat channel, message ack, media upload/download или call setup/UDP media |
| **Browser** | Ближе к реальности для простого HTTPS navigation, но это Conscrypt/Java HTTP/1.1 с Chrome-like User-Agent | Другой TLS ClientHello/fingerprint, нет HTTP/2, HTTP/3, ECH, browser cache/Service Worker и multi-tab mixing |

Особенно нагляден WhatsApp:

- если production `domainFilter=true`, Noise без TLS SNI/HTTP Host попадёт в пустую catch-all и **не получит desync вообще**, хотя Lab выберет «рабочую» стратегию по веб-сайтам;
- если `domainFilter=false` (так создают Wizard/Editor), TCP-стратегия применится шире, включая Noise, но Lab всё равно не проверял, помогает она chat или вредит ему и другим приложениям.

То есть результат Lab корректно называть **`HTTPS_PROBE_REACHABLE`**, но нельзя автоматически поднимать его до `YOUTUBE_HEALTHY`, `WHATSAPP_HEALTHY` и т. п.

### 5.2. Подтверждённый дефект probe: нет hostname verification

В `SiteCheck.measure()` задаётся:

```kotlin
s.sslParameters = s.sslParameters.apply { serverNames = listOf(SNIHostName(host)) }
s.startHandshake()
```

Но не задаётся `endpointIdentificationAlgorithm = "HTTPS"` и не вызывается `HostnameVerifier`. При этом их собственный [`DotClient.kt:73`](https://github.com/halilkhrmn/dpimech-android/blob/6b25a094a99a5f90b2ca263963444af60e3d5671/core/src/main/kotlin/io/github/halilkhrmn/dpimech/core/DotClient.kt#L73) уже использует правильный параметр.

Android прямо предупреждает: **`SSLSocket` сам не выполняет hostname verification** [2](https://developer.android.com/privacy-and-security/security-ssl); Conscrypt включает её через endpoint identification [1](https://github.com/google/conscrypt/blob/master/IMPLEMENTATION_NOTES.md).

Локальный воспроизводимый JDK 21 test:

- server certificate: `CN/SAN=other.test`;
- peer host и SNI: `blocked.target`;
- trust manager доверяет сертификату;
- default `SSLParameters` → handshake и HTTP response **приняты**;
- `endpointIdentificationAlgorithm="HTTPS"` → handshake **отклонён**.

Следствие для DPI oracle: перехватчик/блок-страница с **валидно подписанным сертификатом на другое имя** может быть признана «сайт открылся», если ответ начинается с `HTTP/`. Обычный self-signed block cert отсеется цепочкой доверия, но комментарий «certificate error (block pages) counts as closed» во всех случаях неверен.

Дополнительно `SiteCheck` не разбирает HTTP status: `403/404/500` считаются достижимостью. Для транспортного probe это допустимо, если явно так названо, но не для app health.

### 5.3. `avgMs` — не TTFB и не handshake; он смещает выбор победителя

Наш старый review уже отметил проблему `avgMs`. Полный код делает её ещё существеннее:

1. `SiteCheck.measure()` записывает `handshake` сразу после `startHandshake()`, затем читает тело и в конце возвращает это число.
2. Но `LabRunner.checkSites()` вызывает `opens()` → Boolean и независимо оборачивает **весь** `measure()` в `System.nanoTime()`.
3. Поэтому:
   - **Lab `avgMs`** = TCP + TLS + отправка GET + чтение до 16 KiB/EOF, хотя `Lab.kt:24` называет это mean time to first response byte;
   - **QuickCheck `directMs/bypassMs` и Ping** = числовое значение handshake time, хотя успех определяется только после чтения ответа.
4. Пробы разных кандидатов могут получить разный HTTP status/размер/redirect. Короткий error/redirect response с быстрым EOF даст меньший `avgMs`, чем реальный ответ, который дочитали до 16 KiB.
5. А среди confirmed candidates `rate` у всех одинаковый, поэтому **именно этот смешанный timing выбирает победителя**.

Нужны отдельные typed fields: `connectMs`, `tlsHandshakeMs`, `ttfbMs`, `readToDeadlineOrSampleMs`, `bytesRead`, `httpStatusClass`, `terminalReason`, единый monotonic deadline. Скорость следует сравнивать только на одинаковом fixture и одинаковом критерии completion.

### 5.4. Baseline не является control gate

`LabRunner` выполняет direct baseline первым, но затем не использует его для admission:

- `LabResult.best()` явно исключает baseline и выбирает среди кандидатов;
- если **все сайты уже открываются напрямую**, auto всё равно выберет fastest confirmed bypass и переключится на него;
- нет независимого uncensored direct underlay control;
- нет uncensored through-path control, который обнаружил бы collateral damage самой стратегии;
- transient target/server/CDN outage и общий сбой сети не получают typed `INCONCLUSIVE` протокола.

При этом сам `QuickCheck` у них устроен лучше: если direct открылся, verdict=`OPEN` («nothing to do»). Этот принцип стоит перенести и в auto Lab.

Важно сохранить различие из нашего research: **direct failure заблокированной цели — ожидаемый censorship baseline**, а не признак мёртвого сервера. Для generic network failure нужны другие, uncensored controls.

### 5.5. Lab action не равен production action

Даже для одинакового `StrategyEntry` окружение различается:

| Аспект | Lab | Production |
|---|---|---|
| Путь | DPIMech UID → SOCKS5 → temporary ciadpi | App UID → TUN → optional PacketFilter → HEV/lwIP → production ciadpi |
| Domain filter | `LabRunner` вызывает `ByeDpiCommand.Request(..., hostlist)` с default `domainFilter=false`. Для 12 standard presets без `{hostlist}` созданный `lab-PORT.txt` вообще не попадает в argv | Зависит от профиля; Wizard/Editor задают `false`, но `Profile` default и часть creation paths — `true` |
| DNS | Candidate получает hostname через SOCKS5h и разрешает его внутри ciadpi/system path | По умолчанию `encryptedDns=true`: PacketFilter отвечает приложению через выбранный DoH/DoT с fallback |
| QUIC | Проба всегда TCP/TLS | `blockQuic=false` по умолчанию; при включении UDP/443 глобально drop-ается для routed apps |
| Per-site groups | Не воспроизводятся | Могут менять group selection/default fallback |
| Клиент/MTU/UID | Java TLS, DPIMech UID, без HEV/MTU app path | Официальное приложение, свой TLS/QUIC stack, MTU/lwIP/UID routing |

Для одного TLS SNI scoped/unscoped операция часто совпадёт, поэтому Lab полезен как prefilter. Но **collateral risk и production applicability не доказаны**, а `materializedConfigHash` Lab и production могут отличаться.

### 5.6. Code-derived race: нет network/profile generation

Это самый опасный недостаток их production auto state machine.

`cancelled` проверяет только:

```kotlin
stopping || profile?.id != p.id
```

А перед применением результата — только `profile?.id == p.id`. Не проверяются:

- текущий `NetworkIdentity.networkKey`;
- Android `Network` / network epoch;
- revision профиля, DNS/QUIC/scope settings;
- restart того же `profile.id`;
- ручной выбор стратегии пользователем после старта auto-run.

**Сценарий A — сеть сменилась во время Lab:**

1. Auto начат для `key=A`.
2. Телефон перешёл на `B`; `watchNetwork()` переключает/запускает логику для B, но старый auto-run не отменяется.
3. Поздние probes могут уже идти через новый default network — единый trial смешан.
4. Старый auto завершается, записывает winner в `perNetwork[A]` и вызывает `switchStrategyFor(A)`.
5. `switchStrategyFor(A)` не сверяет A с текущей сетью и может перезапустить production на стратегии для A, пока фактически активна B.

**Сценарий B — mobile key меняется после ASN lookup:**

1. Cellular сразу даёт `mobile:MCCMNC` и может запустить Lab.
2. Позже `ipwho.is` даёт `AS…`; это уже другой `networkKey` в том же физическом подключении.
3. Если для AS была сохранённая стратегия, сервис может переключиться на неё, а затем завершившийся `mobile:` Lab способен снова переключить engine на свой результат.

**Сценарий C — restart/редактирование того же профиля:**

`startEngine()` вызывает `stopEngine()` (`stopping=true`) и сразу продолжает старт (`stopping=false`). Старый daemon `autoRun` не join-ится и не получает generation token. Если новый запуск имеет тот же `profile.id`, старый run может не заметить короткий `stopping` либо всё равно пройти финальную проверку по id и перезаписать более свежий ручной выбор/настройки.

Их fix #48 (`616004a`) закрыл падение после destroy и применение результата к **другому** profile id, но не эти same-id/network-epoch случаи.

### 5.7. `autoTested` съедает попытку до проверки busy/probes

Порядок в `maybeAutoStrategy()`:

```kotlin
... || !autoTested.add(networkKey)) return
val probes = p.probes.take(6)
if (probes.isEmpty() || autoRun?.isAlive == true) return
```

Если key появился без probes или пока жив предыдущий `autoRun`, key уже добавлен в `autoTested`, хотя испытание не запускалось. Повторного события может не быть.

Если Lab закончился `nothing reliable found` из-за временного outage, key также остаётся в `autoTested` до restart/смены профиля. Это защищает от loop, но является грубым one-shot suppression, а не typed cooldown с причиной и повтором после recovery.

Обратная сторона: сохранённая `perNetwork` стратегия не имеет TTL и не revalidate-ируется при возвращении в сеть.

### 5.8. Нет canary/rollback и guard активных потоков

После Lab:

1. winner сначала сохраняется в profile/perNetwork;
2. `switchStrategyFor()` заранее меняет `engineArgs` и `strategy`;
3. `restartEngine()` останавливает старый engine и только потом запускает новый;
4. при неудаче start старого уже нет, rollback не выполняется — watchdog повторяет запуск тех же новых args;
5. через 3 секунды ping только обновляет UI.

TUN остаётся открытым, но остановка старого SOCKS5 engine рвёт существующие через него соединения. Нет проверки активного WhatsApp/Discord call, upload или playback, нет drain/atomic listener swap и свежего target-demand canary.

### 5.9. Эксперимент подвержен contention и selection bias

- До 4 кандидатов и их hosts испытываются одновременно на одном телефоне/радиоканале. Они конкурируют друг с другом за CPU/DNS/WAN, что особенно искажает `avgMs` на LTE.
- Порядок не рандомизирован; finalists не чередуются с incumbent в interleaved pairs.
- Top-5 отбираются по шумному quick timing, затем получают больше замеров — winner's curse/noise band не оцениваются.
- Ручная `LabController` и service `autoRun` имеют независимые locks: пользователь может запустить ручную Lab параллельно с auto и получить до 8 candidate engines. QuickCheck также отдельный.
- В standard set уже есть 2 пресета с engine-native `-A t,r,s`; они могут менять desync group внутри одного run. Для пользователя это допустимый составной preset, но «какая именно операция сработала» без engine exposure counters неизвестно. Наш V1 осознанно исключает такие trigger-пресеты из-за attribution.

### 5.10. Auto-run не формирует пригодный для обучения журнал

`LabHistory` сохраняет последние 5 **ручных** runs на профиль через `LabController`. `maybeAutoStrategy()` вызывает `LabRunner` напрямую и в `LabHistory` не пишет: остаются progress и итоговая строка EngineLog с именем/key/`ok/total`.

Нет структурированных:

- snapshot всех candidates/results auto-run;
- network epoch и network key at start/end;
- exact production vs lab config hashes;
- DNS/QUIC/scope/engine/catalog revisions;
- exposure, app/UID, capability и invalid reasons;
- selection policy/propensities для будущей off-policy оценки.

Поэтому их механизм — **операционная эвристика**, а не замена нашему I05 telemetry dataset.

### 5.11. Приватность и фоновые бюджеты

- `autoStrategy=true`, `providerLookup=true` по умолчанию; после Wizard на новой сети приложение обращается к `ipwho.is`, который видит IP. Это раскрыто в README и отключается.
- Если provider lookup выключен, Wi-Fi имеет `networkKey=null`: ни per-network memory, ни background auto на Wi-Fi не работают; cellular может использовать `mobile:MCCMNC` offline.
- ASN — полезный coarse pooling realm, но две точки одного ISP могут различаться DNS/captive portal/IPv6/local shaping. У DPIMech provider key одновременно служит history bucket и trigger identity; нам лучше разделить `providerRealm`, локальный opaque `networkProfile` и быстрый `networkEpoch`.
- Periodic Ping работает каждые 5 минут, пока включён bypass, даже без явного app demand; stats читаются каждую секунду, notification обновляется каждые 5 секунд. Для auto decisions это не используется, но копировать такой фоновый расход в telemetry без замера battery/radio cost не следует.

---

## 6. Сравнение с нашим предыдущим research

| Вопрос | Наш I05/I06 research | Что показывает DPIMech | Обновлённый вывод |
|---|---|---|---|
| Passive TUN counters | Нужны для контекста/диагностики, не app stall oracle | Counters только для chart/notification | **Подтверждено** |
| Out-of-band active Lab | Вынесена в I06; self-probe не покрывает TUN | Реализована через child `ciadpi` processes вне TUN, production остаётся на incumbent | **Реализуемость подтверждена**, но это engine+HTTPS prefilter |
| Триггер | Подтверждённая capability degradation / revalidation, не только смена сети | В основном новый неизвестный provider key + возврат к remembered key | Их триггер проще и безопаснее timer exploration, но **не реагирует на поломку на той же сети** |
| Controls | Direct underlay + through-path uncensored + strategic incumbent | Только direct baseline самих targets, не участвует в gate | Наши controls необходимы; добавить их `OPEN` direct-first gate |
| Outcome | Typed capability outcome + coverage/validity/INCONCLUSIVE | Boolean HTTPS `/` + `ok/total` + смешанный `avgMs` | Их outcome пригоден только как `HTTPS_PROBE_REACHABLE` |
| Timing | Monotonic staged metrics | `nanoTime` есть, но Lab/QuickCheck/Ping означают разные величины; wall time в stats/history | Не переносить `avgMs` как reward |
| Network context | `networkProfile` для pooling + `networkGeneration` для invalidation | AS/MCCMNC key, без epoch; key мигрирует после lookup | Разделить **providerRealm / localProfile / epoch** |
| Experiment isolation | Immutable run/switch/network identity | Проверка только `profile.id`, нет same-id generation | Наш `runId/switchOpId/episodeId/generation` обязателен |
| Selection | Randomized/interleaved finalist vs incumbent, noise band/TIE | Parallel fixed-order quick + top-5 confirmation, fastest confirmed wins | Top-K confirmation взять как **screening**, не как финальный доказательный протокол |
| Actuation | Один guarded canary + rollback + cooldown | Сразу restart, ping без rollback, нет active-call guard | Их actuation напрямую не брать |
| Несколько приложений/групп | Per-UID разные стратегии требуют dispatcher | Per-site multi-group в одном ByeDPI уже реализованы для host-scoped трафика | **Дополнение:** сначала рассмотреть per-DomainGroup composer; UID dispatcher нужен не всегда |
| WhatsApp / QUIC | Отдельные Noise/UDP capabilities и exposure | WhatsApp probes = web sites; QUIC = optional global drop, off by default | Наши ограничения подтверждаются особенно наглядно |
| Dataset | Append-only I05 events, provenance, censored export | Auto результаты не попадают даже в `LabHistory` | DPIMech не заменяет I05 telemetry |

### Что именно я скорректировал бы в своём предыдущем отчёте

1. **Per-site composition заслуживает отдельного места в I06.** Я верно разделил App UID и Domain Group, но не развёртывал возможность назначить разные стратегии нескольким Domain Groups внутри одного ByeDPI. Для YouTube + Instagram + browser sites это потенциально более дешёвый путь, чем сразу строить per-UID multi-engine dispatcher.
2. **Network identity лучше сделать трёхслойной:** необязательный coarse `providerRealm` (AS/operator), privacy-safe local `networkProfileId`, обязательный `networkEpoch`. Одного AS для invalidation недостаточно, а требовать внешний lookup для любой Wi-Fi памяти — плохой trade-off для INV3.
3. **Two-stage Lab screening — хороший практический механизм бюджета.** Его можно сохранить, заменив финальный «fastest avgMs wins» на interleaved finalist/incumbent validation и явный `NO_WINNER`.

---

## 7. Как адаптировать механизм для нашего проекта

### Оставить в I05

- Shadow-only append-only telemetry, исправление provenance/F-07, network epoch, immutable vote/trial events.
- Не переносить DPIMech auto-actuation в slice4.
- Журналировать будущие Lab trials с `selectionReason` и candidate set, чтобы manual/wizard/auto cohorts не смешивались молча.

### Перенять в I06 как усиленный `LabOrchestrator`

1. **Immutable `LabRunContext`:**

   ```text
   labRunId, profileId + profileRevision, serviceGeneration,
   networkEpoch, localNetworkProfile, optionalProviderRealm,
   targetGroup/capability/workload, probeSetRevision,
   strategyCatalogRevision, engineRevision,
   exactMaterializedConfigHash, scope/DNS/QUIC/routePolicyHash,
   incumbentStrategyHash, selectionPolicy, monotonicStart
   ```

2. **Global single-flight scheduler:** manual Wizard/Lab, QuickCheck и background auto делят один admission/budget controller. Смена network epoch, profile revision, service generation или явный user choice отменяет run; финальный commit повторно проверяет весь token, а не только `profile.id`.
3. **Привязка к underlay:** либо явно открывать probe sockets через captured `Network`, либо доказать эквивалентный protected/outside-VPN path; при потере этого Network закрыть run как `NETWORK_CHANGED`.
4. **Typed probe с корректным TLS:**
   - `endpointIdentificationAlgorithm="HTTPS"` + Android-тест wrong-SAN certificate;
   - общий monotonic deadline, а не только per-read timeout;
   - свежее соединение и SOCKS5h;
   - отдельные connect/TLS/TTFB/sample-read timings, bytes/status/terminal class;
   - честный verdict `HTTPS_PROBE_REACHABLE`, не `APP_HEALTHY`.
5. **Control gates до ранжирования:**
   - если target уже `OPEN` напрямую — bypass для него не нужен;
   - failed independent underlay/DNS/uncensored controls → `GENERIC_NETWORK_FAILURE/INCONCLUSIVE`, не штраф кандидатам;
   - through-path uncensored control → collateral guard.
6. **Две стадии:**
   - screening ограниченного eligible pool без внутренних `-A` triggers в V1;
   - finalists + incumbent в randomized/interleaved повторениях на одном epoch;
   - низкий/нулевой candidate parallelism для timing-sensitive сравнения либо параллелизм только для binary reachability screening;
   - `TIE/NO_WINNER`, если uplift внутри noise band.
7. **Exact-action materialization + exposure:** Lab должен знать, какой scope/DNS/QUIC/per-site composition будет применён в production, а ByeDPI summary — попал ли flow под desync.
8. **Guarded canary:** сохранять incumbent/last-good; применять winner только при отсутствии критичного real-time flow; проверять свежий target demand + controls; при failure откатываться и включать typed cooldown.
9. **Capability layer поверх generic HTTPS prefilter:**
   - YouTube media/playback/seek и QUIC-vs-TCP policy;
   - Instagram API/feed/media/upload/Live отдельно;
   - WhatsApp paired message/media/call и Noise exposure;
   - browser controlled navigation/download/web-video.

### Отдельный кандидат на design spike: per-DomainGroup composer

До построения per-UID dispatcher проверить на нашем pinned engine:

- композицию `YouTube → strategy A`, `Instagram → strategy B`, остальное → incumbent/passthrough через host-scoped groups + `-A n`;
- precedence при overlapping groups;
- запрет/нормализацию strategy-owned `-H`;
- отсутствие trigger-bearing `-A` в V1;
- caps на число групп, argv/hostlist size и max connections;
- явную empty-selection/ALL_TCP семантику;
- telemetry group/exposure ID для каждого соединения.

Это может дать большую часть пользы «разные стратегии для разных сервисов» без усложнения data path. Noise/QUIC/per-UID случаи всё равно останутся отдельными.

---

## 8. Какие тесты у DPIMech есть и каких не хватает

### Уже есть в исходниках

- `LabRunnerTest`: baseline, candidate errors, top-K confirmation, lucky round не становится confirmed, cancellation перед strategies.
- `QuickCheckBackupTest`: `OPEN/BYPASSED/BLOCKED`, host scoping и cleanup.
- `WatchdogTest`: dead process, consecutive failed greetings, restart budget.
- `LabIntegrationTest` + `FakeDpiServer`: настоящий `ciadpi`, fake DPI RST на первом TLS record, `--tlsrec` побеждает.
- `CiadpiIntegrationTest`, `TunnelEndToEndTest`: domain scoping/groups и Linux TUN→HEV→ciadpi в CI.
- Android CI: APK/lint/Robolectric screen tests.

### Не найдено для production auto state machine

Поиск по tracked tests не нашёл тестов `maybeAutoStrategy`, `autoTested`, `switchStrategyFor` и `StrategyLearned` на concurrency/переходы; есть только UI screenshot с готовыми log strings.

Для нашего варианта нужны deterministic tests:

1. network epoch меняется на baseline, quick и confirmation — результат никогда не применяется к новому epoch;
2. `mobile:MCCMNC → AS…` не запускает конфликтующий второй контур и не откатывает AS memory на старый key;
3. restart того же profile id / ручной выбор пользователя invalidates старый run;
4. busy Lab и пустой probe set не съедают attempt без результата;
5. direct-all-open → `NO_ACTION`;
6. failed underlay/control → `INCONCLUSIVE`, нет candidate 👎;
7. wrong-SAN но доверенный сертификат → TLS failure;
8. HTTP error/короткий ответ/trickled body → typed outcome и общий deadline;
9. manual + auto + QuickCheck подчинены global single-flight/resource budget;
10. production materialization/start/canary failure → автоматический rollback на incumbent;
11. активный call/real-time flow блокирует неатомарный switch;
12. process death/always-on restore использует последнее durable learned state, а не устаревший стартовый Intent.

---

## 9. Итог

DPIMech — ценный референс именно как **инженерный прототип активной Lab и per-network/per-site применения стратегий**. Он показывает, что наш предложенный путь не чрезмерно сложен для Android: временные изолированные ByeDPI-процессы, fresh HTTPS probes, confirmation rounds и сохранение incumbent во время поиска вполне практичны.

Но его автоподбор отвечает на более узкий вопрос:

> «Какой standard preset стабильнее и быстрее открывает выбранные HTTPS homepages через временный ByeDPI на этом provider key?»

Наш вопрос шире:

> «Какая materialized конфигурация улучшает конкретную capability официального приложения в данном network epoch, не вредит остальным и безопасно применяется на production?»

Поэтому оптимальная формула для нас:

> **I05 остаётся честным shadow telemetry фундаментом; в I06 берём у DPIMech изоляцию Lab, two-stage screening и идею per-site ByeDPI groups, но добавляем typed TLS/probe outcomes, controls, immutable generations, interleaved incumbent comparison, capability-specific oracles и настоящий canary/rollback.**

**Лицензия:** DPIMech распространяется под GPL-3.0-or-later. Архитектурные выводы и независимая реализация контрактов — один вопрос; прямое копирование их Kotlin-кода требует отдельной проверки совместимости лицензий и обязательств нашего репозитория.
