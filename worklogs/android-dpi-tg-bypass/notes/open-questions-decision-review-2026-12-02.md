# Разбор остатка open-questions для решений пользователя

Дата: 2026-12-02. Source baseline: `a8beff5` на `arena/19a8d30c-test`. **Решения получены и записаны ниже; production implementation и evidence gates отдельно.** Только статический source audit, не JVM/device proof.

## 1. Что действительно требует выбора

В реестре 12 OPEN ID с содержательным остатком: **Q39, Q40, Q41, Q42, Q43, Q44, Q45, Q46, Q49, Q50, Q52, Q53**. Q44/Q52 — одна связанная тема, но сохраняются оба ID (config contract и feature scope). Итого **11 тем**, очередь обсуждения **4 + 4 + 3**.

Q47/Q48 всё ещё написаны OPEN в старом tracker, но решения и код уже есть в SLICE-I04-5: их не следует повторно ставить на продуктовый выбор. Q1, Q16, Q21, Q22 и многие записи I02 имеют pending device/calibration/implementation gates, а не отсутствующее продуктовое решение. Pending acceptance не закрывается голосованием. Q51 закрыт как duplicate/rejected V1.

## 2. Короткий source audit и варианты

Имена файлов без пути — `app/src/main/kotlin/io/github/firstagentdev/byezapret/`.

| Пакет / Q | Source finding | Рекомендуемый вариант | Альтернатива / цена | Gate после решения |
|---|---|---|---|---|
| 1 / Q39 | `TgRelaySession.kt:399–430`: H2 error заканчивает сессию и пишет `h2_media_failed_recovery_deferred_to_next_session`; `TgUpstreamTransport.kt:139–158` учитывает H2 health. Внутри-сессионного переноса потока/replay нет | Для I04 принять per-session recovery с честным исходом; H2 replay/per-request survival оставить I05+ с evidence gates | Требовать recovery без закрытия сессии в I04 — отдельный большой slice с ordering/framing/replay, а не throwaway CF probe | Device reconnect/recovery + ≥5 MB/continuity; согласие не доказывает user-visible бесшовность |
| 1 / Q40 | `TgNetworkGenerationTracker.kt:42–50` записывает новый handle на Debounce; `TgRelayService.kt:326–339` для Debounce ничего не делает. Последующего timer нет. Same-handle jitter уже фильтруется | Trailing-edge reset для последнего актуального validated non-VPN handle; отмена устаревших задач по service run/generation, monotonic clock; active sockets не трогать | Immediate reset на каждый реальный новый handle проще, но чаще стирает знания при handover; оставить текущий drop — сохраняет старые caches | Fake-clock handback/rapid switches, no same-handle jitter resets, stale timer не меняет новый run, DPI toggle не рвёт TG |
| 1 / Q45 | `TgUpstreamTransport.kt:125–178`: fixed DIRECT_WS → media H2 → CF_WS, успех connect снимает direct cooldown; route-mode UI/persisted network memory нет | Пока оставить Auto по умолчанию; согласовать отдельный opt-in «Предпочитать CF» (H2 для media, затем CF_WS, direct/TCP fallback) без SSID history. Сначала pinned-route comparison | Только Auto+feedback без UI; либо постоянная network memory с privacy/staleness/migration ценой. Нельзя обещать, что CF всегда быстрее/доступнее | Ревизия order contract, bounded setup; pinned-route device сравнение. Это product scope approval, не немедленный default reorder до ABBA |
| 1 / Q53 | `TgWsTransport.kt:354`: InterruptedException выходит из await без локального ws.cancel; `TgUpstreamTransport.kt:242` ловит Exception как transport failure; `TgRelayService.kt:309` shutdownNow даёт реальный interrupt path | Включить в ближайший category-2 cleanup slice вместе с active setup cancellation; typed CANCELLED, cleanup неусыновлённого WS, без health penalty/fallback | Отложить отдельным slice до network measurement; это не лечит underlying lifecycle gap | Pending WS interrupt/normal timeout contrast, onOpen race, no-next-rung/resource proof и mutation kills |
| 2 / Q42 | `TgUpstreamTransport.kt:125–136`: cooldown только на connect fail; post-open результат не входит в chain; `TgRelaySession.emit:189–192` callback есть, production feedback не wired | До ABBA оставить default; согласовать per-host/generation TTL feedback как ограниченный эксперимент после повторяемого результата, не raw count 3 ошибок всего DC | Сразу широкий per-DC cooldown проще, но коррелированные обрывы/один media host способны вытеснить здоровые маршруты; оставить без feedback — известный blind spot | Корреляционный guard, причины client/local не штрафуют сеть, host/DC isolation, TTL/re-probe, полезный progress отдельно от handshake |
| 2 / Q43 | `TgWsTransport.kt:47–58`: readTimeout=0, unsolicited ping отсутствует; `receive` ждёт queue. session duration не измеряет terminal RX gap. Никакого доказательства idle edge policy по одним 94 s нет | Сначала bounded progress/gap metrics и black-hole run; без global ping/watchdog. CF-only ping — отдельный opt-in эксперимент при evidence | CF-only ping сейчас: bounded dead-peer detection, но новый missed-pong failure/battery cost; watchdog сейчас требует недоказанного определения «клиент ждёт» для encrypted MTProto | Idle messaging живёт, active black-hole ограничен; pong доказывает WS peer, не MTProto reply/origin health |
| 2 / Q41 | `TgH2MediaTransport.kt:255–264`: POST 3xx не следует, cache invalidates, channel fail; route callback/scheme flip нет | Сохранить текущую безопасную семантику; revisiting по counters. Не replay POST автоматически и не следовать произвольному Location | После доказанного http→https signal повторить на следующей сессии с bounded validated same-endpoint scheme hint, не глобально | Redirect target не вызывается, POST body не превращается в GET; plain HTTP regression proof |
| 2 / Q49 | `TgDomainBalancer.kt:98–116`: shared generation scheme bit; WS switch зависит от response/TLS-class, H2 тоже пользуется битом; `TgUpstreamTransport` не gates H2 по TLS preference | В I04 сохранить полезный plain HTTP и текущий contract; добавить typed-cause/progress metrics, separate experiments до нового learning algorithm | Разнести по transport/domain с success tally: риск cold-start TLS tax на множестве доменов. TLS-only проще, но ломает подтверждённый plain path | Не менять H2 gate заодно; DNS/cancel/capacity не evidence TLS failure; отдельная ревизия CT-I04-4.3(c) |
| 3 / Q44+Q52 | `TgRelayConfig.kt:16–25` выдаёт ee при domain, validate допускает поле, `MainActivity` normal create не задаёт domain; только obf2 listener | Явно не поддерживать FakeTLS в I04; отклонять новый non-null config с объяснением, для существующих данных явная ошибка/repair без тихой смены secret/last-good. Без ee→dd silent substitution | Только зафиксировать feature deferral и пока оставить dead field; либо полноценный отдельный feature slice. nginx не обязательный компонент; loopback masking не меняет исходящий SNI | Config/link tests обновить осознанно; сохранение secret и failure truth. Нормальный dd handoff не меняется |
| 3 / Q46 | `TgRelayService.kt:200–224` outcome только логируется; `TgStats` считает close_handshake_rejected, FGS notification остаётся «активен»; rejection может быть коротким install race | Debounced actionable notification hint только при устойчивом потоке отказов без успешного accepted handshake: «Проверьте proxy / Подключить Telegram». Cooldown + очистка после успеха, без secret/log payload | Оставить log-only минимально; мгновенное уведомление на каждый reject спамит при install race | Fake-clock burst/grace/success-reset, no auto proxy rewriting; тексты не называют любой reject «неверный secret» |
| 3 / Q50 | `MtprotoPacketFramer.kt:18–83` strips header/padding; `TgRelaySession` stream branch шлёт reencrypted chunks. Это не lossless splitter | Оставить category 3 hypothesis; oracle/byte conservation прежде controlled same-host A/B только при residual WS failure | Прямой port сейчас создаёт hot-path buffer/compatibility risk без evidence; закрыть как documented divergence тоже допустимо | Не смешивать с H2 replay; partial/invalid/EOF tail/CTR continuity и bounded memory |

## 3. Не задавать повторно как нерешённый продуктовый вопрос

- **Q47:** `TgWsTransport.kt:69–74` derived H2 client read/write=65 s, нет whole-call cap; H2 slot typed capacity. Тесты production timeout values присутствуют. Device ≥5 MB gate остаётся.
- **Q48:** `TgRelaySession.kt:97–100,117` содержит CLIENT_GONE/LOCAL_CAPACITY и classifier; `TgSessionOutcomeTest.kt:417–438` проверяет disconnect/precedence. Решение принято кодом/SLICE-I04-5; broad SocketException classifier — отдельная техническая точность, не повторный выбор enum.
- **Q1/Q2/Q3/Q4–Q38:** продуктовые решения следует сохранять, если новые evidence не опровергают их. PARTIAL Q16/Q21/Q22 — калибровка по измерениям, не повод выдумывать окончательные числа. Q24/Q25/Q28 и Q29–Q32 — архитектурные решения/исторические execution gates, не новые выборы движка/HEV/CI. Историческая API37 строка Q4 superseded roadmap и текущим API35 baseline, не вопрос пользователю «какой API» заново.
- **RK1–RK13:** реестр рисков и mitigations, не 13 дополнительных вопросов без решения.

## 4. Порядок диалога

1. Q39, Q40, Q45, Q53 — границы recovery/lifecycle и scope routing.
2. Q42, Q43, Q41, Q49 — экспериментальные route/health/scheme решения.
3. Q44+Q52, Q46, Q50 — неподдерживаемый config, UX диагностики, framing hypothesis.

Каждый ответ фиксировать как product/scope decision отдельно от implementation/test/device evidence. Выбор «измерить прежде» — допустимое завершённое решение о gate, не заявление о решении сетевого дефекта. Пороговые числа без данных не считать автоматически утверждёнными. Статусы tracker обновлять после ответов, не до них.

## Ответы первого пакета и дополнительная проверка

- Q39: пользователь выбрал per-session recovery в I04. Implementation/device gates не закрыты этим ответом.
- Q53: пользователь согласовал ближайший correctness-slice. Исправление ещё не выполнено.
- Q40: пользователь запросил вариант с лучшей полевой стабильностью/UX; решения пока нет. Уточнение рекомендации: для текущего дешёвого reset только трёх caches immediate invalidation на каждый реальный validated handle проще и не оставляет окна старых знаний. Debounce нужен для дорогих действий, но их здесь не должно быть; same-handle jitter уже отфильтрован. Trailing остаётся допустимым, но требует timer ownership и имеет окно stale caches. Ни один вариант не гарантирует обход блокировки; stale in-flight setup completions также должны быть generation-fenced.
- Q45: условное согласие с opt-in CF, с просьбой перепроверить upstream. Повторно скачан официальный tag v1.12.0 (Flowseal/tg-ws-proxy). `proxy/tg_ws_proxy.py:324–345` берёт готовый direct WS из pool, при miss сразу вызывает fallback. `proxy/pool.py:42–68,80–117` пополняет pool в фоне с backoff после неудач; caller при miss не ждёт foreground direct dial. `proxy/bridge.py:140–184`: optional Worker → CF (media H2 при TLS preference, затем CF WS) → TCP. Это не CF-first пользовательский режим, и не persistent network memory. Главная разница с нашим foreground ladder — ожидание direct setup на пути новой сессии. Не портировать pool автоматически: Android battery/resource/lifecycle цена и отсутствие device ROI остаются gates. Source URL: https://github.com/Flowseal/tg-ws-proxy/tree/v1.12.0 . Проверка статическая, upstream tests не запускались.

### Подтверждения второго пакета

- Q40: выбран immediate reset согласованных caches на реальный validated non-VPN handle switch; active sockets не закрывать, same-handle jitter игнорировать. Реализация и tests pending.
- Q45: выбран Auto-only: нового CF-first UI сейчас не планировать. Измерить foreground setup tax, дальше evidence-gated Auto feedback; pool не переносить автоматически. Это supersedes предварительное условное согласие на opt-in.
- Q42: выбран evidence-gated per-host/generation feedback, не немедленный широкий per-DC cooldown. Пороги не утверждены; baseline/runs и классификация причин обязательны.
- Q43: выбраны gap/progress telemetry и black-hole measurement прежде ping/watchdog; новых default policy пока нет.

### Ответы последнего пакета (Q41 уточняется)

- Q49: сохранить contract + измерить typed causes/useful progress до нового обучения; plain path не удалять.
- Q44/Q52: явное решение пользователя — FakeTLS deferred в roadmap. Сейчас НЕ строить validator/repair flow и НЕ менять рабочий dd путь. Это supersedes рекомендацию validation/reject выше.
- Q46: согласована guarded actionable hint; grace/threshold/cooldown ещё требуют проектирования, числа не утверждены.
- Q50: согласовано условное category-3 исследование с byte oracle и same-host A/B, не немедленный port.
- Q41: по просьбе пользователя перепроверен `proxy/cf_h2.py` v1.12.0: AsyncClient создаётся без follow_redirects override (:632); POST всегда на https://host/api (:722–742), любой status !=200 (кроме native 403/404/429/444) вызывает ConnectionError. В :795–802 OSError/HTTPError/ValueError/BufferError увеличивают errors и выставляют lane.failed_until; ConnectionError является OSError. В :495–508 exception закрывает native channel через _fail; :352–362 действительно ставит closed=True. Upstream НЕ следует 3xx, НЕ переключает scheme и НЕ сохраняет channel при этой ошибке. Отличие: upstream штрафует H2 lane cooldown, наш 3xx branch инвалидирует verified URL без route cooldown. Особенность upstream: только HTTPS + HTTP/2, поэтому его policy нельзя механически переносить на наш device-proven plain path. Ранние формулировки Q39 о том, что upstream _fail оставляет channel живым, неверны для этого tag; продуктовый выбор per-session от этого не меняется. Статический audit, tests не запускались.

### Завершение

Q41: пользователь выбрал keep + evidence gate. Все 11 тем получили решение о scope/policy или measurement gate. Q47/Q48 не ставились на повторный выбор. Реестр синхронизирован; принятое решение не означает выполненную реализацию/проверку.
