---
Plan-Format: AI-NATIVE-PLAN-V2
Roadmap-ID: RM-android-bypass
document-role: INVARIANT-REGISTRY
status: NORMATIVE
---

# Invariant registry

This file is the single invariant registry. Requirements are horizontal; vertical user/system behavior and contracts live in the corresponding increment. Every increment CT names **exactly one** primary invariant (`INV:`). One invariant may have multiple CTs. Do not create duplicate CT IDs across increments.

## Goals

| ID | Goal |
|---|---|
| G1 | One Android APK combining DPI bypass and Telegram MTProto/WS relay. |
| G2 | Two independently controlled, concurrently usable contours. |
| G3 | Bounded, capability-aware search and recovery; no false success or timer-only rotation. |
| G4 | Domain-list configuration and validated strategy data. |
| G5 | Android-native controls, lifecycle, diagnostics and import/export. |
| G6 | Privacy by default; no app-owned remote data plane. |
| G7 | Versioned operational/config data can be changed in-app without rebuilding APK, within a typed safe schema. |

## Current platform baseline

- Android minimum: API 29 / Android 10+. This supersedes the earlier API 28 choice so the product matches the upstream HEV AAR floor; API 28 devices are not supported. Compile/target SDK is **35 (Android 15)**, superseding the earlier API 37 start choice to match the settled OSS/GitHub-APK and CI emulator baseline; recheck only if store distribution policy later requires it.
- This baseline resolves only the declared minSdk mismatch. HEV is the user-selected adapter, but product acceptance remains blocked until the pinned native build, truthful readiness/lifecycle wrapper and end-to-end TUN-to-SOCKS data path pass.

## Invariants

### INV1 — Explicit independent contours

There is one Android VPN slot, owned by the DPI contour where VPN mode is enabled. HEV sends traffic to the relay and the relay to ByeDPI, all in that same contour (INV9): explicit Stop Proxy shuts down dependent VPN first, waits for its terminal result, then stops the engine; explicit Stop VPN alone leaves Proxy available. Proxy-only mode does not claim a TUN. TG is a separate local MTProto↔WS contour, not a second `VpnService`. The official Telegram package (`org.telegram.messenger`) and the ByeZap app/relay package (`io.github.firstagentdev.byezapret`) remain excluded by default; Telegram uses the local MTProto proxy and its relay upstream egress is direct. I08 adds whole-app routing selection (moved out of I05 with the increment-05 v4 scope, 2026-12-10): the user may configure one Android `VpnService.Builder` include-apps mode or exclude-apps mode, never both lists simultaneously. In include mode, only selected apps use TUN and unlisted apps bypass TUN; in exclude mode, selected apps bypass TUN and the remaining routed apps use TUN. Selecting an app routes the whole package. DomainSets scope only ByeDPI processing and never TUN routes: a browser included in the VPN stays wholly in TUN even for domains ByeDPI does not process. The default routing mode remains open under Q51 (deferred to I08 with the mechanically renumbered former I06/I07 outline); Telegram/ByeZap exclusions are hard safety rules for V1 (Q52 DECIDED 2026-12-10) and may be revisited only after a dedicated no-loop device proof; until then preserve the current full-TUN-with-exclusions behavior. Starting/stopping the DPI contour does not silently start/stop the independent TG contour or replace an existing system VPN. State and route are reported separately.

Catches: competing VPN assumptions, implicit global stop, silent replacement, mixed allow/disallow semantics, accidental browser TUN bypass from DomainSet filtering, or claims that TG necessarily traverses DPI.

### INV2 — No app-owned remote data plane

The app does not provide a remote VPN/proxy service, account backend, analytics service or default crash-upload. Runtime connections are device-to-target/DC/CF/provider endpoints as described by the selected configuration.

Catches: hidden telemetry/data relay or misleading “VPN server” claims.

### INV3 — Sensitive data stays censored

Secrets, complete URLs including query strings, sensitive domain lists and user hostlists do not appear in logs, notifications, diagnostics exports or crash artifacts. No TLS/QUIC payload inspection or decrypted-payload retention.

**Diagnostics report bounds (Q65, 2026-12-17):** full Save/Share JSON contains at most 1000 whole events and is strictly smaller than 256 KiB (262,144 UTF-8 bytes); the compact clipboard is independently capped at 64 KiB. Each variant reports exact included/omitted event counts; byte/count truncation never cuts a row or claims source-history completeness.

**AMENDMENT (product-owner decision, 2026-12-21 — WS-R walking-skeleton stage; СНЯТ 2026-12-24: слой WS-R удалён из приложения по решению владельца, I09-3, поэтому пункт ниже действует только как история и к нынешнему коду не применяется):** на начальном этапе требуются максимально полные логи: в рамках WS-R (ранжирующий скелет, `notes/ws-r-ranking-walking-skeleton.md`) **всё разрешено логировать, записывать и экспортировать** без censoring/redaction/aliasing. Приостановка INV3-цензуры действует только на WS-R-логи (lab-исследовательские журналы и отчёты скелета); для runtime-телеметрии, Diagnostics-экспорта продукта и последующих этапов (Lab UI/Apply, device-кампания, релизные рельсы) INV3 остаётся в полной силе и возвращается к WS-R-наследникам отдельным решением владельца.

**AMENDMENT (product-owner decision, 2026-12-23):** журнал соединений (INV10) хранит имена хостов **только выбранных сервисов**: без них не видно, какой кэш видео не отвечает. История оценок (INV13) хранит id группы, без хостов. Релей читает открытые части TLS: SNI и заголовки записей. Содержимое, URL, имена остальных сайтов и названия приложений по-прежнему запрещены. Файлы уходят с телефона, только когда пользователь сам нажал «Поделиться».

Catches: secret/domain leakage, invasive payload-based video claims, unbounded report export or misleading completeness.

### INV4 — Configuration is validated structured data

Strategies, hostlists, relay settings and supported runtime knobs are typed/versioned/validated data, not shell/native scripts. For Q24, imported ByeDPI CLI lines are tokenized by a deterministic non-executing importer and converted into app-owned typed AST/JSON carrying the pinned engine identity/revision; the source line is inert provenance only and is never runnable configuration. Preserve operation order, repeats and typed ordered `-A` fallback-group boundaries. For fake-SNI, two typed forms are admitted (amended 2026-12-10): the exact `{sni}` placeholder, which must bind to an explicitly validated target hostname at test time, **and** a white-SNI pool of validated literal domains (a single-entry pool is deterministic; the pinned engine picks one entry randomly per fake), rejected when any entry matches the active blocked scope. Unknown placeholders remain rejected. `-j`/CIDR/IPSet and unknown, unsafe or unsupported syntax are rejected visibly and atomically, preserving last-good. The recognized `-S`/MD5SIG option is capability-conditional and must not be silently dropped.

**Numeric cap invariant:** Signed offset is bounded to ±16384; nonnegative step/skip is bounded to 0…16384; repeat count is 1…16. Otherwise well-formed recognized values above an upper cap are clamped to that maximum, stored/validated/run as the effective value, and visibly identified in the UI with the effective cap. Never silently clamp. Malformed values, negative step/repeat, and repeat zero are rejected, not clamped. Validate the effective post-clamp AST with the pinned engine before activation. Every rejection preserves last-good and cannot start with silent empty/default arguments. `_dd` is only an upstream-feed compatibility decoder; canonical in-app domains are plain validated domains. V1 hostlist matching is domain-only.

Catches: command injection, accidental or hidden semantic changes, invalid-data fallback, inconsistent settings and unreviewed executable remote config.

### INV5 — Search/recovery is bounded and evidence-based

Candidate search compares against a current control, classifies outcomes, respects request/byte/provider/time limits and cooldowns, and does not mark generic TLS/site success as YouTube playback. Production ByeDPI and the candidate laboratory are separate processes with distinct loopback listeners; one lifecycle owner supervises both. A laboratory run must not stop/reconfigure production, replace its active strategy, or overwrite its persisted `last-good`. Lab probes must demonstrably use the intended physical underlay rather than loop through the production TUN; if the route cannot be proven, the result is invalid and cannot qualify a candidate. Network-session changes invalidate in-flight/stale lab evidence; an unobservable LTE cell handover must still be caught by bounded health checks rather than being assumed visible from a cell identifier. Any production switch is a separate, monitor-triggered transaction: snapshot `last-good`, apply one bounded canary, and restore the snapshot (or neutral no-desync TUN with “bypass unconfirmed” if none exists) on every failed/cancelled/timed-out path. Do not rotate candidates randomly or label a failed control/network as a bad strategy. Candidate evidence is scoped to tested capabilities, target set, engine/config revision, transport, observed network session and time; it never certifies YouTube playback without the official-app oracle. Checks run under INV11 and proposals under INV13; automatic switching needs a separate owner decision (Q50).

**AMENDMENT (product-owner decision, 2026-12-23):** «Production ByeDPI» is now a set of unpatched copies, one strategy and one port each (INV9). After SLICE-I07-2 switching means sending new connections to another live port, so the snapshot/canary/restore transaction above no longer applies: nothing is stopped, and the previous strategy stays on its port. The lab stays a separate process and still never changes production settings, votes or the selected strategy.

Catches: unbounded outage, retry storm, false `USABLE`, deadlock/loop, lab scan interrupting production, candidate traffic looping through TUN, stale evidence after network change, false DPI attribution, silent restore failure or random rotation.

### INV6 — Telegram is preserved across DPI lifecycle

TG service owner, local listener, WS pool, relay sockets, route and real Telegram message/file transfers survive DPI stop/start/reconfigure, candidate cancellation, crash and rollback. Default relay egress is direct/independent from DPI. Any future DPI routing needs reproduced direct-path failure and separate no-loop/restart-safety device evidence.

Catches: DPI teardown cascading into TG, broken active transfer, hidden route coupling or restart loop. Cleanup of a superseded accept task never touches the current run's flags, listener socket, transport resources or client sockets: a rapid Stop→Start must not leave the port closed after READY was sent (2026-12-26, adversarial CZ-03). A second start on the same port while the first is still starting adopts the new generation instead of vanishing without READY or FAILED (2026-12-26, hardening H-03).

### INV7 — Android lifecycle is honest

VPN start requires Android consent; revoke and process/lifecycle interruptions are handled truthfully; active work has the required foreground notification; boot start is opt-in. The UI cannot report healthy when the service/TUN has stopped or recovery is pending/failed.

Catches: zombie TUN, silent restart, unconsented autostart or stale health display.

**AMENDMENT (product-owner decision, 2026-12-23):** the Q67 switch-owner rules below apply while a switch restarts the engine. After SLICE-I07-2 a switch no longer stops the engine: single-flight admission, promotion by matching READY and rollback stay, the stop/exit-wait phases remain only for Start, Stop and rollback, and the run ID also increases when `:engine` accepts a switch. Q65 and Q66 described the old telemetry journal and expired with it on 2026-12-23 (STEP-I07-1.4); INV10 replaces them.

**Lifecycle retention (normative):** Assign a monotonically increasing run ID when a START is accepted. Persist STARTING before launching native work; persist READY before publishing READY; persist the terminal outcome before sending its terminal callback or retiring the owner process. Retain the latest terminal STOPPED/FAILED outcome per contour until a later START is accepted. A corrupt/unreadable/oversized record or a nonterminal record with no live owner is an explicit FAILED outcome; never infer STOPPED from missing service memory. Bound reads before allocating record-sized buffers. Keep per-contour state isolated and serialize cross-process reads/writes and run-ID allocation.

**Switch owner and rollback handoff (Q67, normative; supersedes Q64/Q64-v2):** every strategy command (shade Next, in-app Next, catalog-row selection) is admitted by the same single-flight owner. While validation, stop/exit wait, persist, dispatch, promotion, or cleanup is active, competing commands return typed Busy and have no queued or selection/persistence side effect. A target is promoted only by matching READY plus durable SessionState and dispatch commit; at promotion the health-gap window closes (CT-I05-3.2) and reopens on rollback. The promoted run's incumbent rollback context is retained with the owner until a later explicit command: such a command may supersede the post-READY rollback watch **only** by atomically handing ownership to a new transaction whose incumbent/fallback is the currently verified READY run (telemetry `CANCELLED`, reason `EXPLICIT_SUPERSESSION`). A terminal result received before that handoff rolls back the current transaction exactly once. Every callback is fenced by operation/dispatch/run identity, so an old watch cannot mutate a newer transaction. Stop wins and keeps ownership through authoritative cleanup. On failure or process death, no unverified run is treated as READY; require explicit verified recovery. **No timer or implicit supersession** — the bounded guard timer covers only the health-gap window, never the rollback watch.

**Projection SSOT (Q67, normative):** catalog, selected-for-next-start, confirmed running-run, and the pending transition are distinct state entities. `EngineOrchestrator` owns execution/selection transitions and publishes one immutable render projection. MainActivity and the shade are projections of that owner state and forward commands; neither surface may persist a running selection or synthesize a run/strategy pair from independently read values. Catalog and raw edit drafts remain separately owned inputs. A stopped selection is staged in owner state without overwriting the last confirmed `SessionState`; the next explicit Start validates it and only matching READY + checked dispatch commit promotes it to the persisted running/last-good state. It is never represented as a confirmed running strategy before then. Rendered run identity is emitted only when the active run and stable attribution match (`StrategySnapshot.verifiedRunId`).

**Next request telemetry (Q66, normative):** record distinct `NEXT_REQUESTED` (only an action received at app ingress) and `NEXT_ADMISSION` (one owner decision) rows linked by an opaque process-local request ID. Use only closed source/outcome/reason values and a report-local alias; never log raw Intent/extras, target strategy/config, user text or stable cross-process identity. Existing async offer/fence durability applies; Accepted means admission only, not dispatch/durable write. A process death may leave a request unresolved; never fabricate its admission. Version/migrate the schema without discarding prior rows or incomplete health.

**Telemetry resource bounds (Q65, normative):** journal retention is conjunctive: ≤1000 events, ≤2 MiB serialized ring rows and ≤30 days; each event ≤2 KiB; persisted JSON/read cap ≤2 MiB including envelope. Full file export remains strictly <256 KiB and clipboard ≤64 KiB, with exact per-variant counts (INV3). Count/byte limits never block runtime or cut rows.

**Callback lifecycle (normative):** Every asynchronous lifecycle callback must carry the owning run ID or startup generation, plus its request/query ID where applicable. State owners must reject callbacks from an older/invalidated run and must not let same-run READY/STARTING supersede a newer STOPPING/terminal state. Serialize state transitions on the documented owner thread/lock. Propagate each status through the real caller/UI, including process recreation and Stop Proxy's VPN-terminal-before-engine cascade. Every explicit Stop caller receives a fresh acknowledgement; native stop/cleanup itself remains one-shot/idempotent.

**Persistence and error propagation (normative):** Check every persistence, command-dispatch, native-cleanup and callback outcome. Attach a bounded actionable error to the affected run and caller; log it without secrets, but do not treat logging as user-visible handling. If READY cannot be persisted, withhold READY and request cleanup. If terminal persistence fails, do not claim durable STOPPED: report FAILED and attempt to persist that failure. Nonzero native cleanup is FAILED even after Stop was requested. Preserve the previous completed outcome when a START is rejected before a new run is accepted. A timeout is not a terminal outcome until owner cleanup/termination is authoritative.

**Oracle sensitivity (normative):** For every new lifecycle transition and failure branch, assert both the accepted status and the forbidden false status, exact run/query correlation, cleanup/one-shot count, and persisted outcome across owner recreation where applicable. Include negative/mutation witnesses for stale callbacks, ignored persistence errors, false READY/STOPPED, duplicate native cleanup and missing repeated-Stop acknowledgement; kill each at its intended oracle, restore source, then prove the baseline again. Host structural checks do not substitute for injected storage/dispatch/native failures on Android.

### INV8 — CI is deterministic and release is gated

Changes are checked by the approved GitHub-hosted runner with pinned JDK/Gradle/Android SDK inputs; required JVM and emulator acceptance selectors must execute rather than skip or collect zero tests. Release jobs run only through the explicit release trigger, require a configured signing identity, publish only the signed verified artifact, and report checksums/provenance. CI does not claim carrier/device/E2E coverage it did not run. Accepted exception (owner, 2026-12-26, Q1): debug builds may set the TG media host mode from a filesDir file; release builds ignore it (BuildConfig.DEBUG gate), CI installs fresh, and a non-default mode is visible in the shade line.

Catches: green build-only claims, untested release artifacts, missing/skip-only test execution, or a release job silently publishing unsigned APKs.

### Правила обхода, телеметрии и автоматики (INV9–INV13)

Решения владельца от 2026-12-23. Основание: [исследование](research-dpi-bypass-architecture-2026-12-23.md) и стенд [`tools/dpi-bench`](../../../tools/dpi-bench/README.md). Подробности и числа: [ADR-0001 §17](adr-0001-lab-strategy-search-and-telemetry.md#17-поправка-v15-релей-журнал-проверка-стратегий). Новый код обязан соблюдать их сразу. Старый переводят срезы SLICE-I07-1…3. В коде приложения уже есть INV10 и INV9, кроме пароля из пункта 10; INV11 — проверка по кнопке и сама от трафика; INV13 — предложение в шторке. Ни одна из них ещё не сверена с живым трафиком на телефоне (STEP-I07-3.5). Уточнены 2026-12-23 после первого прогона на телефоне (E494): INV9.2–4, INV10.6, INV11.1–2 и 11.4–6.

### INV9 — Трафик идёт через наш релей, каждая стратегия живёт на своём порту

1. Путь один: TUN → HEV → релей → порт ByeDPI → сеть. Режим «только прокси» тоже идёт через релей: порт 1080 занимает он.
2. Логику обхода в ByeDPI не патчим; наши только `request_stop` и `listener_is_bound`, чтобы остановить копию и узнать, что порт открыт. Одна копия библиотеки — одна стратегия — один порт, и в боевом контуре, и в лаборатории.
3. Сменить стратегию — значит направить **новые** соединения в другой порт. Движок и VPN не перезапускаются, соединения, по которым сервер уже отвечал, не рвутся. Соединение через прежнюю стратегию, которое ещё не получило ни байта, закрываем: приложение откроет его заново уже через новую стратегию (решение владельца 2026-12-23). Новая копия не запустилась — остаётся прежняя.
4. Сервис определяет релей: по имени из SOCKS, а если пришёл IP — по SNI. Список доменов один, он приходит с командой запуска. В строке, которую получает движок, доменов нет.
5. Трафик невыбранных сервисов идёт через порт без обхода. Не выбрано ничего — через стратегию идёт всё (решение владельца 2026-12-23).
6. ClientHello уходит в движок целиком, одним куском.
7. Повторить через другую стратегию можно только целый TLS ClientHello и только пока сервер не прислал ни байта. Обычный HTTP не повторяем: сервер мог уже выполнить запрос.
8. UDP/443 выбранного сервиса закрыт, чтобы приложение перешло на TCP: стратегии списка на QUIC не действуют. Остальной UDP проходит. Пришёл IP без имени — QUIC не закрываем.
9. Копия движка не запустилась — недоступна только её стратегия, и это видно в приложении.
10. Порт на `127.0.0.1` доступен любому приложению на телефоне. До появления своего внешнего сервера релей обязан требовать пароль. Пароль — MTProto-секрет: обязателен (32 hex), генерируется при отсутствии, без него соединение отклоняется; отдельный человеческий пароль не требуется (решение владельца, 2026-12-26, Q2). **Жизненный цикл секрета — INV16 (2026-12-27; уточнён в rc15):** «генерируется при отсутствии» означает «когда единственное хранилище пусто», а не «когда байты не прочитались»: байты, которые не декодируются, — это порча, и она даёт `CORRUPT` с ротацией секрета и уводом порта, а не тихое создание нового конфига на 1443.
11. **Смена списка доменов и смена выбранной стратегии применяются к обходу сразу, без перезапуска** (владелец, 2026-12-25). Обе идут через одного и того же владельца переключения: `EngineOrchestrator.selectStrategy(SwitchTarget(arguments, label, SessionState(strategyLine, hostlist.domains)))`. Обход работает — переключение выполняется транзакционно на лету, движок и VPN не перезапускаются, и обход продолжает работать уже с новым списком доменов. Обход остановлен — новый выбор откладывается (`stagedSessionState`) и применяется при следующем старте. Отказ владельца переключения показывается пользователю и не выдаётся за успех. Сохранение списка доменов и это применение — разные вещи: первое обязано работать и без запущенного обхода, второе обязано произойти, когда обход запущен.

12. Число адресов дозвона на соединение — настройка 1–3 (по умолчанию 2, прежний потолок `pickAddresses`): первый адрес, первый адрес другого семейства, дальше в порядке DNS. Настройка живёт в `LabSettings` вместе с лабораторными числами (файл читают `:lab` при старте проверки и `:engine` при старте релея), применяется со следующего запуска (2026-12-25, B14/P9, уровень дозвона; решение владельца `b14_both`).
13. Сохранение списка доменов — только после допуска владельца переключения: отказ владельца (занято) не двигает ни файл списка, ни базу сравнения автосейва. Список доменов компонуется поверх живой строки — отложенной стадии или запущенной, — а не персистентной сессии: иначе правка доменов молча отменяет отложенный выбор стратегии (2026-12-26, adversarial CZ-05/CZ-10).

Ловит: перезапуск VPN ради смены стратегии, перебор на чужом трафике, повтор неидемпотентного запроса, второй путь трафика мимо релея, применение нового списка доменов только после перезапуска обхода, расхождение сохранённого и действующего списка доменов, запись состояния сессии мимо владельца переключения.

### INV10 — Телеметрия показывает путь каждого соединения и не выдаёт догадки за факты

1. Источник — релей. Одна запись на каждое соединение с выбранным сервисом, об остальном трафике — только общие счётчики.
2. Исход берётся из закрытого списка. Не знаем — пишем `unknown`.
3. Долгая пауза — обрыв, только если сервер должен нам данные: запись TLS не дочитана или запрос остался без ответа. Иначе соединение просто молчит.
4. «Нет ответа» уточняем состоянием сокета движка (`TCP_INFO`): ClientHello не дошёл или дошёл, но сервер молчит.
5. Сбой DNS, сбой TCP и пропавшая сеть стратегии не засчитываются.
6. «Сервис работает плохо» говорим, только если другие соединения в это же время работали. Считаем решённые попытки текущей стратегии в текущей сети, по каждому сайту сервиса отдельно: успех — с первым байтом, а не при закрытии соединения.
7. Журнал не утверждает, что видео играет, что блокирует именно ТСПУ и кто прислал RST.
8. Запись журнала не задерживает и не рвёт трафик. Потерянные записи считаем и показываем.
9. Журнал живёт на телефоне, ограничен по сроку и размеру, отправляет его только пользователь (INV3).
10. Маршрут соединения фиксирует снимок неизменяемой таблицы маршрутизации в момент первого routing-решения: выбора порта по имени из SOCKS-запроса или по SNI первого ClientHello, если запрос был по IP. Смена таблицы посреди соединения порт уже идущего соединения не меняет. Приписывание соединения сервису в журнале — по таблице на момент записи. У UDP новый destination решается по текущей таблице, открытый flow свою таблицу не меняет (2026-12-25, walking skeleton B).
11. Отказ движка — ненулевой код ответа SOCKS5 на запрос (`reply code`) — пишется отдельным исходом `engine-refused` с кодом в записи попытки (`engine_code`). Это ответ самого движка, не молчание сети: INV10.4 уточняет «нет ответа» состоянием сокета, а здесь движок ответил сам. Старые записи `no-tcp` читаются как прежде (2026-12-25; B3/P4).

Ловит: ложные «обрывы» на простаивающих соединениях, наказание стратегии за плохую сеть, счётчики на весь туннель вместо пути соединения, смену маршрута под уже идущим соединением.

### INV11 — Проверка стратегий идёт тем же путём, что и живой трафик, и сравнивает с контролем

1. Проверка использует тот же код релея и тот же ByeDPI, но в отдельном процессе `:lab` и на своих портах. Прогон целиком идёт в `:lab`, результаты пишет только он. Падение `:lab` не задевает ни прокси, ни VPN.
2. Повод для фоновой проверки — живой трафик к выбранному сервису. Она идёт один раз после старта, потом пауза 3 часа, отдельно для каждой сети. Нет трафика — нет фоновой проверки. Перезапуск VPN паузу не сбрасывает. Кнопка запускает проверку в любой момент (владелец, Q71).
3. До и после каждого сервиса проверяем контрольный сайт. Не открылся до сервиса — прогон останавливается, и ни одна стратегия не получает минус. Не открылся после сервиса — прогон останавливается, а уже измеренный сервис сохраняется: его ответы пришли, пока контроль до него проходил (2026-12-26, adversarial CZ-15; заголовок итога не объявляет сохранённое недостоверным — INV13.14). Минус возможен, только если после неудачи на том же имени прошла другая стратегия. С 2026-12-26 (A1-1) «контроль не открылся» — это INCONCLUSIVE при нулевом learned/sawAnswer (п. 22): после измеренного сервиса мёртвый контроль прогон не останавливает.
4. Сравниваем строки между собой в одном прогоне. Открытый ClientHello с именем выбранного сервиса лаборатория не отправляет никогда (владелец, Q70).
5. Свои ClientHello лаборатория шлёт ограниченно и настраиваемо (владелец, 2026-12-25): по умолчанию не больше десяти попыток на одно имя за окно 5 секунд, окно — общее для всех параллельных веток лаборатории; после серии быстрых ответов подряд (по умолчанию 5 ответов быстрее 200 мс) — пауза (по умолчанию 2 секунды). До 2026-12-25 правило было «одна попытка за раз и не больше десяти на SNI за 60 секунд» (Q70); пересмотрено владельцем: окно 10/60 с давало до 9 минут одного ожидания при последовательной проверке. Одна проверка последовательно идёт по-прежнему — параллельность даёт только число веток, не отмена контроля и остановки по кнопке. Живой трафик не ограничиваем и не считаем. Числа — в настройках лаборатории (`LabSettings`, страница «Настройки проверки» в Диагностике), меняются без пересборки и читаются `:lab` на старте прогона.
6. Успех — `ServerHello` в ответ на ClientHello, похожий на живой. Одного успеха мало: кандидату нужны 2 из 3 раундов на каждом адресе.
7. Адреса берём из журнала релея: имена серверов видео меняются. Журнала нет — спрашиваем у самого YouTube через стратегию (Q71). Мёртвый адрес означает «не проверено», а не «не работает».
8. Результат действует для своей сети (Wi-Fi или сотовая), сервиса, точной строки и версии движка, и не дольше 7 дней.
9. Сеть сменилась — прогон останавливается, незавершённое не засчитывается.
10. Открытая страница не доказывает, что видео играет.
11. Имя сервера не приговаривается: счётчики отказов имени («не ответило N раз подряд») — наблюдение, а не вердикт, и выключать имя проверка не вправе. Цели строятся заново на каждый прогон из постоянного списка; имя, снятое внутри одного прогона, в следующем спрашивается снова (2026-12-25).
12. У каждого исхода попытки заранее задан смысл — что он доказывает и винит ли стратегию: таблица закрыта в `Outcome.blamesStrategy` (винят: HELLO_LOST, SILENT, NO_REPLY, RESET, ALERT, NOT_TLS; не винят: OK, DNS, NO_TCP, ENGINE_REFUSED, CANCELLED, UNKNOWN). ENGINE_REFUSED пока не винит стратегию — решение отложено до полевых данных с кодами движка (C1, 2026-12-25, ledger E517; INV10.11). Исход без записи в таблице не добавляется; не знаем — UNKNOWN (INV10.2).
13. Стратегия судится только по имени, которое в этом прогоне отвечало хотя бы кому-то: минус по имени возможен, только если после неудачи на том же имени прошла другая стратегия. П. 3 запрещает минус при мёртвом контроле; этот пункт запрещает вердикт по мёртвому имени даже при живом контроле. Имя, не ответившее никому, вердиктов не выносит: по нему все стратегии — «не проверено».
14. Прогон без единого ответа не выносит вердиктов «работает»/«не работает» — все стратегии получают «неясно». «Ни одна стратегия не прошла» говорим, только когда их правда пробовали и отказал сервер; пустой результат — «проверить не удалось», а не приговор стратегиям (INV13.7).
15. Терминальный исход имени внутри прогона — факт этого прогона, а не действие против имени: когда имя перестаёт отвечать по DNS, оно снимается из целей прогона для всех стратегий (NO_TCP и отказ движка имя не снимают — п. 20), а сомнительные провалы по нему сбрасываются. Постоянный список, остальные имена и следующие прогоны этот факт не затрагивает.
16. «Приветствие не дошло» и «дошло, но сервер молчит» — разные исходы с разным доказательством: релей различает их по TCP-состоянию сокетов движка (HELLO_LOST против SILENT; состояние неизвестно — NO_REPLY), а не одним тайм-аутом (INV10.4).
17. Числовые настройки лаборатории вводятся десятичными с точностью до десятой секунды; запятая и точка равносильны («1,5» = «1.5»). Две дробные цифры, знак и мусор отклоняются с сообщением, а не округляются молча и не превращаются в ноль (владелец, 2026-12-25).
18. Цель, у которой не осталось живых имён (все сняты по DNS/NO_TCP внутри прогона, п. 15), воронку не обнуляет: кандидаты передаются следующей цели, вопросы по живым целям задаются. Мёртвая цель вердиктов не выносит (п. 13) — но WORKS требует прохождения каждой цели (п. 6), поэтому без пройденной цели максимум — PASSED (2026-12-25; дефект B2/P5).
19. Прогон, где ни одна цель не ответила никому (все ответы — DNS, NO_TCP или отказ движка, либо имён не было), завершается отдельным исходом NO_ADDRESS («адреса не отвечают»), отличимым от NO_ANSWER, где цели отвечали, но никто не прошёл. Оба исхода — не приговор стратегиям (п. 14, INV13.7).
20. NO_TCP и отказ движка (`engine-refused`) — повод перейти к следующему имени только для этой стратегии: имя остаётся в целях прогона для остальных (2026-12-25, B4/P6, решение владельца «никогда, кроме DNS»; цена — мёртвое имя спрашивается каждой стратегией один раз, темп ограничивает п. 5). Вину этих исходов не трогаем до полевых данных (C1, ledger E517).
21. Если все имена цели умерли в прогоне (цель не ответила никому), проверка один раз переспрашивает адреса у FINDER — не чаще одного повтора на цель за прогон, тем же пейсингом (п. 5): адреса кэшей меняются на ходу. Частичная смерть (кто-то ответил) повтором не считается (2026-12-25, B8/P7).
22. Контроль прогона различает только «сеть доказуемо жива» и «доказать не удалось» (2026-12-26, A1-1; замещает прежнюю тройку ONLINE/GOOGLE_SILENT/OFFLINE от 2026-12-25): проба проверяет контрольные точки точным ответом (статус + тело: пустое тело для generate_204, маркерный текст для остальных) и возвращает ONLINE при хотя бы одном точном ответе, иначе INCONCLUSIVE. INCONCLUSIVE прерывает прогон отдельным состоянием INCONCLUSIVE только когда прогон ещё ничего не измерил (ни learned-сервиса, ни ответа цели); после измеренного сервиса прогон продолжается, измеренное сохраняется. Утверждать «интернета нет» (NO_CONTROL) и «Google молчит» (GOOGLE_SILENT) контроль больше не вправе: оба состояния остаются в enum только для чтения старых статусов, новых не производится. «Любой 2xx» точным ответом не считается: captive-портал отвечает 200 с HTML.
23. Попытки пары «имя+стратегия» — настройка 1–3 (по умолчанию 2): при винящем ответе проверка повторяет запрос к той же паре, пока попыток не станет N; засчитывается последний ответ. Раньше было жёстко 1 на первой цели и до 2 на остальных — теперь одно число на все цели, по умолчанию поведение API-целей (решение владельца `b14_both`, 2026-12-25). Подтверждающие раунды лучших стратегий настройкой не меняются.
24. Подписка на проверку в `:lab` парная: неудачный `bindService` не регистрирует соединение, и `unbindService` для него не вызывается — необоснованный unbind бросает исключение и роняет процесс `:engine` (2026-12-26, adversarial CZ-01).
25. Запись релея принадлежит попытке, чьё соединение она закрыла: запись, пришедшая позже своей попытки, пишется в журнал один раз, но не кредитуется следующей попытке (ANALOG: тот же хост и стратегия у повторов пары) — иначе вердикт строится на чужом ответе (2026-12-26, adversarial CZ-11).
    Дополнение к п. 21 (решение владельца `preset_too`): повторный found() разрешён и целям с заданными именами — но только тем, чьи имена вида googlevideo (какие возвращает FINDER: в проде это журнальные имена video-цели YouTube): замена «как на как». Цели с иными заданными именами (API, чужие сервисы) не обновляются.

26. Набор контрольных точек адаптивный по сети (2026-12-26, A1-1, требование владельца): первая проба в сети проверяет все точные endpoint'ы (connectivitycheck generate_204, msftconnecttest, detectportal firefox, captive apple). Точка, не давшая точного ответа в двух пробах подряд при том, что другая точка в той же пробе ответила точно, снимается для этой сети; провал при полностью мёртвой сети точку не наказывает. Снятая точка перепроверяется каждые 5 проб; смена сети начинает статистику заново. Активный набор не бывает пуст: сняты все — пробуются все. Битый или отсутствующий файл статистики — полный набор (безопасный дефолт). Статистика ведётся отдельно для каждой сети (идентификатор сети прогона); хранимых сетей не больше восьми, старые вытесняются.
27. Прямая проба сервиса перед воронкой (2026-12-26, A1-2, решение владельца): перед воронкой стратегий по первичному имени сервиса тем же ClientHello, что и treated-попытка, но прямым сокетом (мимо движка), проверяется достижимость без обхода. Ответ пришёл — воронка пропускается, сервис записывается с фактом directOk и вердиктов стратегий не получает, а прогон считает это измеренным (learned). Не пришёл (один повтор после таймаута) — воронка идёт как раньше. Имени нет (цель раскрывается через FINDER) — прямой пробы нет, воронка идёт обычным путём. Прямой факт не есть вердикт стратегии.
28. Здоровье прода судится только по живым потокам (2026-12-26, A1-2 продолжение): сервисное здоровье текущего запуска (`ServiceHealth`/`LiveTraffic`) строится из записей реальных соединений релея (INV10.6) и ничем иным. Синтетические соединения существуют только как лабораторные измерения (контроль, воронка, прямая проба — INV11.1/22/27) и не предъявляются как «сервис работает» в проде. Готовность движка доказывается заряженными копиями за работающим релеем (`EnginePorts` ждёт привязки листенера каждой копии, `isServing` — маршрут установлен), а не приветствием собственного листенера: greeting собственной ручке доказательств не добавляет и может только ложно убить здоровый старт по таймауту.

Ловит: «200 OK» как доказательство обхода, вечные результаты, проверку через другой код, чем у живого трафика, блокировку, которую вызвали сами проверки, приговор имени по отсутствию ответа, вердикт «ни одна не прошла» без единого вопроса, молчаливое округление введённых чисел.

### INV12 — Как составлен список стратегий

1. В стандартном списке не больше **30** строк (владелец, 2026-12-24; раньше было 20). Методов больше, строк на метод меньше: список проверяют в разных сетях и городах.
2. Один id — одна точная строка, навсегда. Изменилась строка — новый id, и для правок пользователя тоже: голоса и история не переходят к другой стратегии.
3. Правила строки, конец 2026 года:
   - одна группа операций: без `-A`, `-S` и `-H`;
   - не больше одного OOB-байта (`-o` или `-q`): второй портит поток на сервере;
   - у фейка всегда свой `-t`, от 2 до 6: с TTL 8 по умолчанию фейк может дойти до сервера;
   - позиции идут по возрастанию, иначе движок молча отбрасывает хвост строки;
   - в фейке — имя точно открытого сайта, не из выбранных сервисов;
   - строка работает и с коротким ClientHello (~360 байт), и с постквантовым (~1550 байт).
4. Новая строка попадает в список, если известен её источник и сервер стенда принял её 10 раз из 10.
5. Модели DPI на стенде — повод для проверки на телефоне. Сами по себе они не удаляют строку и не доказывают, что она работает.
6. Строки сгруппированы по методу, первой в группе — лучшая по журналам с телефона. «Следующая» берёт сначала по одной строке каждого метода, потом вторые (решение владельца 2026-12-24).
7. Изменили список — подняли `REVISION`. Сохранённый список теряет только снятые строки и получает новые. Свои строки пользователя стоят ПОСЛЕ стандартных, в его порядке, стандартные — по группам, в своём (решение владельца 2026-12-24: «было бы логично считать пользовательские, как номера после основных стандартных»). Одна нумерация на всех: номер в главном списке, в шторке и в диагностике — одно и то же число; диагностика показывает номер, а не `pool-NN`, и только для строки, которой в списке уже нет, показывает её id.
8. Удалённое обновление списка возможно только как подписанные данные, без исполняемого кода (INV4).
9. Сервису может быть нужно несколько имён сразу. Для YouTube во всех методах «… и разрез имени сайта» и в «Несколько приёмов сразу» граница TLS-записи стоит и внутри `googlevideo`, и внутри `youtubei` (E498, E502).

Ловит: перенос голосов на другую строку, сломанные рецепты в списке, потерю правок пользователя при обновлении.

### INV13 — Система предлагает, решает пользователь

1. Система ищет и предлагает стратегии, но сама не переключает. Автопереключение требует отдельного решения владельца.
2. Главное управление — шторка. Кнопка «Следующая» ходит по пяти стратегиям, общий список остаётся в приложении для ручного выбора.
3. Порядок пятёрки: голос пользователя → живой трафик → лаборатория, между прошедшими — более быстрая → порядок из INV12.6. Есть предложение — «Следующая» сначала идёт к нему.
4. Голоса и результаты действуют отдельно для Wi-Fi и сотовой сети и устаревают через 7 дней. Метка из будущего (часы на телефоне переведены вперёд) не действует, пока её время не наступит, — иначе она живёт дольше срока (2026-12-26, adversarial CZ-08).
5. Из общего списка ничего не удаляется автоматически: 👎 убирает стратегию только из пятёрки.
6. Каждое нажатие 👍/👎 — строка в отдельном файле: время, сеть, группа доменов, стратегия, оценка. Туда же пишем каждое предложение: по ним решим, можно ли доверить системе переключение. Файлом можно поделиться из приложения. Сбой записи истории не отменяет голос.
7. Ни одна стратегия не помогла — так и пишем: «в этой сети не обходится».
8. Цель первого запуска: пользователь выбирает сервисы, остальное делает приложение.
9. Вывод проверки по текущей сети называет универсальной только стратегию со статусом WORKS в каждом проверенном сервисе этой сети. Такой нет — говорит это прямо. Пока ни по одному сервису рабочее не найдено, универсальность не утверждает и не отрицает (INV13.7; владелец, 2026-12-25). Уточнение (2026-12-26, CZ-13-A): слово «универсальная» — только если каждый показанный сервис сети измерен в последнем запуске этой сети; при частичном покрытии вывод говорит «во всех проверенных сервисах». Сервисы, работающие в этом запуске без обхода (INV11.27), в расчёт универсальной не входят: стратегия им не нужна, и пустой список работающих у них универсальную не обнуляет (2026-12-26, A1-2).
10. Отчёт и экран диагностики показывают результаты только сети статуса (последнего или идущего прогона): чужие сети не подмешиваются под шапку одной сети, но одной строкой называется их наличие («Есть результаты в других сетях: …»). Хранилище не фильтруется (INV11.8) — результаты не показываются, а не удаляются. Статуса нет — показывается всё: обещания одной сети не было (2026-12-25; B5/P2).
11. Несохранённые правки полей настроек диагностики не сбрасываются при паузе/возврате на экран: перезагрузка из файла — только пока владелец ничего не печатал с момента показа (иначе черновик теряется молча) (2026-12-25, ревью F1).
12. Вывод об универсальной стратегии не печатается в состояниях, чьи заголовки объявляют результаты недостоверными (NO_CONTROL, GOOGLE_SILENT, OTHER_VPN): сохранённые вердикты ранних сервисов под таким заголовком — уже сказанное, а не повод для вывода (2026-12-25, ревью F2).
13. Активная строка — не кандидат: предложение шторки и «Следующая» никогда не возвращают уже включённую стратегию, даже полным кругом по списку. «Проверено» в предложении — про предлагаемую строку в этой сети, а не про любой контроль сервиса (2026-12-26, adversarial CZ-06/CZ-07, hardening H-08).
14. Заголовок итога прогона не объявляет недостоверными сервисы, измеренные до потери контроля: говорится, что измерено и что не проверено (2026-12-26, adversarial CZ-15).
15. Таблицы, целиком предшествующие текущему запуску, не выдаются за его результат: у таблиц пустого запуска есть строка-указатель, что ниже — предыдущие измерения (2026-12-26, adversarial CZ-16). Тот же указатель — на экране диагностики, тем же текстом и при том же условии (2026-12-26, CZ-16, решение владельца).

Ловит: смену стратегии без спроса, пятёрку из уже отвергнутых стратегий, бесконечный перебор вместо честного ответа.

### INV14 — Ресурсные границы: статус, журнал и завершение не жгут диск и потоки (2026-12-25, B16/P13–P15)

1. Промежуточные записи статуса прогона (`StrategyChecks.write(status)`) — не чаще раза в 500 мс: полный перепись файла на каждый шаг прогона — лишний износ флеша и тормоз самого прогона. Смена `trying` (пробуемой стратегии) пишется всегда сразу: это данные восстановления после сбоя, а не косметика. Терминальный статус и результаты сервисов пишутся всегда сразу, без троттлинга.
2. Закрытие журнала на пути завершения не делает домработу: prune пропускается в закрывающей порции записи. Остановка лаборатории не блокирует главный поток ожиданием сброса журнала: терминальный статус пишется синхронно, сброс журнала и конец процесса — на фоне (гонка с перехватом процесса системой стоит не дороже секунды хвоста журнала).
3. Отчёт (`LabReport` через `DiagnosticsActivity.reportText`) читает лабораторный журнал хвостом ограниченного размера (2 МиБ): память экрана ограничена размером хвоста, а не журнала. Деградация при переполнении — только отсечение старых строк окна «Что видела», заголовок и состояние не страдают; экспорт журнала — по-прежнему полным чтением.
4. Обрезка файлов истории выполняется не на потоке вызывающего: чтение и перепись до 512 КБ на главном потоке (нажатие голоса, шторка) — видимый лаг именно на действии пользователя (2026-12-26, hardening H-06).

### INV15 — TG-контур: свой журнальный файл и раздельная диагностика (2026-12-25)

1. Завершённые TG-сессии пишутся в отдельный файл журнала TG-контура (одна JSON-строка на сессию: время, DC, транспорт, объём, причина закрытия, время установки, попытки по стадиям и маршрутам). Строка содержит только форму — имена enum'ов и числа: доменов, URL, секретов и сырых текстов ошибок в ней нет (INV3). Файл ограничен по размеру с обрезкой старой части; сбой записи не влияет на релей.
2. Экран диагностики показывает сводки DPI- и TG-контуров отдельными заголовками в одном тексте: пустой контур называет себя пустым под собственным заголовком и не маскирует другой.
3. «Поделиться журналом» спрашивает контур (DPI / TG / оба) и отправляет выбранное отдельными файлами; пустой выбор честно сообщает о пустоте именно этого контура, а не подменяет его другим.
4. **Честность журнала под штормом (2026-12-28).** Reject-bucket сбрасывается только по границе секунды: reject следующей секунды или явный `flush()` на стопе. Flush по non-reject записи запрещён — он ставит построчные reject'ы ровно там, где штормит легитимный трафик, и искажает хронологию файла (на этом сломался разбор журнала (20)). До keep-лимита (5/с, в extended — 50/с) строки дословно, дальше — один rollup в секунду с причиной и счётчиком; JSON строится только для сохраняемых строк (ленивый `lineOf` до решения keep/drop); `mkdirs()` — один раз на инстанс/первую запись, не на каждую запись. Свидетель CT-I07-23.11; прежний тест-пин flush-на-non-reject переписывается сознательно.

### INV16 — Один MTProto-секрет, одно приватное место; переживает обновление, не удаление (2026-12-28, решение владельца; заменяет rc14/rc15)

Владелец (2026-12-28): минимум действий пользователя; распространение — подписанный APK
с GitHub и обновление из приложения, на горизонте Play Store; **сохранность при удалении
снимается** (якорь rc15/rc18 за три дня попыток не стал надёжным обещанием); **при обновлении
с тем же ключом подписи конфиг обязан сохраняться**. Механизм якоря, резервных мест и миграций
сносится. Этот раздел заменяет INV16 rc14→rc15 целиком: отменены одноразовые миграции как
постоянный механизм, выбор места, обещание п.7 старой редакции и правило «первый запуск —
порт 1443». Уцелевшие правила (fail-closed чтение, честный `persisted`, один писатель,
запуск только от магазина) переписаны ниже в новой форме. Порт как поколение секрета —
INV18; цена отказа под штормом — INV19.

1. **Одно место — приватный файл.** Единственное хранилище: `noBackupFilesDir/tg/config.json`.
   Один писатель — `TgConfigStore` через `TgConfigHolder.of(context)`; читатели (сервис,
   активити, диагностика, цензура падений) — только `peek()`, который не создаёт ничего никогда.
   Второго места, резервного чтения и «копии на всякий случай» не существует. Якорь
   `Android/media/<pkg>` и локальная копия отменены как места записи (legacy-чтение — только
   одноразовый adopt перехода, п. 7).
2. **Создание — только когда читать нечего.** Секрет (`SecureRandom`, 32 hex) создаёт только
   магазин и только когда приватный файл пуст (`CREATED`) или содержит не декодируемые байты
   (`CORRUPT`); в обоих случаях минтится новое поколение — новый секрет **и** новый порт по
   INV18. Экран секрет не создаёт: он просит магазин.
3. **Чтение fail-closed.** I/O-ошибка чтения приватного файла — `UNREADABLE`: секрет не минтится,
   ничего не пишется, adopt не запускается, запуск не авторизуется. Транзиентная недоступность —
   не «пусто» и не повод переиздавать поколение.
4. **Запись честная и атомарная.** Файл — конверт `{"v":1,"rev":N,"config":{…}}`; запись —
   tmp + rename; `save()` читает `rev` с диска перед записью и подтверждает значение read-back.
   `rev` только растёт внутри жизни файла и служит журнальной форензикой поколений (формат
   конверта сохранён сознательно: сносится выбор места, а не формат). Неподтверждённая запись —
   `persisted=false`: ревизия без read-back не двигается, экран предупреждает, журнал пишет
   `config{…, "persisted":false}`; ссылка и авто-восстановление требуют `canHandoff` и
   ephemeral-конфиг не авторизуют (правило rc16 сохранено).
5. **Обновление приложения.** In-place обновление с тем же ключом подписи (GitHub in-app
   updater, Play при том же app signing key) файл не трогает: состояние `LOADED`, секрет и порт
   неизменны, запись в Telegram продолжает работать **без действий пользователя**. Обещание
   привязано к непрерывности ключа подписи: другой ключ Android поверх не поставит — это
   переустановка (п. 6), а не «потеря данных при обновлении».
6. **Удаление и установка заново не переживаются — и это нормально.** Приватный каталог умирает
   вместе с приложением; облачный бэкап и перенос устройство→устройство секрет не несут
   (`noBackupFilesDir` вне бэкапа, `allowBackup=false`/`dataExtractionRules` как раньше).
   Первый запуск минтит новое поколение (п. 2, INV18). Старая запись в Telegram может остаться:
   её порт закрыт, она инертна, удалять её не требуется; пользователь один раз переподключается
   из приложения. Журнал честно показывает `state:"CREATED"|"CORRUPT"` и новый порт.
7. **Переход с rc18 — одноразовый adopt (только релиз сноса).** Если приватный файл отсутствует
   или не декодируется, а legacy-значение (якорь `Android/media`, затем старая local-копия)
   декодируется — точное значение (секрет+порт+rev) переносится в приватный файл с read-back;
   валидный приватный файл legacy не читает и не перезаписывается. Legacy-файлы после adopt не
   удаляются в этом релизе и никогда больше не читаются; legacy-читалка удаляется следующим
   релизом. Нет декодируемого legacy — минт по п. 2 (вечная блокировка запуска из-за legacy-байт
   отменена вместе с механизмом, который её требовал).
8. **Запуск разрешает только магазин.** `TgStartConfig.resolve(stored)` возвращает `stored` и
   ничего больше; секрет из intent не запускает релей никогда; отказ для чужой `schemaVersion`
   — `TgStartupRefusal` вслух (правило rc14/rc15 сохранено).
9. **Чего не бывает.** Второго хранилища или писателя; секрета в prefs, облаке или D2D;
   секрета, выведенного из `ANDROID_ID` или любого идентификатора, читаемого другими
   приложениями (отклонено повторно: секрет обязан быть случайным, а не производным);
   запуска по intent; обещания пережить удаление; молчаливого изменения порта загруженного
   конфига (только INV18-ротация с уведомлением); минта при `UNREADABLE`.
10. **Свидетели.** JVM (`TgConfigLoadTest` переписан под v2; старые тесты миграций/якоря
    удаляются или переписываются в SLICE-I07-23): CT-I07-23.1 (валидный load не пишет;
    обновление хранит секрет+порт), CT-I07-23.2 (IO-error не минтит и не пишет),
    CT-I07-23.3 (adopt точного значения; валидный приватный не перезаписывается legacy),
    CT-I07-23.4 (`persisted=false` без движения rev). Мутации: минт при UNREADABLE,
    adopt поверх валидного приватного, `write()` без read-back. Приёмка на устройстве:
    rc18 → новый релиз той же подписью — Telegram работает без действий, config-строка
    `LOADED` с прежним портом; переустановка — новый порт вне 1443–1483, старая запись молчит.

Ловит: смену секрета при обновлении; второй ключ в Telegram после переустановки как источник
шторма (порт уводит INV18); минт поверх транзиентно недоступного хранилища; запуск по intent;
секрет в облаке; потерю конфига при переходе с rc18.

### INV17 — Запуск и остановка имеют одно решение (2026-12-27, rc16)

Владелец: «same-port с другим конфигом — честный отказ с сообщением». Эти правила закрывают класс
дефектов, в котором UI и релей рассказывали друг другу разные истории про один и тот же прогон.

1. **Busy-старт решает одна именованная функция.** `TgBusyStart.decide(active, incoming)`:
   тот же прогон (`TgRelayConfig.sameRunAs` — схема, хост, порт, секрет, legacy fakeTls, H2 и
   **эффективный** список доменов) → `Adopt` (двойное нажатие Start — это один прогон);
   другой порт → `Refuse` с номером занятого порта; тот же порт, но другой конфиг → `Refuse` с текстом
   «Настройки TG изменились — остановите прокси и запустите снова»; busy без известного конфига →
   `Refuse` (раньше этот случай не совпадал ни с одной ветвью и не отвечал вообще — экран висел в
   STARTING). Сервис не сравнивает поля сам: он только вызывает решение.
2. **Stop доставляется по факту существования сервиса, а не по `isActive`.** `TgRunLifecycle.stopAction`
   отвечает `DISPATCH`, если инстанс сервиса жив, и `ANSWER_STOPPED`, если его нет. Раньше `isActive`
   публиковался только после bind, поэтому Stop во время STARTING подтверждался без `ACTION_STOP`.
3. **Прогон становится видимым только через гейт.** Сокет публикуется `claimListener`, состояние —
   `claimActive`, оба под одним локом и через `TgRunLifecycle.mayPublish(stopRequested, ownsToken)`.
   Остановленный прогон не может ни опубликовать сокет, ни поставить `isActive`, ни записать постоянный
   ACTIVE-флаг: приложение после перезапуска не восстановит то, что владелец уже остановил.
4. **Свидетели.** JVM: `TgBusyStartTest` (9), `TgRunLifecycleTest` (13). Устройство: точный порядок
   «Start → Stop до READY» — Level-2 вопрос; instrumentation source содержит селекторы, но их
   compilation/execution в этом sandbox — **NOT RUN** (см. §34 и addendum в handoff notes).

## INV17 (rc17) — продолжение: один владелец у прибора, один смысл у ответа

1. **Запрос допуска не имеет побочных эффектов.** `TgRouteCooldown.allow(key)` только отвечает «можно
   ли»; заявка единственной post-cooldown пробы делается `claimProbe(key)` ровно в точке диала (WS и TCP).
   Причина: транспорт спрашивает `allow()` дважды на одно решение (диал + диагностика), и побочный
   эффект в запросе тратил пробу на пропущенный маршрут.
2. **Лок журнала принадлежит файлу, а не экземпляру.** `TgJournal.lockFor(canonicalPath)` — единственный
   путь получить лок; два экземпляра на один файл делят один лок. Временный файл пруна уникален
   (`.tmp.<processTag>.<counter>`). Crash-writer пишет без лока **намеренно** (обработчик падения).
3. **Отказ не равен провалу.** Start, отклонённый супервизором при живом релее, отвечает
   `RESULT_REFUSED` и показывается уведомлением; фаза UI не меняется. `RESULT_FAILED` означает «работать
   нельзя», `RESULT_READY` — «прогон идёт с этими настройками».
4. **Штормовые измерения принадлежат прогону.** `rejectWindow`, `liveSinceStorm`, `lastOwnerSample`
   создаются/сбрасываются в начале прогона: рестарт не наследует ни темп отказов, ни сэмпл владельца.
5. **Аварийная очистка подчиняется владению.** Любой `catch` вокруг участка bind→accept-loop освобождает
   ресурсы и снимает флаги только при `activeRunToken === runToken`; чужой прогон не теряет ни сокет, ни
   публикацию.

## INV17 (rc18) — fencing request generations, включая Android restoration zero

1. Request ids монотонны; stale start не может adopted/reset newer run, а stale Stop получает
   `RESULT_REFUSED` со snapshot живого run вместо false `STOPPED`.
2. Generation `0` не является invalid по определению. Он допустим только для genuinely recreated
   Android service restoration; unordered explicit zero start после earlier requests и zero Stop против
   positive-generation run отказываются. This distinction is pinned by `TgRunLifecycleTest` and
   `TgControllerTest`, not by rejecting all zero callbacks.
3. Android instrumentation uses monotonic generations and includes stale-Stop and immediate-Stop
   witnesses. Their Gradle compilation and device execution remain **NOT RUN** because the sandbox
   cannot provision Gradle/SDK through the permitted egress.

### INV18 — Порт принадлежит поколению секрета; коллизия endpoint'а лечится сдвигом порта (2026-12-28)

Факт, не баг: две записи Telegram на один `127.0.0.1:port` до чтения init неразличимы — секрет
находится внутри зашифрованных первых 64 байт. История портов после потери конфига неизвестна,
поэтому коллизия обнаруживается по шторму, а не по реестру. Цель — минимум действий
пользователя: обновление не трогает ни секрет, ни порт (INV16), а коллизия лечится
приложением, не удалением записей в Telegram.

1. **Новый секрет ⇒ новый порт.** Холодный минт (`CREATED`/`CORRUPT`, INV16 п.2): порт случайный
   в диапазоне 20000–59999, никогда 1443–1483 (историческая зона rc12–rc18, где могли остаться
   записи). Кандидат занят чужим листенером — перевыбор при бинде. Валидный загруженный конфиг
   порт не меняет; его занятость — честный отказ старта, а не молчаливый сдвиг.
2. **Детект коллизии — безысторичный.** Счётчики с последнего сдвига порта (или старта запуска):
   принято parse — 0; BAD_INIT именно obf2-формы (`why=obf2_tag` и класс `BAD_INIT`) — ≥500;
   прошло ≥60 с; ротаций в этом запуске <10. Все четыре условия = эмпирическое доказательство:
   ни одна стучащаяся запись не держит текущий секрет на этом порту. Значения порогов —
   [допущение], калибруются по устройству; структура (ноль успехов + count + окно + потолок) —
   контракт.
3. **Ротация двигает только порт.** Порт `n+1` (занят → следующий кандидат с потолком попыток);
   секрет не перевыпускается: запись с тем же секретом на новом порту оживёт сама. Порядок
   make-before-break: кандидатный листенер биндится, конфиг с новым портом сохраняется с
   read-back (`persisted=true`), только после этого закрывается старый листенер; любой провал
   отменяет ротацию, работающий листенер не трогается. Счётчики детекта сбрасываются только
   успешной ротацией.
4. **Гейт рабочего входа.** Любой принятый parse после последней ротации/старта отключает детект
   до следующего сброса: рабочая запись существует, шторм от старой — шум для INV19, а не повод
   двигать порт (журнал (25): ротация без гейта убила бы работающую запись). Повторная коллизия
   на новом порту детектится заново — `n+1, n+2, …` без знания истории.
5. **Уведомление.** Строка шторки существующим механизмом подсказок + action на FGS-уведомлении:
   подпись из `strings.xml`, `PendingIntent.getActivity` c `FLAG_IMMUTABLE` напрямую в
   MainActivity с extra open-connect (без broadcast/service-трамплина). Висит до первого принятого
   parse после ротации. Секрет и сырые ошибки в уведомлении или журнале не появляются (INV3).
6. **Свидетели.** CT-I07-23.5 (минт вне 1443–1483, re-roll), CT-I07-23.6 (гейт и пороги детекта),
   CT-I07-23.7 (make-before-break, секрет неизменен), CT-I07-23.8 (уведомление и кнопка).
   Приёмка на устройстве: запись с чужим секретом на текущий порт → за ~минуту порт сдвигается,
   старая запись инертна, кнопка открывает экран подключения; рабочая запись + стучащая старая —
   ротации нет.

### INV19 — Цена отказа не зависит от рейта стучащегося (2026-12-28)

Цель («шторм как класс»): ни журнал, ни логи, ни потоки не платят за рейт чужого стучания;
легитимный трафик не страдает от соседней мёртвой записи. Реализация — SLICE-I07-23, шаги 2 и 4;
здесь — инвариант, который она обязана держать.

1. **Политика — чистая функция исходов.** `TgStormPolicy(clock)`: streak'и по классам — parse-reject
   отдельно, upstream-fail-без-попыток отдельно; задержка 50 мс × 2^n с капом 1000 мс; сброс —
   только случившимся соединением (Connected): оба streak'а обнуляются, когда трафик пошёл
   (CHK-6 повторного recheck'а rc2–rc18). Сброс по принятому parse запрещён для обоих классов:
   в смешанном шторме (журнал (25)) легитимный клиент с мёртвым upstream парсится на каждой
   сессии — такой сброс держал бы parse-лестницу чужого шторма на первом шаге и обесценивал
   held-кап (п.2). Задерживаются только исходы, где клиент ждёт вердикта:
   reject'ы `BAD_INIT`/`TLS_HELLO`/`HTTP_CLIENT` и `UPSTREAM_ERROR` с пустыми `attempts`.
   `CLOSED_BEFORE_INIT` (пир ушёл), `INIT_TIMEOUT` (пир молчал 10 с), `LOCAL_ERROR`, `CANCELLED`
   закрываются сразу. Политика потокобезопасна (вызовы с пула сессий) — часть контракта.
2. **Задержка не занимает пул сессий.** Permit гейта handshakes (24) отпускается в точке вердикта,
   до любого ожидания. Held-сокет принадлежит dedicated планировщику (не потоку сессии) и остаётся
   в `activeClientSockets`/`runClients` до фактического закрытия: `finally` сессии закрывает только
   непереданное, teardown снапшотом `closeSocketsAndResourcesAsync` held-сокеты видит и закрывает.
   Кап held — 96; сверх капа — немедленное закрытие сразу после парсинга (парсинг — единственный
   дискриминатор «стучальник/легитимный», его цена на попытку принята); счётчик `storm_overflow`
   в stats показывает режим переполнения на устройстве.
3. **Журнал и логи ограничены рейтом, не штормом.** INV15 п.4 — про файл. `Log.w` по reject-сессиям
   троттлится (носитель правды — rollup в журнале); отказы gate-full и admission-ceiling —
   счётчик + троттленная строка, не строка на сокет; `route_dec` коалесцируется в колбэке
   `onRouteDecision` — единственной точке, питающей и logcat, и журнал (одинаковые строки в окне
   10 с — одна строка + счётчик подавленных).
4. **Счётчики детекта INV18 не маскируются задержкой:** исходы считаются в точке вердикта, до
   планирования ожидания; tarpit снижает рейт стука, но не показания детекта.
5. **Свидетели.** CT-I07-23.9 (политика по классам, мутация delay→0 убивается),
   CT-I07-23.10 (проводка: gate-release в точке вердикта, held вне пула, teardown видит held —
   instrumented на живом сокете), CT-I07-23.12 (границы логов и коалесценция).

## Traceability and evidence rules

- Increment files own all CT contracts and acceptance mapping. Each CT has one type (`FUNCTIONAL`, `CONSTRAINT`, or `PRESERVATION`) and exactly one `INV:`.
- Each TEST-ID maps to exactly one CT and one exact executable selector/nodeid, verified against the actual runner before implementation admission. Each slice's step has an EXIT-CHECK tied to TEST-ID(s).
- Before new production behavior, acceptance tests must exist and run in the actual app checkout. Expected assertion failures may be red; collection/setup/runner errors, skip, timeout or zero tests are ERROR. Use a known-bad/no-op witness to establish sensitivity.
- For each new production producer, test its removal; for each real caller/EDGE, test a bypass that must fail the corresponding acceptance. Unit-only tests do not prove real composition, device or host behavior.
- Device/E2E records include code revision, plan/test version, exact commands/actions, device/build, network/provider, outcome, limitations and reviewer. PASS/FAIL/NOT RUN are separate; unrun evidence remains NOT RUN.

## Product evidence that must not be conflated

- Telegram socket/listener acceptance is not Telegram acceptance; Q1 needs official Telegram handoff, messages, real upload and download on Wi-Fi and cellular on Nothing Phone (3a).
- HTTP/TLS/site/manifest or TUN byte counters do not establish YouTube playback. V1 video acceptance is manual playback in the official YouTube app.
- A dated “works for me” marker may select/pin a strategy for that user but never changes automated status or capability evidence.
- Unit/local tests, Android composition tests, target-device tests, integration and release/deployment are distinct evidence levels.
