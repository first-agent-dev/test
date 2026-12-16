# ByeZapret Lab: архитектура от walking skeleton к MVP

**Дата:** 2026-12-14 (v1.1); **v1.2 — 2026-12-15**; **v1.3 — 2026-12-16 (repository-effective, pass #3 amendments)**<br>
**Статус:** **DESIGN APPENDIX v1.3** к каноническому [ADR-0001](adr-0001-lab-strategy-search-and-telemetry.md) v1.2; при расхождении приоритет имеет ADR. Документ сохраняет подробные расчёты/примеры для детализации I06 и **не является авторизацией production-кода**. Синхронизировано с `lab-architecture-adversarial-review.md` (AR-01…AR-20); V-01…V-09 — самопроверка вердикта, disposition в §18.<br>
**Baseline:** `first-agent-dev/test @ b2d7b5445d67c469d0a6d1b1ee14c1fe0e77913a`; production tree повторно сверен без изменений с `5eae740f986f102c7a622b8d1561d7cfbc7236ec`.<br>
**Pinned engine:** `hufrea/byedpi @ e2684772fbda45f2ff4fc220922a010370534216`, JNI shared library `libbyedpi.so`.  
**Входные материалы:** `I05-slice4-android-telemetry-research.md`, `dpimech-autostrategy-code-review.md`, INV1–INV8, Q50–Q55, `increment-07-ux-automation-and-release.md`.

> **Целевая формулировка продукта для MVP**  
> Пользователь выбирает **одну включённую Domain Group**, явно запускает ограниченную проверку на текущей сети и получает честный результат об **HTTPS-reachability конкретных catalog probes**. Production `1080` во время поиска не меняется. Если текущая стратегия не проходит, а кандидат воспроизводимо проходит paired trials и полную multi-group проверку, пользователь может явно нажать **Apply**. Только тогда выполняется отдельная транзакция `last-good → target canary → commit | rollback`.  
> Это **не** обещание автоматического лечения YouTube playback, QUIC, WhatsApp или любого сайта и не включение фонового автопереключения.

---

## 1. Решения на верхнем уровне

1. **Один запуск — одна Domain Group.** Не сканируем YouTube, Instagram, Discord, Cloudflare и General одной очередью. Следующий override применяется поверх уже сохранённого плана, поэтому группы улучшаются итеративно.
2. **Walking skeleton — полезная диагностика incumbent, а не throwaway demo.** Первый вертикальный срез запускает сохранённую стратегию в изолированном `:lab`, сравнивает её с neutral/no-desync arm и controls, показывает typed outcome и сохраняет redacted journal. Apply и поиск победителя там отсутствуют.
3. **Disposable Android `:lab` process на один arm-trial.** Наш ByeDPI — JNI `.so` с процессно-глобальным состоянием, а не executable DPIMech. Повторное `nativeValidate()`/`nativeRun()` в одном процессе запрещено. Завершение процесса — механизм reset.
4. **Никакого `isolatedProcess=true` для network Lab.** Isolated UID не совпадает с hard-excluded package UID и может попасть в собственный TUN. Используется private same-UID `android:process=":lab"`.
5. **`parallelism = 1`.** Кандидаты не конкурируют за LTE, CPU, DNS, серверный rate limit и порт `1081`; порядок paired rounds воспроизводим.
6. **Единый app-scoped supervisor + token-based global single-flight.** `Lab`, `Start`, `Next` и `Apply` не пересекаются. `Stop` и `Cancel` — recovery-исключения, которые всегда допускаются и инвалидируют старые generations.
7. **Сравнение `NEUTRAL ↔ INCUMBENT ↔ CANDIDATES` + независимые controls.** Один HTTPS 200 или SOCKS greeting ничего не доказывает. Все таймауты считаются по monotonic clock, каждое HTTP-соединение свежее, TLS hostname verification обязателен; decisive negative trials bracket-ируются controls до и после target.
8. **Satisficing вместо «оптимизатора latency».** Если incumbent стабильно проходит, MVP рекомендует оставить его. Если стабильно проходит `NEUTRAL`, а incumbent вредит, новый desync не рекомендуется: единственный допустимый override — уже измеренный typed `PASSTHROUGH`. Latency среди подтверждённых bypass-кандидатов — только tie-breaker с noise band.
9. **Per-group композиция только для single-group/no-trigger AST.** Все встроенные pool-пресеты подходят. Trigger groups (`-A t/r/s/c`), strategy-owned `-H` и неоднозначные overlapping scopes не склеиваются молча.
10. **Явный Apply и короткий engine/runtime canary — граница MVP.** Periodic refresh, generator, автономное восстановление и production health monitor остаются за отдельными Q50/Q55 gates.

---

## 2. Что консолидируем из I05 и DPIMech

| Идея | Решение для нашей Lab | Причина |
|---|---|---|
| Пассивный aggregate `Δrx==0` | **Не входит** в candidate evaluator | Это TUN-wide silence, не stall приложения и не attribution к Domain Group |
| Контекст `C / A / E / Y / V` из I05 | Сохраняем в `LabRunContext`, `MaterializedPlan`, `ExposureEvidence`, `ProbeOutcome.validity` | Нельзя смешивать сети, config revisions, PASSTHROUGH и отсутствие измерения; неизвестный exposure не выдаём за `DESYNC_APPLIED` |
| Изолированные short-lived engines DPIMech | Переносим принцип, но реализуем через Android `:lab` service | Наш native packaging/lifecycle отличается от `ProcessBuilder(libciadpi.so)` |
| Liveness отдельно от fitness | SOCKS greeting = только readiness; далее TLS + HTTP + bounded body read | Порт `1081` и greeting не доказывают обход |
| Fresh TCP на каждый probe | Обязателен во всех arms и canary | По умолчанию `-R` обрабатывает только первый request на соединении |
| Quick → подтверждение финалистов | Quick pool → incumbent + максимум 2 finalists → 3 валидных interleaved rounds | Отсекает lucky one-shot без DPIMech-scale нагрузки |
| Controls | Два catalog control endpoints; pre-control на каждый trial, alternate post-control для decisive negative | Отличает DPI target failure от DNS/сети/provider и от обрыва сразу после pre-control без лишних запросов на успешных trials |
| Per-site `-A n` | Типизированный `ScopedPlanComposer`, disjoint scopes и implicit passthrough | Позволяет разные стратегии в одном `1080` без UID dispatcher |
| Автоматический Apply после скана | **Не переносим** | Сначала staged result, fingerprint/TTL check и отдельная canary-транзакция |
| TLS без endpoint identification | **Запрещён** | `SSLSocket` сам не выполняет HTTPS hostname verification |
| Per-network ASN lookup | **Не нужен в MVP** | Evidence действует только в текущем observed session; внешний lookup не нужен и добавляет privacy/network dependency |
| Часовой background refresh / generator | **Post-MVP** | Сначала нужны device cost data и корреляция synthetic verdict с реальным UX |

### 2.1. Подтверждённые ограничения текущего checkout

- `CMakeLists.txt` собирает shared library; [`byedpi_jni.c`](https://github.com/first-agent-dev/test/blob/b2d7b5445d67c469d0a6d1b1ee14c1fe0e77913a/app/src/main/cpp/byedpi_jni.c) вызывает глобальные `parse_args()/main()/request_stop()` и ограничивает оба entry point **128 аргументами**.
- [`ByedpiEngineService`](https://github.com/first-agent-dev/test/blob/b2d7b5445d67c469d0a6d1b1ee14c1fe0e77913a/app/src/main/kotlin/io/github/firstagentdev/byezapret/ByedpiEngineService.kt) уже one-shot в `:engine`, слушает `127.0.0.1:1080`, а после terminal делает `stopSelf` + kill своего процесса. Это работающий образец native reset, но не reusable library API.
- [`ByeZapretApplication`](https://github.com/first-agent-dev/test/blob/b2d7b5445d67c469d0a6d1b1ee14c1fe0e77913a/app/src/main/kotlin/io/github/firstagentdev/byezapret/ByeZapretApplication.kt) устанавливает `AppContainer` только в main process. `:lab` должен пройти тот же guard и никогда не строить production graph.
- [`VpnModeService`](https://github.com/first-agent-dev/test/blob/b2d7b5445d67c469d0a6d1b1ee14c1fe0e77913a/app/src/main/kotlin/io/github/firstagentdev/byezapret/VpnModeService.kt) делает `addDisallowedApplication(packageName)` и hard-excludes оба официальных Telegram package. Поэтому same-UID Lab не входит в собственный TUN, но self-probe через SOCKS также **не проходит путь app→TUN→HEV**.
- Фактические transport limits сегодня рассогласованы: `ByedpiConfiguration` допускает `320 / 24_576`, а validator/client/engine/JNI — `128 / 4096`. Единый runtime SSOT обязан использовать фактический fail-closed минимум **128 args / 4096 chars**.
- Статический расчёт на текущем каталоге: даже 5 встроенных groups с 5 самыми тяжёлыми разными pool-пресетами занимают около **63 args / 2,4 тыс. chars**. Повышать JNI limit для MVP не требуется; JVM test обязан пересчитывать это из реального каталога.
- [`EngineOrchestrator.requestNext()`](https://github.com/first-agent-dev/test/blob/b2d7b5445d67c469d0a6d1b1ee14c1fe0e77913a/app/src/main/kotlin/io/github/firstagentdev/byezapret/EngineOrchestrator.kt#L668-L714) делает promote на `RESULT_READY`. Для Lab Apply этот путь нельзя переиспользовать без новой staged state machine.
- `currentNetworkType()` перебирает non-VPN `allNetworks`; `TgNetworkGenerationTracker` имеет 1500 ms debounce и in-memory counter. Ни один из них напрямую не является Lab underlay proof. **v1.3:** по AOSP `android-15.0.0_r1` собственный UID, исключённый `addDisallowedApplication(packageName)`, не входит в VPN ranges (`Vpn.addUserToRanges` 1916–1930, `appliesToUid` 2272–2282), и `getDefaultNetworkForUid` (ConnectivityService 8762–8781) отдаёт физический default; javadoc `ConnectivityManager` 5009–5031 прямо допускает такой per-app default. Поэтому own-UID `registerDefaultNetworkCallback` корректен при активном собственном VPN, а telemetry BASIC_V1 остаётся telemetry-only (не production admission gate и не замена `PoolProfileKey`).

---

## 3. Полевые сценарии и ожидаемое поведение

| Сценарий на устройстве пользователя | Что делает Lab | Чего Lab не утверждает |
|---|---|---|
| **Домашний Wi-Fi, YouTube HTTPS reset** | Пользователь запускает поиск для `youtube`; production продолжает работать. Neutral падает, controls проходят, кандидат проходит 3 paired rounds и full-plan check → доступен Apply | Не пишет «YouTube работает»; результат — `LAB_ELIGIBLE_HTTPS` для указанного probe set |
| **YouTube TLS/HTTP проходит, но видео throttled** | Все arms эквивалентны на маленьком HTTPS probe → `HTTPS_EQUIVALENT / KEEP_INCUMBENT`; UI предлагает ручную проверку официального приложения | Не выбирает победителя по шумным миллисекундам и не выдаёт homepage за `googlevideo` playback |
| **Instagram API/feed доступен по TCP после fallback** | Можно искать отдельный `instagram` override, не меняя уже настроенный YouTube | Не доказывает Reels sustained playback, upload, Live или QUIC |
| **Wi-Fi ↔ LTE во время скана** | Немедленный `NETWORK_CHANGED`, cancel текущего worker, очистка `1081`; частичные trials censored, staged winner не создаётся | Не смешивает два underlay и не наказывает кандидата |
| **LTE cell handover без Android callback** | Evidence остаётся короткоживущим (`5 min` Apply TTL); Apply перепроверяет текущий Network, а canary проверяет фактический target снова | Не утверждает, что handover был замечен; никаких cell ID/location API |
| **Office/guest Wi-Fi, captive portal или потерян `VALIDATED`** | Fail-closed отказ в PolicyV1: `CAPTIVE_PORTAL` / `SYSTEM_VALIDATION_UNAVAILABLE`; UI показывает фактический default transport. Заблокированный системный connectivity-check — отдельный P0/G0 product scenario | Не записывает стратегии как плохие и не ослабляет `VALIDATED` молча; если gate делает Lab бесполезной на целевых сетях, требуется явное Q-решение |
| **Сторонний VPN / Work Profile VPN в default route** | Если маршрут собственного UID имеет `TRANSPORT_VPN` или физический underlay не доказан — `ROUTE_UNPROVEN` | Не запускается «на всякий случай» через чужой VPN |
| **Private DNS, DNS poisoning, IPv6-only/DS-Lite** | Используется DNS captured `Network`; фиксируются stage и IP family. Control DNS failure → `INCONCLUSIVE_DNS`; target-only DNS failure → отдельный outcome | TCP split/fake не объявляется лекарством DNS |
| **Экран погас / Activity закрыта** | User-started Lab FGS продолжает bounded run; worker bind использует только `BIND_AUTO_CREATE`, без понижения main client через `BIND_ABOVE_CLIENT`. Wake lock не удерживается; длинный sleep/freeze gap делает trial invalid | Не превращает suspend gap в timeout стратегии и не замораживает main VPN/TG ради важности worker |
| **Swipe из Recents / reboot / process death** | Recents отменяет Lab; worker видит смерть client binder и сам завершается. Reboot не восстанавливает Lab автоматически. Actionable staged result не переживает main-process restart | Не восстанавливает «почти готовый» Apply по неполным данным |
| **Telegram relay + активная передача файла** | `:lab` binding действует только на свой процесс; Telegram contour и `1080` не меняются. Это отдельный device gate | Lab никогда не останавливает TG для «чистого» замера |
| **Повторный tap / вход из уведомления / два экрана** | Один owner и один `runId`; повторный Start = `Busy`, не очередь. Все экраны видят тот же immutable `LabUiState` | Нет параллельных Lab и гонки за `1081` |
| **Несколько групп требуют разных стратегий** | Сначала Apply для A, затем отдельный run для B поверх сохранённого plan; перед каждым Apply проверяется вся композиция | Не обещает per-app различие двух UID на одном SNI |

---

## 4. YAGNI-границы

### 4.1. Что реально строим

- Логический package `io.github.firstagentdev.byezapret.lab` **внутри существующего `:app`**.
- Pure Kotlin state machines и stores с constructor-injected ports; Android только в тонких adapters/services.
- Существующие `Handler`, single-thread `ExecutorService`, sticky listener в стиле `EngineOrchestrator`; **без добавления Room, Hilt, Compose, WorkManager или coroutines только ради Lab**.
- Один bounded checked generationed `EnginePlanEnvelope` v2 (`noBackupFilesDir/engine-plan-v2/`, максимум две retained generations) как runtime SSOT для `committedPlan + pendingTransition + requestedExecution`; legacy `CONFIG_PREFS` и `domain-sets.json` используются только при одноразовой миграции. Lab outcome/journal — отдельные малые bounded files, не runtime truth.
- Curated `StrategyPool` и версионированный built-in `ProbeCatalog`.
- Release native C и pinned ByeDPI в MVP не переписываются. Для LAB-S0 допускается отдельный compile-time test/debug route diagnostic на фактическом upstream FD; если INV5 не допускает даже такой instrumentation patch или OEM не даёт доказательство, activation блокируется, а не подменяется Java smoke.

> В workflow skill есть общая рекомендация `StateFlow`/coroutines, но baseline использует callback-driven `EngineOrchestrator` и не имеет coroutines dependency. При активации I06 нужно явно зафиксировать выбор: сохранить существующий main-thread callback contract для Lab (рекомендуемый YAGNI-вариант) или отдельным решением вводить coroutines adapter. Смешивать две модели внутри одного owner нельзя.

### 4.2. Что сознательно НЕ строим в walking skeleton и MVP

- Standalone `ciadpi` executable / `ProcessBuilder` и собственный native reset API.
- Параллельные candidate engines, очередь нескольких групп, per-UID dispatcher, второй VPN, companion test app.
- Background periodic Lab, Doze scheduler, wake lock, автономный production monitor и автоматическое переключение до отдельного закрытия Q50.
- `DpiStrategyGenerator`, случайные mutations, bandits/ML и off-policy выводы из deterministic ladder logs.
- Внешние ASN/IP-echo сервисы, app-owned telemetry backend, SSID/BSSID/cell ID/IMEI/location collection.
- QUIC/UDP desync claims, глобальный UDP/QUIC block, WhatsApp Noise/call automation, Accessibility/MediaSession «oracles».
- Поднятие argv limits, hostlist files, `--protect-path`, arbitrary CLI execution, fallback на скан через production `1080`.
- Синтетический YouTube media downloader или «вечный» signed `googlevideo` URL.

### 4.3. Критерий добавления post-MVP механизма

Новый механизм допускается только при измеренной проблеме: например, native per-group atomic counters — если synthetic differential недостаточно для exposure; stable SOCKS dispatcher — если измеренный restart gap реально неприемлем; fixed-media fixture — если есть поддерживаемый легальный asset и доказанная корреляция с official-app QoE; WorkManager — только для opt-in background refresh после Q50 и измеренного energy/data бюджета.

---

## 5. Целевая архитектура

### 5.1. Component и process diagram

```text
┌──────────────────────────── main process: io.github.firstagentdev.byezapret ───────────────────────────┐
│                                                                                                        │
│  LabActivity (thin Views)        MainActivity / existing controls        LabSessionService (FGS)       │
│  render / forward only                    │                              notification + Cancel forward  │
│           └───────────────────────────────┼──────────────────────────────────────────────┘            │
│                                           ▼                                                             │
│                           DpiRuntimeSupervisor  ← main-thread commands                                  │
│                           • token OperationGate (global single-flight)                                  │
│                           • cold-start order + cross-owner invalidation                                 │
│                           • no blocking network/native calls                                            │
│                                  │                              │                                       │
│                    ┌─────────────┘                              └──────────────┐                        │
│                    ▼                                                           ▼                        │
│        EngineOrchestrator (existing)                          LabOrchestrator (new, pure core)          │
│        • production 1080 / VPN cascade                        • immutable LabRunContext                 │
│        • NEW staged Apply/canary/rollback                     • phase machine + budget ledger           │
│        • SessionPlan committed only after canary              • typed LabUiState + stale-callback guard │
│                    │                                                           │                        │
│        EnginePlanStore (checked generations, one SSOT)          LabEvaluator + ProbeCatalog + LabJournal │
│                    │                                                           │                        │
│        NetworkSessionTracker (app-scoped; no TG debounce) ◄───── epoch/routeFingerprint validation      │
└──────────────────────────────────┬───────────────────────────────────────────┬────────────────────────┘
                                   │ explicit start/status                     │ bind(BIND_AUTO_CREATE) + Messenger
                                   ▼                                           ▼             ▲
┌────────────────── :engine (private FGS, existing) ───────────┐  ┌──────────── :lab (private same UID, disposable) ─────┐
│ ByedpiEngineService                                           │  │ ByedpiLabWorkerService (NOT FGS, NOT isolated UID)   │
│ one-shot nativeRun → 127.0.0.1:1080                           │  │ one MSG_RUN per fresh process                       │
│ serves HEV / proxy clients                                    │  │ 1. verify captured Network before bind              │
│ process exit resets JNI globals                               │  │ 2. bindProcessToNetwork(Network)                    │
└───────────────────────────────────────────────────────────────┘  │ 3. route smoke → nativeRun → 127.0.0.1:1081          │
                                                                   │ 4. fresh SOCKS5h→TLS→HTTP probes                     │
┌────────────────── :validator (existing isolated) ─────────────┐  │ 5. stop native → typed MSG_RESULT → client close     │
│ parse-only; used for actual production Apply argv             │  │ 6. kill own process; death + port-release confirmed  │
└───────────────────────────────────────────────────────────────┘  └──────────────────────────────────────────────────────┘
                                   │                                           │
                                   └──── physical Wi-Fi / cellular only ───────┘
                                         (own package disallowed from own TUN)

Independent contour: TgRelayService + official Telegram remain untouched (INV6).
```

### 5.2. Ответственность компонентов

| Компонент | Владеет | Не делает |
|---|---|---|
| `DpiRuntimeSupervisor` | Единая точка команд DPI contours, shared gate, порядок cold start, cross-cancel | Не дублирует внутренние state machines и не выполняет I/O |
| `LabOrchestrator` | `LabRunContext`, phases, arm schedule, budgets, cancellation, staged result | Не читает `SharedPreferences` в середине trial и не мутирует production |
| `LabEvaluator` (pure) | Eligibility, interleaving, paired validity, finalists, verdict | Не знает о Android sockets/processes |
| `NetworkSessionTracker` | Process-lifetime `networkEpoch`, current default non-VPN Network token, invalidation listeners | Не использует 1500 ms TG debounce и не угадывает ASN/cell |
| `LabSessionService` | Foreground lifetime активного run, notification, Cancel/TaskRemoved/FGS timeout forwarding | Не хранит бизнес-истину и не запускает probes сам |
| `ByedpiLabWorkerService` | Один `WorkerTrialSpec`: route bind, один native run, probes, typed result, self-exit | Не читает/пишет session, last-good, RunJournal, TG/VPN state |
| `ScopedPlanComposer` | Typed scopes → coalesced blocks → deterministic argv + budget report | Не принимает shell/CLI provenance как исполняемый источник |
| `EngineOrchestrator.requestApply()` | Отдельная staged switch transaction и production canary | Не делает promote на первом `RESULT_READY` |
| `LabActivity` | Исчерпывающий render `LabUiState`, подтверждения, forwarding | Нет timers, retry loops, ранжирования или скрытых drafts |

### 5.3. Global single-flight и supervision

Текущий `LatestOnly.finish()` не проверяет владельца. Для Lab gate обновляется до capability-token модели:

```kotlin
interface OperationGate {
    fun tryBegin(owner: String, operationId: Long): Long? // opaque non-zero token; null = Busy
    fun finish(token: Long)                               // no-op for stale/foreign token
    fun isBusy(): Boolean
}
```

- Gate main-thread confined, как существующий `EngineOrchestrator`; блокировки для него не нужны.
- `Start`, `Next`, `Apply` и `LabRun` используют один injected экземпляр. Gate удерживается до **завершения cleanup**, а не до отправки последнего network request.
- Новый Lab допускается только из stable production state. Для MVP Search требуется `EngineOpState.READY` и валидный committed plan; walking-skeleton Diagnose разрешает также `STOPPED`, поскольку клонирует сохранённый plan в `:lab`.
- `Stop Proxy` и `Cancel Lab` всегда принимаются. `Stop Proxy` сначала инвалидирует Lab generation, затем выполняет существующий VPN→engine stop cascade; новый Start/Next до окончания Lab cleanup получает короткий `Busy`, а не гонку.
- Неожиданный production terminal или смена VPN mode отменяет активный Lab (`PRODUCTION_CHANGED`). Явный TG lifecycle на gate не влияет.

---

## 6. Immutable context, network session и route proof

### 6.1. `LabRunContext`

Pure Kotlin объект создается **один раз при admission**. Все списки defensive-copied; внутри нет `Activity`, `Context`, `Service`, mutable store или лямбд, читающих «текущее» состояние.

```kotlin
data class LabRunContext(
    val schemaVersion: Int,                 // LAB_CONTEXT_V1
    val runId: Long,                        // durable monotonic Lab run id
    val groupId: String,                    // built-in enabled non-empty group only
    val mode: LabMode,                      // DIAGNOSE_INCUMBENT | SEARCH_GROUP
    val engine: EngineIdentity,             // version + revision + appVersionCode
    val policy: LabPolicy,                  // immutable POLICY_V1, all budgets/deadlines
    val incumbentPlan: MaterializedPlan,    // exact base + overrides + scopes + argv hash
    val targetAssignment: GroupAssignment,  // effective preset for THIS group + scope hash
    val probeSuite: ProbeSuite,             // catalog IDs, resolved immutable specs, control IDs
    val network: NetworkSessionToken,       // pure data; no android.net.Network in JVM core
    val production: ProductionSnapshot,     // proxyRunId, proxyPhase, vpnMode, planHash
    val createdWallMs: Long,
    val createdElapsedMs: Long,
    val bootMarker: String,                 // local boot identity; never exported raw
)

data class NetworkSessionToken(
    val epoch: Long,                        // app-process-lifetime; immediate invalidation
    val networkHandle: Long,
    val transport: LabTransport,            // WIFI | CELLULAR | ETHERNET | OTHER
    val metered: Boolean,
    /** Internal HMAC fingerprint of transport/interface/default routes/DNS/MTU/validated/metered.
     *  Ephemeral IPv6 privacy-address list churn is excluded; live source address is checked separately. */
    val routeFingerprint: String,
)

data class ProductionSnapshot(
    val proxyRunId: Long,
    val proxyPhase: ProxyUiPhase,           // RUNNING required for SEARCH_GROUP
    val vpnMode: LabVpnMode,                // VPN_RUNNING | PROXY_ONLY
    val planHash: String,
)
```

**Правило actionable evidence:** staged result живёт только в main-process memory и не старше `5 min`. Rotation/закрытие экрана его сохраняют; main-process death превращает сохранённую journal summary в историю с `canApply=false`. На `LabActivity.onResume` и непосредственно перед Apply заново захватываются default Network + полный `routeFingerprint`; большой looper/freeze/scheduling gap или разрыв непрерывного tracker coverage даёт `STALE_REVALIDATE`. Это исключает network-handle ABA, пропущенные в cached/freezer промежуточные изменения и восстановление устаревшего A/B после reboot. Durable cross-process network history в MVP не нужна.

### 6.2. Захват и наблюдение сети

1. Main-process `NetworkSessionTracker` регистрирует `registerDefaultNetworkCallback(callback, mainHandler)` для собственного UID и живёт в `AppContainer`; main никогда не bind-ится к captured Network. **v1.3:** в telemetry-режиме (`BASIC_V1`, SLICE-I06-1) отсутствие ordered initial callback не блокирует Start/Next: tracker честно публикует `PENDING/UNKNOWN` coverage, а не выдуманный epoch; admission-семантика этого §6.2 остаётся LAB_STRICT_V2 (SLICE-I06-2).
2. При Start делается синхронный snapshot `activeNetwork + capabilities + linkProperties`, но admission завершается только после initial ordered `onCapabilitiesChanged + onLinkPropertiesChanged (+ onBlockedStatusChanged)` для того же handle (гарантировано на поддерживаемом API 29+). **Внутри callback sync getters не вызываются**: tracker хранит именно callback arguments и их sequence, чтобы не смешать stale/current snapshots; расхождение initial snapshot и callback инвалидирует/перезапускает admission до worker.
3. Допуск PolicyV1: `INTERNET`, `VALIDATED`, нет `TRANSPORT_VPN`, нет `CAPTIVE_PORTAL`, `bindProcessToNetwork` поддерживается и возвращает `true`.
4. `onLost(capturedHandle)`, потеря `INTERNET/VALIDATED`, появление VPN/captive, смена transport, `routeFingerprint`, metered status (`NETWORK_POLICY_CHANGED`) или blocked status **немедленно** увеличивают `epoch` и отменяют run. Signal/bandwidth-only jitter и безвлияющая на выбранный source ротация IPv6 privacy addresses не увеличивают epoch.
5. Tracker Lab не дебаунсит invalidation. `TgNetworkGenerationTracker` остаётся отдельным механизмом Telegram.
6. `WorkerTrialSpec` несёт internal `routeFingerprint` и per-run random HMAC key: worker до bind сам канонизирует текущие capabilities/LinkProperties, вычисляет HMAC-SHA256 и сверяет fingerprint. Main повторно сверяет `(epoch, handle, routeFingerprint)` при приёме каждого `MSG_RESULT`, перед staged verdict и перед Apply. Key и fingerprint не попадают в journal/export.
7. Android не обязан сообщать LTE tower handover. Поэтому evidence короткоживущее, а canary — новое измерение, а не продление старого сертификата.

**Полевое ограничение `VALIDATED`:** системный connectivity-check может быть заблокирован/перехвачен даже тогда, когда controls и target через bypass работают; Android при этом может молча выбрать LTE вместо видимого пользователю Wi-Fi. PolicyV1 не ослабляет gate самовольно: UI различает `SYSTEM_VALIDATION_UNAVAILABLE` и `CAPTIVE_PORTAL` и показывает фактический transport. P0/LAB-S0 обязаны воспроизвести blocked-connectivity-check сценарий. Если он делает Lab непригодной на целевых сетях, нужно отдельное Q-решение об альтернативном gate `INTERNET + proven non-VPN route + both controls + DNS` с captive safety tests; до него fail-closed поведение сохраняется.

### 6.3. Доказательство underlay в `:lab`

Каждый worker выполняет строгий порядок:

1. До bind сверяет system default handle с `WorkerTrialSpec.networkHandle` и повторно читает capabilities. **После bind `activeNetwork` уже означает process-bound network и не может служить проверкой system default.**
2. Вызывает `ConnectivityManager.bindProcessToNetwork(capturedNetwork)` **до** `System.loadLibrary`/создания sockets.
3. До запуска ByeDPI открывает plain Java control socket в bound process и проверяет, что `localAddress` принадлежит `LinkProperties` captured Network, не `10.203.0.0/...`, не `198.18.0.0/15` и не VPN interface. Это preflight, но ещё не финальное доказательство native upstream.
4. Запускает JNI `nativeRun`. DNS C resolver и upstream sockets наследуют binding свежего процесса; loopback `127.0.0.1:1081` остаётся локальным.
5. В **LAB-S0 debug/test instrumentation** для фактического C upstream FD после `connect()` в `create_conn` (либо эквивалентного diagnostic JNI hook в том же fresh `:lab`) выполняется `getsockname(fd)` и наружу возвращаются только `family + matchesCapturedLinkProperties`, не IP. Release не несёт diagnostic behavior; production desync logic не меняется.
6. Не вызывает `bindProcessToNetwork(null)` до полного native stop; процесс сразу завершается и ничего не «отвязывает» у main/TG.

**Device proof, а не только кодовая цепочка:** на Nothing Phone (3a) отдельно для Wi-Fi и LTE, при выключенном и включённом собственном VPN, фиксируются PID процессов, отсутствие VPN transport, **actual native upstream local-address match**, прохождение LAN/Wi-Fi fixture с ожидаемым source address и реальные target/control trials через ByeDPI. Для LTE это доказывает source до carrier NAT; ограничения внешней видимости записываются отдельно. Один Java smoke или `bindProcessToNetwork()==true` не повышает gate до PASS. Если доказать маршрут нельзя — `ROUTE_UNPROVEN`, стоп/replan; fallback через `1080` запрещён.

---

## 7. Worker IPC и lifecycle contract

### 7.1. Почему bound `Messenger`, а не polling PID

- `LabSessionService` использует отдельный manifest `foregroundServiceType="dataSync"` + `FOREGROUND_SERVICE_DATA_SYNC` и запускается **только видимым пользовательским действием**, пока Activity foreground, и существует лишь во время активного run (до `STAGED`, не на 5-минутный TTL). Это bounded fetch/probe task, а не background sync. Тип `shortService` не подходит и не должен предлагаться при «упрощении»: его 3-минутный системный лимит короче hard cap 300 s (§9.1), поэтому выбор `dataSync` осознанный, а не случайный. При `targetSdk 35` действует [Android 15 `dataSync` timeout/budget](https://developer.android.com/about/versions/15/behavior-changes-15#data-sync-timeout) — общий app limit **6 h / 24 h**: foreground user interaction даёт полный budget для ≤300 s run, но исчерпание budget/`ForegroundServiceStartNotAllowedException` маппится в typed `FGS_BUDGET_EXHAUSTED` до запуска worker. API 35 `Service.onTimeout(startId, fgsType)` немедленно forwarding-ит cancel, вызывает `stopForeground/stopSelf` в отведённые секунды; worker сохраняет собственный monotonic self-kill fallback, cold outcome становится `INTERRUPTED`, не strategy 👎. Существующие `:engine`/TG `specialUse` и VPN `systemExempted` остаются отдельными declarations и не смешиваются с Lab type. `specialUse` специально не используется для обхода dataSync limit без отдельного policy/Play subtype решения. Service имеет `stopWithTask=false`, `onTaskRemoved → Cancel` и возвращает `START_NOT_STICKY`; LAB-S1 дополнительно прогоняет сокращённый `device_config data_sync_fgs_timeout_duration` с обязательным reset настройки после теста.
- `ByedpiLabWorkerService` — `exported=false`, `process=":lab"`, `isolatedProcess=false`, **не FGS**. Main binds **только с `BIND_AUTO_CREATE`**: обычного binding inheritance достаточно для memory importance worker, а background-FGS restrictions не затрагивают каждый bound trial. `BIND_ABOVE_CLIENT` запрещён: Android намеренно понижает клиента ради service ([Android 15 AOSP `ProcessServiceRecord.modifyRawOomAdj()`](https://android.googlesource.com/platform/frameworks/base/+/android-15.0.0_r1/services/core/java/com/android/server/am/ProcessServiceRecord.java#L375-L396) опускает вплоть до cached adj 900), что может заморозить main process вместе с Lab, VPN и TG. `BIND_IMPORTANT` не добавляется без отдельного доказательства.
- `MSG_RUN` отправляется только после `onServiceConnected`; `replyTo` — main-process `Messenger`. Custom AIDL не нужен.
- Client вызывает `IBinder.linkToDeath` для worker; worker симметрично связывается с `replyTo.binder`. Смерть main/client немедленно инициирует native stop + self-kill worker.
- Bundle versioned и ограничен (`≤32 KiB`): IDs, exact argv, public probe specs, `Network`, `routeFingerprint` + per-run HMAC key, monotonic deadline/timeout values. Пользовательские URLs и filesystem paths не принимаются.
- LAB-S0 при background/screen-off проверяет `dumpsys activity processes`: `hasAboveClient=false`, main и worker не переходят в cached freezer на полном медленном run и 15-min test-only bound-idle soak, callbacks и TG transfer продолжаются.

### 7.2. Exactly-once terminal sequence

```text
Main / LabWorkerClient                         :lab / ByedpiLabWorkerService
        │ bind(BIND_AUTO_CREATE only)                     │
        │◄──────────── onServiceConnected ────────────────│
        │ linkToDeath(worker); MSG_RUN(spec, replyTo) ───►│ AtomicBoolean one-shot admission
        │                                                 │ persist nothing to production stores
        │                                                 │ preflight → bind → nativeRun thread
        │                                                 │ readiness → control(s) → target
        │                                                 │ nativeRequestStop + bounded join
        │◄──────────── MSG_RESULT(TrialResult) ───────────│ schedule own kill fallback
        │ validate runId/trialId/instance/epoch           │
        │ MSG_CLOSE + unbind ────────────────────────────►│ stop/destroy → kill own PID
        │◄──────────── death notification ────────────────│ process gone
        │ verify 127.0.0.1:1081 refused/released          │
        ▼ next trial OR terminal cleanup complete
```

- До `MSG_RESULT` worker death без `closeRequested` = `WORKER_DIED`, никогда не `STOPPED OK`.
- После `MSG_RESULT` orchestrator принимает результат только после смерти worker и освобождения `1081`. Запускать следующий native run в ещё живом процессе запрещено.
- Readiness имеет собственный deadline; greeting проверяет только SOCKS5 no-auth reply.
- Worker имеет собственные monotonic trial deadline и self-kill fallback. Main имеет чуть больший IPC deadline. Timeout — сначала stop/close и подтверждённый cleanup, затем terminal outcome.
- Если cleanup не подтверждён, run = `FAILED(CLEANUP_UNCONFIRMED)`, gate не освобождается для нового trial; доступны повторная cleanup/recovery и Stop. Никакого молчаливого bind «поверх» занятого порта.
- Main сохраняет только один малый durable `LabOutcomeRecord` на границах `STARTING → READY(активный run) → TERMINAL`, а не 4 записи на каждый worker. При cold start незакрытый record становится `INTERRUPTED/FAILED`; Lab FGS автоматически не перезапускается.

---

## 8. Probe contract и typed outcomes

### 8.1. Arms

- **`NEUTRAL`** — fresh `:lab` только с `--ip 127.0.0.1 --port 1081`, без desync operations. Даёт тот же SOCKS5h + native resolver + upstream path, что и кандидат, но без обработки.
- **`INCUMBENT`** — effective preset выбранной группы (её override или base), scoped к этой группе.
- **`CANDIDATE(id)`** — только audited `StrategyPool`, single-group/no-trigger, прошедший white-SNI/capability/argv eligibility. Exact AST duplicate incumbent пропускается.
- **Direct Java controls** — только route/preflight smoke; latency с ними не сравнивается.

Для поиска все target comparisons выполняются через `NEUTRAL/INCUMBENT/CANDIDATE`, поэтому различие Java DNS vs C DNS не маскируется под эффект стратегии.

### 8.2. Одна HTTPS attempt

1. Новый blocking `Socket` → `127.0.0.1`, порт arm (`1081` для Lab, `1080` только для canary). Raw socket имеет `use/finally` owner; TLS layer создаётся с `autoClose=true`, а deadline watchdog закрывает оба idempotently. Это обязательно и для main-process canary: никакого FD leak из layered `autoClose=false`.
2. Полный SOCKS5 handshake с **domain form (`socks5h`)**, без локальной подстановки IP для target. SOCKS reply codes маппятся typed, а не в generic `IOException`.
3. `SSLSocketFactory` по умолчанию и default system trust; `createSocket(raw, hostname, 443, true)`, явный `SNIHostName(hostname)` в `SSLParameters.serverNames` и `endpointIdentificationAlgorithm = "HTTPS"`. Дополнительно проверяется `HttpsURLConnection.getDefaultHostnameVerifier().verify(hostname, session)`.
4. Ни custom permissive `TrustManager`, ни `HostnameVerifier { true }`, ни отключения проверки при DPI/captive portal.
5. Один фиксированный HTTP/1.1 `GET` из catalog: `Accept-Encoding: identity`, `Connection: close`, без cookies/auth/query/redirect following.
6. Bounded parser: `MAX_HEADER_BYTES = 16 KiB`, `MAX_BODY_BYTES = 16 KiB`; поддерживает `Content-Length`, chunked и EOF-by-close, не ждёт timeout после уже полного известного ответа. Catalog явно выбирает `READ_TO_CAP` (например, большой homepage — cap достаточен) или `COMPLETE_SMALL_BODY` (нужен доказанный конец малого ответа), поэтому большой `Content-Length` не превращается в ложный `BODY_SHORT`. Parser отклоняет conflicting/duplicate `Content-Length`, `Transfer-Encoding + Content-Length`, malformed/overflow chunks и чрезмерное число `1xx`/строк; буфер никогда не выделяется по remote length. Это ловит обрыв после ClientHello без новой parser-уязвимости.
7. Новое TCP+TLS соединение на каждую attempt (в том числе между несколькими group probes внутри одного full-plan worker). Повторное использование connection/OkHttp pool/HTTP/2 запрещено для fitness path.
8. Общий monotonic deadline attempt закрывает socket; socket timeouts отдельно не считаются полным deadline.

### 8.3. Catalog targets и controls

`ProbeCatalog` versioned и поставляется с APK; remote config в MVP нет. Для каждого target задаются immutable `probeId`, built-in `groupId`, hostname, path (первоначально `/`), port `443`, допустимые status classes, минимальное/ожидаемое завершение тела и `catalogRevision`.

- Первоначальные built-in targets берутся из текущих `DomainGroup.probeTargets`, но допустимые status/body profiles **калибруются на устройстве**, а не предполагаются «200 для всех». Калибровка обязана явно классифицировать и **3xx-статусы**: probe идёт без redirect following (§8.2), поэтому закреплённый 301/302 от catalog endpoint должен быть заранее отнесён в profile к `PASS`/`TARGET_BLOCK`/невалидной категории, а не остаться «неизвестным кодом» → ложный `CATALOG_MISMATCH` на первом же прогоне.
- `401/403/404` могут быть валидным reachability только если это явно записано в target profile. Каждый status profile заранее делит коды на `PASS`, plausible `TARGET_BLOCK` и `PROVIDER/CATALOG_INVALID`; неизвестный код или несоответствие body profile = `CATALOG_MISMATCH / INVALID_PROVIDER`, не минус кандидату. `429` и `5xx` — provider inconclusive.
- Два initial control candidates — `example.com` и `www.google.com` — остаются **provisional** до Nothing Phone Wi-Fi/LTE calibration. Control исключается, если он suffix-overlaps любую активную blocked scope.
- Trial порядок: `control A/B → (при endpoint-specific failure другой control) → target`. Если оба controls не прошли, target не запрашивается и trial invalid. Более двух endpoint-degraded controls за run = `CONTROL_CATALOG_UNSTABLE`.
- **Decisive negative bracketing:** в confirmation, full composition и canary каждый plausibly-target failure после pre-control проверяется alternate **post-control**. Его failure означает `INVALID_ENVIRONMENT / ABORTED_INCONCLUSIVE`, а не поражение стратегии. В quick negative — лишь non-accusatory shortlist miss; на успешных trials post-control не тратится.
- Пользовательские custom domains в MVP не становятся probe destinations: это исключает SSRF/local-network scanning и утечку приватных fixtures.

### 8.4. Typed taxonomy

```kotlin
enum class ProbeStage {
    ROUTE_PREFLIGHT, NATIVE_START, SOCKS_READY, SOCKS_CONNECT,
    DNS_OR_SOCKS_REPLY, TCP_CONNECT, TLS_HANDSHAKE, TLS_IDENTITY,
    HTTP_WRITE, HTTP_HEADERS, HTTP_BODY, CLEANUP
}

enum class ProbeCode {
    OK, CANCELLED, NETWORK_CHANGED, SCHEDULING_GAP,
    ROUTE_UNPROVEN, UNDERLAY_NOT_VALIDATED, SYSTEM_VALIDATION_UNAVAILABLE,
    NETWORK_POLICY_CHANGED, CAPTIVE_PORTAL, VPN_TRANSPORT_REJECTED,
    BIND_FAILED, LISTENER_BUSY, READINESS_TIMEOUT, WORKER_DIED, IPC_TIMEOUT,
    NATIVE_START_REJECTED, NATIVE_EXITED, CLEANUP_UNCONFIRMED,
    SOCKS_REJECTED, SOCKS_TIMEOUT, TARGET_DNS_FAILED,
    TCP_TIMEOUT, TCP_RESET, TLS_HANDSHAKE_FAILED, TLS_CERTIFICATE_FAILED,
    TLS_HOSTNAME_FAILED, HTTP_WRITE_FAILED, HTTP_TIMEOUT, HTTP_RESET,
    HTTP_MALFORMED, HTTP_STATUS_UNEXPECTED, CATALOG_MISMATCH, PROVIDER_RATE_LIMITED,
    PROVIDER_HTTP_UNHEALTHY, BODY_SHORT, BUDGET_EXHAUSTED, INTERNAL_INVALID_RESPONSE
}

enum class ProbeValidity {
    PASS,                    // valid positive measurement
    TARGET_FAILURE,          // controls valid; target failed at a DPI/plausibly-target stage
    INVALID_ENVIRONMENT,     // network, route, worker, scheduling or both controls failed
    INVALID_PROVIDER,        // rate limit/5xx/catalog response anomaly; do not blame strategy
    CANCELLED                // censored by user/lifecycle/network invalidation
}

data class ProbeOutcome(
    val probeId: String,
    val role: ProbeRole,                  // CONTROL | TARGET
    val transportPath: TransportPath,     // DIRECT_PREFLIGHT | NEUTRAL | LAB_ARM | CANARY_1080
    val stage: ProbeStage,
    val code: ProbeCode,
    val validity: ProbeValidity,
    val startedElapsedMs: Long,
    val durationMs: Long,
    val ipFamily: IpFamily?,              // V4 | V6; no address
    val httpStatus: Int?,                 // public catalog endpoint only
    val headerBytes: Int,
    val bodyBytes: Int,
)
```

На уровне целого arm отдельно фиксируется честная сила treatment evidence — synthetic request сам по себе не наблюдает `dp->id`:

```kotlin
enum class ExposureEvidence {
    STATIC_HOST_SCOPED_EXPECTATION,  // expected SNI/Host → block; not an engine counter
    DIFFERENTIAL_ENGINE_EFFECT,      // paired stable NEUTRAL failure vs arm pass
    LOCAL_RAW_GROUP_VERIFIED,        // local composer fixture observed exact group mutation
    UNKNOWN,
}

data class TrialResult(
    val armId: String,
    val outcomes: List<ProbeOutcome>,
    val exposure: ExposureEvidence,
    val workerInstanceId: String,
    val nativeExitCode: Int?,
)
```

Значения `DESYNC_APPLIED_CONFIRMED` в MVP нет: оно допустимо только после отдельного race-free native per-group snapshot contract. Никакие raw exception messages, certificate subjects, URLs, resolved IPs и response bodies не попадают в outcome/journal. `SCHEDULING_GAP` выставляется при недопустимом monotonic провале между этапами (CPU suspend/cached freeze), а не считается сетевым timeout кандидата.

---

## 9. Evaluator: ограниченный и воспроизводимый поиск

### 9.1. Единый `LabPolicyV1`

| Параметр | Значение-ограничение | Комментарий |
|---|---:|---|
| Candidate catalog | `≤10` eligible pool entries | Static deterministic order; exact incumbent AST deduplicated |
| Parallel workers | `1` | Жёстко, не настройка |
| Quick arms | `NEUTRAL + INCUMBENT + ≤10 candidates` | До 12 fresh workers |
| Finalists | `≤2` + `NEUTRAL + INCUMBENT` | До 4 arms в confirmation |
| Confirmation | `3` валидных paired rounds; максимум `1` discarded round | Все arms round получают свежий процесс |
| Full composition check | Incumbent full plan + proposed full plan; target first, затем остальные ≤4 groups | До 2 workers; fresh TCP per probe, native process один на полный no-trigger plan |
| Worker process cap | `30` на run | 12 quick + 16 confirm max + 2 composition |
| Probe attempt cap | `112` HTTP control/target attempts на run | Консервативный hard ledger; enumerated schedule ≤109 (расчёт ниже), остаток не является скрытым retry budget |
| Read cap | `3,5 MiB` application header+body reads | `112 × 32 KiB` hard envelope; не точный cellular bill, native/TLS overhead дисклеймируется |
| Attempt deadline | `8 s` monotonic | Включает SOCKS→TLS→HTTP bounded read |
| Native readiness | `5 s` | Greeting только как liveness |
| Whole-run deadline | `300 s` monotonic | Hard UX ceiling после time-arithmetic review; `180 s` — лишь calibration p-target, превышение лимита = `BUDGET_EXHAUSTED`, не частичный winner |
| Staged Apply TTL | `5 min` и тот же process/network/config token | После процесса/reboot — не actionable |
| Re-run UX | Результат <`5 min` в том же контексте показывается до явного «Run anyway» | Первый запуск никогда не задерживается cooldown |

**Проверка арифметики верхней границы (2 finalists, 5 built-in groups):** preflight ≤2 direct HTTP controls; quick `12 × (pre-control + target) = 24`, плюс до 2 fallback controls = 26; confirmation с максимум одним discarded round `4 rounds × 4 arms × 2 = 32`, плюс ≤16 decisive post-controls и консервативно ещё 2 fallback = 50; full composition `2 plans × 5 groups × 2 = 20`, плюс ≤9 decisive post-controls (target proposed обязан пройти; для 4 collateral groups допустим paired `BOTH_FAIL`) и консервативно 2 fallback = 31. Сумма `2 + 26 + 50 + 31 = 109`; глобальное правило «не более двух degraded controls за весь run» делает реальный потолок ещё ниже. Hard ledger `112 / 3,5 MiB` округляет границу вверх, но evaluator не имеет неучтённых retry и останавливается по первому достигнутому лимиту. SOCKS greetings и TLS handshake bytes учитываются отдельными time/worker guards, а не называются HTTP attempts.

Перед запуском UI показывает бюджет; на metered network требуется отдельное подтверждение: «до 3,5 MiB чтения + служебный/TLS/ByeDPI трафик, до 5 минут». 180 s не обещается как worst-case: иллюстративный timeout-heavy путь quick (~105–110 s) + confirmation (~55–65 s) + composition (~20–35 s) + preflight/cleanup уже занимает ~185–210 s. Полная сумма всех attempt/readiness maxima ещё больше и намеренно обрывается первым first-hit budget без partial winner. Мы не обещаем точную сумму счёта оператора без native per-socket accounting.

### 9.2. State flow

```text
IDLE
  │ user Start(group) → allocate runId + persist STARTING + acquire gate + start FGS
  ▼
PREFLIGHT ── invalid route/captive/VPN/busy port ─────────────► INCONCLUSIVE / FAILED → CLEANUP
  │ snapshot confirmed; direct controls OK; persist READY
  ▼
QUICK_SCAN
  │ sequential fresh workers: NEUTRAL → INCUMBENT → eligible pool
  │ each: control → target; record typed outcome
  ▼
SELECT_FINALISTS
  ├─ controls/network/catalog globally invalid ───────────────► INCONCLUSIVE → CLEANUP
  ├─ no candidate passed quick ───────────────────────────────► NO_CONFIRMED_ALTERNATIVE → CLEANUP
  │    (incumbentQuick=PASS/FAIL shown separately; not "all strategies are bad")
  └─ choose ≤2 by quick target duration, tie = pool order ──────┐
                                                                ▼
CONFIRM (3 valid paired rounds; schedule revision + runId parity persisted)
  Two finalists, even runId (A)       Two finalists, odd runId (B: mirror F1/F2)
  R1: N → I → F1 → F2               R1: N → I → F2 → F1
  R2: F1 → F2 → N → I               R2: F2 → F1 → N → I
  R3: F2 → I → N → F1               R3: F1 → I → N → F2
  One finalist: R1 N→I→F1 / R2 I→F1→N / R3 F1→N→I (exact Latin square)
  │ decisive target negative → alternate post-control
  │ any control/environment invalid ⇒ discard WHOLE round; retry SAME row once to preserve balance
  │ second invalid round ⇒ INCONCLUSIVE; no partial pairing
  │
  ├─ NEUTRAL mixed/unstable or budget exhausted ───────────────► INCONCLUSIVE → CLEANUP
  ├─ NEUTRAL 3/3 + INCUMBENT 3/3 ──────────────────────────────► KEEP_INCUMBENT → CLEANUP
  ├─ NEUTRAL fails stably + INCUMBENT 3/3 ─────────────────────► KEEP_INCUMBENT → CLEANUP
  ├─ NEUTRAL 3/3 + INCUMBENT≠3/3 ──────────────► proposed=typed PASSTHROUGH ─┐
  ├─ no finalist 3/3 with bracketed valid controls ────────────► NO_WINNER_WITHIN_BUDGET → CLEANUP
  └─ NEUTRAL fails stably + INCUMBENT≠3/3 + ≥1 finalist 3/3 ───┤
                                                                ▼
FULL_COMPOSITION_CHECK (incumbent full plan vs proposed full plan)
  ├─ target fails / healthy collateral regresses / inconclusive ├► REJECTED_COMPOSITION → CLEANUP
  └─ pass + compose/validate actual plan ───────────────────────┘
                                                                ▼
STAGED (in-memory immutable result + applyToken; persist redacted journal; release gate/FGS)
  │ onResume + explicit Apply: TTL/continuous tracker coverage/routeFingerprint/config re-check
  ▼
EngineOrchestrator staged Apply transaction (§11), NOT LabOrchestrator
```

### 9.3. Решения evaluator

- **Quick pass:** валидный pre-control + target `PASS`. Quick target failure — лишь `QUICK_FAIL`, не доказательство устойчивой неработоспособности. При отсутствии quick-pass candidates результат `NO_CONFIRMED_ALTERNATIVE` с отдельным `incumbentQuick` статусом, а не обвинение incumbent.
- **Finalist shortlist:** минимальный quick target duration, tie — pool order; F1/F2 затем канонически упорядочиваются по catalog ID, чтобы mirror не зависел от noisy rank. Для двух finalists schedule A/B имеет position sums `7/7/8/8`, оба finalists посещают три разные позиции, а каждая pair идёт в обоих направлениях хотя бы раз. Три раунда не могут дать четырём arms одинаковый mean position; mirror по `runId` убирает постоянный перекос между запусками и целиком записывается в evidence. Последовательный quick подвержен temporal drift, поэтому quick latency/fail не выдаются за устойчивый verdict.
- **Baseline decision matrix:**
  - `NEUTRAL=3/3, INCUMBENT=3/3` → `KEEP_INCUMBENT / HTTPS_EQUIVALENT`;
  - `NEUTRAL=3/3, INCUMBENT≠3/3` → `INCUMBENT_HARMS_TARGET / NEUTRAL_HEALTHY`: direct path уже работает, MVP **не предлагает** новый fake/split/OOB override. В `STAGED` допускается только typed `PASSTHROUGH` для этой группы — уже измеренный NEUTRAL action, явно названный «отключить desync для группы», а не «стратегия обхода»;
  - `NEUTRAL` нестабилен между confirmation rounds → `INCONCLUSIVE_UNSTABLE_BASELINE`, winner не создаётся;
  - стабильно failing `NEUTRAL + INCUMBENT=3/3` → `KEEP_INCUMBENT`.
- **Confirmed bypass recovery:** только при стабильно failing `NEUTRAL`, `INCUMBENT≠3/3` и finalist `3/3` с валидными bracketing controls. Exposure помечается `DIFFERENTIAL_ENGINE_EFFECT`, не подтверждённым native group counter.
- **Decisive negative:** в confirmation/composition/canary признаётся только после alternate post-control; иначе round invalid/discarded либо canary `ABORTED_INCONCLUSIVE`.
- **Tie-break среди confirmed finalists:** медиана confirmation target duration; различие учитывается только если больше `max(100 ms, 15% от большей медианы)`, иначе pool order. Это provisional policy constant для device calibration, не статистическое обещание QoE.
- **Provider/control/network invalidity** никогда не записывается как плохой кандидат и не порождает 👎. `NO_WINNER_WITHIN_BUDGET` в UI означает именно ограниченный поиск, а не «все стратегии плохие».
- **В walking skeleton** выполняются только `PREFLIGHT → NEUTRAL → INCUMBENT → CLEANUP → DIAGNOSIS`; evaluator уже принимает те же `TrialResult`, поэтому расширение до quick/confirm не меняет worker/probe/journal contracts.

---

## 10. Per-DomainGroup composer: design spike → production contract

### 10.1. Факты pinned ByeDPI, определяющие грамматику

- [`find_dp()`](https://github.com/first-agent-dev/test/blob/b2d7b5445d67c469d0a6d1b1ee14c1fe0e77913a/app/src/main/cpp/byedpi/extend.c#L557-L581) выбирает группу по L3/L4/proto и TLS SNI / HTTP Host; [`host_cmp()`](https://github.com/first-agent-dev/test/blob/b2d7b5445d67c469d0a6d1b1ee14c1fe0e77913a/app/src/main/cpp/byedpi/mpool.c#L38-L53) делает exact или dot-boundary suffix match.
- [`parse_args()`](https://github.com/first-agent-dev/test/blob/b2d7b5445d67c469d0a6d1b1ee14c1fe0e77913a/app/src/main/cpp/byedpi/main.c#L1320-L1345) при `all_limited=true` сам добавляет пустую группу — unmatched TCP идёт passthrough. Отдельный trailing `-A n` без необходимости не генерируем.
- [`on_trigger()`](https://github.com/first-agent-dev/test/blob/b2d7b5445d67c469d0a6d1b1ee14c1fe0e77913a/app/src/main/cpp/byedpi/extend.c#L343-L400) ищет следующую trigger-compatible группу **без повторной проверки её hostlist**. Поэтому произвольные `-A t/r/s/c` блоки в per-group цепочку вставлять нельзя.
- В no-trigger pool path `cache_add()` вызывается только из `on_trigger()`, поэтому IP cache не должен наполняться. Тест двух hosts на одном IP всё равно обязателен: он фиксирует допущение и защищает будущее расширение грамматики.
- `data_from_str()` обрабатывает inline `:...` как C-form data. Наши canonical ASCII domains содержат только буквы/цифры/`-`/`.` и `\n`-сепаратор, поэтому file paths и escape injection исключены.
- `dp->bit = 1 << dp->id` делает неограниченное число групп небезопасным. Composer cap — **максимум 8 materialized blocks и 16 native groups включая implicit passthrough**; built-in MVP использует до 6–7.

### 10.2. Разрешённая MVP-грамматика

Для каждого materialized block:

```text
--hosts :domain-1\ndomain-2 <одна single-group/no-trigger typed AST>
```

Между разными blocks ровно один `--auto n`; в конце общие listener args. Пример:

```text
--hosts :youtube.com\ngooglevideo.com\n…        <AST pool-03>
--auto n
--hosts :instagram.com\ncdninstagram.com\n…     <AST pool-07>
--auto n
--hosts :discord.com\n…\n<custom residual>      <общий base AST>
--ip 127.0.0.1 --port 1080
# parse_args() добавляет empty passthrough group для всех прочих SNI/Host
```

**Отклоняются для composed plan:** любой block с `groups.size != 1`, любой trigger кроме `NONE`, strategy-owned `-H`, file-based `-H`, listener/cache/protect/file options из block AST, UDP/`-a`, cross-strategy suffix overlap, orphan/disabled override и превышение любого budget. Legacy single-preset config продолжает поддерживать прежний typed importer; ограничение относится к per-group composition.

### 10.3. `SessionPlan` v2 и checked envelope — один runtime SSOT

Текущая пара `domain-sets.json + SessionState(strategyLine, flatDomains)` не может атомарно выразить владельца hostlist и per-group action. Вместо параллельных mutable ключей и второго JSON-SSOT вводится один версионный `EnginePlanEnvelope` в private `noBackupFilesDir/engine-plan-v2/` (bounded canonical codec `MAX_ENVELOPE_BYTES = 2_359_296` / 2,25 MiB, выведенный ниже):

```kotlin
data class EnginePlanEnvelope(
    val schemaVersion: Int,                  // ENGINE_PLAN_ENVELOPE_V2
    val generation: Long,                    // strictly increasing, checked against filename
    val committedPlan: SessionPlan,          // only committed last-good configuration
    val pendingTransition: PendingTransition?,
    val requestedExecution: RequestedExecution?,
)

data class PendingTransition(
    val txId: String,
    val origin: TransitionOrigin,            // LAB_APPLY | MANUAL_SWITCH
    val incumbentPlanHash: String,
    val targetPlan: SessionPlan,             // typed, not a raw argv string
    val phase: TransitionPhase,              // PREPARED/STOPPING/.../USER_STOP_REQUESTED
    val requiresCanary: Boolean,             // true for Lab Apply
)

data class RequestedExecution(
    val runId: String,
    val planHash: String,
    val role: ExecutionRole,                 // COMMITTED | APPLY_TARGET | ROLLBACK_INCUMBENT
    val bootId: String,
    val argsDigest: String,                  // derived execution receipt, not plan SSOT
)

sealed interface SessionPlan {
    data class LegacyFlat(
        val baseLine: String,                // inert provenance; parsed to AST on materialize
        val domains: List<String>,           // exact old order for byte-identical migration
        val editorSelection: DomainSetSelection?, // non-runtime draft if divergent v1
    ) : SessionPlan

    data class Scoped(
        val baseLine: String,
        val selection: DomainSetSelection,   // sole persisted owner of groups/custom domains
        val overrides: List<GroupOverride>,  // canonical sorted by groupId
    ) : SessionPlan
}

data class GroupOverride(
    val groupId: String,                     // built-in group only in MVP
    val action: GroupAction,
)

sealed interface GroupAction {
    data object Passthrough : GroupAction    // measured NEUTRAL; no desync block emitted
    data class UsePreset(
        val presetId: String,                // audited catalog ID for Lab-created override
        val strategyLine: String,            // inert provenance; lowered only via parsed AST
    ) : GroupAction
}

data class MaterializedPlan(
    val source: SessionPlan,
    val argv: List<String>,                  // actual production listener 1080
    val planHash: String,                    // internal equality fingerprint
    val domainSetHash: String,
    val blocks: List<MaterializedBlock>,
    val effectiveAssignments: List<GroupAssignment>, // includes PASSTHROUGH explicitly
    val label: String,
    val isPerGroup: Boolean,
)
```

**Почему не `SharedPreferences.Editor` и не «просто `AtomicFile`».** [AOSP `SharedPreferencesImpl.commit()`](https://android.googlesource.com/platform/frameworks/base/+/android-15.0.0_r1/core/java/android/app/SharedPreferencesImpl.java#L602-L627) сначала меняет in-memory map, затем пишет XML; `false` не откатывает память, а после interrupt не доказывает disk outcome. В свою очередь Android 15 [`AtomicFile.finishWrite()`](https://android.googlesource.com/platform/frameworks/base/+/android-15.0.0_r1/core/java/android/util/AtomicFile.java#L172-L187) лишь логирует ошибку `FileUtils.sync()`/`close()` и всё равно делает rename. Поэтому оба API недостаточны как доказательство durable Apply.

**Минимальный checked single-writer protocol (`EnginePlanStore`):**

1. Все записи сериализуются одним main-owned writer на I/O executor; `:engine` файлы не читает, UI получает immutable snapshot после callback. Manual switches используют тот же `PendingTransition`, а config update при остановленном engine — тот же generation writer.
2. Файл содержит canonical JSON + `schemaVersion/generation/txId/SHA-256`. Cap `2_359_296` bytes = `2 ×` [`FileDomainSetPersistence.MAX_PERSISTENCE_BYTES (1 MiB)`](https://github.com/first-agent-dev/test/blob/b2d7b5445d67c469d0a6d1b1ee14c1fe0e77913a/app/src/main/kotlin/io/github/firstagentdev/byezapret/DomainSetStore.kt#L134-L159) + `256 KiB` на escaped AST/base/overrides/receipts/schema: даже две максимально допустимые v1 selections не отсекаются произвольным typical-case лимитом. Это fail-closed верхняя граница, не ожидаемый размер; truncate/drop запрещены. Сначала создаётся unique sibling `.tmp`; checked `flush + FileDescriptor.sync()`; затем same-directory atomic `android.system.Os.rename(tmp, final)`; checked `fsync` parent directory через `Os.open/Os.fsync/Os.close`; bounded read-back сверяет bytes/checksum/generation.
3. Только исход **`APPLIED`** публикует новый authoritative in-memory envelope. Ошибка **до** rename = `NOT_APPLIED` (старые finals не тронуты, tmp best-effort удаляется). Любая неопределённость от rename/directory-sync/read-back = **`UNKNOWN`**, а не автоматический `false ⇒ old`.
4. При `UNKNOWN` writer блокирует новые transitions, сканирует каталог и сверяет live engine receipt. Startup и in-place reconciliation выбирают **highest valid generation**. Повреждённый/oversize final с generation выше последней valid, duplicate generation с разным hash или unreadable scan = `CONFIG_CORRUPT`; молчаливо подставить старый plan и продолжить engine запрещено. Orphan `.tmp` в выборе не участвует.
5. После `APPLIED` сохраняются текущая и одна предыдущая valid generations; более старые finals и stale tmp удаляются bounded cleanup с directory sync. Таким образом crash даёт целую старую или целую новую запись, но не смесь ключей. Если rename был виден до crash, но потерян после reboot из-за незавершённого directory sync, recovery журналирует `COMMIT_UNKNOWN_RECONCILED` с фактическим durable winner, а не выдуманной гарантией.
6. Raw argv не хранится как plan truth. `RequestedExecution` связывает typed `planHash` с engine `runId/bootId/argsDigest`; при load/adoption argv детерминированно materialize-ится заново и digest обязан совпасть. `planHash` включает canonical typed AST/actions, scopes, composer/policy schema и engine revision; stored hash перепроверяется.

**Миграция и единый owner:**

- **v1 consistent:** если flat `SessionState.hostlistDomains` согласован с compiled `DomainSetSelection`, создаётся `Scoped(overrides=[])`.
- **v1 divergent/corrupt pair:** создаётся `LegacyFlat` из фактически запущенного `SessionState` + inert `editorSelection`; UI просит один раз пересохранить Domain Set перед per-group Lab. Владельцы доменов не угадываются. Primary/current generation нечитаема после миграции = `CONFIG_CORRUPT` и neutral/explicit recovery по Q3.
- **`DomainSetStore` больше не владеет вторым persisted runtime selection:** остаётся pure validator/compiler/codec. Draft редактируется в памяти и сохраняется только как часть нового `SessionPlan.Scoped` в envelope; `domain-sets.json` и legacy prefs читает только `LegacySessionMigration`.
- **Byte-identical baseline:** `LegacyFlat` и `Scoped(overrides=[])` после глобального exclude subtraction и coalescing одинакового base AST выдают ровно старый strategy argv + те же neutral listener args. Union scopes равен старому `compiled.scope.effectiveDomains`. Внутри merged block сохраняется текущий `distinct().sorted()` порядок; redundant parent/child не сворачиваются Kotlin-композером, чтобы не ломать byte parity.
- **Manual global choice:** без overrides Pool tap/import/Next работают как раньше. При `isPerGroup` destructive global действие требует **pre-action confirmation в приложении** со списком сбрасываемых overrides. Shade/notification Next не стирает и не частично меняет план молча: открывает приложение с объяснением либо возвращает truthful blocked result. Lab Apply — единственный автоматический creator override; `Reset overrides` также подтверждается.
- **DomainSet edit:** сохраняет overrides только для остающихся enabled non-empty groups; pre-save diff заранее показывает удаляемые disabled bindings и passthrough bindings. Изменение scope инвалидирует старое Lab evidence, но не считается сетевым 👎. Полная композиция заново проходит overlap/white-SNI/native validation до новой generation.
- **Все consumers переезжают в LAB-S3:** MainActivity pool/import/DomainSet flows, `PoolLadderPort`, `StrategyPoolUi`, `StrategySnapshot`, `VpnModeService` host snapshot, shade sync, feedback, cold start. Один `MaterializedPlan` атомарно поставляет base/overrides/selection/argv/label/planHash всем views и contours. Mechanical gate запрещает прямые записи legacy session/last-good/runtime/domain-set keys вне `LegacySessionMigration`. `ActiveStrategy`, feedback и `RunJournal` идентифицируют конфигурацию через `planHash + baseStrategyId + typed actions`; base `line` сам по себе недостаточен.

**Admission legacy configs:** strategy-owned `-H` и multi-group/trigger base продолжают materialize через legacy single-preset adapter без per-group переписывания. `SEARCH_GROUP` для них отклоняется до worker с typed `UNSUPPORTED_INCUMBENT_SHAPE`, потому что single-group `targetAssignment` не существует. `DIAGNOSE_INCUMBENT` может испытать exact full argv только если probe входит в effective scope, обязательно сохраняя `scopeOrigin`; per-group Apply для strategy-owned `-H` запрещён.

### 10.4. Алгоритм `ScopedPlanComposer`

1. Выполнить существующую validation/normalization selection и сначала вычислить **единый global enabled exclude set**, как в текущем `DomainSetStore`. Применить **весь этот set** к includes каждой enabled group и custom residual по текущему `include == exclude || include.endsWith(".$exclude")` контракту, затем `distinct().sorted()` внутри bucket. Cross-group parent exclude (A включает `shop.example.com`, B исключает `example.com`) обязан удалить домен из A и сохранить старое union-поведение.
2. Разрешить каждой группе effective `GroupAction`: override `UsePreset/Passthrough` или base; custom всегда base. Проверить engine/capability/white-SNI против полного active desync scope.
3. **До удаления любого bucket** проверить между всеми buckets с разными canonical actions (включая `Passthrough`) попарное отсутствие `a == b`, `a.endsWith(".$b")`, `b.endsWith(".$a")`. Любое пересечение = typed `AMBIGUOUS_SCOPE(leftGroup, rightGroup)`, не first-match guess. Built-in catalog test обязан удерживать built-in groups disjoint.
4. Объединить desync buckets с одинаковым canonical AST в один block в порядке первого catalog appearance; domains каждого merged block — `distinct().sorted()`. Поэтому отсутствие overrides даёт один legacy block. `Passthrough` buckets не получают desync block: при наличии других `--hosts` их обрабатывает native implicit empty passthrough group; если desync blocks не осталось, исполняется обычный neutral listener argv. `effectiveAssignments` явно сохраняет каждый passthrough group.
5. Сгенерировать block argv + `--auto n` boundaries + listener args; посчитать exact `args`, chars и UTF-8 bytes, native groups и per-block breakdown.
6. Проверить `NativeArgvBudget(128, 4096)`, hostlist entry/input caps, `≤8 blocks`, `≤16 native groups`, Bundle bound. Превышение = typed `BUDGET_EXCEEDED`, без truncate/drop.
7. `ByedpiConfiguration`, validator client/service, engine service/client и Lab worker импортируют один `NativeArgvBudget`. Старые `320 / 24_576` как второй runtime contract удаляются.

### 10.5. Обязательный design spike до поиска/UI overrides

**Host/JVM:** golden vectors, coalescing, byte parity, cross-group parent exclude и равенство union buckets старому compile, exact/suffix/dot-boundary (`notyoutube.com` ≠ `youtube.com`), parent/child overlap в разных группах, custom residual, disabled groups, legacy admission matrix, max budgets и mutation tests.

**Android local raw-HTTP fixture (без внешней сети):**
- Один server на `127.0.0.1`; SOCKS CONNECT идёт к одному IP, requests содержат `Host: a.test`, `b.test`, `outside.test`.
- Block A использует детерминированный `-M h`, block B — `-M d`; fixture читает raw request bytes и различает выбранную группу. `outside.test` обязан прийти неизменным — доказательство implicit passthrough. Отдельный `PASSTHROUGH` override для A обязан дать unchanged `a.test`, сохранить mutation B и не менять overlap guard.
- Повторить `a.test → b.test → a.test` на одном IP; проверить отсутствие ложного cache routing в no-trigger grammar.
- Два request на одном TCP соединении показывают default `-R` (обработан только первый); production probe обязан открывать новое соединение.
- Trigger-containing block должен быть отклонён Kotlin composer’ом; отдельный spike-тест фиксирует опасную native semantics `on_trigger`, чтобы будущее ослабление guard не прошло незамеченным.
- Максимальная built-in composition проходит реальный `:validator` и fresh `:lab`; over-budget composition получает typed rejection до JNI.

### 10.6. Full composition collateral gate

До `STAGED` победитель вставляется в **полный** `SessionPlan`, включая прошлые overrides и custom residual:

1. Fresh worker с incumbent full plan: target group первой, затем один catalog target на каждую другую enabled built-in group; перед каждым target свой control. Несколько fresh-TCP probes в одном worker допустимы: native plan не меняется, grammar no-trigger и IP cache не наполняется.
2. Fresh worker с proposed full plan: тот же набор в том же порядке на другом fresh process. Target-first минимизирует расстояние от confirmation; deterministic group order фиксируется в journal. При первом доказанном regression worker может завершить composition досрочно.
3. Target group обязана пройти; decisive negatives проверяются alternate post-control. Любая группа `INCUMBENT_PASS → CANDIDATE_TARGET_FAILURE` или inconclusive comparison блокирует Apply. `BOTH_FAIL_SAME_CLASS` при валидных controls отображается как pre-existing unverified, а не «стало хуже».
4. Custom scope не имеет synthetic certification, но её base AST и effective hostlist обязаны остаться неизменными по typed plan diff.
5. Actual production `1080` argv дополнительно проходит существующий isolated `:validator` уже в начале Apply.

---

## 11. Explicit Apply: staged switch, canary и rollback

### 11.1. Предусловие: immutable production run context

До Apply закрывается найденный в I05 дефект старого scope/profile: `SwitchTarget`/новый `ApplyTarget` несёт заранее вычисленный `EngineRunContext(targetPlan, targetEffectiveScope, networkToken)`. Validation, start, journal и rollback не вызывают provider, читающий старую persisted SessionState. Обязательны regression tests `session → -H`, `-H(A) → -H(B)`, `-H → session`, target FAILED и rollback. Per-group Apply для strategy-owned `-H` остаётся unsupported. В MVP Apply требует **живой matching incumbent** (`RUNNING_INCUMBENT_REQUIRED`): если proxy остановлен, кнопка предлагает обычный явный Start, а не объявляет canary без production process.

### 11.2. Transaction state flow

```text
[Lab STAGED: same process + continuous tracker coverage, age <5m, same epoch/routeFingerprint/planHash/runId/vpnMode]
                                  │ user confirms brief engine restart / possible connection reset
                                  ▼
VALIDATE_TARGET (:validator on exact 1080 argv; running incumbent receipt matches context)
                                  │ checked generation{committed=incumbent, pending=PREPARED, requested=incumbent}
                                  ▼
persist STOPPING → STOP_INCUMBENT (VPN stays up; expectedGapOpen=true) → AWAIT_EXIT
                                  │ checked generation{pending=OLD_EXITED, requested=null}
                                  ▼
persist STARTING_TARGET + RequestedExecution(APPLY_TARGET) → START_TARGET
                                  (envelope.committedPlan STILL contains incumbent)
                                  ▼
RESULT_READY(targetRunId/receipt) → persist CANARY before publishing canary
                                  ▼
BOUNDED_CANARY_1080 (≤20s, ≤6 HTTP attempts: 2× pre-control→target; negative→alternate post-control)
       │                                           │                              │
       │ all valid + target passes                 │ failed/timeout/stale        │ explicit Stop Proxy
       ▼                                           ▼                              ▼
CHECKED COMMIT GENERATION:                  ROLLBACK ONCE:                  USER_STOP_WINS:
committed=target, pending=null,             persist ROLLING_BACK;           invalidate token immediately;
requested=COMMITTED(target receipt)         stop target→await exit→         persist USER_STOP_REQUESTED
→ publish ActivePlan                        persist/start incumbent once;   best-effort + cascade stop;
                                            on READY clear pending          never restart incumbent;
       │                                    show ROLLED_BACK                after confirmed death persist
       ▼                                                                    stopped envelope/incumbent plan
COMMITTED + optional manual official-app check / fingerprint-guarded Revert as new transaction
```

- Все transition записи используют checked protocol §10.3. Authoritative memory/UI меняются только после `APPLIED`; между envelope и фактическим engine нет смеси SharedPreferences/XML keys. До commit UI показывает incumbent как last-good и target как pending.
- **Commit `NOT_APPLIED` (ошибка до rename):** authoritative record всё ещё `CANARY` с committed incumbent; live target останавливается, затем выполняется один bounded rollback, если store исправен.
- **Commit `UNKNOWN`:** нельзя решать по старой памяти. Writer сначала сканирует generations и сверяет live target receipt:
  - highest valid = новый committed target + live receipt совпал → повторно проверяется directory durability; только после checked reconciliation публикуется `COMMITTED`;
  - highest valid = прежний pending → обычный bounded rollback;
  - storage по-прежнему degraded/unreadable → target останавливается, engine остаётся down в `STORAGE_DEGRADED/CONFIG_CORRUPT`, без ложного «восстановлено».
- **Rollback-storage failure:** target всё равно останавливается, чтобы не осталась неучтённая активная конфигурация; restart без durable receipt не объявляется восстановлением. Сохранённый incumbent не перезаписывается; cold recovery повторяет scan, когда storage доступен.
- **User Stop:** токен инвалидируется синхронно до любого I/O, поэтому поздний canary/commit callback уже не может победить. Durable `USER_STOP_REQUESTED` и cascade stop инициируются немедленно; storage failure не задерживает stop и никогда не вызывает restart. Pending очищается только после authoritative terminal + checked stopped envelope.
- `expectedGapOpen=true` непрерывно удерживается от первого stop incumbent до `COMMIT`, `ROLLED_BACK(READY)` либо truthful terminal `ROLLBACK_FAILED/STOPPED`; `VpnModeService` не трактует canary/rollback restart как неожиданный outage. **v1.3 (F-01):** тот же gap owner обязан переоткрывать gap на post-READY rollback restart и в текущем обычном switch-пути: на HEAD `promoteSwitch` (`EngineOrchestrator.kt:693–714`) оставляет `switchActive=true` и снимает `expectedGapOpen`, а `beginRollback` (:748–785) gap не открывает, поэтому monitor может принять rollback restart за outage. SLICE-I06-1 вводит state-derived gap owner и явную rollback-arm semantics, не меняя закреплённое поведение `stoppedAfterReadyDuringActiveSwitchAlsoRollsBack`. `attemptedLine`/`journalTerminal` (:716–745) перестают читать `DpiUiState.activeStrategy` как атрибуцию run. Смена VPN mode отменяет canary по generation; старый callback не закрывает новую transaction window. Обычный `requestNext()` и новый Lab заблокированы shared gate.
- Canary через `1080` доказывает **новый production process + exact argv + runtime target/control path**. При включённом VPN он не доказывает synthetic путь app→TUN→HEV, потому что собственный UID excluded; HEV config при этом не меняется. Official-app check остаётся отдельным.
- Каждый decisive negative target в canary проверяется alternate post-control в пределах общих `≤6 attempts`; если fallback/post-control не помещается, canary завершается `ABORTED_INCONCLUSIVE`, не обвиняет стратегию и не коммитит target. Control/provider/network failure обрабатывается так же.
- Если единственный bounded rollback сам падает, состояние `ROLLBACK_FAILED / engine down` показывается честно; бесконечный restart/neutral loop запрещён. После rollback на новой сети UI говорит «предыдущая конфигурация восстановлена; bypass на новой сети не подтверждён», а не «сеть здорова».

### 11.3. Process death и reboot во время Apply

`DpiRuntimeSupervisor.coldStart()` сначала выполняет checked scan/reconciliation и только затем обычный engine adoption:

- **Corrupt highest generation / conflicting valid generation:** `CONFIG_CORRUPT`; живой неизвестный engine останавливается, а не усыновляется. Предыдущая valid generation может быть показана для explicit recovery по Q3, но не применяется молча поверх новой повреждённой.
- **Нет pending:** adoption допускается только при совпадении `requestedExecution(runId, planHash, bootId, argsDigest)` с live engine receipt.
- **Same boot + `PREPARED` + живой matching incumbent:** stop ещё не был авторизован этой фазой; recovery записывает abort новой generation и оставляет incumbent работать.
- **Same boot + любая более поздняя pending phase (`STOPPING/OLD_EXITED/STARTING_TARGET/CANARY/ROLLING_BACK/USER_STOP_REQUESTED`):** живой target никогда не усыновляется как committed. Supervisor прекращает/дожидается любого transition engine и подтверждает terminal state. Если процесс-владелец умер посреди Apply, recovery **не делает слепой same-boot restart incumbent**: записывает `committed=incumbent, pending=null, requested=null` и показывает `INTERRUPTED_PREVIOUS_PLAN_RETAINED — нажмите Start` (для Stop — `STOPPED`). Это сознательная availability-уступка ради `USER_STOP_WINS` даже в узком окне «tap Stop → смерть до durable callback».
- **Новый boot:** target прошлого boot не считается живым. Для durable committed-target generation действует обычный existing opt-in boot policy; для старого pending сохраняется committed incumbent, журналируется `ABORTED_REBOOT`/`COMMIT_UNKNOWN_RECONCILED`. `USER_STOP_REQUESTED` запрещает restart; остальные interrupted phases запускают incumbent на boot только если это уже разрешено существующей opt-in boot policy и recovery record успешно записан.
- **Commit generation полностью durable:** это обычный committed run, cold start использует receipt-checked adoption.
- Журналируются этапы `requested → oldExited → targetReady → canaryFinished → committed/rolledBack/interrupted` с monotonic timestamps внутри boot; wall time используется только для отображения/cross-boot diagnostics.

### 11.4. Official-app oracle и Revert

После commit UI предлагает открыть официальное приложение и отметить конкретную capability (`YouTube VOD 60–120 s + seek`, `Instagram feed`, `Instagram Reels`) как `PASS/FAIL`. Это отдельный `USER_CAPABILITY_VERDICT`, привязанный к `planHash` и network session; он не перезаписывает synthetic HTTPS outcome. `Revert Lab change` использует сохранённый локально previous plan и выполняет ту же staged canary-транзакцию, а не прямую запись файла/prefs. Revert допускается только при `currentCommittedPlanHash == appliedTargetPlanHash` и актуальных preconditions: более поздние DomainSet/base/override edits он не затирает, а предлагает открыть конфигурацию.

---

## 12. Persistence, privacy и диагностика

### 12.1. Хранение

| Store | Содержимое | Границы / lifecycle |
|---|---|---|
| `EnginePlanStore` (checked generations) | Один `EnginePlanEnvelope`: committed `SessionPlan` v2 (включая selection) + `pendingTransition` + execution receipt | `noBackupFilesDir/engine-plan-v2/`, `≤2,25 MiB`/generation, максимум 2 finals; checked file+dir sync/read-back и `UNKNOWN` scan; Lab search не пишет |
| `LegacySessionMigration` | Одноразовое чтение v1 prefs + `domain-sets.json` | После миграции прямые legacy/domain-set writers запрещены mechanical gate; divergent v1 → `LegacyFlat` |
| `LabOutcomeStore` | Last allocated `runId`, `STARTING/READY/TERMINAL`, boot marker | Один main writer, малый checked file; cross-process lock не нужен, т.к. `:lab` ничего не пишет; запись STARTING обязательна до FGS |
| `LabJournal` | До `10` целых run bundles, общий cap `256 KiB` | `noBackupFilesDir`, write once на terminal вне main thread; eviction целым bundle |
| In-memory staged result | Winner + full target plan + applyToken | Только main process, TTL 5 min; не экспортируется как secret config |

Открытый run после process death закрывается как `INTERRUPTED`, не как 👎 всем уже опробованным arms. При переполнении bundle сохраняются arm summaries и `droppedCounts/truncated=true`, а не orphan хвост attempts.

### 12.2. Export allowlist

Разрешены: schema/policy/catalog revisions, app/engine versions, run result, built-in group/probe IDs, catalog strategy IDs, typed codes/stages, timings, byte counts, IP family, transport/metered, opaque local session/config tokens, summary counts.

Запрещены: raw `strategyLine` и materialized `-H`, custom domains, unsalted hashes маленьких custom sets, full URLs/query strings, resolved/local/public IPs, DNS server IPs, SSID/BSSID/MCC/MNC/cell IDs, certificate details, payload, arbitrary exception/native log text, Android IDs.

- Для custom base/export identity используется `CUSTOM` + keyed локальным random secret token либо случайный local config UUID; dictionary-guessable SHA256 custom scope не экспортируется.
- Clipboard/export запускается только пользователем; на поддерживаемых API clip помечается sensitive. **v1.3:** полный JSON через Share идёт через `FileProvider` `content://` (pinned `androidx.core:core`, `res/xml/diagnostics_share_paths.xml`, cache-only файл, transient read grant, очистка на Clear/next export); при отсутствии provider/grant export fail-closed, `file://`/world-readable не используется. Save — SAF `ACTION_CREATE_DOCUMENT`. Diagnostic journal использует opaque config refs (`cfg-N`), а не raw/unsalted hashes custom strategy lines/domain sets.
- Android native tag `proxy` может писать debug диагностику upstream. Lab worker в release не включает дополнительный verbose logging и не копирует logcat в export; локальный composer fixture использует только `.test` names.

---

## 13. UX и Android lifecycle

### 13.1. Поток пользователя

1. В DomainSet/главном экране пользователь открывает `LabActivity`; выбор содержит только enabled built-in groups с non-empty effective scope.
2. Walking skeleton: кнопка **«Диагностика текущей стратегии»**. MVP: **«Подбор для группы»**; при metered network отдельный budget consent, при Proxy STOPPED для Search — понятная подсказка сначала запустить Proxy.
3. Во время run один экран и notification рендерят `phase`, `completedWorkers/totalBound`, текущий public arm label, elapsed и Cancel. Не показывается ложный процент, если upper bound зависит от finalists.
4. Terminal экран различает: `KEEP_INCUMBENT`, `STAGED_PASSTHROUGH`, `STAGED_DESYNC`, `NO_CONFIRMED_ALTERNATIVE`, `NO_WINNER_WITHIN_BUDGET`, `INCONCLUSIVE`, `CANCELLED`, `FAILED`. Для `NEUTRAL_HEALTHY` CTA прямо говорит «Отключить desync для этой группы»; для каждого candidate доступен typed summary без технического шума, а quick/ограниченный бюджет не подаются как абсолютный приговор.
5. `STAGED` явно перечисляет: tested probe IDs, что именно не доказано (playback/QUIC/custom domains), **что проверен только слой движка ByeDPI — lab/canary идут мимо TUN/HEV из-за own-UID exclusion (§2.1, §11.2), полный production-путь доказывает только official-app oracle**, какие другие groups проверены/уже были unverified, ожидаемый короткий restart. Кнопка **Apply** исчезает/блокируется при stale token.
6. После commit доступны official-app checklist, capability-specific vote, fingerprint-guarded `Revert` и `Export diagnostics`. При активных overrides любые destructive global Pool/Import/Next/Reset действия требуют предварительного подтверждения; shade Next только открывает объяснение и не стирает план.

### 13.2. Тонкий View-слой и selectors

Отдельная `LabActivity` предпочтительнее добавления сотен строк в уже большой `MainActivity`; новых UI frameworks не требуется. Все решения приходят из вычисленных `LabUiState.canStart/canCancel/canApply/canRevert/canExport`.

Предлагаемые стабильные resource selectors (создаются вместе с feature, ghost selectors запрещены):

- `R.id.lab_group_list`, `R.id.lab_start_button`, `R.id.lab_cancel_button`;
- `R.id.lab_phase_text`, `R.id.lab_progress_text`, `R.id.lab_budget_text`;
- `R.id.lab_results_container`, `R.id.lab_apply_button`, `R.id.lab_revert_button`, `R.id.lab_export_button`;
- notification explicit actions `ACTION_LAB_CANCEL`, `ACTION_LAB_OPEN`, routed в тот же supervisor; extras ограничены `runId` и проверяются на stale.

Поведение вне UI: Activity death — run продолжается; rotation — replay текущего owner state; `onResume` staged результата — полная revalidation и `STALE_REVALIDATE` после freeze/coverage gap; Recents swipe — cancel Lab (production engine остаётся по своему INV7 contract); FGS `onTimeout` для dataSync — cancel + truthful terminal; reboot — нет Lab autostart; notification permission denied — пользовательский foreground flow всё равно получает in-app state, а системные ограничения фиксируются, не маскируются.

---

## 14. Эволюционный план: walking skeleton → MVP

> Все IDs ниже — **предлагаемые design IDs**. Перед кодом их нужно перенести в активный `increment-06`, назначить официальные CT/TEST IDs без коллизий и ровно один primary invariant на CT. Текущий I06 имеет `status: OUTLINED`, поэтому этот документ сам по себе implementation gate не открывает.

**Релизная нарезка (v1.2):** LAB-S1 — независимо релизабельный срез: ноль записей в production config, пользовательская ценность (диагностика текущей стратегии) есть и без поиска/Apply. S2+S3+S4 релизятся **только вместе** (staged-результат без персистентных overrides и Apply бесполезен), и включение Search/Apply по умолчанию в первом релизе этой тройки обусловлено agreement-строками LAB-S5 (см. §18, V-05). Инцидентная возможность §16 (отключить Search/Apply, оставить Diagnose) подтверждает независимость S1.

### Gate P0 — синхронизация нормативных документов

- Активировать/детализировать I06 Lab slices и ledger; явно записать разрешение **manual isolated Lab + user-confirmed Apply/canary** и сохранение запрета autonomous admission/production health switching до отдельного Q50 решения.
- Проверить blocked Android connectivity-check на целевых сетях и либо подтвердить применимость PolicyV1 `VALIDATED`, либо открыть отдельный Q для альтернативного controls-based gate; молчаливо ослаблять admission нельзя.
- Зафиксировать callback-owner vs coroutines decision, probe catalog calibration owner и допустимость HTTPS-only MVP с manual official-app oracle.
- Добавить CT для `EngineRunContext` fix и SessionPlan migration до production Apply.

### LAB-S0 — два feasibility/design spikes (без пользовательского auto-flow)

**Primary invariants:** `INV5` для disposable worker/route; `INV4` для composer.  
**Разрешённая зона:** manifest + private worker skeleton + test-only fixture; `ScopedPlanComposer` и JVM tests; никаких изменений production switch.

**DoD / stop conditions:**
1. На Nothing Phone (3a), Wi-Fi и LTE, VPN off/on: `:engine` PID/runId/args и `1080` не меняются; `:lab` получает новый PID/instance, bind и loopback `1081` работают, **actual native upstream** local-address match доказан debug/test diagnostic, после stop процесс и порт исчезают. Во время полного screen-off/background run main не получает `hasAboveClient/cached frozen`, а TG transfer продолжается.
2. Worker death/client death/timeout/occupied `1081` дают typed outcome; второй request в том же worker отклонён.
3. Local raw-HTTP composer spike проходит A/B/outside/same-IP/`-R`; global cross-group exclude сохраняет byte-parity; trigger/overlap/budget guards краснеют при producer-removal mutation.
4. Любой неподтверждённый underlay или невозможность чистого process reset = **STOP/REPLAN**, не fallback.

### LAB-S1 — Walking skeleton: диагностика текущей группы end-to-end

**User value:** «Работает ли моя текущая стратегия для этого HTTPS target прямо сейчас, если запустить её отдельно от production?»  
**Primary invariants:** `INV5` (context/evaluator), `INV7` (owner/FGS lifecycle), `INV3` (journal/export).

**Вертикаль:** `LabActivity → Supervisor → LabOrchestrator → LabSessionService → NEUTRAL + INCUMBENT workers → ProbeEngine → typed Diagnosis → LabJournal/Export`.  
**Явно нет:** candidates после incumbent, finalists, winner, overrides, Apply, production restart.

**Ключевые контракты/тесты:**
- `CT-I06-LAB-1.1 (INV5)`: immutable context, all-fields snapshot, stale callbacks, Busy, no production writes.
- `CT-I06-LAB-1.2 (INV7)`: runId phases, Activity recreation, Recents cancel, binder death both ways, FGS timeout, cold-start INTERRUPTED, запрет `BIND_ABOVE_CLIENT` и screen-off non-freeze supervision.
- `CT-I06-LAB-1.3 (INV5)`: probe stages, SOCKS5h, wrong SAN/certificate rejection, repeated canary FD-closure check, fresh connection, monotonic deadline, chunk/content-length/EOF caps, controls classification.
- `CT-I06-LAB-1.4 (INV3)`: bundle eviction/truncation и allowlist export с planted secret/custom domain/URL/exception.

**Allowed files (предлагаемый maximum blast radius):** новые `lab/{LabContracts,LabOrchestrator,LabProbe,LabWorkerClient,ByedpiLabWorkerService,LabSessionService,NetworkSessionTracker,LabJournal,LabActivity}.kt`, manifest/resources; минимальные `AppContainer`, `ByeZapretApplication`, `LatestOnly`, `MainActivity` entry point, shared `NativeArgvBudget`. Pinned C и `VpnModeService` не меняются.

### LAB-S2 — Curated search и paired evaluator

**Primary invariant:** `INV5`.  
**Дельта:** eligibility pool, quick ≤10, top-2 finalists, balanced mirrored paired rounds A/B (и 3×3 для одного finalist), 300-s hard cap + calibration p-target, budgets/cooldown UX, verdicts `KEEP_INCUMBENT / STAGED_PASSTHROUGH / STAGED_DESYNC / NO_CONFIRMED_ALTERNATIVE / NO_WINNER_WITHIN_BUDGET / INCONCLUSIVE`.

**Обязательные JVM сценарии:** pre/post-control classification и сетевой обрыв после pre-control; provider 429/5xx; neutral unstable; neutral healthy + incumbent harmful даёт только Passthrough, не desync; position-sum/orientation property обоих A/B и точный 3×3 schedule; timeout-heavy budget path; incumbent healthy despite slower candidate; one lucky quick pass loses confirmation; no quick candidate при incumbent quick-pass; discarded whole round; новые 112-attempt/3,5-MiB caps; deterministic tie; cancellation между любыми callbacks; exact incumbent dedup; unsupported incumbent shapes; `pool-10` white-SNI exclusion для YouTube.  
**Device gate:** измеренные p50/p95 duration, process-start cost, response bytes, thermal/battery observations на Wi-Fi/LTE; числа policy либо подтверждены, либо изменены версией `LabPolicyV2` до Apply.

### LAB-S3 — `SessionPlan` v2 и полная per-DomainGroup композиция

**Primary invariants:** `INV4` (schema/composer/migration), `INV5` (collateral gate).  
**Дельта:** одно runtime plan SSOT, v1/LegacyFlat migration, byte-parity, snapshot/journal plan identity, global Next reset semantics, DomainSet edit behavior, full-plan incumbent/proposed checks.

**Обязательные тесты:** все §10.5 + v1 consistent/divergent/corrupt migration; max legal 1-MiB v1 selection + manual target в пределах 2,25-MiB envelope и oversize+1 rejection; mechanical отсутствие legacy/domain-set writers у MainActivity/Application/VpnModeService/shade/ladder; Base/Override `planHash` отличаются; snapshot/vote/journal не используют только base `line`; pre-action override reset confirmation и non-destructive shade Next; custom residual unchanged; every built-in group pair; max built-in composition в `:validator`/`:lab`.

### LAB-S4 — Explicit Apply, canary/rollback и capability oracle

**Primary invariants:** `INV5` (transaction), `INV7` (recovery), `INV6` (TG continuity).  
**Дельта:** `EngineRunContext` prerequisite, checked `PendingTransition`, `requestApply()` для desync/Passthrough, bounded canary `1080`, checked `APPLIED/NOT_APPLIED/UNKNOWN` commit/rollback, non-blind cold-start/reboot recovery, user Stop wins, Revert, official-app checklist.

**Обязательные тесты:** target rejected/start-failed/READY-then-died; bracketed canary target fail/control fail/provider inconclusive/timeout; generation writer failure до/после file sync, rename, directory sync/read-back и ambiguous `UNKNOWN`; rollback-storage failure; непрерывный expected gap; network/VPN/domain/plan change before Apply; duplicate READY/stale callbacks; main death на каждой durable phase; reboot; rollback failure; stale Revert после новых edits; active Telegram upload/download во время Lab и Apply.

### LAB-S5 — MVP release acceptance, не новая функциональность

- Полный `:app:testDebugUnitTest`, lint, assemble, deterministic Android instrumented selectors.
- Отдельные recorded PASS/FAIL/NOT RUN для Nothing Phone (3a) Wi-Fi и LTE, APK hash/commit/device build/reviewer.
- Никаких `PASS` по непройденному LTE handover или по одному TLS handshake; YouTube/Instagram app outcomes записываются отдельно от synthetic Lab.
- **Agreement-evidence до default-on:** на Wi-Fi и LTE записаны dogfood-прогоны `staged → official-app verdict`; расхождение synthetic winner с manual oracle = стоп-признак (§16), а не наблюдение мимоходом.

---

## 15. Test matrix и команды проверки

### 15.1. Обязательные слои

| Слой | Что доказывает | Не может доказать |
|---|---|---|
| JVM pure tests | Context, state machines, evaluator, classifier, composer, codecs, redaction, stale tokens; **вся fault-injection матрица persistence/Apply-транзакции (injectable FS: file-sync, rename, dir-sync, read-back, `UNKNOWN`-ветки, main-death) — method-level CI-гейты, не device-only** | Реальный SELinux/netd/JNI/TUN behavior |
| Android instrumentation | JNI fresh process, validator, `1080/1081`, local HTTP/TLS fixtures, binder/FGS lifecycle, Activity selectors | DPI конкретного ISP и official-app QoE |
| Nothing Phone (3a) Layer 3 | Wi-Fi/LTE underlay, VPN exclusion, OEM FGS/process behavior, suspend, network switch, Telegram continuity, canary gap | Неподтверждённые сотовые handovers и все capabilities |

Для каждого нового guard выполняется двойная mutation check: удаление producer и bypass caller/edge должны превратить тест в red. Особенно: hostname verification, process-death wait, запрет `BIND_ABOVE_CLIENT`, post-bind system-default misuse, actual native route proof, trigger/overlap/global-exclude guards, neutral-healthy no-desync / passthrough-only, post-control bracketing, no-promote-before-canary, envelope cold-start/no-legacy-writer gates, export allowlist.

### 15.2. Минимальные device acceptance cases

1. **LAB-D01 / Wi-Fi isolation + screen off:** VPN on, `1080` health request + TG download продолжаются во время полного run и 15-min test-only bound-idle soak с погашенным экраном/background; main не frozen, `hasAboveClient=false`, PIDs/engine runId/planHash неизменны.
2. **LAB-D02 / LTE isolation:** то же на cellular с budget consent; фактические attempts/read bytes/process count ≤ policy; нет TG interruption.
3. **LAB-D03 / Network invalidation:** переключение Wi-Fi→LTE во время quick и во время confirmation; отмена без debounce, `1081` освобождён, Apply отсутствует.
4. **LAB-D04 / Route refusal:** captive portal, unvalidated/blocked-connectivity-check Wi-Fi (включая проверку незаметного LTE default), сторонний VPN и занятый `1081`; ни один candidate не получает отрицательную оценку, альтернативный gate без Q-решения не включается.
5. **LAB-D05 / TLS oracle:** wrong-SAN и untrusted-CA fixtures отклонены; valid TLS + truncated body отличается от handshake-only успеха; второй request на reused connection не используется evaluator’ом.
6. **LAB-D06 / Composer:** A/B/outside на одном IP, 5 built-in groups + custom residual, overlap rejection, byte parity до/после no-override migration.
7. **LAB-D07 / Apply rollback + storage faults:** fault-injected canary failure/timeout и generation writer failures; authoritative memory + highest-valid cold scan + engine receipt/argv согласованы, максимум один rollback, incumbent не потерян, expected gap не мигает, UI truthful.
8. **LAB-D08 / Process/reboot:** kill main во время Lab, CANARY и после COMMIT; reboot в CANARY; ни один target не принят молча.
9. **LAB-D09 / Telegram INV6:** реальные message + upload + download на Wi-Fi/LTE во время scan, Apply и rollback.
10. **LAB-D10 / Manual app oracle:** официальный YouTube VOD 60–120 s + seek; Instagram feed и Reels отдельно; browser fixture отдельно. WhatsApp/QUIC/calls = `NOT RUN / NOT CLAIMED`, если специально не тестировались.
11. **LAB-D11 / FGS timeout + time budget:** сокращённый `data_sync_fgs_timeout_duration` вызывает `onTimeout` без RemoteServiceException, останавливает FGS/worker и затем обязательно reset-ит device_config; отдельный timeout-heavy fixture доказывает прогресс/Cancel и first-hit 300-s cap без partial winner.

### 15.3. PowerShell для Windows VS Code / USB workflow

Имена классов ниже — предлагаемые; до появления кода/официальных TEST IDs это шаблон команд, а не заявленные существующие selectors.

```powershell
# Layer 1: весь suite и точечные будущие Lab contracts
.\gradlew.bat :app:testDebugUnitTest
.\gradlew.bat :app:testDebugUnitTest --tests 'dev.firstagent.androidbypass.acceptance.LabOrchestratorTest'
.\gradlew.bat :app:testDebugUnitTest --tests 'dev.firstagent.androidbypass.acceptance.LabEvaluatorTest'
.\gradlew.bat :app:testDebugUnitTest --tests 'dev.firstagent.androidbypass.acceptance.ScopedPlanComposerTest'
.\gradlew.bat :app:testDebugUnitTest --tests 'dev.firstagent.androidbypass.acceptance.LabApplyTransactionTest'
.\gradlew.bat :app:lintDebug :app:assembleDebug

# Layer 2: один USB/emulator за раз; class selector обязательно в одинарных кавычках
.\gradlew.bat :app:connectedDebugAndroidTest '--project-prop=android.testInstrumentationRunnerArguments.class=io.github.firstagentdev.byezapret.LabWorkerAcceptanceTest'
.\gradlew.bat :app:connectedDebugAndroidTest '--project-prop=android.testInstrumentationRunnerArguments.class=io.github.firstagentdev.byezapret.ScopedPlanNativeAcceptanceTest'
.\gradlew.bat :app:connectedDebugAndroidTest '--project-prop=android.testInstrumentationRunnerArguments.class=io.github.firstagentdev.byezapret.LabApplyAcceptanceTest'

# Полезные read-only проверки во время ручного device gate (имя процесса сверить с package)
adb shell ps -A | Select-String 'byezapret'
adb shell dumpsys connectivity
# Во время screen-off gate: hasAboveClient=false, main/worker не cached/frozen
adb shell dumpsys activity processes | Select-String 'byezapret|hasAboveClient|isFrozen|oom adj'
adb logcat -s ByedpiEngine:V ByedpiLab:V AndroidRuntime:E
```

Перед APK dogfooding фиксируются `Get-FileHash .\app\build\outputs\apk\debug\app-debug.apk -Algorithm SHA256`, git commit, Android build fingerprint, network scenario, catalog/policy revisions и результат каждого LAB-Dxx.

---

## 16. Эксплуатация и сопровождаемость

- **Одна таблица UI copy для typed codes:** пользователь видит действие («проверьте DNS/сеть», «повторите на стабильном underlay», «оставлена текущая стратегия»), а diagnostics хранит enum. Русский UI text никогда не парсится обратно в логику.
- **Catalog update = отдельный маленький PR:** probe response calibration + disjoint built-in scopes + budget golden + real device smoke. Если endpoint изменил ответ, результат `CATALOG/PROVIDER_INCONCLUSIVE`, а не массовое понижение всех стратегий.
- **Engine upgrade = отдельный increment:** `engineRevision` меняет plan/evidence identity и повторно открывает LAB-S0 spikes; старые overrides не считаются перенесённым доказательством.
- **Нет скрытых recovery loops:** каждый timeout имеет owner, deadline, cleanup и terminal state; каждый restart ограничен существующей switch/rollback дисциплиной.
- **Метрики здоровья самой Lab:** run completion/inconclusive rate по причине, p50/p95 duration, worker-start cost, budget hits, staged→Apply→commit/rollback rate, official-app agreement по capability. Собираются локально агрегатно, без background upload.
- **Признаки остановки rollout:** main/worker cached freeze на OEM, нестабильный worker death, route proof ambiguity, массовый `SYSTEM_VALIDATION_UNAVAILABLE` на целевых сетях (открыть Q, не обходить), частые `COLLATERAL_REGRESSION`, расхождение synthetic winner с manual YouTube/Instagram oracle, неприемлемый LTE cost. В этих случаях отключается Search/Apply, но Diagnose и существующий manual ladder остаются независимыми.

---

## 17. Что должно быть решено при активации

1. **I06 activation:** внести предложенные slices/CT/TEST IDs и разрешённые файлы; сейчас Lab в I06 только упомянута в deferred scope.
2. **Q50 wording:** зафиксировать manual Lab + explicit Apply canary как разрешённый MVP contour; автономный admission/monitor/switch остаётся закрытым до отдельного анализа shadow logs.
3. **G0 feasibility:** физический underlay и disposable `:lab` должны быть доказаны на Nothing Phone (3a) до зависимого UI/поиска.
4. **HTTPS MVP sufficiency:** принять, что MVP оптимизирует synthetic reachability и требует manual official-app oracle для playback/QoE; media-goodput automation не прячется в roadmap как уже решённая задача.
5. **System validation policy:** проверить blocked connectivity-check/незаметный LTE default и явно решить применимость `VALIDATED`; любое controls-based исключение оформляется новым Q/contract и captive tests.
6. **Probe calibration:** подтвердить catalog statuses и `READ_TO_CAP/COMPLETE_SMALL_BODY`, два независимых controls, scheduling/freeze-gap и latency noise band на реальных Wi-Fi/LTE; до этого числа `LabPolicyV1` — безопасные верхние границы, не измеренные оптимальные пороги.
7. **Architecture style:** официально разрешить существующий callback/executor owner pattern для Lab или отдельно утвердить coroutines adapter; не добавлять зависимости неявно.
8. **Prerequisite correctness:** `EngineRunContext` target-scope fix, полный перевод legacy writers на один `EnginePlanEnvelope` и checked generation writer и `UNKNOWN` recovery обязательны до LAB-S4; попытка прикрутить overrides к flattened argv/строковой склейке или pseudo-transaction SharedPreferences отклоняется.

**Итог:** walking skeleton мал, но уже проходит весь трудный путь `UI → owner → non-freezing FGS/binding → bound disposable :lab → nativeRun 1081 → fresh verified HTTPS probes → typed/redacted result`. MVP расширяет именно этот путь paired evaluator, typed per-group plan в checked generationed envelope и отдельной Apply/canary-транзакцией — без смены native packaging, без лишней инфраструктуры и без ложных обещаний о непрозрачных app-layer capabilities. Результат отдельного оппонентного разбора и карта исправлений находятся в `lab-architecture-adversarial-review.md`.

---

## 18. История версий и disposition V-findings (v1.2, 2026-12-15; v1.3 addendum 2026-12-16)

V-01…V-09 — находки собственного вердикта по v1.1, проверенные по первоисточникам (AOSP `android-10.0.0_r1` = API 29, наш baseline `b2d7b54` — код не менялся, hygiene-коммиты только docs/logs).

**Отозваны (документ был прав):**
- **V-01 («`onBlockedStatusChanged` — API 31 → зависание admission на API 29/30») — ЛОЖНО.** Метод объявлен в `ConnectivityManager.java:3358` уже на `android-10.0.0_r1` (API 29 = наш minSdk); внутренний `onAvailable(network, caps, lp, blocked)` (`:3250-3264`) вызывает `onCapabilitiesChanged → onLinkPropertiesChanged → onBlockedStatusChanged` в этом порядке, и javadoc публичного `onAvailable` гарантирует его («always immediately be followed by … a call to `onBlockedStatusChanged`»). Формулировка §6.2 «гарантировано на поддерживаемом API 29+» **верна**, правок не требует.
- **V-03 (черновик Q по blocked connectivity-check в P0) — уже покрыто:** P0 («проверить … либо открыть отдельный Q») + формулировка fallback-гейта в §6.2 + AR-06.
- **V-08 (callback-vs-coroutines) — уже покрыто:** §4.1 («рекомендуемый YAGNI-вариант» — callbacks) + §17.7 (явное решение на активации).

**Внесены в v1.2:**
- **V-02 → §13.1:** список «не доказано» теперь включает слой цепочки (lab/canary мимо TUN/HEV, own-UID exclusion) — вердикт для пользователя = «слой движка», end-to-end только official-app oracle.
- **V-04 → §8.3:** калибровка явно классифицирует 3xx (probe без redirect following) — защита от ложного `CATALOG_MISMATCH`.
- **V-05 → LAB-S5 + §14:** agreement-evidence (staged→official-app на Wi-Fi и LTE) — gate до включения Search/Apply по умолчанию; расхождение = стоп (§16).
- **V-06 → §15.1:** fault-injection матрица persistence/Apply закреплена за JVM-слоем как method-level CI-гейты (injectable FS), не device-only.
- **V-07 → §14:** релизная нарезка — S1 независимо релизабелен; S2+S3+S4 только вместе.
- **V-09 → §7.1:** rationale выбора `dataSync` против `shortService` (3-мин лимит < 300-s hard cap) — защита от будущего «упрощения» типа FGS.

**v1.3 (2026-12-16, code/AOSP-verified pass #3):**
- §2.1/§6.1/§6.2 — own-UID `registerDefaultNetworkCallback` при собственном VPN корректен по AOSP (`Vpn.addUserToRanges` 1916–1930, `appliesToUid` 2272–2282, `getDefaultNetworkForUid` ConnectivityService 8762–8781, javadoc `ConnectivityManager` 5009–5031); telemetry `BASIC_V1` — telemetry-only, отсутствие initial callback → `PENDING/UNKNOWN`, не admission-блокировка.
- §11.2 — F-01: gap owner переоткрывает gap на post-READY rollback (HEAD `promoteSwitch` :693–714 снимает `expectedGapOpen`, `beginRollback` :748–785 его не открывает; `requestStart` не проверяет `switchActive`).
- §12.2 — Share только через `FileProvider` (`androidx.core`, `res/xml`, cache + transient grant); diagnostic journal хранит opaque `cfg-N`, не raw/unsalted hashes.
- Все эти пункты — design amendments, не evidence; новые selectors остаются NOT RUN. Канонический ADR — v1.2 (§2.1 pass #3).
