# ADR-0001 — Лаборатория подбора стратегий и локальная телеметрия ByeZapret

- **Версия ADR:** 1.5 — поправка `2026-12-23` в [§17](#17-поправка-v15-релей-журнал-проверка-стратегий) важнее §§1–16.
- **Дата редакции:** **2026-12-19 (repository-effective date)**.
- **Хронология:** v1.0 draft — `2026-12-14`; v1.1 — `2026-12-16` (F1–F5); v1.2 — `2026-12-16` (adversarial review pass #3, code/AOSP amendments §§6.3, 8.2–8.7, 9.1, 13, 15); **v1.3 — `2026-12-17`** (product decisions Q64–Q66); **v1.4 — `2026-12-19`** (Q67: explicit rollback-owner handoff, arbitrary-row selection through the engine owner, projection SSOT; Q64/Q64-v2 superseded); design appendix v1.2 — `2026-12-15`, appendix v1.3 — `2026-12-16`. The v1.2 source snapshot recorded HEAD `5eae740f…` at `2026-12-16T08:30:06Z`; that object is absent from the current checkout, so the historical source-review verdict is not re-asserted here. v1.4 records product contracts, not runtime evidence.
- **Статус:** **CANONICAL DESIGN / DECIDED AT ADR LEVEL; ACTIVE PLANNING BASELINE FOR I06**. Implementation admission разделён на исполнимые gates §13. По решению владельца продукта I05 считается закрытым baseline и не редактируется; незавершённые `CT-I05-4.1` / `STEP-I05-4.2/4.3` перенесены в активный I06 как **TRANSFERRED / NOT RUN**, без ретроспективного PASS (§8.9).
- **Проверенный checkout для v1.2:** `first-agent-dev/test`, ветка `arena/b475b162-test`, HEAD `5eae740f986f102c7a622b8d1561d7cfbc7236ec` (historical snapshot; not available in current object database).
- **Production baseline:** дерево `app/src`, Gradle, workflows и skills совпадает с `b2d7b5445d67c469d0a6d1b1ee14c1fe0e77913a`.
- **Pinned ByeDPI:** `e2684772fbda45f2ff4fc220922a010370534216`. **Pinned HEV:** `867e1e59dcf30ed75c0ee840991e441539fafb92`.
- **Design appendix:** [lab-architecture-walking-skeleton-mvp.md](lab-architecture-walking-skeleton-mvp.md) v1.3 — расчёты, примеры AST/argv, детальные диаграммы и история AR/V-review.

> **Что этот документ решает.** Ручная диагностика и ограниченный подбор для одной Domain Group выполняются в одноразовом same-UID `:lab` процессе и не меняют production. Найденный результат можно применить только отдельным явным действием пользователя через checked staged transaction `incumbent → target canary → commit | rollback`. Production HEV/VPN телеметрия остаётся локальной, bounded, censored и строго shadow-mode: она помогает коррелировать запуски и пользовательские оценки, но не запускает restart, Search или Apply.
>
> **Что этот документ не утверждает.** HTTPS probe, SOCKS greeting, Java route smoke, canary через `1080`, JVM fault test и эмулятор не доказывают путь `official app → TUN → HEV → ByeDPI`, воспроизведение видео или качество официального приложения. Все Lab/device проверки на момент этого ADR — **NOT RUN**, а не PASS. Production-код этим документом не изменён.

---

## 0. Авторитет документа и правила разрешения конфликтов

1. **Продуктовые решения пользователя, `INV1–INV13`, закрытые `Q#` и CT/TEST активного increment остаются нормативными.** Если ADR противоречит им, реализация останавливается; нормативный текст меняется явно через P0 и запись в [ledger.md](../ledger.md), а не обходится кодом.
2. **Этот ADR — единственный architecture decision record для связки Lab + strategy search + DPI telemetry.** Appendix v1.3 сохраняет детализацию, но при расхождении приоритет имеет ADR. Новые параллельные «архитектуры Lab» не создаются: изменения оформляются новой версией/amendment этого ADR.
3. **Runtime SSOT не живёт в Markdown.** После LAB-S3 единственный runtime SSOT конфигурации — `EnginePlanEnvelope` в `EnginePlanStore`. `RunJournal`, `DpiTelemetryJournal`, `LabJournal` и экспортированные отчёты не являются конфигурацией и не могут её восстанавливать или мутировать.
4. **Исходный код на pinned HEAD важнее устаревшего narrative.** Зафиксированы следующие фактические поправки:
   - `app/build.gradle.kts`: `minSdk=29`, `compileSdk/targetSdk=35`, Java 17, `arm64-v8a` + `x86_64`; упоминания API 37 в старых разделах invariants/README не описывают текущий build;
   - `DpiTelemetryJournal.kt` пока отсутствует: закрыт только `STEP-I05-4.1`, шаги 4.2/4.3 открыты;
   - HEV counters обнуляются в **`hev_socks5_tunnel_fini()`**, `hev-socks5-tunnel.c:867–870`, а не в `init()`, как ошибочно записано в research note/E392. Append-only ledger не переписывается: поправка фиксируется новой записью;
   - HEV counters **не** обнуляются при смене ByeDPI `runId`, пока TUN не пересоздаётся. Поэтому engine switch требует отдельного attribution/rebase даже при неизменном `startupGeneration`;
   - `RunJournalEntry.endedAt` у записи `READY` — момент принятия `RESULT_READY`, а не завершение всей пользовательской сессии. Длительность сессии и switch latency вычисляются по событиям telemetry, а не по неверному прочтению этого поля;
   - наш JNI-файл — `app/src/main/cpp/hev_jni.c` (подключён `app/src/main/cpp/hev/CMakeLists.txt:70–72`), `nativeStats` — `hev_jni.c:28–37`; `hev-jni.c:194–210/201` и `native_get_stats` — нумерация upstream-файла HEV, к нашему tree не применима (research и §15 исправлены);
   - Исторический source-review перед Q67 показал, что `DpiUiState.activeStrategy` был selection'ом для следующего Start/редактора, а `setPreset` вызывался pool tap без live-engine transition — источник возможного UI/run расхождения (не доказательство инцидента). Q67 переводит pool tap на owner transaction, блокирует restoration writes поверх verified run и выдаёт runId только при matching verified attribution. Domain-edit/config restoration остаются отдельными inputs и проходят owner gating.

---

## 1. Итоговые решения

> **v1.5 (2026-12-23):** D-01, D-02, D-03, D-08, D-09, D-12, D-13, D-14, D-16 и D-19 изменены или сняты, см. [§17.1](#171-что-меняется-в-решениях-1).

| ID | Решение | Обязательный эффект |
|---|---|---|
| **D-01** | Один ручной Lab run проверяет **одну включённую built-in Domain Group** | Нет общей очереди «все сервисы сразу»; следующий override строится поверх сохранённого плана |
| **D-02** | S1 поставляет независимый **Diagnose** (`NEUTRAL + INCUMBENT → DIAGNOSIS`); Search и Apply там отсутствуют | S1 не пишет production config и имеет собственный release/kill-switch профиль |
| **D-03** | Каждый arm-trial — свежий private `android:process=":lab"` того же UID; `isolatedProcess=false`, loopback `1081` | Повторный native validate/run в одном PID запрещён; process exit — механизм reset глобального JNI state |
| **D-04** | Production `:engine`/`1080`, VPN и Telegram во время Lab не останавливаются и не переконфигурируются | Fallback на скан через `1080` запрещён; TG continuity проверяется отдельно |
| **D-05** | `parallelism=1`, один app-scoped supervisor и token-based global single-flight для `Start/Next/Apply/Lab` | Повторный запуск = `Busy`, не очередь; gate освобождается только после подтверждённого cleanup |
| **D-06** | Сохраняется существующий стек: Views, Java 17, JUnit4, main-thread callback owner + bounded executors | Не добавлять Compose/Hilt/Room/WorkManager/coroutines ради Lab; смешивать две concurrency-модели в одном owner нельзя |
| **D-07** | Lab admission требует подтверждённый non-VPN physical underlay и непрерывный `NetworkSessionTracker` | Смена session немедленно отменяет run; недоказанный маршрут = `ROUTE_UNPROVEN`, не кандидатский FAIL |
| **D-08** | User-started `LabSessionService` — FGS `dataSync`; worker — bound service только с `BIND_AUTO_CREATE` | `shortService` (~3 мин) короче hard cap 300 s; `BIND_ABOVE_CLIENT` запрещён из-за риска cached/frozen main |
| **D-09** | Fitness — только fresh TCP + SOCKS5h + verified TLS + bounded HTTP/1.1 + device-calibrated catalog | Без cookies/auth/redirect following/pooling/H2; status и expected redirect определяются профилем target |
| **D-10** | Satisficing paired evaluator: `NEUTRAL ↔ INCUMBENT ↔ ≤10 curated candidates`, ≤2 finalists, mirrored rounds | Нет scalar site-ratio, lucky one-shot, noisy latency optimization, ML/genetic search в MVP |
| **D-11** | Здоровый `NEUTRAL` никогда не проигрывает desync candidate | При harmful incumbent разрешён только typed `PASSTHROUGH`, явно названный отключением desync для группы |
| **D-12** | Per-group composition только из single-group/no-trigger AST в один `EnginePlanEnvelope` v2 | Byte-parity для no-override, global exclude parity, overlap fail-closed, checked file+directory sync и `UNKNOWN` recovery |
| **D-13** | Только explicit staged Apply с TTL 5 min, `RUNNING_INCUMBENT_REQUIRED`, canary `1080` ≤20 s/≤6 attempts и одним rollback | `RESULT_READY` не означает commit; `USER_STOP_WINS`; pending target никогда молча не усыновляется |
| **D-14** | `DpiTelemetryJournal` — write-only runtime diagnostic sink без решений по telemetry; retention ≤1000 events, ≤2 MiB serialized ring rows, ≤30 days; ≤2 KiB/event and persisted/read cap ≤2 MiB including envelope | Shadow-mode навсегда для этого контура; автономный trigger требует нового ADR/Q50 решения |
| **D-15** | HEV counters — per-field `_Atomic size_t`, `memory_order_relaxed`, чтение только для READY generation, rebase на reset/gap/switch | Нет torn 64-bit reads на поддерживаемых ABI; cross-field snapshot consistency не обещается; отрицательный throughput невозможен |
| **D-16** | Каждое измерение и vote имеют одну immutable attribution `(runId, configIdentity, tunnelEpoch: TunnelEpoch, networkEpoch, segmentId)` | Switch-gap исключается; байты старой стратегии не приписываются новой; голоса во время нестабильного switch не принимаются |
| **D-17** | Runtime plan, RunJournal, DPI telemetry ring и Lab run bundles — разные bounded stores | Нет второго конфигурационного SSOT, cross-process journal writes или потери lifecycle truth при eviction диагностики |
| **D-18** | Только локальное хранение и явный allowlist export; пер-report pseudonyms | Никаких URL/query, payload, custom domains, IP/DNS/SSID/cell IDs, unsalted custom hashes или periodic upload |
| **D-19** | Релизы: **S1 отдельно**, затем **S2+S3+S4 вместе** в opt-in preview; Search UI default-on только после S5 | «Default-on» означает доступность кнопки, а не фоновый запуск или автоматический Apply |
| **D-20** | Два обязательных тестовых слоя отказов: deterministic method-level JVM CI **и** Android adapters + Nothing Phone (3a) | JVM не заменяет Binder/JNI/reboot/storage behavior; эмулятор не заменяет carrier/official-app oracle |
| **D-21** | Selection отделён от атрибуции: `selectedConfig` ≠ `stableAttribution`; `DispatchTicket` + `:engine` receipt echo; cold-start adoption только по commit-checked ticket | `setPreset`/`activeStrategy` не меняют run/vote attribution; без matching receipt — fail-closed `ATTRIBUTION_UNVERIFIED`, voting/run-telemetry выключены до явного Start |
| **D-22** | Один state-derived gap owner покрывает и post-READY switch rollback (F-01), и staged Apply | `promoteSwitch` больше не оставляет gap закрытым/`switchActive` без определённой rollback-arm semantics; rollback restart снова открывает gap (§6.3) |
| **D-23** | `NetworkSessionTracker` BASIC_V1 — telemetry-only; own-UID default callback при собственном VPN корректен по AOSP | BASIC_V1 не является production admission gate и не меняет legacy `PoolProfileKey`/`currentNetworkType()`; нет initial callback → честный `PENDING/UNKNOWN` |
| **D-24** | `TelemetrySink.offer` — admission-only; Share идёт через `FileProvider` (pinned `androidx.core`) | Async `PERSISTED/MEMORY_ONLY/REJECTED` приходит в health/flush snapshot; ≤2 KiB/event; отсутствие provider = fail-closed, не world-readable/`file://` |

Подробности process/composer/Apply-механики наследуются из appendix v1.3 §§5–11 с уточнениями ниже.

---

## 2. Disposition adversarial review pass #2

Проверка выполнялась по HEAD, AOSP/Android первоисточникам и соотношению UX → probe → evaluator → Apply → release gates. Все шесть находок **подтверждены**; ни одна не принята только на основании авторитетности ревью.

| Finding | Вердикт и доказательство | Решение в каноническом ADR |
|---|---|---|
| **V-02 — слой доказанности в staged UX** | **CONFIRMED.** `VpnModeService` делает `addDisallowedApplication(packageName)` (`:292`). Поэтому Lab и main-process canary идут через ByeDPI мимо собственного TUN/HEV. Раньше список «не доказано» называл capabilities, но не сам разрыв пути | §3.1, §6.3, §9.3: UI обязан прямо сказать «проверен слой ByeDPI, не полный app→TUN→HEV путь»; полный путь подтверждает official-app oracle/отдельный included-app device test |
| **V-04 — no-follow probe и 3xx** | **CONFIRMED.** Probe не следует redirect, поэтому ожидаемый `301/302` без профиля стал бы ложным `CATALOG_MISMATCH` | §5.4: для PASS требуется не просто разрешённый 3xx, а calibrated **allowlist `Location`**; посторонний redirect/captive не маскируется под успех |
| **V-05 — synthetic verdict против official app** | **CONFIRMED.** Lab измеряет catalog HTTPS reachability, а VOD/Reels/QUIC/QoE — другие capabilities | §9.3: S5 отделяет **full-path contract violation**, **expected capability gap**, **oracle invalid** и **collateral regression**; default-on требует и безопасности контракта, и достаточной product utility |
| **V-06 — слой fault matrix** | **CONFIRMED.** Rename/dir-sync/read-back/`UNKNOWN`/cold recovery должны гоняться детерминированно на каждом CI, а не только вручную. При этом INV7 прямо требует injected failures на Android | §10: полная injectable-FS/state-machine матрица — method-level JVM gate; реальные Android adapters, Binder/JNI death, kill/reboot и storage faults — обязательный второй слой |
| **V-07 — релизная нарезка S1** | **CONFIRMED.** Diagnose полезен сам, не имеет winner/override/Apply и не пишет plan | §9: отдельный профиль R1 и kill-switch для Diagnose; ожидание Search/Apply S5 не блокирует R1. S2+S3+S4 не разделяются |
| **V-09 — тип FGS** | **CONFIRMED.** 300-s hard cap больше ~3-минутного лимита `shortService` | §4.4: `dataSync` с manifest permission/type, foreground start, API-35 `onTimeout(startId,type)`, 6 h/24 h budget handling и собственным 300-s deadline |

**Почему уточнения V-04…V-07 существенны:** базовые исправления уже вошли в appendix v1.2 (v1.3 — уточнения pass #3), но без них оставались лазейки: captive redirect можно было принять за PASS, неизбежный HTTPS/VOD разрыв — объявить «ложным probe», JVM suite — выдать за доказательство Android durability, а S1 — заблокировать не относящимся к нему rollout gate.

### 2.1 Disposition adversarial review pass #3 (2026-12-16, code + AOSP verified)

Все находки подтверждены по source на HEAD `5eae740f…` и AOSP `android-15.0.0_r1`; ни одна не принята на основании авторитетности ревью. F1–F5 и продуктовые gates §13 сохраняются; новые пункты — только явные поправки контракта и плана.

| Finding | Вердикт и доказательство | Решение в ADR v1.2 |
|---|---|---|
| **P3-01 — selection выдаётся за атрибуцию** | **CONFIRMED.** `DpiUiState.activeStrategy` (`MainActivity.kt:1277–1289`) — Start-input; `setPreset` (`EngineOrchestrator.kt:227–235`) вызывается из `MainActivity.kt:538–545,942–949,1015,1137` без runId; `expectedGapOpen` — plain flag `DpiUiState` (:51), true :614, false :325/:643/:705 | D-21, §8.3: `selectedConfig` ≠ `stableAttribution`; атрибуция только из committed READY с matching receipt; gap получает shared owner (§6.3) |
| **P3-02 — cold-start oracle E2E-14 неисполним как задумано** | **CONFIRMED.** `LifecycleOutcomeRecord(runId, phase, message?)`; runId выделяет сам `:engine` (`ByedpiEngineService.kt:139–160`); terminal `sendResult(receiver, code, error)` (:346–361) не несёт config/args digest; `ByedpiEngineClient.queryStatus` отдаёт runId только при отсутствии `:engine`-процесса | D-21, §8.3: `DispatchTicket` + receipt echo; adoption после смерти main только при совпадении ticket, иначе fail-closed `ATTRIBUTION_UNVERIFIED`; E2E-14 переписан |
| **P3-03 — F-01 post-READY rollback без gap owner** | **CONFIRMED.** `promoteSwitch` (:693–714) оставляет `switchActive=true` и ставит `switchPromoted=true`; поздний `RESULT_STOPPED/FAILED` входит в `switchActive && switchPromoted` → `beginRollback` к pre-switch args; закреплено `EngineOrchestratorTest.stoppedAfterReadyDuringActiveSwitchAlsoRollsBack`; `requestStart` не проверяет `switchActive`; `journalTerminal`/`attemptedLine` читают UI-state | D-22, §6.3/§8.3: gap owner переоткрывает gap на rollback restart; Slice 1 определяет rollback-arm/attribution semantics явно, не ломая F-01 молча |
| **P3-04 — Allowed Files/anchors не соответствуют tree** | **CONFIRMED.** План ссылался на несуществующий `hev-jni.c` (факт: `hev_jni.c`, `nativeStats` :28–37) и не включал `TgRelayService.kt`; Share без FileProvider невозможен (`res/` — только `layout/`, `values/`; `res/xml` и `androidx.core` отсутствуют); строк «Скопировать лог/отчёт»/`copy_log` нет; anchors `hev-jni.c:194–210/201` (research:18/:103, ADR §15) — upstream-нумерация | §9.1, §15, план Allowed Files: реальные файлы, pinned `androidx.core` + `res/xml/diagnostics_share_paths.xml`; research/anchors исправлены |
| **P3-05 — dispatch event до runId, ключи без operationId** | **CONFIRMED.** `ENGINE_RUN_DISPATCHED` пишется до получения runId, а `EngineAttribution.runId` обязателен; идемпотентные ключи без `dispatchId/operationId` | §8.3/§8.6: `DispatchTicket`, `runId` заполняется при matching STARTING; ключи `(type, dispatchId/operationId/runId/txId/segmentId, phase)` |
| **P3-06 — vote guard односторонний, toggle теряет результат** | **CONFIRMED.** `ShadeActionRouter.decide` (:28–48) сверяет только runId; `MainActivity.toggleFeedback` (:611–629) не перепроверяет snapshot и игнорирует `Boolean`-результат `DpiFeedbackStore.toggle`; persistence — синхронный `.commit()`; `VpnModeService.recordShadeVote` (:617–632) игнорирует результат, snapshot берёт из prefs | §8.3 п.6: один pure vote guard + typed `SET|REPLACED|CLEARED` + persistence outcome для Activity и shade; telemetry пишет только принятый mutation |
| **P3-07 — TG structured telemetry hook отсутствует** | **CONFIRMED.** `TgStats`/`TgSessionSummary`/`TgTransportAttempt` внутренние; наружу только `ResultReceiver` статусы и censored `Log.i("TG stats summary: …")`; `TgAttemptTelemetry.kt` ничего не эмитит | §8.6, CT-I06-1.10: owner-hop из terminal summary `TgRelayService.kt:214–246` с relay-generation guard; transport не переписывается |
| **P3-08 — схема sink/overflow/внутренние хеши/срез Slice 1** | **CONFIRMED.** `offer` не может синхронно вернуть `PERSISTED`; нет per-event byte cap и правила при полном reserved-пуле; внутренние unsalted SHA-256 (`StrategyScope.hashOf`, `activeDomainSetHash`) допустимы внутри sandbox, но не в diagnostic journal/export; `OperationGate` в Slice 1 — раньше реального владельца | §8.7/§9.1: `offer` → admission-only, async status через health/flush, ≤2 KiB/event, `droppedCritical`/`historyComplete=false`; `OperationGate.kt`/`DpiRuntimeSupervisor.kt` → Slice 2; минимальный tracer первым шагом Slice 1 |
| **P3-09 — `currentNetworkType()` не default proof** | **CONFIRMED.** `ByeZapretApplication.kt:295–307` синхронно сканирует `allNetworks`; persistent default callback/generation отсутствует; используется в `profileKeyProvider` и `PoolLadderPort` | §8.5: tracker отдельный, callback-driven; legacy `PoolProfileKey` admission в Slice 1 не меняется |
| **P3-10 — own-UID default callback: AOSP-проверка** | **CONFIRMED (не дефект).** AOSP `Vpn.addUserToRanges` (1916–1930) пропускает disallowed UID; `appliesToUid` (2272–2282) по `mNetworkCapabilities.getUids()`; `getDefaultNetworkForUid` (ConnectivityService 8762–8781) возвращает физический default; javadoc `ConnectivityManager` 5009–5031 подтверждает per-app default | §8.5: own-UID callback при собственном VPN корректен; BASIC_V1 — telemetry-only, не admission gate; headless Android selector `TEST-I06-1.1-A`; нет initial callback → `PENDING/UNKNOWN` |

---

## 3. Продуктовый контракт и границы MVP

### 3.1 Пользовательский результат

1. Пользователь выбирает одну enabled built-in группу с non-empty effective scope.
2. **Diagnose:** Lab запускает сохранённый effective incumbent и neutral arm отдельно от production, затем показывает typed диагностику: помогает ли текущий desync для указанных catalog HTTPS probes, вредит ли он, либо среда неопределённа.
3. **Search:** если incumbent не подтверждает требуемый HTTPS result, Lab последовательно проверяет curated candidates, повторяет финалистов против baselines и проверяет полную композицию с остальными группами.
4. Результат `STAGED` — только `LAB_ELIGIBLE_HTTPS` для конкретных `probeId`, policy/catalog/engine/config revisions и network session. Это не `USABLE` для всех возможностей сервиса.
5. **Apply** — всегда отдельный tap после показа restart impact и границ доказанности. До него production plan, `1080`, last-good и Telegram не меняются.
6. После commit пользователь вручную проверяет конкретную официальную capability и может выполнить fingerprint-guarded `Revert` через ту же транзакцию.

### 3.2 Не входит и не разблокируется этим ADR

- автономный background/hourly refresh, Doze scheduler, wake lock и production health monitor;
- automatic pool admission, automatic degradation trigger и automatic candidate switch;
- `DpiStrategyGenerator`/mutations сверх curated pool, genetic algorithms, bandits/ML;
- QUIC/UDP/VoIP/calls fitness, глобальный QUIC block, Accessibility/MediaSession oracle;
- custom user domains как network destinations (SSRF/private-network/ privacy риск);
- переписывание pinned ByeDPI/HEV ради reusable in-process engine, повышение argv limits, hostlist files, arbitrary CLI;
- cloud telemetry, app-owned analytics/crash backend, удалённый kill-switch.

Порядок Q55 (`curated → deterministic single-change mutations → compatible assemblies`) сохраняется как **post-MVP** направление, а не скрытая часть Search MVP.

---

## 4. Android/process/lifecycle архитектура

### 4.1 Владельцы и процессы

```text
main process (UID = application UID)
  LabActivity (thin Views) ─┐
  MainActivity / shade ─────┼─→ DpiRuntimeSupervisor (main-thread, one OperationGate)
  LabSessionService FGS ────┘              ├─→ EngineOrchestrator → :engine / 127.0.0.1:1080
                                           ├─→ LabOrchestrator → LabWorkerClient → :lab / 127.0.0.1:1081
                                           ├─→ EnginePlanStore (only runtime config SSOT, S3+)
                                           └─→ TelemetrySink ─→ bounded async DpiTelemetryJournal

VpnModeService (main process) → HevNativeBridge → HEV TUN counters → HevTelemetrySampler → TelemetrySink
TgRelayService + official Telegram: independent contour, never stopped for Lab/Apply

:engine     private one-shot FGS, production native ByeDPI, exit resets globals
:validator  existing isolated parse-only validation of actual target argv
:lab        private same-UID disposable bound worker; ONE WorkerTrialSpec per fresh PID; no disk stores
```

`VpnModeService` и `TgRelayService` находятся в main process. Поэтому:

- crash `:engine` или `:lab` не должен ронять VPN/TG;
- нормальный Lab и staged Apply обязаны сохранять реальную TG передачу;
- принудительное убийство **всего main PID** неизбежно затрагивает находящиеся в нём services; тест такого сценария проверяет truthful recovery, а не выдуманную непрерывность Telegram через смерть всего процесса.

### 4.2 Единый supervisor и single-flight

`LatestOnly.finish()` без владельца заменяется capability-token контрактом:

```kotlin
interface OperationGate {
    fun tryBegin(owner: String, operationId: Long): Long? // non-zero opaque token; null = Busy
    fun finish(token: Long)                              // foreign/stale token = no-op
    fun isBusy(): Boolean
}
```

- Gate и все transition reducers исполняются на main owner thread; network, native run и disk I/O — вне его.
- `Start`, `Next`, `Apply`, `LabRun` используют один injected gate. Gate живёт до terminal **и** подтверждения смерти worker/закрытия порта/завершения Apply cleanup.
- **Q67 switch-owner handoff (supersedes Q64):** matching target `READY` plus durable SessionState/dispatch proof settles that transition as the confirmed running projection while retaining its incumbent rollback context with the owner until a later explicit command. That explicit command may atomically hand ownership to a new transaction whose incumbent is the currently verified READY run (telemetry `CANCELLED`, reason `EXPLICIT_SUPERSESSION`). During any in-flight phase, competing Next/row selection is typed Busy with no queue or selection/persistence side effect. A matching terminal before handoff rolls back exactly once; stale callbacks cannot affect the new operation/dispatch/run. Stop wins and holds ownership through authoritative cleanup. Failure/process death remain fail-closed; **no timers or implicit supersession** (the bounded guard timer covers only the CT-I05-3.2 health-gap window, which closes at promote and reopens on rollback). Search still requires stable READY; Diagnose may clone a saved plan from STOPPED without concurrent Start.
- **Q67 render projection:** selected-for-next-start, confirmed running-run, pending transition and catalog are distinct entities. Activity and shade render a shared owner projection and cannot independently persist a running strategy or associate a new selection with an old run ID; rendered run identity appears only under matching verified attribution. Literal action disappearance is not diagnosed by Q67 and remains a real Android notification-renderer test requirement.
- Search requires stable production `READY` and совпадающий committed plan. Diagnose допускает `STOPPED`, поскольку клонирует сохранённый plan, но блокирует одновременный production Start тем же gate.
- `Stop Proxy` и `Cancel Lab` принимаются всегда. Сначала синхронно инвалидируются generation/tokens, затем идёт bounded cleanup; новый Start до cleanup получает короткий `Busy`, не race.
- Каждый async callback несёт `(operationId, runId/trialId, generation, workerInstanceId)`; sticky UI state — единственный render source после recreate.

### 4.3 Immutable run contexts

`LabRunContext` создаётся один раз при admission и содержит только defensive-copied данные: `schemaVersion`, durable `labRunId`, `groupId`, `mode`, `EngineIdentity`, `LabPolicy`, `MaterializedPlan`, effective `GroupAssignment`, immutable `ProbeSuite`, `NetworkSessionToken`, `ProductionSnapshot`, wall/elapsed timestamps и internal boot marker. Внутри нет `Activity`, store provider или лямбды, читающей «текущие» prefs посреди trial.

Аналогично `EngineRunContext` обязателен для **каждого** production start/switch/Apply: он заранее фиксирует target plan, effective scope, profile/network identity и args digest. Validation, start receipt, RunJournal, telemetry и rollback читают этот контекст, а не старую persisted SessionState. Регрессионная матрица `session → -H`, `-H(A) → -H(B)`, `-H → session`, FAILED и rollback закрывается до LAB-S4.

### 4.4 FGS, binding, death и таймауты

- `LabSessionService`: `exported=false`, `foregroundServiceType="dataSync"`, разрешение `FOREGROUND_SERVICE_DATA_SYNC`, запуск только из видимого пользовательского действия. `START_NOT_STICKY`, `stopWithTask=false`, `onTaskRemoved → Cancel`.
- Выбор `dataSync` обоснован bounded user-initiated network task длительностью до 300 s. `shortService` не подходит; `specialUse` не используется для обхода лимита без отдельного store/policy решения.
- API 35: обрабатываются `ForegroundServiceStartNotAllowedException`/исчерпание общего 6 h/24 h `dataSync` budget как typed `FGS_BUDGET_EXHAUSTED`, а также `onTimeout(startId, fgsType)`: немедленный cancel, `stopForeground`/`stopSelf` в отведённые секунды и truthful `INTERRUPTED`, не strategy 👎. Совместимость API 29–34 проверяется отдельно; собственный monotonic deadline работает на всех API.
- Тест LAB-S1 временно уменьшает `device_config data_sync_fgs_timeout_duration`, проверяет отсутствие `RemoteServiceException` и **в `finally` восстанавливает** настройку.
- `ByedpiLabWorkerService`: не FGS, `exported=false`, `isolatedProcess=false`, `process=":lab"`. Main вызывает только `bindService(..., BIND_AUTO_CREATE)`; `BIND_ABOVE_CLIENT` и недоказанный `BIND_IMPORTANT` запрещены.
- Стороны делают `linkToDeath` симметрично. `MSG_RUN` передаётся после `onServiceConnected` в versioned Bundle ≤32 KiB; произвольные paths/URLs запрещены.
- Worker имеет one-shot `AtomicBoolean` admission, собственный monotonic deadline и self-kill fallback. До `MSG_RESULT` его смерть = `WORKER_DIED`; после результата main отправляет `MSG_CLOSE`, unbind и ждёт death + отказ соединения к `1081`.
- Trial result засчитывается только после подтверждённого cleanup. `CLEANUP_UNCONFIRMED` не освобождает gate для очередного native run.
- Wake lock не удерживается. Все сроки используют `SystemClock.elapsedRealtime()`; после suspend/freeze проверяется фактический gap, испорченный trial отбрасывается как `SCHEDULING_GAP`, а не обвиняется стратегия.

### 4.5 Network session и underlay proof

1. App-scoped `NetworkSessionTracker` живёт в main process и **не** использует 1500-ms debounce `TgNetworkGenerationTracker`. Он регистрирует `registerDefaultNetworkCallback(callback, mainHandler)` и хранит именно callback arguments и их порядок, не смешивая их со stale synchronous getters.
2. Admission делает initial snapshot и ждёт упорядоченные initial `onCapabilitiesChanged`, `onLinkPropertiesChanged`, `onBlockedStatusChanged` для того же handle. Расхождение snapshot/callback перезапускает admission до worker.
3. PolicyV1 требует `INTERNET`, `VALIDATED`, отсутствие `TRANSPORT_VPN` и `CAPTIVE_PORTAL`. Заблокированный системный connectivity-check не ослабляется молча: LAB-S0 воспроизводит его; если `VALIDATED` делает Lab неприменимой на целевых сетях, открывается отдельный Q для controls-based policy с captive safety tests.
4. `onLost`, потеря обязательных capabilities, смена transport/routes/DNS/default interface, metered/blocked status немедленно увеличивают `epoch` и отменяют run. Signal-only jitter и не влияющая на выбранный source ротация privacy IPv6 не наказывают кандидата.
5. Worker **до bind** сверяет system default handle/capabilities; затем `bindProcessToNetwork(capturedNetwork)` до загрузки native library и создания sockets. Он пересчитывает per-run HMAC `routeFingerprint`, сверяет с `WorkerTrialSpec` и проверяет Java preflight local address против captured `LinkProperties`.
6. LAB-S0 debug/test-only native hook после реального C upstream `connect()` выполняет `getsockname(fd)` и возвращает только `family + matchesCapturedLinkProperties`. RFC1918 сам по себе не запрещён (LTE/Wi-Fi используют private addresses); отвергаются VPN/TUN interface и чужой source. Release не получает дополнительного diagnostic surface.
7. На Nothing Phone (3a), Wi-Fi и LTE, VPN off/on, gate требует фактический native source match, fixture source observation и PID/port/lifecycle evidence. `bindProcessToNetwork()==true`, Java socket или shell route без native FD — недостаточны.
8. Android может не сообщить LTE cell handover. Никаких cell ID/location API; evidence имеет TTL 5 min, Apply заново сверяет continuous tracker coverage + epoch + routeFingerprint, а canary повторно измеряет target.

---

## 5. Probe и evaluator contract

### 5.1 Arms и изоляция измерения

- `NEUTRAL`: тот же JNI/ByeDPI/resolver/SOCKS5h путь на `1081`, listener-only argv без desync operations.
- `INCUMBENT`: effective action выбранной группы (override или base), scoped к ней; exact AST duplicate не запускается повторно как candidate.
- `CANDIDATE(pool-id)`: только audited combined catalog, eligible по single-group/no-trigger grammar, engine capabilities, white-SNI и argv budgets.
- Direct Java controls — только preflight smoke; их latency не сравнивается с engine arms.

### 5.2 Одна HTTPS attempt

1. Новый blocking raw socket к loopback arm (`1081` Lab; `1080` только canary), полный SOCKS5 no-auth + CONNECT в **domain form**. Каждый request, включая разные probes внутри full-plan worker, получает новый TCP.
2. Default trust + `SSLSocket`, `autoClose=true`, явный `SNIHostName`, `endpointIdentificationAlgorithm="HTTPS"` и default `HostnameVerifier`. Permissive TrustManager/verifier запрещены.
3. Один catalog HTTP/1.1 GET: `Accept-Encoding: identity`, `Connection: close`, без cookies/auth/query/redirect following/H2/OkHttp pool.
4. Общий monotonic deadline 8 s закрывает оба socket layers идемпотентно; socket timeout не заменяет deadline.
5. Bounded parser: header ≤16 KiB, body read ≤16 KiB; profiles `READ_TO_CAP` или `COMPLETE_SMALL_BODY`; Content-Length/chunked/EOF-by-close; reject conflicting/framing-invalid lengths и chunks. Remote length никогда не определяет allocation.
6. В journal попадают только typed stage/code, duration, counts, IP family, `probeId`, public status и matched catalog profile ID — никогда body, certificate, resolved IP или exception text.

### 5.3 Baselines, bracketing и итоговый evaluator

`LabPolicyV1` фиксируется как hard envelope, а не обещание среднего времени/счёта оператора:

| Параметр | Hard bound |
|---|---:|
| Curated candidates / finalists | ≤10 / ≤2 |
| Workers / parallelism | ≤30 fresh PIDs / 1 |
| HTTP control+target attempts | ≤112 (enumerated worst-case schedule ≤109) |
| Application header+body reads | ≤3,5 MiB + disclosed TLS/native overhead |
| Confirmation | 3 valid paired rounds; ≤1 whole discarded round; mirrored A/B schedule |
| Native readiness / HTTPS attempt | 5 s / 8 s |
| Whole run / staged Apply TTL | 300 s / 5 min |
| Production canary | ≤20 s, ≤6 HTTP attempts |

- Quick: `pre-control → target` (и только при endpoint-specific control failure второй control). Оба controls плохие — target не запрашивается, environment invalid.
- В confirmation, composition и canary каждый decisive target negative bracket-ируется alternate **post-control**. Его сбой делает trial `INVALID_ENVIRONMENT`, а не поражением стратегии.
- Невалидная среда в confirmation отбрасывает **весь round**; тот же schedule row повторяется один раз. Второй invalid round = `INCONCLUSIVE`.
- Решения:
  - `NEUTRAL 3/3 + INCUMBENT 3/3` → `KEEP_INCUMBENT / HTTPS_EQUIVALENT`;
  - стабильно failing `NEUTRAL + INCUMBENT 3/3` → `KEEP_INCUMBENT`;
  - `NEUTRAL 3/3 + INCUMBENT≠3/3` → только `STAGED_PASSTHROUGH`;
  - нестабильный neutral → `INCONCLUSIVE_UNSTABLE_BASELINE`;
  - bypass winner только при стабильно failing neutral, incumbent≠3/3 и finalist 3/3 с валидными controls;
  - отсутствие quick-pass candidate = `NO_CONFIRMED_ALTERNATIVE`, а не «все стратегии плохие»; исчерпание лимита = `NO_WINNER_WITHIN_BUDGET`.
- Latency — только tie-break между подтверждёнными bypass finalists: разница медиан должна превышать `max(100 ms, 15% большей медианы)`, иначе выигрывает pool order. Константа подлежит device calibration версией policy.
- Aggregate HEV `Δrx==0` и production RunJournal **не входят** в evaluator: первый TUN-wide, второй не является randomized экспериментом.

### 5.4 Device-calibrated catalog и no-follow redirect allowlist (V-04)

Каждый built-in target имеет versioned immutable `ProbeTargetProfile`:

```kotlin
data class ProbeTargetProfile(
    val probeId: String,
    val groupId: String,
    val host: String,                 // built-in catalog only
    val path: String,                 // fixed path, initially "/"; no query
    val bodyProfile: BodyProfile,     // READ_TO_CAP | COMPLETE_SMALL_BODY(+expected bytes)
    val acceptedOutcomes: List<ExpectedHttpOutcome>,
    val catalogRevision: String,
)

sealed interface ExpectedHttpOutcome {
    data class FinalStatus(val statuses: Set<Int>, val outcomeId: String) : ExpectedHttpOutcome
    data class ExpectedRedirect(
        val statuses: Set<Int>,       // e.g. 301/308, calibrated per endpoint
        val locations: List<AllowedLocation>,
        val outcomeId: String,        // logged instead of raw Location
    ) : ExpectedHttpOutcome
}
```

Для MVP `AllowedLocation` — только точный relative path либо точный absolute HTTPS URL с явно перечисленным hostname, port `443`/default, **без userinfo, IP-literal, query и fragment**. Wildcards и runtime self-learning запрещены. Endpoint с динамическим/tracking redirect не подходит для fitness catalog.

Правила:

1. Probe никогда не следует redirect. Для `ExpectedRedirect` требуется ровно один корректный `Location`, совпадающий с allowlist, и разрешённый status. Только тогда outcome = `PASS` с `redirectOutcomeId`.
2. Неизвестный 3xx, другой host/path, HTTP downgrade, несколько `Location` или malformed value = `UNEXPECTED_REDIRECT / CATALOG_MISMATCH` (`INVALID_PROVIDER`/environment), **не PASS и не минус кандидату**. `UNEXPECTED_REDIRECT` добавляется в versioned `ProbeCode`; raw `Location` не сохраняется. При признаках captive portal run abort-ится как inconclusive.
3. `401/403/404` допустимы только если профиль явно считает их ожидаемым reachability с подходящим body profile; иначе это typed target/provider class. Generic 403 не повышается до автоматического `USABLE`.
4. `429/5xx`, изменённый body profile и provider anomaly = `INVALID_PROVIDER`; более двух degraded controls за run = `CONTROL_CATALOG_UNSTABLE`.
5. Calibration выполняется на Wi-Fi и LTE до включения target и повторяется при catalog update. Все arms получают одинаковую классификацию: ожидаемый redirect у neutral и candidate означает эквивалентность, а не desync win.
6. Control не должен suffix-overlap-аться с active blocked scope. `example.com` и `www.google.com` остаются provisional до device calibration; региональный redirect у control калибруется тем же строгим способом или control заменяется.

### 5.5 Полная композиция перед STAGED

Победитель вставляется в полный план со всеми прежними overrides и custom residual. Два свежих worker последовательно проверяют incumbent full plan и proposed full plan: target group первой, затем по одному catalog target на остальные ≤4 built-in groups, control перед каждым target и post-control для decisive negative.

- Target proposed обязан пройти.
- `INCUMBENT_PASS → PROPOSED_TARGET_FAILURE`, inconclusive или healthy collateral regression блокирует STAGED.
- `BOTH_FAIL_SAME_CLASS` остаётся явно `PREEXISTING_UNVERIFIED`, а не улучшением/регрессией.
- Custom residual не сертифицируется synthetic probe, но typed AST/base/effective scope обязаны остаться неизменными.
- Фактический argv `1080` повторно проходит `:validator` уже в начале Apply.

---

## 6. `SessionPlan` v2 и explicit Apply

### 6.1 Composer и единый runtime SSOT

Допускается только `--hosts :inline-domains <single-group/no-trigger AST>`, между blocks `--auto n`, затем общие listener args. Native implicit empty passthrough обрабатывает unmatched scopes; отдельный trailing `-A n` не нужен.

Отклоняются до JNI: multi-group/trigger blocks, strategy/file `-H` в composed mode, listener/cache/protect/file/UDP options внутри block, cross-action exact/suffix overlap, orphan/disabled override и любой budget overflow. Единый `NativeArgvBudget(128 args, 4096 chars)` заменяет рассинхрон `320/24_576`; дополнительно ≤8 materialized blocks и ≤16 native groups включая implicit passthrough.

Composer сначала вычисляет **один global enabled exclude set** и применяет его ко всем buckets, затем проверяет pairwise overlap до удаления пустых buckets, coalesces одинаковые AST и сохраняет `distinct().sorted()` domain order. No-override `LegacyFlat` и `Scoped(overrides=[])` обязаны дать byte-identical legacy argv и тот же effective union scope; redundant parent/child внутри одного bucket не «оптимизируются», если это ломает parity.

### 6.2 Checked generation protocol

`EnginePlanEnvelope(schemaVersion=2, generation, committedPlan, pendingTransition, requestedExecution)` хранится в `noBackupFilesDir/engine-plan-v2/`, canonical JSON + checksum, ≤`2_359_296` bytes/generation, не более двух retained valid finals. Raw argv и журнал не являются plan truth.

1. Единственный main-owned writer на I/O executor сериализует все plan mutations. `DomainSetStore` остаётся validator/compiler/codec; после миграции второго persisted runtime selection у него нет.
2. Unique sibling `.tmp` → checked `flush + FileDescriptor.sync()` → same-directory atomic `Os.rename()` → checked parent directory `fsync` → bounded byte/checksum/generation read-back.
3. Только `APPLIED` публикует новый authoritative memory/UI snapshot. Ошибка до rename = `NOT_APPLIED`; любая неопределённость rename/dir-sync/read-back = `UNKNOWN`, а не `false = точно старое состояние`.
4. При `UNKNOWN` новые transitions блокируются, writer сканирует каталог и сверяет live execution receipt. Highest valid generation выигрывает; более новый corrupt/oversize final, conflicting duplicate generation или нечитаемый scan = `CONFIG_CORRUPT`, без молчаливого fallback поверх него.
5. `RequestedExecution(runId, planHash, role, bootId, argsDigest)` связывает typed plan с фактическим engine receipt. `:engine` получает/возвращает opaque execution metadata, но не читает файлы main process.
6. Consistent v1 мигрирует в `Scoped(overrides=[])`; divergent v1 — в `LegacyFlat` с inert editor selection и явным запросом пересохранения. Valid v2 всегда важнее legacy; dual-write в prefs и envelope запрещён.
7. Все consumers переезжают атомарно в LAB-S3; mechanical gate запрещает legacy runtime writers. Destructive global Pool/Import/Next при overrides требует in-app pre-action confirmation; shade Next не стирает overrides молча.

### 6.3 Apply state machine и recovery

```text
STAGED (same main PID, continuous network coverage, <5 min, same plan/run/mode)
  → explicit confirmation of brief restart / possible connection reset
  → VALIDATE_TARGET + checked PREPARED(committed=incumbent, requested=incumbent)
  → STOPPING / OLD_EXITED                    [expectedGapOpen continuously true]
  → STARTING_TARGET(RequestedExecution=APPLY_TARGET)
  → RESULT_READY(matching target receipt)    [still NOT committed]
  → checked CANARY → bounded fresh-TCP canary via 1080
       ├─ valid PASS → checked COMMIT(target) → publish target → close gap
       ├─ target/control/provider/timeout/storage NOT_APPLIED → one bounded ROLLBACK
       ├─ commit UNKNOWN → scan + receipt reconciliation before publish/rollback
       └─ explicit Stop Proxy → synchronous USER_STOP_WINS; never restart incumbent
```

- До checked commit UI и envelope считают incumbent последним good. Pending target не усыновляется после main death/reboot как committed.
- При `Commit NOT_APPLIED` target останавливается и выполняется один rollback, если store исправен. При degraded/unreadable `UNKNOWN` target останавливается; ложное «восстановлено» запрещено.
- При rollback-storage failure неучтённый target всё равно останавливается; restart без durable receipt не называется восстановлением. Второй автоматический rollback/restart loop запрещён.
- User Stop инвалидирует token **до I/O**; поздний canary/commit callback не может победить. Storage failure не задерживает остановку.
- `expectedGapOpen` непрерывен от первого stop до commit/ready rollback/truthful terminal. Тот же владелец gap применяется к post-READY switch rollback, чтобы monitor не принял ожидаемый restart за outage.
- **Реализационная поправка (pass #3, P3-03):** на HEAD `promoteSwitch` очищает `expectedGapOpen` (`EngineOrchestrator.kt:693–714`) и оставляет `switchActive=true`; поздний terminal входит в rollback-ветку, а `beginRollback` gap не переоткрывает. Slice 1 вводит один state-derived gap owner, покрывающий post-READY rollback, и явно фиксирует semantics `switchActive`/rollback-arm (включая `requestStart`) без изменения закреплённого F-01 поведения `stoppedAfterReadyDuringActiveSwitchAlsoRollsBack`; `attemptedLine`/`journalTerminal` перестают читать selection как атрибуцию.
- Same-boot recovery после более поздней чем `PREPARED` pending phase сначала прекращает/дожидается transition engine, сохраняет committed incumbent без live execution и предлагает явный Start. Это осознанная availability-уступка ради `USER_STOP_WINS` в узком окне смерти после Stop.
- **Adoption живого engine после смерти main (P3-02):** допустимо только при совпадении commit-checked `DispatchTicket(dispatchId, operationId, configIdentity, argsDigest)` с engine receipt echo. `SessionState`/`RunJournal`/`LifecycleOutcomeRecord` сами по себе не доказывают identity конфигурации; при отсутствии/несовпадении/повреждении ticket — fail-closed `ATTRIBUTION_UNVERIFIED`: votes и run-telemetry выключены, UI показывает «конфигурация движка не подтверждена» и предлагает явный Start/Stop.
- New boot: выполняется checked scan; `USER_STOP_REQUESTED` запрещает restart. Остальные старты на boot — только по существующей opt-in policy и после успешной recovery record.
- Canary доказывает новый production ByeDPI PID + exact argv + engine-layer target/control result. При включённом VPN own UID исключён, поэтому canary **не доказывает TUN/HEV и официальное приложение**. STAGED обязан содержать явный текст: «Lab и canary проверяют движок ByeDPI напрямую, мимо TUN/HEV. Воспроизведение и полный путь официального приложения проверяются отдельно после Apply».

---

## 7. Границы журналов и идентичность конфигурации

### 7.1 Stores и их полномочия

| Store | Назначение | Кто пишет / читает | Bound и retention | Может влиять на runtime? |
|---|---|---|---|---|
| `LifecycleOutcomeStore` | Write-ahead lifecycle truth по INV7 | Владельцы контуров | Существующий bounded per-contour record | Да, lifecycle/recovery; не поглощается журналами |
| `EnginePlanStore` (S3+) | Единственный committed plan + pending tx + execution receipt | Один main-owned writer; runtime readers | ≤2,25 MiB/generation, ≤2 finals | **Да — единственный config SSOT** |
| `RunJournal` | Terminal run spine и derivation позиции ladder | `EngineOrchestrator`; ladder/export projection | 100 записей; legacy SharedPrefs внутри app sandbox | Только существующий cursor derivation; не last-good plan |
| `LabOutcomeStore` | `runId`, STARTING/READY/TERMINAL активного Lab | Main Lab owner | Малый checked file; открытый run после death → INTERRUPTED | Только Lab lifecycle; не production plan |
| `DpiTelemetryJournal` | Shadow production run/tunnel/vote/request/admission events | Runtime видит только неблокирующий `TelemetrySink.offer`; exporter читает | ≤1000 events **и** ≤2 MiB serialized ring **и** ≤30 дней; ≤2 KiB/event; versioned payload/read cap ≤2 MiB including envelope | **Нет** |
| `LabJournal` | Целые redacted Lab run bundles | Main на terminal; `:lab` ничего не пишет | ≤10 bundles **и** ≤256 KiB, ≤30 дней | **Нет**; actionable STAGED живёт только в памяти |
| In-memory staged result | Immutable winner + target plan + applyToken | Main Lab/Apply owners | Один result, 5 min, теряется при main death | Даёт вход в explicit Apply, не persistence truth |

Дополнительные правила:

- Mechanical dependency gate: `LabEvaluator`, ladder и switch/apply decision code не импортируют read API telemetry/Lab journals. Runtime получает узкий `fun interface TelemetrySink { fun offer(event: TelemetryEvent) }`.
- Eviction/повреждение telemetry не меняет `LifecycleOutcomeStore`, plan, голос или статус VPN. Локальный `TelemetryHealth` показывает потерю истории честно.
- Один unified diagnostic report может содержать отдельные секции `runJournal`, `telemetry`, `labRuns` с собственными schema versions; это формат экспорта, не слияние stores.

### 7.2 Config identity до и после SessionPlan v2

Нельзя задним числом приписать старым записям несуществующий `planHash`. Используется versioned union:

```kotlin
sealed interface ConfigIdentity {
    data class LegacyV1(
        val strategyId: String,
        val strategyHash: String,
        val profileKey: PoolProfileKey,
    ) : ConfigIdentity

    data class PlanV2(
        val planHash: String,
        val baseStrategyId: String,
        val groupActions: List<GroupActionRef>, // only explicit per-group overrides
        val engineRevision: String,
    ) : ConfigIdentity
}

/** Closed reference to an audited built-in action; never a caller-supplied CLI line. */
sealed interface GroupActionRef {
    val groupId: String // validated membership in the built-in group catalog

    data class Passthrough(override val groupId: String) : GroupActionRef

    data class UseAuditedPreset(
        override val groupId: String,
        val presetId: String, // exact StrategyPool.entries ID, e.g. pool-01 … pool-10
    ) : GroupActionRef
}
```

**Каноническое соответствие `GroupActionRef ↔ appendix GroupAction` (F4):**

1. `GroupActionRef` — компактная typed ссылка в `ConfigIdentity.PlanV2`/Search result; он **не заменяет** runtime `SessionPlan` и не добавляет второй способ описания scopes. Полный `planHash` вычисляется над каноническим `SessionPlan.Scoped`, включая effective scopes, base AST, все overrides, composer/policy schema и `engineRevision`.
2. `Passthrough(groupId)` materialize-ится ровно в `GroupOverride(groupId, GroupAction.Passthrough)`. Это измеренный `NEUTRAL` для группы, а не отсутствие override и не синтетическая strategy line/hash.
3. `UseAuditedPreset(groupId, presetId)` разрешается только через immutable built-in `StrategyPool.entries` того же `engineRevision`/`candidateSpaceHash`. Composer берёт `sourceLine` **из catalog entry**, повторно пропускает её через `ByedpiCliImporter` в typed AST и создаёт appendix `GroupOverride(groupId, GroupAction.UsePreset(presetId, catalogEntry.sourceLine))`. Caller-provided `strategyLine`, imported `byedpi-*` ID вне audited pool, raw argv и scope strings в `GroupActionRef` запрещены.
4. Отсутствие ref для группы означает наследование `BASE`; отдельный `Base` ref не создаётся. `groupId` обязаны быть уникальными built-in enabled группами с non-empty effective scope; duplicate/unknown/disabled/orphan ref, неизвестный `presetId` или сменившийся catalog hash = typed rejection/`STALE_PLAN`, без fallback на raw line.
5. `GroupActionRef` не хранит scope: scopes остаются в `SessionPlan.Scoped` и `GroupAssignment` из appendix §7. Так `PlanV2` — идентичность/результат над той же моделью, а не параллельная plan model.

- Telemetry для legacy runs записывает `LegacyV1`. После LAB-S3 новые runs обязаны иметь `PlanV2`; historical v1 остаётся `identityKind=LEGACY_V1` и не смешивается с per-group PlanV2 статистикой.
- RunJournal v2 расширяется additive полями `planHash`, `role`, `txId`, `argsDigest`. Старые записи сохраняют прежний line/profile derivation; telemetry не выдумывает для них PlanV2 identity.
- В PlanV2 base `line` недостаточен: один base с разными overrides — разные `planHash`. Provenance vote/snapshot включает `planHash` и effective typed group action.
- Для `PASSTHROUGH` не создаётся фиктивный strategy line/hash. Feedback v2 использует tagged `GroupActionKey`: `LegacyPreset(strategyHash)` для совместимого toggle, `Preset(presetId, actionHash)`, `Base(...)`, `Passthrough`. UI toggle по-прежнему адресует одну текущую пару `(group, effectiveAction)`; старые записи не переписываются.

---

## 8. Production shadow telemetry contract

### 8.1 Цель и предел наблюдения

Telemetry отвечает: **«какой exact engine/config run был активен, сколько длился чистый TUN segment, какие агрегатные байты/пакеты и rx-zero окна наблюдались, когда переключались стратегии и какую группу пользователь оценил?»**

Она **не** отвечает: какой именно URL/flow внутри чужого приложения сломался, какая Domain Group породила байты, завершился ли video segment, почему пауза плеера молчит, был ли DPI или tower handover. HEV counters — TUN-wide для всех routed apps. Поэтому per-group vote рядом с TUN aggregate — временная корреляция с возможным фоновым confounding, не causal attribution.

### 8.2 Native F-07 protocol до включения sampler

До production sampling в `hev-socks5-tunnel.c`:

1. Четыре `static size_t` заменяются на `static _Atomic size_t`.
2. Все data-path increments используют `atomic_fetch_add_explicit(..., memory_order_relaxed)`; reset в `hev_socks5_tunnel_fini()` — `atomic_store_explicit(..., 0, memory_order_relaxed)`; `hev_socks5_tunnel_stats()` — четыре `atomic_load_explicit(..., memory_order_relaxed)`.
3. Мьютексы/блокировка tunnel thread запрещены. Для поддерживаемых 64-bit ABI (`arm64-v8a`, `x86_64`) native build/test подтверждает lock-free atomic 64-bit counter operations; неподдерживаемый ABI не включается молча.
4. JNI сохраняет порядок `[tx_packets, tx_bytes, rx_packets, rx_bytes]`. Kotlin принимает только array length 4 и неотрицательные signed `Long` values; нарушение = `INVALID_SAMPLE`, не отрицательная дельта.
5. Гарантируется **per-field atomicity**, но не согласованный четырёхполевой моментальный снимок. Нельзя вычислять точный bytes/packet из разных полей одного read; все показатели — per-field approximate deltas.
6. Чтение запрашивается только для generation, который owner наблюдает `READY`. Atomics делают безопасной неизбежную гонку с terminal reset, но main принимает sample только если тот же `TunnelEpoch` всё ещё `READY` и gap не открылся.

### 8.3 Корреляционная модель и запрет switch-window смешения

```kotlin
data class EngineAttribution(
    val runId: Long,
    val role: RunRole,                 // NORMAL | MANUAL_TARGET | LAB_APPLY_TARGET | ROLLBACK
    val config: ConfigIdentity,
    val argsDigest: String,
    val txId: String?,                 // switch/Apply transaction
)

/** Создаётся до dispatch; :engine echo-ит его в STARTING/READY/terminal/status. */
data class DispatchTicket(
    val dispatchId: String,            // process-unique opaque; main allocates
    val operationId: String,           // Start/Next/Apply/Lab operation
    val role: RunRole,
    val configIdentity: String,        // internal; never exported
    val argsDigest: String,            // internal digest of effective argv; never exported
)

/** Selection (Start-input/editor) — никогда не атрибуция run/vote/journal. */
data class SelectedConfig(val line: String?, val label: String, val arguments: List<String>)

/** Публикуется только из committed READY с matching DispatchTicket/receipt. */
data class StableAttribution(val engine: EngineAttribution, val dispatchId: String)

/** Persisted/journal attribution identity for one HEV tunnel lifetime. */
data class TunnelEpoch(
    val serviceInstanceId: String,     // fresh random per main-process lifetime; internal only
    val tunnelGeneration: Long,        // native-start attempt; published only for matching READY
)

data class TunnelSegmentKey(
    val tunnelEpoch: TunnelEpoch,
    val networkEpoch: Long,            // NetworkSessionTracker epoch; process-lifetime scoped
    val segmentId: Long,               // new for every clean attribution window
    val engine: EngineAttribution,
)
```

**Naming/mapping атрибуции (F3 — канонический источник):**

| Понятие | Каноническое имя и owner | Назначение | Чем не является |
|---|---|---|---|
| Жизнь main PID | `TunnelEpoch.serviceInstanceId`, создаёт `ByeZapretApplication`/app container | Отличает поколения после process death; наружу не экспортируется | Не Android ID, bootId или persistent user identifier |
| Жизнь HEV tunnel | `TunnelEpoch.tunnelGeneration`, владеет `VpnModeService`/`HevTunnelSupervisor` | Отдельный monotonic counter каждого accepted native-start attempt; становится attribution только для matching READY; новый baseline после establish/`fini()`/recreate | Не ByeDPI `runId`, не raw `startupGeneration` и не `gapEpoch` |
| VPN service callback guard | Существующий `VpnModeService.startupGeneration` | In-memory invalidation VPN callbacks; в текущем source растёт также на stop/revoke/failure paths (`:179,201,493,518,540`) | **Не** persisted tunnel identity: нельзя механически переименовать/записать его как `tunnelGeneration` |
| Поколение default network | `TunnelSegmentKey.networkEpoch`, владеет `NetworkSessionTracker` | Немедленно закрывает/rebase-ит segment при наблюдаемой смене сети | Не 1500-ms TG debounce generation и не доказанный cell handover |
| Чистое окно атрибуции | `TunnelSegmentKey.segmentId`, владеет `TelemetrySegmentCoordinator` | Новое окно после switch gap, network/scheduling break, tunnel recreate; связывает samples/votes | Не `EnginePlanEnvelope.generation` |
| In-memory race guard | `VpnUpstreamHealthTracker.gapEpoch` (`currentEpoch`) | Только stamp/reject для probe/sample при `beginExpectedGap`/`closeExpectedGap`; never persisted/exported as attribution | **Не** `TunnelEpoch`, не reset `consecutiveFailures`, не engine/tunnel identity |
| Durable plan generation | `EnginePlanEnvelope.generation`, владеет `EnginePlanStore` | Checked filename/generation recovery конфигурации | Не network/tunnel/run generation |
| Выбор пользователя | `selectedConfig` (бывший `DpiUiState.activeStrategy`), owner `EngineOrchestrator` | Вход следующего Start и отображение редактора; меняется `setPreset` без runId | **Не** атрибуция run/vote/journal |
| Dispatch identity | `DispatchTicket(dispatchId, operationId, configIdentity, argsDigest)`, owner `EngineOrchestrator` | Создаётся до dispatch, сверяется с `:engine` echo; после смерти main — commit-checked `noBackupFilesDir/engine-dispatch-ticket.json` | Не config SSOT; без matching ticket cold-start adoption запрещён (`ATTRIBUTION_UNVERIFIED`) |

Persisted `TunnelSegmentKey` содержит `TunnelEpoch`; слово `tunnelEpoch` без типа больше не используется как скрытый синоним `serviceInstanceId`, `tunnelGeneration` или `gapEpoch`. VpnModeService сначала проверяет свой `startupGeneration`, затем публикует отдельный `TunnelEpoch`; JNI/HEV telemetry callbacks и sampler принимают owner token `(serviceInstanceId, tunnelGeneration, gapEpoch)`; reader приёма сверяет все три поля на owner thread, а в журнал передаёт только `TunnelEpoch + segmentId + networkEpoch`. Текущий `VpnUpstreamHealthTracker` сам по себе не является tunnel owner: `consecutiveFailures` живёт внутри health window, а `TunnelEpoch` меняется только фактическим tunnel lifecycle.

`EngineOrchestrator` хранит immutable `pendingRunContext` от dispatch до terminal и отдельно публикует `stableAttribution` только когда run/config/receipt согласованы. Обновление `activeRunId` на `RESULT_STARTING` само по себе не делает старую `ActiveStrategy` атрибуцией нового run. `DispatchTicket` создаётся до dispatch; `runId` может быть неизвестен в момент `ENGINE_RUN_DISPATCHED` (его выделяет `:engine`) и заполняется при matching STARTING/READY. `:engine` возвращает opaque `dispatchId` + `argsDigest` echo в STARTING/READY/terminal/status-ответах (in-memory; raw argv в журнал не попадает). Cold start после смерти main не усыновляет живой engine по `SessionState`/prefs: adoption только при совпадении commit-checked ticket, иначе `ATTRIBUTION_UNVERIFIED` — voting/run-telemetry выключены до явного Start, UI показывает «конфигурация движка не подтверждена».

**Обязательный протокол окна:**

1. При `expectedGapOpen=true` текущий segment закрывается с reason `SWITCH_GAP` и фиксирует собственные totals только до последнего accepted pre-gap sample. `rxZeroStreak` сбрасывается; samples в gap не запрашиваются/не принимаются.
2. Гонка закрытия/открытия gap использует тот же `VpnUpstreamHealthTracker.gapEpoch`: sample stamp-ируется до работы, результат с другим epoch отбрасывается.
3. После закрытия gap и появления нового `stableAttribution` первый valid READY sample становится **baseline нового segment**; дельта через gap не считается и не делится между old/new run.
4. Target Apply во время CANARY имеет `role=LAB_APPLY_TARGET` и не смешивается с committed history. Rollback прежнего плана получает **новый `runId` и новый segment**, даже если `planHash` совпал со старым.
5. Tunnel READY после нового establish всегда начинает новый baseline, потому что `fini()`/process death обнуляет native statics. Engine switch без TUN recreate тоже начинает новый segment, хотя native counters продолжают расти.
6. Vote из UI и shade принимается только при `stableAttribution != null`, совпадающем rendered/active `runId + configIdentity`, `!expectedGapOpen` и `pendingTransition == null`; один pure guard используется и Activity, и shade-путём (`ShadeActionRouter.decide` сейчас сверяет только runId; `MainActivity.toggleFeedback` не перепроверяет snapshot и игнорирует результат; `VpnModeService.recordShadeVote` — тоже). `DpiFeedbackStore.toggle` возвращает typed результат принятой мутации (`SET | REPLACED | CLEARED`) + persistence outcome (сейчас — `Boolean` и синхронный `.commit()`); при отказе/ошибке persistence UI показывает правду, telemetry пишет только принятый mutation. Иначе действие блокируется с «Дождитесь завершения переключения». Это закрывает известное окно `(old line, new runId)` из SSOT note; telemetry также fail-closed отбрасывает такой vote.

### 8.4 Sampling, rebase и rx-zero detector

Sampler живёт на существующем 5-s upstream monitor schedule, без нового периодического таймера:

- максимум **12 JNI reads/min** при VPN READY, стабильной attribution и закрытом gap; **0** при VPN down/gap;
- JNI read stamp-ирует фактическое `elapsedRealtime()` после/рядом с probe, а не предполагает идеальные 5000 ms;
- sample содержит `TunnelSegmentKey`, отдельный in-memory `gapEpoch`, monotonic timestamp и четыре raw cumulative values только во внутреннем O(1) state;
- дискового write на tick нет.

Для каждого поля независимо:

```text
first sample of segment     → baseline = current; delta = none
current >= previous         → delta = current - previous; previous = current
current < previous          → COUNTER_RESET: previous = current; delta = none
invalid array / stale epoch / phase / attribution → DISCARD; no baseline advance
```

Reset любого counter сбрасывает `rxZeroStreak`; отрицательные bytes/rate никогда не публикуются. Если monotonic interval выходит за calibrated valid band (стартовый policy band `4–10 s`) или обнаружен suspend/scheduling gap, текущий clean segment закрывается `SCHEDULING_GAP`; следующий sample — новый baseline. Segment summary содержит `cleanCoverageMs` и excluded/reset counts; пропущенное время не экстраполируется.

**RX-zero правило:** после baseline требуется **3 подряд валидных интервала** с `Δrx_bytes == 0` (то есть обычно 4 samples и ~15 s, не 3 samples/~10 s). Генерируется один переход `RX_ZERO_WINDOW_STARTED`; при следующем `Δrx_bytes>0` — один обычный `RX_ZERO_WINDOW_ENDED`. Если continuity теряется раньше (switch/scheduling gap, counter rebase или lifecycle reset), открытое окно всё равно закрывается ровно одним paired `ENDED`, помеченным typed `voided=GAP|REBASE|RESET`, а не маскируется под traffic recovery. STARTED/ENDED используют один opaque per-window `txId`, полученный из run + segment + start elapsed time; следующий window в том же segment получает другой identity.

- Событие называется **rx-zero/silence window**, а не доказанным stall стратегии.
- Оно несёт `activityClass=NO_TRAFFIC | TX_WITHOUT_RX | OTHER_QUIESCENT`: полное отсутствие трафика и `tx>0/rx=0` имеют разную диагностическую ценность.
- Даже `TX_WITHOUT_RX` не доказывает DPI и не инициирует restart/switch. Пороги автономного recovery могут появиться только по отдельному Q50/ADR решению после анализа votes/official outcomes.

### 8.5 Network generation: BASIC_V1 → LAB_STRICT_V2

Перенесённый `CT-I05-4.1` требует `networkType/generation`, тогда как research note правильно указывает, что continuous callback пока отсутствует. В I06 контракт нельзя закрыть фиктивным `generation=0`:

- **SLICE-I06-1** до telemetry RED фиксирует и затем реализует **базовый shared `NetworkSessionTracker`**: `registerDefaultNetworkCallback(callback, mainHandler)` для собственного UID (без sync getters внутри callback; ordered initial capabilities→link→blocked), callback-driven `epoch`, handle/transport/validated state из callback arguments, без TG debounce и без location identifiers; при отсутствии initial callback — честный `PENDING/UNKNOWN` coverage.
- На этом этапе tracker закрывает/rebase-ит telemetry segment при наблюдаемой смене default network/session и помечает записи `networkContextSchema=BASIC_V1`. В **SLICE-I06-2 (LAB-S1)** тот же tracker расширяется ordered initial admission, full `routeFingerprint`, worker HMAC и немедленной Lab invalidation (`LAB_STRICT_V2`); второй параллельный network tracker не создаётся. BASIC_V1 не выдаётся за полное route/handover доказательство.
- Отказ от continuous tracker требует явного product amendment `generation=null / COARSE_NETWORK_CONTEXT` до RED и запрета threshold design на таких данных. Молчаливая подмена generation запрещена.
- **AOSP-факт (pass #3, P3-10):** собственный UID исключён из VPN ranges (`Vpn.addUserToRanges` 1916–1930, `appliesToUid` 2272–2282), и `getDefaultNetworkForUid` (ConnectivityService 8762–8781) возвращает физический default; javadoc `ConnectivityManager` 5009–5031 прямо говорит «may be a physical network, or … a VPN that applies to the application». Поэтому own-UID `registerDefaultNetworkCallback` при активном собственном VPN — корректный путь к физическому underlay, а не дефект. BASIC_V1 при этом остаётся **telemetry-only**: не production admission gate и не меняет legacy `PoolProfileKey`/`currentNetworkType()` семантику (`ByeZapretApplication.kt:295–307` — синхронный скан, не default proof). Headless Android selector `TEST-I06-1.1-A` проверяет это на устройстве/эмуляторе; если ordered initial callback не пришёл — `PENDING/UNKNOWN` coverage, а не выдуманный epoch.

### 8.6 Event model и self-contained summaries

Общий envelope (event schema v2): `schemaVersion`, монотонный `seq`, `type`, `wallMs` (display/cross-boot only), `elapsedMs`, internal boot/session ids, `EngineAttribution?`, `TunnelSegmentKey?`, `requestId?` (opaque/process-local for Q66 only), network context и строго typed payload. Минимальный набор:

| Event | Когда пишется | Ключевые typed данные |
|---|---|---|
| `ENGINE_RUN_DISPATCHED` | Принят start перед dispatch | DispatchTicket(dispatchId, operationId), role, configIdentity alias, argsDigest; runId заполняется позже при matching STARTING (в этот момент может быть неизвестен) |
| `ENGINE_RUN_STARTING` | Принят matching STARTING | bound runId + pending context |
| `ENGINE_RUN_READY` | Принят READY/commit stage | dispatch→ready ms, receipt match, role |
| `ENGINE_RUN_TERMINAL` | Принят terminal | result, duration, self-contained segment totals/coverage, cleanup outcome |
| `SWITCH_TRANSITION` | Gap open, canary/rollback/commit terminal | txId, from/to aliases, phase/outcome, latency, expected-gap consistency |
| `NEXT_REQUESTED` | App receives a Next action, before owner admission | opaque process-local `requestId`, closed source `SHADE|IN_APP`; no Intent or target config |
| `NEXT_ADMISSION` | Owner resolves that request exactly once | same `requestId`, closed admission `ACCEPTED|BUSY|NOT_READY|STALE_ACTION`, typed reason/owner phase; Accepted is not dispatch or durability |
| `TUNNEL_SEGMENT_CLOSED` | VPN down, switch gap, scheduling/network break | clean deltas/coverage, reset/discard counts, close reason |
| `RX_ZERO_WINDOW_STARTED/ENDED` | Только переходы состояния | activityClass, duration, tx bytes, sample count; `ENDED` may include allowlisted `voided=GAP|REBASE|RESET` |
| `USER_VOTE` | Принятый стабильный toggle (typed mutation result `SET/REPLACED/CLEARED`) | group/action key, vote or CLEARED, run/config provenance, time-to-vote |
| `USER_CAPABILITY_VERDICT` | Явный official-app checklist | built-in group/capability ID, PASS/FAIL, plan/network alias |
| `TELEMETRY_HEALTH` | Recovery/overflow/write degradation | dropped/evicted counts, typed persistence status; no free text |

Идемпотентность обычных lifecycle-событий обеспечивается `(type, dispatchId/operationId/runId/txId/segmentId, phase)` keys. Q66 request rows use independent `(type, requestId)` keys, so `NEXT_REQUESTED` и `NEXT_ADMISSION` remain distinct facts but duplicate callbacks cannot duplicate either. `requestId` is process-local and exported only as a fresh report-local alias; a request may remain unresolved after process death and no admission is fabricated. The v2 telemetry/persistence schema must decode/migrate v1 rows and health before writing v2; migration failure is fail-closed/incomplete. RX-zero edges MUST use one opaque per-window `txId` derived from run + segment + start elapsed time (not only segment), shared by STARTED/ENDED, so replayed edges coalesce but repeated windows in one segment remain distinct. Terminal/segment summaries самодостаточны, поэтому eviction старого START не обнуляет уже посчитанные totals. Если начало run/segment всё же вытеснено, export ставит `historyComplete=false` и `oldestAvailableSeq`, а агрегаты согласованности считаются только по complete items.

### 8.7 Асинхронная запись и отказ storage

- Runtime вызывает неблокирующий `TelemetrySink.offer()` на owner thread. Один dedicated single-thread I/O writer сериализует codec + bounded file write в `noBackupFilesDir`.
- Очередь ограничена: 64 обычных слота + 8 reserved для lifecycle/switch/flush; каждый event ограничен ≤2 KiB serialized UTF-8 JSON. Переполнение не блокирует VPN/engine: low-priority/coalescable event вытесняется или отклоняется с `droppedCount`; если все 72 слота заняты неcoalescable critical events, самый старый noncritical вытесняется либо event отклоняется с `droppedCritical` + `historyComplete=false`. Reserved terminal не обещается «всегда доставленным».
- **Q65 retention and persistence:** keep at most 1000 events **and** 2 MiB of serialized event rows **and** 30 days (conjunctive count/byte/age bounds). The persisted JSON and bounded read cap are each ≤2 MiB including the envelope. `1000 × 2048 B = 2,048,000 B`; its at-most-999 array commas and small versioned envelope still fit below 2,097,152 B. The proof must include near-2-KiB rows and the encoded envelope; corrupt/oversized input remains all-or-nothing fail-closed.
- **Q66 schema:** event/persisted schema v2 adds exactly `NEXT_REQUESTED` and `NEXT_ADMISSION` plus `requestId`; existing v1 payloads must decode and migrate without dropping history/health. Unknown future versions fail closed.
- Некритичные записи coalesce-ятся до 2 s; terminal/switch и явный Export инициируют prompt flush. На tick записи нет. Diagnostics не претендует на transactional durability плана: crash может потерять не более незакрытого batch и текущий in-memory segment; такое run помечается `INCOMPLETE_PROCESS_DEATH`, без выдуманных totals.
- Persisted payload — versioned bounded JSON, atomic temp+rename на I/O thread; read bounded до allocation. Corrupt/oversize payload не парсится частично и не попадает в export: history сбрасывается с typed `JOURNAL_RECOVERED`, production продолжается.
- `TelemetrySink.offer()` синхронно возвращает только admission (`ACCEPTED | COALESCED | REJECTED`); результат записи `PERSISTED | MEMORY_ONLY | REJECTED` приходит асинхронно в bounded health/flush snapshot (с fence/timeout), поэтому offer не блокирует owner на диске. При ошибке текущий bounded ring остаётся доступен для явного export с предупреждением «только в памяти», но UI никогда не сообщает ложное «сохранено». Censor/codec failure закрывает export fail-closed.

### 8.8 Локальные производные метрики

На чтение/export строятся rebuildable aggregates, не новый persisted SSOT:

- run ready latency и duration по role; switch/Apply duration и commit/rollback/interrupted counts;
- clean coverage, per-field deltas, reset/gap/discard counts;
- rx-zero windows по `activityClass`, отдельно от idle time;
- time-to-vote и vote по `(config/action, group)` с числом неполных/confounded наблюдений;
- Lab: completion/inconclusive reasons, p50/p95 duration, worker-start cost, budget hits, staged→Apply→commit/rollback, staged→official classification;
- telemetry health: queue/drop/eviction/write failures и approximate journal bytes.

Никакой score из этих рядов не подаётся обратно в production evaluator или switch guard.

### 8.9 Disposition закрытого I05 Slice 4 и перенос в I06

По решению владельца продукта I05 закрыт как baseline и его файл **не редактируется**. Фактическое состояние на HEAD сохраняется без cosmetic history rewrite:

| Исходный элемент I05 | Факт на baseline | Disposition в I06 |
|---|---|---|
| `STEP-I05-4.1` / research note | Выполнен как research, но содержит ошибочный `init()` reset и не учитывает engine-switch без TUN reset | Research исправляется отдельной errata-правкой; E392 не переписывается, новая ledger запись supersede-ит фактическую ошибку |
| `CT-I05-4.1` / `TEST-I05-4.1` | `DpiTelemetryJournal.kt` и его acceptance suite отсутствуют; GREEN/mutation evidence нет | **TRANSFERRED / NOT RUN** → декомпозируется в `CT-I06-1.*` / `TEST-I06-1.*`; новые тесты сначала исполняются RED в I06 |
| `STEP-I05-4.2` | Чекбокс открыт, implementation не выполнен | Перенесён целиком в **SLICE-I06-1** вместе со всеми уточнениями §8.2–§8.8 и diagnostics/export UI |
| `STEP-I05-4.3` + `E2E-13/14/15` | Чекбокс открыт, device/export gate не выполнен | Перенесён в **SLICE-I06-1** device DoD на Nothing Phone (3a), Wi-Fi + LTE; старый шаг не помечается PASS |

Все семь обязательных уточнений — atomic C protocol/`fini`, BASIC_V1 tracker, pending/stable attribution + vote guard, switch/scheduling rebase, 3 rx-zero **интервала**, bounded queue/count/bytes/age + pseudonymous export, exact JVM/Android/device selectors — плюс поправки pass #3 (§2.1: D-21…D-24) являются admission contracts SLICE-I06-1 **до первого telemetry RED**. Это не «доделка после GREEN» и не ожидание шага из уже закрытого I05.

---

## 9. Privacy, export и release/rollout

### 9.1 Privacy-by-design contract

**Внутри app sandbox:** `EnginePlanStore` и legacy SessionState вынуждены хранить точную конфигурацию/custom domains; `allowBackup=false` уже задан, новые diagnostic/config stores дополнительно размещаются в `noBackupFilesDir`. `:lab` получает секретные/internal spec только через private Binder и ничего не пишет.

**Внутренние хеши vs export (pass #3, P3-08):** внутренние operational stores (`RunJournal`, `DpiFeedbackStore`, `StrategyScope.hashOf` — unsalted SHA-256, `activeDomainSetHash`, engine log) могут держать внутренние digest/ID только внутри app sandbox для matching. Diagnostic journals не хранят raw или unsalted hashes custom strategy lines/domain sets: журнал использует opaque diagnostic-local config refs (`cfg-N`), которые выдаёт процесс, а export создаёт fresh per-report aliases. Internal boot/session IDs, `routeFingerprint`, `networkHandle` не журналируются и не экспортируются.

**В telemetry/Lab journals и любом export разрешены только:** schema/policy/catalog revisions, app/engine versions, API level/ABI, built-in group/probe/catalog strategy IDs, typed action kind (`BASE/BUILT_IN_PRESET/PASSTHROUGH/CUSTOM`), typed stages/codes, durations/offsets, byte/packet/attempt counts, IP family, transport/metered/validated booleans, report-local aliases, summary/completeness counts.

**Запрещены:** raw strategy line/materialized argv/hostlists/custom domains; полные URL, path/query вне фиксированного catalog ID и raw `Location`; resolved/local/public/DNS IPs; unsalted hashes маленьких custom sets; SSID/BSSID/MCC/MNC/cell/IMEI/IMSI/Android IDs/Build serial; certificate subjects; bodies/payload/credentials; arbitrary exception/native/logcat text; HMAC keys, networkHandle, bootId и routeFingerprint.

Механика:

1. Export строится ручным **allowlist projector**, а не reflection serialization с blacklist. Нетипизированный string из failure не имеет пути в JSON.
2. При каждом export создаётся random 128-bit `reportNonce`. `runId`, `planHash`, custom config UUID, network epoch и Q66 `requestId` маппируются в короткие per-report aliases (`run-1`, `cfg-1`, `net-1`, `req-1` либо keyed digest), сохраняя joins **внутри одного отчёта**, но не stable cross-report tracking.
3. Built-in `pool-NN` и `probeId` можно экспортировать как public IDs; custom strategy/scope экспортируется только как `CUSTOM` + report-local alias. Сырой `strategyHash`/`activeDomainSetHash` наружу не выходит.
4. Длительности и time-to-vote экспортируются по monotonic offsets. Абсолютное wall time ограничивается `exportedAt` и coarse per-run bucket; UI preview честно предупреждает, что отчёт раскрывает время использования и выбранные built-in сервисы.
5. Export/Copy/Share/Clear diagnostics — только явные действия. Clipboard на поддерживаемых API помечается sensitive; на старых API показывается предупреждение. Автоочистка чужого/system clipboard не обещается.
6. **Compact clipboard report ≤64 KiB** (Binder-safe): последние complete summaries + exact typed omission/count metadata. Full censored JSON via explicit Save/Share contains at most 1000 events and must be **strictly <256 KiB** (`<262,144` UTF-8 bytes); full files are valid JSON. Count and byte caps are conjunctive; select whole newest complete bundles first, preserve sequence/pairs and chronology, and publish exact file/clipboard `included`/`omitted` counts. No JSON or row is cut mid-string. Save uses SAF `ACTION_CREATE_DOCUMENT`; Share uses `FileProvider` `content://` (pinned `androidx.core:core` в `app/build.gradle.kts`, `res/xml/diagnostics_share_paths.xml`, cache-only файл, transient `FLAG_GRANT_READ_URI_PERMISSION`, очистка на Clear/next export); отсутствие provider/разрешения или report размером ≥262,144 UTF-8 bytes — fail-closed, никогда world-readable или untrusted `file://` URI.
7. Planted-secret тесты проверяют отсутствие canary domain/query/token/IP/exception/cert во всех export variants. Любая неизвестная schema/field/version = fail-closed, не best-effort утечка.
8. Локальная кнопка **Clear diagnostics** удаляет только telemetry/Lab journals и local derived cache; plan, votes и lifecycle outcomes не стираются неявно.

### 9.2 Release channels и kill-switch без remote control

GitHub OSS APK не имеет честного percentage rollout и app-owned backend. Поэтому rollout — последовательные signed channels/artifacts, а не выдуманные проценты:

1. internal debug + hosted CI emulator;
2. signed dogfood APK на Nothing Phone (3a), Wi-Fi/LTE;
3. GitHub prerelease для явных opt-in testers;
4. stable OSS APK с соответствующим release profile;
5. горячий APK с большим `versionCode` при инциденте.

В APK есть typed local `LabFeaturePolicy`: `diagnoseEnabled`, `searchPreviewEnabled`, `searchUiEnabledByDefault`, `applyEnabled`. Compile-time release channel задаёт верхний предел; локальный kill-switch может только **уменьшать** возможности, не повышать сверх channel.

- Выключение Diagnose/Search: прекращает admission, синхронно отменяет активный Lab, дожидается bounded worker/FGS cleanup и оставляет production/TG нетронутыми.
- Отдельный аварийный `Apply OFF` запрещает новые STAGED/Apply, не мешая текущему committed plan и Diagnose. Во время уже активного Apply kill-switch действует как безопасный cancel к incumbent, **но explicit Stop всё равно имеет приоритет `USER_STOP_WINS`** и не запускает incumbent заново.
- Unknown/corrupt policy version = all Lab features OFF; production manual ladder остаётся доступным.
- **Мгновенного remote kill-switch нет** по INV2. Incident response = локальный switch + prerelease/stable hotfix + явное сообщение пользователям. Сетевой update feed не превращается в скрытый remote config.

После миграции Plan v2 старый APK, не понимающий envelope, не поддерживается для downgrade: dual-write ради него запрещён. Android downgrade блокируется возрастающим `versionCode`; rollback выпускается как **новый v2-aware APK** с выключенными features. Неуспешная первая миграция оставляет v1 нетронутым и Lab выключенной; после valid v2 legacy никогда молча не побеждает.

### 9.3 Профили выпуска и S1/S5 acceptance

| Профиль | Состав | Обязательный gate | Состояние по умолчанию |
|---|---|---|---|
| **G0** | P0 + LAB-S0 route/process/composer spikes | §10; physical native route proof, non-freezing bind, byte-parity/raw fixture | Не пользовательский релиз; при неудаче STOP/REPLAN |
| **R1 — Diagnose** | **LAB-S1 только** | P0 + SLICE-I06-1 telemetry closeout + S1 CI/Android/device matrix + R1 privacy/UX disclosure | Diagnose ON; Search/Apply отсутствуют; production config writes = 0 |
| **R2 — Search/Apply Preview** | **LAB-S2 + S3 + S4 вместе** | Все JVM/Android/device safety gates S2–S4, Plan v2 migration/recovery, TG continuity | Opt-in preview; Apply explicit; не default-on |
| **R3 — Search UI available by default** | Тот же MVP, без новой функциональности | **LAB-S5 agreement + utility + operational gate** | Кнопка Search доступна всем; каждый run/Apply всё равно ручной |
| **Post-MVP Auto** | Generator/refresh/monitor/auto-switch | Отдельный Q50-B/Q54/Q55 analysis + новый ADR | OFF / не авторизовано |

**R1 не ждёт R3/S5:** у Diagnose нет рекомендуемого winner, Apply и per-group migration. Но R1 обязан пройти собственные isolation, route, TLS/redirect, lifecycle, network invalidation, FGS timeout, privacy и TG-preservation tests и показывать engine-layer limitation.

#### S5: как классифицировать `staged → official-app` (V-05)

Каждая valid пара фиксирует `staged/apply tx`, `planHash`, group/probe suite, synthetic result, canary/commit result, pre-existing official capability и результат checklist в том же network session (начат ≤10 min после commit):

| Класс | Критерий | Действие |
|---|---|---|
| `CONCORDANT_IMPROVED` | До Apply target capability FAIL, staged+commit прошли, после Apply конкретная official capability PASS без collateral | Засчитывается в product utility |
| `CONCORDANT_NO_CHANGE` | Synthetic и официальный результат согласованы без улучшения/ухудшения | Не regression; не improvement |
| `EXPECTED_CAPABILITY_GAP` | Через included browser на том же TUN exact catalog HTTPS проходит, но official VOD/Reels/QUIC/QoE capability падает; Lab не заявлял эту capability | **Не** называть false synthetic PASS. Не засчитывать как utility improvement; документировать границу MVP |
| `FULL_PATH_CONTRACT_FAILURE` | Exact заявленная catalog HTTPS capability через реальный included-app/TUN путь воспроизводимо падает при повторно проходящих Lab/canary | **STOP R3**: нарушен engine→full-path inference; triage HEV/TUN/probe |
| `COLLATERAL_REGRESSION` | Другая ранее healthy group/capability или Telegram ухудшилась после Apply | **STOP R2/R3**; Revert/root-cause |
| `ORACLE_INVALID` | Сменилась сеть/plan/account, VPN выключен, cached/не тот сценарий, checklist не выполнен | `NOT RUN/INVALID`, исключить из знаменателя, не обвинять стратегию |
| `UNRESOLVED_DIVERGENCE` | Не хватает evidence отличить capability gap от full-path failure | Блокирует R3 до triage; не перекрашивается автоматически |

Стартовый PO gate для R3 (минимум для первого OSS dogfood, не статистическая гарантия всего рынка):

- **≥12 valid pre-broken staged→commit→official pairs на Wi-Fi и ≥12 на LTE** (до Apply выбранная official capability воспроизводимо FAIL), минимум в 2 distinct network sessions на транспорт; если Search включён для YouTube и Instagram, ≥4 pairs на каждую группу на транспорт. Пары с исходно healthy target проверяются отдельно на no-regression и не подменяют этот минимум. Недобор сценариев = gate `NOT MET`, не PASS;
- **0** unresolved `FULL_PATH_CONTRACT_FAILURE`, `UNRESOLVED_DIVERGENCE`, `COLLATERAL_REGRESSION`, untruthful recovery или secret leak;
- на каждом транспорте **≥75% и не менее 9 из первых 12** valid pre-broken pairs = `CONCORDANT_IMPROVED` без collateral; при большей cohort доля считается по всем valid pairs. `EXPECTED_CAPABILITY_GAP` не портит репутацию HTTPS oracle, но и не повышает этот показатель: если HTTPS проходит, а видео пользователю не помогает, Search остаётся opt-in preview, а не default-on;
- p50/p95 run duration, attempts/read bytes/worker count, battery/thermal observations и rollback latency записаны по Wi-Fi/LTE; hard limits не нарушены;
- named reviewer подписывает отдельно synthetic safety, official-app utility и оставшиеся `NOT RUN`.

Порог можно изменить только новой версией ADR/product decision **до** просмотра итогового выборочного результата либо с фиксацией новой независимой cohort, чтобы не подгонять gate под желаемый релиз.

---

## 10. Верификация, CI и fault matrix (V-06)

### 10.1 Иерархия доказательств

| Слой | Обязательные проверки | Чего не доказывает |
|---|---|---|
| **JVM method-level CI** | Pure reducers, evaluator, schedule properties, probe/redirect classifiers, composer/byte parity, codecs/redaction, telemetry attribution/rebase/ring, **вся deterministic FS/Apply branch matrix** | Реальные SELinux/netd/JNI/Binder/FGS/TUN, OEM freezer, carrier, flash/power loss |
| **Android instrumentation (API 35 x86_64 + USB arm64)** | Real `:validator/:engine/:lab`, JNI `.so`, local raw HTTP/TLS fixtures, real file adapters с interposed faults, Binder death, FGS timeout, Activity/notification behavior | Конкретный ISP DPI, Nothing OS полностью, официальный YouTube/Instagram QoE |
| **Nothing Phone (3a), Wi-Fi + LTE** | Native underlay proof, own-UID/VPN behavior, screen-off/OOM freezer, kill/reboot, dataSync timeout, реальные Telegram transfers, Apply gap, manual official apps | Невоспроизведённый handover, все carriers/devices, внезапный power-cut durability, если он не тестировался специально |

Каждый новый `@Test` метод добавляется **в том же RED/GREEN атомарном изменении** и в `--tests 'class.method'` `.github/workflows/android-ci.yml`, и в `EXPECTED` `.github/scripts/summarize_jvm_test_results.py`. Android selectors синхронно идут в runner helper + strict summarizer. Missing/unexpected/duplicate/skipped/zero tests = gate ERROR/FAIL, не PASS. Hosted CI использует pinned JDK 17/Gradle/SDK; локальная Arena без SDK/JDK 17 не подменяет его.

Для каждого нового producer и реального caller/EDGE выполняются отдельные mutation kill-checks с restore: hostname verification, no-follow Location allowlist, post-control, native route check, no `BIND_ABOVE_CLIENT`, process-death wait, global exclude/overlap, neutral-healthy passthrough-only, no-promote-before-canary, checked writer/UNKNOWN scan, switch attribution/vote guard, counter rebase, telemetry no-feedback и export allowlist.

### 10.2 Обязательная JVM fault/transition матрица

Injectable ports: `FileSystemPort`, `SyncPort`, `Clock`, `ReceiptProvider`, `Validator`, `EnginePort`, `CanaryProbe`, `NetworkSession`, `TelemetryPersistence`.

1. **Generation write:** create/write/flush/file-sync failure; rename до/после видимого эффекта; parent open/sync/close failure; read-back timeout/truncation/hash/generation mismatch; orphan tmp; cleanup/delete failure. Ожидаются точные `APPLIED/NOT_APPLIED/UNKNOWN`, отсутствие premature memory publish и bounded buffers.
2. **Scan/reconcile:** highest valid old/new, corrupt higher generation, oversize+1, duplicate generation разного hash, unreadable directory, live receipt match/mismatch, `COMMIT_UNKNOWN_RECONCILED`, degraded store.
3. **Apply каждый шаг:** validation reject, dispatch throw, target STARTING/READY stale/duplicate, READY-then-died, canary target/control/provider/timeout, fallback/post-control budget exhausted, commit NOT_APPLIED/UNKNOWN, rollback start/READY/FAILED/storage failure, максимум один rollback.
4. **Stop/races:** Stop в каждой фазе до и во время I/O callback; `USER_STOP_WINS`; VPN mode/network/plan change; stale callback не закрывает новый gap; gate остаётся занят до cleanup.
5. **Owner recreation/reboot reducer:** восстановление из каждого durable phase и boot marker change; `PREPARED` с живым incumbent; поздние phases без blind restart/adoption; durable committed target обычный adoption.
6. **Lab/evaluator:** pre/post-control outage, unstable neutral, neutral-healthy, lucky quick pass, discarded whole round, A/B position/orientation properties, 109/112/3,5-MiB/30-worker/300-s first-hit, cancellation между любыми callbacks.
7. **Telemetry:** STARTING new runId + old line никогда не смешиваются; vote gap rejected; switch без TUN reset делает новый baseline; fini/process reset/negative delta не даёт отрицательного rate; mixed per-field reads не используются как snapshot; scheduling gap; 3 intervals rx-zero + idle vs TX_WITHOUT_RX; ring eviction по count/bytes/age, queue overflow, duplicate terminal, write/censor failure.

### 10.3 Android и реальные device случаи

- **Android adapters:** настоящий `noBackupFilesDir` writer через fault-interposition seam, реальные `Os.rename/fsync` success path, legacy migration, corrupt/oversize file; fresh native process reset; занятый `1081`; second MSG_RUN rejected; local wrong-SAN/untrusted-CA/truncated/chunked/conflicting-length и expected/unexpected redirect fixtures; raw composer A/B/outside/same-IP/`-R`; binder death обе стороны; shade/Activity stale vote.
- **LAB-D01/D02:** Wi-Fi/LTE VPN on, полный run и test-only 15-min bound-idle soak screen off: `1080`, engine runId/planHash и TG download не меняются; `hasAboveClient=false`, main/worker не cached/frozen; actual native source match.
- **LAB-D03/D04:** Wi-Fi↔LTE в quick/confirm/staged; captive/unvalidated/blocked connectivity-check, сторонний VPN, занятый порт; нет candidate 👎 или скрытого fallback.
- **LAB-D07 storage/Apply:** реальные Android adapters + injected faults для canary/rename/dir-sync/read-back/UNKNOWN/rollback; authoritative memory, highest-valid scan, receipt/argv/UI согласованы, gap не мигает. Физический ENOSPC помечается отдельно: если безопасно не воспроизведён, это injected proof + `DEVICE_ENOSPC NOT RUN`, а не выдуманный PASS.
- **LAB-D08 death/reboot:** убить `:lab` до/после result; `:engine` target во время canary; main в Lab, CANARY и после COMMIT; clean `adb reboot` в CANARY/после COMMIT. Проверяется truthful recovery; после main-PID kill не утверждается непрерывность сервисов этого же PID. Clean reboot не доказывает sudden power-cut между rename и directory sync — последний либо проверяется специальным power-cut rig, либо явно остаётся residual risk.
- **LAB-D09 Telegram:** реальные message + upload + download на Wi-Fi/LTE во время Search, Apply и rollback; crash `:lab`/`:engine` не роняет TG.
- **LAB-D10 official:** YouTube VOD 60–120 s + seek; Instagram feed и Reels отдельно; included browser exact catalog check для triage. QUIC/WhatsApp/calls — `NOT RUN / NOT CLAIMED` без отдельного теста.
- **LAB-D11 FGS/budget:** shortened dataSync timeout + `finally` reset; timeout-heavy fixture доходит до 300-s first-hit без partial winner; Cancel остаётся responsive.
- **TEL-D01…03:** реальные HEV counters под parallel traffic и repeated engine-only switch без TUN restart не переносят old bytes/votes; screen-off/idle не создаёт ложный strategy stall; Wi-Fi/LTE E2E-13/14/15 + clipboard/file planted-secret export.

Каждая device запись содержит APK SHA-256, source commit, policy/catalog/plan schema, device build, network scenario, commands/actions, PASS/FAIL/NOT RUN, limitations и reviewer. Локальный read-only `dumpsys` — supporting evidence, не замена behavioral assertion.

---

## 11. Эксплуатация и сопровождение

### 11.1 Health screen и алармы без backend

Локальный Diagnostics screen показывает только агрегаты последних ≤30 дней: доступность features/kill-switch, last run/Apply outcome, incomplete/evicted history, storage degraded, route/catalog inconclusive rates, p50/p95 duration, LTE attempts/bytes, rollback/interrupted count, rx-zero по классам и agreement counts. Он не показывает «здоровье сети» по одному молчаливому TUN.

Так как upload отсутствует, команда не утверждает fleet-wide crash/success rate. Rollout опирается на named dogfood cohort и добровольно переданные censored reports; отсутствие жалоб не считается измеренной метрикой.

### 11.2 Stop-rollout триггеры и действия

| Триггер | Немедленное действие | Что остаётся включено |
|---|---|---|
| Route proof ambiguity / unexpected native VPN source / worker leak | Search+Apply OFF; при затронутом S1 также Diagnose OFF; STOP/REPLAN | Manual production ladder/TG |
| OEM main/worker cached freeze, repeated `WORKER_DIED`, FGS timeout crash | Diagnose+Search+Apply OFF на канале, hotfix | Manual production/TG |
| Массовый `SYSTEM_VALIDATION_UNAVAILABLE` | Не ослаблять gate; открыть Q/controls-policy experiment | S1 только для явного diagnosis либо OFF по UX решению |
| `CATALOG_MISMATCH`/provider instability | Отключить конкретный `probeId` в новом catalog revision; не понижать все стратегии | Остальные calibrated groups |
| `FULL_PATH_CONTRACT_FAILURE`, collateral regression, silent wrong attribution | Search+Apply OFF (R3 stop), сохранить/запросить censored report | Diagnose при доказанной независимости, manual ladder |
| Повторный `CONFIG_CORRUPT`/rollback-storage failure | Apply OFF, config recovery runbook; не удалять generations автоматически | Engine down/explicit safe recovery по Q3, TG |
| `EXPECTED_CAPABILITY_GAP` доминирует, utility < gate | Search остаётся preview; скорректировать product message/backlog | Diagnose и opt-in Search без обещания playback |
| Secret в export | Немедленный export/Lab feature OFF + hotfix; не запрашивать у пользователя публикацию секрета | Production manual mode |

### 11.3 Runbook изменений

- **Probe catalog PR:** pin catalogRevision, calibration Wi-Fi/LTE, exact final/redirect/body profiles, control overlap check, budget golden, device smoke. Runtime никогда не обучает allowlist по первому полученному redirect.
- **Engine upgrade:** отдельный increment и новый `engineRevision`; plan/evidence identity меняется, LAB-S0 native/process/composer spikes повторяются; старый verdict не переносится.
- **Policy change:** новый `LabPolicyVn`, отдельные golden/budget tests; пользовательские editable knobs не могут превысить compile-time safety envelope.
- **Config corruption:** сохранить локальные generation filenames/checksums без публикации custom payload, не запускать repeated Apply; checked scan определяет valid state. Пользовательский explicit recovery не молча выбирает старый plan поверх более нового corrupt generation.
- **Отчёт пользователя:** сначала schema/policy/catalog/revisions и completeness, затем typed route/probe/Apply/telemetry timeline. Не запрашивать raw logcat/hostlists как обычный первый шаг.

---

## 12. Альтернативы и последствия

### 12.1 Отклонённые/отложенные альтернативы

| Альтернатива | Почему не выбрана сейчас |
|---|---|
| Reusable in-process JNI context / singleton reset | Pinned ByeDPI имеет process-global state и неполный reset; риск cross-trial contamination и native crash main |
| `isolatedProcess=true` для Lab | Другой UID не наследует own-package VPN exclusion и может попасть в собственный TUN |
| Standalone `ciadpi` + `ProcessBuilder` как DPIMech | Меняет native packaging/лицензионную и IPC поверхность без необходимости; Android bound one-shot service решает ту же задачу |
| Scan через production `1080` или параллельные engines | Останавливает/искажает production либо создаёт LTE/DNS/rate-limit contention; нарушает INV5 |
| `shortService` / polling PID / `BIND_ABOVE_CLIENT` | Короче 300-s cap / слабый death oracle / понижает main client вплоть до cached freezer |
| Naive `SharedPreferences.commit()` или просто `AtomicFile` | Memory меняется до disk; `false` не откатывает память; `AtomicFile.finishWrite()` логирует sync failure и продолжает rename |
| Автоматический Apply, scalar success ratio, latency optimizer, ML/genetic MVP | Ложная точность, небезопасный blast radius, смешение capabilities; сначала нужен satisficing evidence и dogfood correlation |
| Четырёхполевой «точный» HEV snapshot, per-flow inference из aggregate | Не нужен для per-field deltas и добавил бы синхронизацию; aggregate всё равно не даёт app/domain causality |
| Единый журнал для plan/run/telemetry/Lab | Смешал бы lifecycle truth, cursor, diagnostics и retention; eviction/st corruption стал бы production риском |
| Remote analytics и remote kill-switch | Противоречит INV2/privacy-by-default и создаёт control-plane, которого у OSS APK нет |
| WorkManager/hourly Lab в MVP | Не доказана потребность/energy-data budget; user-started FGS честнее и проще |

### 12.2 Принятые издержки и риски

- До 30 process starts делают поиск заметно дороже desktop in-process sweep; пользователь ждёт до 300 s и может получить честный `NO_WINNER_WITHIN_BUDGET`.
- HTTPS-only MVP может не улучшать throttled VOD/QUIC. Это ограничение продукта видно в UI и измеряется S5, а не компенсируется слабым proxy-метрикой.
- Own-UID exclusion делает synthetic full-path automation неполным; остаётся ручной official-app oracle и стоимость device cohort.
- `dataSync` зависит от Android 15 budget и будущих store policies; OSS APK — текущий канал, Play distribution потребует отдельного policy review.
- TUN-wide telemetry страдает фоновым трафиком и idle silence; её можно использовать для гипотез/корреляции, не для causal auto-switch.
- Локальные журналы ограничивают видимость fleet; нет мгновенного remote incident kill-switch.
- Plan v2 требует полного перевода consumers и v2-aware hotfix/downgrade policy; попытка частичного rollout S3 отдельно от S2/S4 создаст dual SSOT.
- Checked fsync снижает окно потери, но без power-cut rig не является математическим доказательством стойкости к внезапному отключению питания на любой flash/F2FS конфигурации.

---

## 13. Gate P0 — исполнимые admission gates без циклической зависимости

**F1 resolution.** I05 уже закрыт решением владельца продукта и заморожен. Поэтому P0 больше не требует одновременно «внести правку в I05 до RED» и «дождаться закрытия I05». Весь незакрытый telemetry объём принадлежит I06. Gates ниже упорядочены по реальным зависимостям и не приравнивают planning/static PASS к Android/device PASS.

### P0-A — единый docs/planning baseline commit (до любого I06 production RED)

Один атомарный docs/meta commit с ledger entry и named reviewer содержит:

1. ADR v1.2 + подчинённый appendix v1.3; активный `increment-06-telemetry-lab-and-staged-apply.md` со ссылками на оба документа, официальными CT/TEST без коллизий, одним primary INV на CT, Allowed Files, exact selectors и producer/caller mutation targets.
2. Roadmap: I05 = **CLOSED baseline с явно перенесённым Slice 4**, новый I06 = **ACTIVE**, бывший UX/release I06 механически переименован в I07 с синхронизацией `I06 → I07`, ссылок и `test_plan_consistency.py`. I07 зависит от I06; final OSS/stable release и per-app routing принадлежат I07. Дублирующийся outline-текст I07 не активируется поверх контрактов I06.
3. Research/SSOT hygiene: `fini()` reset и engine-switch non-reset исправлены в `research-nonroot-android-vpn-telemetry.md`; новая ledger запись supersede-ит E392, не переписывая его. `ssot-strategy-2026-12-14.md` помечен как historical contract там, где он говорит «implementation not started / Q63 OPEN»; активные increment + ledger имеют приоритет. API-35 baseline синхронизирован в invariants без изменения API-29 floor.
4. Хост planning/consistency checks зелёные, `git diff --check` чист, production diff = `0`. Это **P0-A static PASS only**; JVM Android unit tests, instrumentation и device gates остаются NOT RUN до своих реальных команд.

До P0-A разрешены только чтение и неинтегрированные host fixtures, явно перечисленные активным планом.

### P0-TEL — admission SLICE-I06-1 (сразу после P0-A)

5. Named reviewer подтверждает mapping §8.9 и присутствие RED/mutation/device спецификаций для `EngineRunContext` + `selectedConfig`/`stableAttribution`, `DispatchTicket` + `:engine` receipt echo и fail-closed cold-start adoption, shared gap owner + `TunnelEpoch` (включая переоткрытие gap при F-01 post-READY rollback), shared pure vote guard с typed результатом toggle, BASIC_V1 telemetry-only `NetworkSessionTracker` (own-UID callback — физический default по AOSP; не production admission gate), реального owner-hop producer `TgRelayService` и FileProvider-backed Share. **До зависимого кода**; см. также §2.1 pass #3.
6. Первый implementation commit Slice 1 добавляет новые CT-owned JVM tests как **RED** и их exact CI wiring в том же TDD изменении по skill; перенесённый `TEST-I05-4.1` не помечается выполненным задним числом. Shadow-only boundary сохраняется: telemetry не вызывает restart/Search/Apply и не пишет автоматический 👎.

P0-TEL **не ждёт** R2/R3 product decisions ниже, потому что локальная telemetry/Diagnose-подготовка не выполняет production switch и не запускает фоновый контур.

### P0-LAB / P0-R2 / P0-R3 — нормативные и продуктовые gates

7. **До LAB-S0/G0 и SLICE-I06-2 — синхронизировать Q3/Q50/INV5 явной product записью:**
   - Q3 сохраняет last-good → neutral/no-desync + «bypass unconfirmed» для автономного поиска без winner и запрет автоматического live rotation;
   - `Q50-M` (manual isolated Lab + explicit user-confirmed single staged Apply/canary) отделяется от `Q50-B`; разрешённый объём и restart disclosure подтверждает владелец продукта;
   - `Q50-B` (automatic admission, production monitor/probes, degradation-triggered switch, periodic refresh) остаётся OPEN/неавторизованным;
   - INV5 различает `USER_CONFIRMED_LAB_APPLY` и `MONITOR_TRIGGERED_RECOVERY` (только после Q50-B), не утверждая, что automatic recovery уже разрешён. Route proof, bounded canary/rollback, capability scoping и Q50-B boundary сохраняются.
8. **До LAB-S1:** LAB-S0 воспроизводит blocked system connectivity-check на целевых Wi-Fi/LTE; PolicyV1 `VALIDATED` либо подтверждается, либо открывается отдельный Q с безопасной альтернативой. Скрытого fallback нет. Владелец продукта подтверждает HTTPS-only Diagnose, callback-owner без coroutines и назначает built-in catalog/redirect calibration owner.
9. **До R2 (SLICE-I06-3 + SLICE-I06-4):** владелец продукта явно подтверждает `Q50-M` explicit Apply/canary + manual official-app oracle и local-only incident response/отсутствие remote kill-switch. Plan v2 migration, checked generation writer и все consumers имеют RED/mutation/Android mapping до зависимого кода; S2+S3+S4 выпускаются только вместе.
10. **До старта S5/R3 cohort:** владелец продукта подтверждает или заранее версионирует R3 utility threshold §9.3 и operational gate. Изменение порога после просмотра итоговой cohort запрещено без новой независимой cohort.

**Явно оставлено открытым в ADR v1.2:** пункты 7–10 не подменяются молчаливым решением архитектора. До их закрытия соответствующий slice/cohort имеет статус **BLOCKED BY PRODUCT GATE**, а не условный PASS.

---

## 14. Порядок реализации и выходные критерии

```text
I05 CLOSED baseline (файл заморожен; STEP-4.2/4.3 + TEST-I05-4.1 = TRANSFERRED / NOT RUN)
  ↓
I06 P0-A docs/planning gate → P0-TEL admission
  ↓
SLICE-I06-1: вся production telemetry + diagnostics/export UI
  RED → GREEN → producer/caller mutations → hosted CI → Wi-Fi/LTE E2E-13/14/15
  ↓
P0-LAB → SLICE-I06-2 entry STEP-I06-2.0 / LAB-S0
  (route/process/non-freeze + composer/raw-HTTP one-time RED→GREEN feasibility; STOP/REPLAN on unproven route)
  ↓
SLICE-I06-2 / LAB-S1 Diagnose vertical (G0 selectors preserved GREEN) → R1 signed release + local kill-switch
  ↓ P0-R2
SLICE-I06-3 / LAB-S2 evaluator + LAB-S3 Plan v2 ─┐
                                               ├─→ только вместе: R2 opt-in preview
SLICE-I06-4 / LAB-S4 Apply + full-path UI ───────┘
  ↓ P0-R3 + LAB-S5 Wi-Fi/LTE safety + staged→official agreement/utility
R3 Search UI default-on (каждый run/Apply всё равно ручной)
  ↓ (только новый Q50-B/ADR)
Post-MVP generator / opt-in refresh / automatic recovery research
```

**DoD архитектуры считается реализованным только когда:**

- все официальные CT имеют executable exact selectors, producer/caller mutations убиты и исходники восстановлены;
- Diagnose не вызывает ни одного production plan/last-good writer — это доказано behaviorally и mechanical gate;
- физический native underlay доказан на Nothing Phone (3a) Wi-Fi/LTE при VPN off/on;
- worker/FGS/Binder/screen-off/death/reboot/Apply/UNKNOWN/Stop/TG матрица имеет раздельные результаты по слоям;
- HEV telemetry не смешивает engine runs, не выдаёт silence за stall, не влияет на runtime и ограничена по JNI/disk/memory;
- planted-secret export, ring/bundle eviction и downgrade/kill-switch drills пройдены;
- official-app evidence и synthetic evidence записаны раздельно; любое незапущенное остаётся `NOT RUN`;
- R3 включён только после подписанного S5, а не потому, что JVM CI и assembleDebug зелёные.

---

## 15. Основные источники и приложения

### Репозиторий (HEAD `5eae740f986f102c7a622b8d1561d7cfbc7236ec`)

- [Design appendix v1.3](lab-architecture-walking-skeleton-mvp.md) — подробные §§5–18, AST/SessionPlan examples, расписание rounds, расчёт 109/112 и PowerShell workflow; §6.1/§6.2 — own-UID BASIC_V1 vs LAB_STRICT_V2, §12 — FileProvider Share.
- [I06 plan (closed)](../increments/increment-06-telemetry-lab-and-staged-apply.md), [former I06 → I08 outline](../increments/increment-08-ux-automation-and-release.md), [active I07 plan](../increments/increment-07-relay-journal-and-strategy-check.md), [I05 frozen baseline](../increments/increment-05-auto-pick-and-autoswitch.md), [roadmap](../roadmap.md), [invariants](invariants-and-contracts.md), [Q3/Q50/Q54/Q55/Q63–Q66](open-questions.md), [ledger](../ledger.md).
- [Telemetry research](research-nonroot-android-vpn-telemetry.md), [strategy adaptation](strategy-adaptation-telemetry-and-candidates.md), [SSOT contract](ssot-strategy-2026-12-14.md), [testing methodology](testing-methodology.md).
- Source anchors: `VpnModeService.kt:292,600–632,642–656,897`; `EngineOrchestrator.kt:51,227–235,249–275,309–328,345–358,396–490,614,635–644,693–714,716–745,755–785`; `ByedpiEngineClient.kt:1–70`; `ByedpiEngineService.kt:139–160,346–361`; `MainActivity.kt:40,538–545,611–629,885–965,976–1030,1137`; `ShadeActionRouter.kt:28–48`; `DpiFeedbackStore.kt`; `StrategySnapshot.kt`; `LatestOnly.kt`; `LifecycleOutcomeStore.kt`; `TgRelayService.kt:214–246,271–280`; `TgAttemptTelemetry.kt`; `HevNativeBridge.kt`; `hev_jni.c:28–37,139–147` (наш JNI; `hev-jni.c` — имя upstream-файла); `hev-socks5-tunnel.c:67–70,106–107,440–441,850–870,925–940`; `byedpi/proxy.c:498` (`create_conn`, вызовы `extend.c:639,647`); `app/build.gradle.kts`; `AndroidManifest.xml`.

### Платформенные первоисточники

- AOSP Android 15 [`SharedPreferencesImpl.commit()`](https://android.googlesource.com/platform/frameworks/base/+/android-15.0.0_r1/core/java/android/app/SharedPreferencesImpl.java#L602-L627), [`AtomicFile.finishWrite()`](https://android.googlesource.com/platform/frameworks/base/+/android-15.0.0_r1/core/java/android/util/AtomicFile.java#L172-L187), [`FileUtils.sync()`](https://android.googlesource.com/platform/frameworks/base/+/android-15.0.0_r1/core/java/android/os/FileUtils.java#L275-L284).
- AOSP [`ProcessServiceRecord.modifyRawOomAdj()`](https://android.googlesource.com/platform/frameworks/base/+/android-15.0.0_r1/services/core/java/com/android/server/am/ProcessServiceRecord.java#L375-L396), [`ProcessList` cached/freezer threshold](https://android.googlesource.com/platform/frameworks/base/+/master/services/core/java/com/android/server/am/ProcessList.java), Android [service binding guidance](https://developer.android.com/topic/performance/memory/guide/service-bindings).
- Android [FGS types](https://developer.android.com/develop/background-work/services/fgs/service-types), [Android 15 `dataSync` timeout/budget](https://developer.android.com/about/versions/15/behavior-changes-15#data-sync-timeout), [network state](https://developer.android.com/develop/connectivity/network-ops/reading-network-state) и [`NetworkCallback`](https://developer.android.com/reference/android/net/ConnectivityManager.NetworkCallback).

---

## 16. Disposition внешнего ревью ADR v1.0 (F1–F5)

| ID | Вердикт v1.1 | Проверка и изменение |
|---|---|---|
| **F1 — P0 sequencing / executability** | **CONFIRMED / FIXED** | v1.0 требовал правки I05 до RED 4.2, другого действия после закрытия I05 и одного P0 после I05. §8.9, §13 и §14 теперь закрепляют закрытый замороженный I05, перенос `4.2/4.3` в SLICE-I06-1 как NOT RUN и линейные P0-A → P0-TEL → P0-LAB/R2/R3 gates. Цикла нет. |
| **F2 — инверсия дат** | **CONFIRMED / FIXED** | `git show` подтверждает HEAD `2026-12-16T08:30:06Z`; appendix v1.2 датирован `2026-12-15`. Header v1.1 использует repository-effective `2026-12-16` и сохраняет исходный draft `2026-12-14` как историю. |
| **F3 — `tunnelEpoch` naming** | **CONFIRMED / FIXED** | D-16 и §8.3 вводят typed `TunnelEpoch(serviceInstanceId, tunnelGeneration)`, явный `networkEpoch` и таблицу соответствия. `VpnUpstreamHealthTracker.gapEpoch` остаётся только in-memory guard гонок; `EnginePlanEnvelope.generation` и TG generation не смешиваются с tunnel identity. |
| **F4 — неопределённый `GroupActionRef`** | **CONFIRMED / FIXED** | §7.2 определяет closed union `Passthrough` / `UseAuditedPreset`, уникальный built-in `groupId` и точную materialization в appendix `GroupOverride` + `GroupAction`. Preset line берётся только из audited `StrategyPool`; raw CLI/scopes и неизвестные IDs отклоняются. |
| **F5 — HEV reset в `fini()`** | **REJECTED AS ADR DEFECT / VERDICT UPHELD** | Source подтверждает reset именно в `hev_socks5_tunnel_fini()` (`hev-socks5-tunnel.c:867–870`), не в `init()`. Архитектура не меняется; P0-A сохраняет обязательную errata-правку research note и superseding ledger entry к E392. |

Никакой из пунктов F1–F5 не является доказательством JVM/Android/device PASS. Продуктовые подтверждения §13, пункты 7–10, остаются отдельными явными решениями владельца продукта.

**v1.2 addendum:** pass #3 findings P3-01…P3-10 (§2.1) — code/AOSP-verified поправки к §6.3, §8.2–§8.7, §9.1 и §13; они также не являются JVM/Android/device evidence. All v1.2 selectors were **NOT RUN** at that historical edit.

**v1.3 decision addendum (2026-12-17):** Q64 selects an owner-held post-READY rollback watch with typed Busy/no queue or timeout, Q65 selects a ≤1000-event/2-MiB/30-day journal and full report `<256 KiB` with a separate 64-KiB clipboard, and Q66 approves only the paired `NEXT_REQUESTED`/`NEXT_ADMISSION` event kinds under a versioned, privacy-allowlisted schema. These are product decisions and normative contracts; this amendment does **not** claim source implementation, passing selectors, Android instrumentation, device acceptance or hosted CI. Source-review observations remain separate from incident diagnosis; I05 remains frozen.

---

## 17. Поправка v1.5: релей, журнал, проверка стратегий

**Дата:** 2026-12-23. **Решения:** владелец продукта. **Основание:** [исследование](research-dpi-bypass-architecture-2026-12-23.md) и стенд [`tools/dpi-bench`](../../../tools/dpi-bench/README.md). Правила, которые нельзя нарушать, — `INV9–INV13` в [реестре](invariants-and-contracts.md). Здесь — как их выполнить.

При расхождении с §§1–16 действует §17. На телефоне проверены релей, журнал и `TCP_INFO`: 20 минут, только Wi-Fi, 2026-12-23 ([разбор](phone-log-2026-12-23.md)). Копии движка, закрытый QUIC, LTE и лаборатория — NOT RUN. Числа с пометкой «старт» — первые значения, их уточняем по журналу.

**Правка 2026-12-23 (E494):** §§17.3–17.6 изменены после проверки плана по коду, стенду и журналу с телефона.

### 17.1 Что меняется в решениях §1

| ID | Было | Стало |
|---|---|---|
| D-01 | Проверку запускает только пользователь, одна группа | Повод — живой трафик к выбранному сервису (INV11), кнопка остаётся. Все выбранные сервисы с трафиком, по очереди |
| D-02, D-19 | Отдельные релизы Diagnose и Search/Apply | Заменено срезами SLICE-I07-1…3. Diagnose стал контрольной частью проверки |
| D-03, D-04 | `:lab` проверяет одну стратегию за запуск на `1081` | Процесс `:lab` остаётся отдельным. Внутри — копии ByeDPI, у каждой свой порт. Боевые порты лаборатория не трогает |
| D-08 | Проверку держит отдельный foreground service | Не нужен, пока проверка идёт только при включённом VPN |
| D-09 | Отдельный HTTPS-клиент прямо в `:lab` | Проверка идёт через код релея |
| D-12 | `PlanV2`: одна строка на все группы | Снято: группы разделяет релей |
| D-13 | Apply с остановкой движка, canary и откатом | Снято: новые соединения идут в другой порт, старая копия дорабатывает на своём. Откат нужен, только если процесс упал или 3 с не отвечает на переключение |
| D-14 | Телеметрия ни на что не влияет | Журнал релея предлагает стратегии. Сам не переключает |
| D-16 | Привязка байтов к запуску, туннелю и сегменту | Не нужна: стратегия записана в самом соединении |
| D-05, D-07, D-10, D-11, D-15, D-18 | — | Остаются. Исключение для D-18: журнал хранит хосты выбранных сервисов (INV3) |

### 17.2 Где снимать данные

| Точка | Что она даёт | Решение |
|---|---|---|
| **Релей**, между HEV и движком | Имя сайта, сервис, попытки, время до ответа, байты, паузы | Основа журнала |
| **Сокет движка в сеть** (`TCP_INFO`) | Дошёл ли ClientHello до сервера | **Добавляем.** Без root и без патча: сокеты принадлежат нашему процессу |
| Граница HEV и VPN | Четыре счётчика на весь туннель | Не нужны: HEV знает только адрес релея, мимо него трафик не пройдёт |
| Ответ сервера | Тип первой записи: TLS, TLS alert, не TLS | Уже видно в релее |
| HTTP-код и содержимое | Зашифрованы, видны только в собственных запросах | Даёт лаборатория |
| Захват пакетов на TUN | Пакеты между приложением и HEV, а не то, что видит DPI | Не нужен. Исходящие пакеты движка без root не снять |
| Плеер YouTube | Недоступен без root | Голос пользователя |

Стенд показал, зачем нужен `TCP_INFO`. Релей в обоих случаях видит одно и то же «нет ответа»:

| Что сделал DPI | `acked` | `received` | `unacked` | Вывод |
|---|---|---|---|---|
| Вырезал ClientHello | 1 | 0 | 1 | Запрос не дошёл: нужна другая стратегия |
| Вырезал ответы сервера | 524 | 0 | 0 | Запрос дошёл: другая разбивка ClientHello вряд ли поможет |

### 17.3 Журнал соединений

**Запись** — одна строка JSON на соединение с выбранным сервисом:

| Поле | Смысл |
|---|---|
| `time`, `net` | Время с часовым поясом; `wifi`, `cellular` или `other` |
| `service`, `host` | Группа доменов, имя сайта |
| `origin` | `live` или `lab`. Появится вместе с лабораторией (I07, срез 3) |
| `proto`, `hello` | `tcp` или `udp`; размер ClientHello в байтах |
| `attempts` | Список попыток: id стратегии, адрес сервера `ip`, исход, миллисекунды, данные `TCP_INFO` для неудачных |
| `first_byte_ms` | Время до первого байта ответа |
| `up`, `down` | Байты в обе стороны |
| `pause_ms`, `stall` | Самая долгая пауза; `record`, `answer`, `idle` или пусто |
| `end` | Кто закрыл: приложение, сервер, сбой, наш таймаут |

Раз в минуту — строка со счётчиками остального трафика. Со среза 2 в ней есть `quic_closed`: сколько адресов UDP/443 релей закрыл. Отдельной записи закрытый QUIC не получает.

**Исходы попытки:**

| Исход | Когда ставим | Минус стратегии |
|---|---|---|
| `ok` | Пришёл ответ TLS-сервера | — |
| `dns` | Имя не нашлось | нет |
| `no-tcp` | TCP не установился, это видно по ответу движка или по `TCP_INFO` | нет |
| `hello-lost` | Нет ответа, ClientHello не подтверждён сервером | да |
| `silent` | Нет ответа, ClientHello подтверждён | да |
| `no-reply` | Нет ответа, `TCP_INFO` прочитать не удалось | да |
| `reset` | TCP установился, но соединение закрыто до первого байта | да |
| `alert` | Сервер ответил TLS alert: возможно, стратегия испортила ClientHello | да |
| `not-tls` | Пришёл не TLS, похоже на заглушку | да |
| `cancelled` | Приложение ушло само или соединение закрыли мы, и ждали меньше 2 с. Дольше — `hello-lost`, `silent` или `no-reply` (со среза 2; сейчас наша остановка всегда даёт `cancelled`) | нет |
| `unknown` | Всё остальное: UDP, HTTP без шифрования, закрытие без данных о TCP | нет |

**Обрыв посреди потока.** Релей читает открытые 5-байтные заголовки TLS-записей и знает, сколько байт записи ещё не пришло. Пауза от 5 с (старт):

- запись не дочитана → `stall=record`, это обрыв;
- приложение отправило запрос и не получило ответа → `stall=answer`, это обрыв. Запрос — запись TLS от 100 байт: служебные кадры HTTP/2 короче, ответа на них не бывает;
- ни того ни другого → `stall=idle`, соединение просто молчит.

На стенде это сработало: замирание после 25 пакетов дало `record`, исправное соединение с паузой 6 с — `idle`. Обрыв ровно на границе записи релей не отличит от тишины.

**`TCP_INFO`.** Релей живёт в процессе `:engine` и читает сокеты движка напрямую.

- *Когда.* Пока соединение ждёт ответа: через 10, 20, 40 … 5120 мс. После обрыва движок закрывает сокет, и спрашивать уже некого. Удвоение выбрано не случайно: обрыв приходит через два пути туда-обратно, TCP устанавливается за один, поэтому между ними всегда попадает одна проверка.
- *Чьи сокеты.* Все сокеты к этому адресу, которые ещё ничего не получили. Говорят разное — вывода нет.
- *Зачем ещё.* Пока в строке есть список доменов `-H`, движок отвечает «соединено» до настоящего соединения. Поэтому сбой TCP отличаем от сброса только по `TCP_INFO`; не успели прочитать — исход `unknown`, стратегии не засчитываем. Со среза 2 списка в строке нет, и движок отвечает после настоящего соединения.
- *Предел точности.* Сокеты различаем только по адресу и порту сервера. Параллельные соединения к одному адресу, в том числе через разные копии, могут говорить разное; тогда вывода нет.

**«Сервис работает плохо» (старт):** за 10 минут не меньше 5 решённых попыток, от 60 % из них с минусом или обрывом, и при этом не меньше 3 успехов у других сайтов.

- Считаем только текущую стратегию и текущую сеть. Переключение начинает счёт заново, иначе новая стратегия получит минусы старой.
- Успех засчитываем с первым байтом. Запись в журнале появляется при закрытии, и видео, которое играет две минуты, всё это время было бы невидимо, а сбои видны сразу.
- На журнале с телефона правило сработало для всех трёх плохих стратегий YouTube через 12–40 с после переключения и ни разу — для хороших. У Instagram с тремя соединениями данных мало, вывода нет.

**Хранение (старт):** два файла по 5 МБ, не дольше 7 дней. Час просмотра даёт около 550 КБ, поэтому прежних 2 МБ хватало на 3,7 часа. Файл живёт в `noBackupFilesDir`, его пишет только `:engine`. Запись идёт из очереди на 256 строк. Очередь полна — строку теряем, счётчик потерь показываем в «Диагностике».

**Удалено вместе с появлением журнала (STEP-I07-1.4):** `DpiTelemetry`, `DpiTelemetryJournal`, `TelemetrySegmentCoordinator`, `HevTelemetrySampler`, `RxZeroWindowDetector`, `NetworkSessionTracker`, их экран и экспорт. `RunJournal` остаётся. `EngineAttribution` тоже остаётся: на нём держатся голоса и смена стратегии. Голоса уходят в отдельную историю (INV13).

### 17.4 Проверка стратегий

**Когда.** Прошло 60 с после первого соединения с выбранным сервисом (старт): к этому времени стихает залп запросов при открытии приложения и известны настоящие адреса. Экран включён, активная сеть нашего процесса — не чужой VPN. Режим «только прокси» подходит так же, как VPN: повод даёт релей. Пауза 3 часа считается от начала прогона, отдельно для Wi-Fi и сотовой. Контроль не прошёл сразу — пауза 15 минут. Кнопка в «Диагностике» запускает проверку без паузы, но в тех же лимитах.

**Чем проверяем.** Релей держит в памяти последний ClientHello приложения для каждого имени. Лаборатория отправляет те же байты и ждёт `ServerHello`. DPI различает клиентов, и чужой ClientHello дал бы чужой результат. Соединение дальше не продолжаем. На диск ClientHello не пишем: в нём бывают идентификаторы сессии. Как это выглядит на телефоне, проверяет STEP-I07-3.1 до остального кода.

**Адреса.** Имена из памяти релея группируем по домену из списка сервиса. Берём две группы с наибольшим числом ClientHello: на телефоне у YouTube это `googlevideo.com` (255 из 350), следом `youtubei.googleapis.com` (36) и `youtube.com` (28). Внутри группы — имя, на которое за последнюю минуту ушло меньше всего ClientHello. Встроенных адресов нет: сервис без трафика не проверяем.

**Поправка E497 к адресам.** В группе `googlevideo.com` берём только серверы видео (`---` в имени): `redirector.googlevideo.com` на LTE открывался с 09, 19 и 21, а видео с ними не шло. Хотя бы одно имя отбора — с адресом из самой частой подсети /24 за последние 10 минут [старт]: серверы в сети оператора проверяются строже, чем адреса Google. Данные — [журнал LTE](phone-log-lte-2026-12-23.md).

**Поправка E498 к адресам.** Для YouTube вторая группа — всегда `youtubei.googleapis.com`, сколько бы ClientHello на него ни ушло: без ответа API приложение не показывает видео, даже если серверы видео отвечают (19 из 19 против 0 из 27).

**Прогон, сервисы по очереди, первым — тот, который работает хуже:**

1. **Контроль.** Без обхода открывается `example.com` или `www.gstatic.com/generate_204`: обычный HTTPS с проверкой сертификата. Не открылся ни один — прогон отменяется.
2. **Без обхода — не проверяем** (Q70, владелец 2026-12-24). Лаборатория не отправляет открытый ClientHello с именем выбранного сервиса: он мог бы сам вызвать отказ всех адресов Google.
3. **Отбор.** По одной попытке на стратегию на адресе первой группы, в порядке пятёрки и общего списка. Останавливаемся на пяти прошедших. Порядок пятёрки чередует методы (INV12.6), поэтому и прошедшие будут разными.
4. **Подтверждение.** Эти пять и текущая стратегия, 3 раунда на обоих адресах, порядок каждый раз меняется. Внутри раунда имя одно для всех стратегий, между раундами может меняться.
5. **Контроль ещё раз** после всех сервисов. Не прошёл — весь прогон недействителен.

**Поправка E499: второй контроль.** На LTE бывают минуты, когда к серверам сервиса не проходит ничего: TCP к Google не открывается, ClientHello к Instagram пропадает, а `example.com` при этом может открываться. Поэтому «не работает» ставим, только если в том же прогоне на том же адресе прошла хотя бы одна стратегия. Не прошла ни одна, а в этой сети за 7 дней какая-то работала — весь сервис «неясно», повтор через 15 минут.

**Лимит повторов (Q70, E501).** Десять ClientHello на имя за 60 с вместо трёх: наши журналы наказания за повторы не показывают (86 из 86).

**Итог для пары «стратегия + сервис»:**

| Итог | Условие |
|---|---|
| работает | 2 из 3 раундов на каждом адресе, оба контроля прошли |
| не работает | Не прошла отбор или меньше 2 из 3 на одном из адресов, оба контроля прошли |
| неясно | Нет контроля, сменилась сеть, `dns` или `no-tcp`, `:lab` не ответила, кончился лимит, признак наказания |

**Лимиты (старт):** одна попытка за раз, ответ ждём 5 с, читаем до 16 КБ. Прогон до 20 минут и до 130 попыток. На один SNI — не больше десяти ClientHello за 60 с вместе с живым трафиком: занято — берём другое имя группы или ждём.

- *Сколько длится.* Отбор — до 2 минут, подтверждение — 18 ClientHello на адрес, при десяти в минуту — 2 минуты. Один сервис — примерно 3–5 минут [оценка]. Не уместился второй — следующий прогон начинается с него.

**Когда останавливаемся раньше.** Во всех случаях незавершённое — «неясно»:

- подряд замолчали 3 стратегии, и среди них та, что в этом прогоне уже отвечала: похоже на наказание за частые запросы. Всё после последнего успеха — «неясно»;
- в начале прогона сервис работал хорошо, а теперь работает плохо: лаборатория могла навредить живому трафику;
- до и после попытки разные сети.

### 17.5 Что происходит с результатом

- **Пятёрка «Следующей».** Свежий 👍 → хороший живой трафик (от 5 попыток, 80 % `ok` без обрывов) → «работает» в лаборатории → нет данных → живой трафик плохой или «не работает» → свежий 👎. При равенстве выше стоит стратегия с меньшей медианой времени до первого байта (решение владельца 2026-12-24): берём худший из сервисов и округляем вниз до 100 мс [старт], чтобы случайная разница не меняла порядок. Снова поровну — порядок из INV12.6.
- **Несколько сервисов.** Стратегия пока одна на всех, поэтому живой трафик и лаборатория оценивают её по худшему из выбранных сервисов, по которым есть данные. Для одного сервиса живой трафик важнее лаборатории. Голоса считаем как сейчас, общей суммой: владелец решил не менять это до своей стратегии для каждого сервиса.
- **Предложение.** Сервис работает плохо, и есть стратегия с итогом «работает» для него и без «не работает» для остальных выбранных. В шторке без звука: «YouTube: 6 из 8 соединений без ответа. «Следующая» включит проверенную стратегию».
- **Ничего не помогло.** Все стратегии «не работает», оба контроля прошли: пишем «в этой сети не обходится» и ждём следующего прогона.
- **Автопереключение** в этот план не входит. Для него нужны данные: как часто предложение совпало с голосом 👍. После этого владелец решает отдельно (Q50).

### 17.6 Копии движка

- Копий шесть: «без обхода» и пять слотов для стратегий. Слот занимает та стратегия, которую включили; заранее пятёрку не запускаем. На стенде четыре копии заняли 612 КБ памяти (Pss), запуск вместе с приветствием SOCKS — в среднем до 1 мс, худший случай 34 мс.
- Копии запускаем по очереди и перед каждой сбрасываем `optind`: `getopt` из libc хранит общий счётчик.
- Свободного слота нет — освобождаем тот, которым дольше всех не пользовались. Его оставшиеся соединения закрываются.
- Перед `dlclose` закрываем два дескриптора из `res_fds`: ByeDPI открывает их при каждом запуске и сам не закрывает. На стенде 50 замен оставляли 100 дескрипторов, при своём закрытии 3000 замен — ноль, память не росла.
- `setrlimit` в каждой копии безвреден: он только поднимает предел (`main.c:1389-1390`).
- `dlopen` и `dlclose` копий на Android не проверены, это первый шаг среза 2 (эмулятор и телефон). Не выгружается — по файлу на каждую строку списка, без выгрузки.
- После `dlclose` обработчики SIGTERM и SIGHUP указывают в выгруженную библиотеку, пока не запустится следующая копия. Android завершает процессы через SIGKILL, поэтому принимаем как есть.
- Стартовый TTL фейка 2–6 подобран на стенде с 7 узлами. До кэша видео внутри сети оператора путь бывает короче; тогда фейк дойдёт до сервера. Телефон это, похоже, показал: у pool-15 (`-t6`) 8 ответов TLS alert через 18–63 мс.

### 17.7 Предложение: проверка видеопотока без живого трафика (E502, решает владелец)

**Идея владельца, 2026-12-24:** приложение само пробует открыть видео по ссылке. Первым нужно разблокировать видеопоток, поэтому хватит своего модуля, который проверяет TCP и TLS до сервера видео.

**Рекомендация: свой модуль — да, движок YouTube внутри приложения — нет.** Это тот же срез 3, меняется один пункт: сервис можно проверить и без живого трафика, по кнопке.

| Вариант | Что доказывает | Почему да или нет |
|---|---|---|
| **TCP и TLS до сервера видео** | Обходит ли стратегия блокировку | Основа. Без ответа сервера видео поток не идёт. Одного его мало: приложению нужен ещё ответ `youtubei` (E498), поэтому проверяем оба имени |
| Короткий HTTPS-запрос `/generate_204` туда же | То же и сертификат сервера | Второй шаг для прошедших отбор. Ответ пустой, обрыв посреди видео не покажет |
| NewPipeExtractor и похожие | Настоящий кусок видео | Нет: GPL-3.0; в 2026 году изменения YouTube ломали его не меньше трёх раз ([выпуски NewPipe](https://github.com/TeamNewPipe/NewPipe/releases) 0.28.7, 0.28.8, 0.29.1), часть токенов он берёт через WebView. Сломался — не отличить от блокировки |
| Скрытый WebView с плеером | Видео играет | Возможно позже, как проверка одной победившей стратегии: медленно, у WebView другой ClientHello |

**Где взять адрес сервера видео,** по порядку: журнал этой сети → страница видео по ссылке, в ней есть имена `rrN---sn-….googlevideo.com` → `redirector.googlevideo.com/report_mapping?di=no`. Страница и `redirector` запрашиваются только через стратегию, ни разу — открыто (INV11.4): берём первую, с которой они открылись. Последние два источника на телефоне не проверены.

**ClientHello.** Лучший — от самого приложения YouTube, из памяти релея. Если его ещё нет, берём свой; такой результат помечаем и не считаем равным живому: DPI различает клиентов.

**Что дальше с результатом:** порядок «Следующей» и предложение в шторке (§17.5). Автопереключение — отдельное решение (INV13.1).

