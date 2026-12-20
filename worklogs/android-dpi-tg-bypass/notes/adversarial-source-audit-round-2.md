# Adversarial source audit — round 2 (методичный, весь production-код)

_2026-12-20 · skill: `android-adversarial-review` (docs-and-tests mode: продукт не изменяется) · branch `arena/1a6b86a9-test`, reviewed SHA `676364f`_

## Scope and reviewed revision

- **Mode:** review-only для продукта (фиксы только в тестовом слое/планах/доках).
- **Branch and SHA:** `arena/1a6b86a9-test` @ `676364f` (= последний зелёный GA run 50659418986).
- **Task/contracts/invariants:** пункты 1–21 (R1–R3 закрыты, SLICE-I06-5 закрыт E480); методология 001410Z/002146Z; roadmap `9f2c33c`.
- **Files and production paths reviewed (Phase A):** `app/src/main/AndroidManifest.xml`; `app/build.gradle.kts` (SDK-границы); все 59 файлов `app/src/main/kotlin/.../byezapret/` — глубокое чтение швов: `ContourShade.kt` (shade-sync протокол), `ByedpiEngineService.kt` (start-контракт, shade-ресивер, FGS), `VpnModeService.kt` (PendingIntent-идентичность, shade-ресивер, notification), `TgRelayService.kt`, `TgFrontingSocketFactory.kt`/`TgWsTransport.kt` (TLS), `ByedpiValidatorService.kt`, `Socks5ProxyServer.kt`, `SessionStateStore.kt`, `ByeZapretApplication.kt`/`AppContainer.kt` (пер-процессная инициализация, prefs-контур), `DiagnosticsActivity.kt` + `res/xml/diagnostics_share_paths.xml`; выборочно `EngineOrchestrator`/`EngineStopTransition`/`ShadeActionRouter`/store-кодеки (сверка с R2/R3-пинами).
- **Files reviewed (Phase D):** `app/src/test`/`app/src/androidTest` (321 @Test-инвентарь, MA-аудит E480), `tests/native`, `scripts/` (test_local/mutate/CI-triage), `android-ci.yml`.
- **Pre-existing work preserved:** пины R1–R3, 9 MA-записей E480, все гейтовые артефакты.

Метод: контекст манифеста/SDK → контурные трассы (start/stop-адмиссия, shade-rewire, TG-tunnel, stores) → платформенные границы (PendingIntent, FGS, broadcasts, Parcelable, FileProvider, prefs-процессы) → тестовый слой → findings-ledger.

## Findings (ranked)

### R4-01 · Pre-33 SHADE_SYNC-ресиверы принимают спуф-интенты от любого приложения: подмена shade-контента и уведомления FGS (root cause: регистрация без permission при guessable action)

- **Impact:** Medium — UI-спуфинг под идентичностью приложения (уведомление FGS с attacker-контентом и action-PendingIntent'ами), подмена текста в shared shade, minor leak выбранной стратегии; плюс возможный crash `:engine` на malformed Parcelable. Локальный attacker, без интернета.
- **Reachability:** API 29–32 (`minSdk = 29`, `app/build.gradle.kts:14`), любое установленное приложение без каких-либо разрешений; никаких действий пользователя не требуется (при работающем engine/VPN/TG). API 33+ закрыто (`RECEIVER_NOT_EXPORTED`). Затронутая популяция: устройства до Android 13.
- **Confidence:** Medium/High — прямой source + устоявшийся platform-contract (pre-33 context-регистрация = exported по умолчанию); runtime-witness на API 29–32 не собран (нет устройства в этом раунде).
- **Production status:** Probable (разрешающий тест назван ниже).
- **Priority:** P2 — широкая затронутая популяция (29–32), нулевая стоимость атаки, заметный видимый эффект; фикс дешёвый.
- **Exact behavior and root cause:** три сервиса регистрируют приёмник `ContourShadeSync.ACTION = "io.github.firstagentdev.byezapret.action.SHADE_SYNC"` (фиксированный, угадываемый; `ContourShade.kt:115`):
  1. `ByedpiEngineService.kt:415-467` (`registerShadeReceiver`) — на `<33` ветка `:464` `registerReceiver(receiver, filter)` **без permission и без export-флага**. Приёмник: (а) применяет `EXTRA_NOTIFICATION` → `startForegroundCompat(sharedNotification)` (`:439-444`) — произвольный `Notification` из интента встаёт в FGS под идентичностью приложения (кнопки = attacker-PendingIntent); (б) `EXTRA_RENDERER`-flip → перехват/перепост shared-уведомления (`:429-437`, `:434`); (в) `EXTRA_REQUEST=true` → ответ `ownLine` (текущая стратегия пользователя) отправителю.
  2. `VpnModeService.kt:1120-1153` — `EXTRA_CONTOUR=ENGINE_NAME` + `EXTRA_LINE=<текст>` → `ContourShadeState.depositEngine(...)` (`:1136-1143`) — attacker-текст в строке ENGINE общего shade; `EXTRA_REQUEST` → ответ `vpnLine`.
  3. `TgRelayService.kt:493+` — тот же шаблон (`EXTRA_REQUEST` → `tgLine`).
  Отправка своей side сделана правильно (`setPackage(packageName)`, `ByedpiEngineService.kt:398` и пары) — защищает от перехвата, но **не** от подделанного входящего. На `<33` deprecated-overload `getParcelableExtra` (`:406-412`) парсит attacker-parcelable без try/catch → `BadParcelableException` роняет `:engine`.
- **Source location and revision:** `676364f` — строки выше; platform semantics: pre-33 `Context.registerReceiver` без флага.
- **Affected path and preconditions:** malicious app `sendBroadcast(Intent(ACTION).putExtra(...))` → ресивер сервиса → shade/FGS-эффект. Precondition: сервис жив (обычно — при использовании VPN/TG) и API < 33.
- **Concrete impact:** пользователь видит уведомление/строку shade с чужим текстом (социальная инженерия: «введите пароль/перейдите по ссылке» под брендом приложения); выбор стратегии утекает отправителю; DoS через крах `:engine`.
- **Evidence/reproduction:** source-trace (выше). Разрешающий runtime-witness: на API 29–32 устройстве `adb shell am broadcast -a io.github.firstagentdev.byezapret.action.SHADE_SYNC --es shade.renderer false --es shade.line FAKE` (uid shell ≠ app) и наблюдение поста/подмены shade. **Runtime-доказательства в этом раунде нет** — явно.
- **Proposed correction (не применён — продукт не трогаем):**
  1. В манифест: `<permission android:name="${applicationId}.permission.SHADE_SYNC" android:protectionLevel="signature" />`.
  2. Все шесть сайтов (3× send `sendBroadcast(intent, PERM)`, 3× register `registerReceiver(receiver, filter, PERM, null)` — флаг RECEIVER_NOT_EXPORTED оставить для 33+).
  3. Defense-in-depth: `EXTRA_NOTIFICATION`-зеркало завернуть в `runCatching` и принимать только при `Build.VERSION.SDK_INT >= 33` (или валидировать `sentFromUid` на 34+).
  Отклонённый вариант: «просто setPackage на receive-side» — не существует; проверка `intent.\`package\`` не аутентифицирует отправителя.
- **Regression test:** (1) device-test `Pre33ShadeSyncSpoofTest` (androidTest + `am broadcast` из shell): отправка спуф-интента НЕ меняет shade/notification и НЕ роняет `:engine` (до фикса — FAIL); (2) JVM-контракт `ContourShadeSyncSecurityTest` (Robolectric): регистрация и отправка используют одну и ту же signature-permission-константу (до фикса — FAIL); (3) mutational-kill: убрать permission из register-сайта → тест (2) падает.
- **Disposition/status:** Open → next action: решение владельца по патчу (P2); тесты ставятся вместе с патчем (иначе красный suite).

### R4-02 · Socks5ProxyServer: безлимитный thread-per-connection (root cause: отсутствие капа пула/соединений)

- **Impact:** Low — локальный (loopback) DoS: поток 127.0.0.1-соединений исчерпывает FD/память, прокси деградирует. Удалённый attacker через VPN недоступен (bind только на LOOPBACK).
- **Reachability:** любое локальное приложение; состояние: прокси запущен (обычно при работе VPN/TG).
- **Confidence:** High (прямой source).
- **Production status:** Hardening (нет продемонстрированного инцидента).
- **Priority:** P3.
- **Exact behavior and root cause:** `Socks5ProxyServer.kt:26-35` — accept-цикл на каждое `accept()` поднимает поток `socks5-client` без ограничения числа. Сопутствующее — уже правильно: bind на loopback (`:18-20`), устойчивый accept-loop (`SocketException`/`IOException` → `close()`, `:28-35`), `soTimeout` на клиенте, tracked `clients` для `close()`.
- **Source location and revision:** `Socks5ProxyServer.kt:26-35` @ `676364f`.
- **Affected path:** malicious local app → `connect()`-флуд → тысячи потоков → memory/FD pressure → падение прокси/приложения.
- **Evidence/reproduction:** source-level; runtime-witness не собирался.
- **Proposed correction:** ограниченный executor (cap N=64, напр.) + жёсткий кап одновременных клиентов (`clients.size >= MAX` → accept и немедленный close) + счётчик отклонённых.
- **Regression test:** JVM `Socks5ProxyServerConnectionCapTest`: открыть >cap одновременных соединений → сервер остаётся жив, активных клиентов ≤ cap, accept-цикл отвечает; до фикса — FAIL. Mutational-kill: убрать кап → FAIL.
- **Disposition/status:** Open.

### R4-03 · `usesCleartextTraffic="true"` глобально вместо loopback-скоупа (root cause: отсутствие NetworkSecurityConfig)

- **Impact:** Low — политика разрешает cleartext на все хосты; легитимный cleartext приложения — только loopback (SOCKS/relay 127.0.0.1). Риск — будущая/случайная http-коммуникация с реальным хостом без TLS не будет заблокирована платформой.
- **Reachability:** любой сетевой код приложения; все устройства.
- **Confidence:** High (манифест).
- **Production status:** Hardening (политическая дисциплина, не текущая уязвимость; продукту нужен cleartext к loopback).
- **Priority:** P3.
- **Exact behavior and root cause:** `AndroidManifest.xml:8` `usesCleartextTraffic="true"`, `networkSecurityConfig` отсутствует.
- **Proposed correction:** `android:networkSecurityConfig="@xml/network_security_config"` с base-config `cleartextTrafficPermitted="false"` + domain-config для `127.0.0.1`/`localhost`/`::1` с `cleartextTrafficPermitted="true"`; `usesCleartextTraffic="false"` (или убрать атрибут). Поведение loopback-прокси не меняется.
- **Regression test:** JVM/Robolectric `NetworkSecurityConfigScopeTest`: парсинг ресурса — base cleartext=false, loopback-only исключение; до фикса — FAIL. Mutational-kill: включить cleartext глобально → FAIL.
- **Disposition/status:** Open (нужен лишь апрув владельца — поведение для продукта нейтрально).

### R4-04 · Контент уведомления и shade-строки попадают в logcat (root cause: content-логирование в updateNotification)

- **Impact:** Informational/Low — приватность: выбранная стратегия/статус-текст в логах (logcat на современных Android приватен для приложений, доступен через adb). Совокупно с route-редактированием (уже закрытым) — гигиена.
- **Reachability:** adb-подключение; все устройства.
- **Confidence:** High (source).
- **Production status:** Hardening.
- **Priority:** P4.
- **Exact behavior and root cause:** `VpnModeService.kt:1202-1212` — `Log.i(TAG, "... content=${content.take(120)}")` пишет текст уведомления (стратегия/статус).
- **Proposed correction:** логировать id/фазу/длину без контента (`contentLen=${content.length}`); прогнать grep-audit логов на user-контент.
- **Regression test:** JVM `LogPrivacyContractTest`: редуктор `updateNotification`-аргументов к log-строке не содержит значения стратегии (вынести формат в чистую функцию и пинить её); до фикса — FAIL.
- **Disposition/status:** Open.

## Cleared leads (Not a defect — проверено и признано корректным)

| # | Шов | Вердикт и доказательство |
|---|---|---|
| C1 | Мультипроцессные prefs (main ↔ `:engine`) | **Не дефект.** Args едут intent'ом + digest (`ByedpiEngineService.kt:118-138`), lifecycle-outcomes — `AtomicFile`-кодек (`LifecycleOutcomeStore`), остальные store — только main-процесс; `AppContainer.install` отклоняется вне main-процесса (`ByeZapretApplication.kt:24-31`). |
| C2 | PendingIntent-идентичность | **Не дефект.** Все сайты `FLAG_IMMUTABLE`; run-биндинг через data-URI `byezapret://shade/next/$runId` с осознанным комментарием про filterEquals (`VpnModeService.kt:918-935`) — старые токены rejectable. |
| C3 | TLS/SNI-fronting | **Не дефект.** System CA trust (`TgFrontingSocketFactory.kt:143-150`), строгий `TgTelegramHostnameVerifier` (RFC 2818 SAN + regex `kws[1-5](-1)?\.web\.telegram\.org`, `:158-170`; контраст с upstream `check_hostname=False`), применён в `TgWsTransport.kt:86`. Trust-all отсутствует. |
| C4 | Изолированный валидатор | **Не дефект.** `onBind=null`, single-shot (`ByedpiValidatorService.kt:40`), капы аргументов (`:54-55`), `terminateProcess` после ответа (`:94`); `isolatedProcess` + `stopWithTask=true`. |
| C5 | FileProvider/diagnostics | **Не дефект.** `exported=false` + `grantUriPermissions`; `diagnostics_share_paths.xml` — только `cache-path diagnostic_reports/`. |
| C6 | Экспортная поверхность манифеста | **Не дефект.** Экспортирован только `MainActivity` (LAUNCHER); `VpnModeService` за `BIND_VPN_SERVICE`; `queries` — только outbound. `allowBackup=false`. |
| C7 | Gson-any-depth/scratch-скан | Hardening-заметка уровня транспорта (server-side depth caps; `TEST-I02-1.23` уже кроет scratch/retention) — вне продуктового периметра в этом режиме. |

## Changes made

- Продукт: **0 изменений** (docs-and-tests mode). Предлагаемые патчи R4-01…R4-04 — только текстом выше.
- Тестовый слой: новые тесты к R4-01…R4-04 намеренно не добавлялись — каждый пин ложится вместе со своим патчем (иначе suite станет красным до апрува владельца). Точные спеки тестов — в findings.
- Документация: этот отчёт (`notes/adversarial-source-audit-round-2.md`), запись ledger E481, `session-state.md`.

## Verification evidence

| Layer | Exact command/run/device/API/SHA | Result | Evidence and limitations |
|---|---|---|---|
| JVM | `bash scripts/test_local.sh` (post-audit, `676364f`+) | см. ledger E481 | 321-инвентарь + гейты; валидирует, что аудит ничего не сломал |
| Android instrumentation | GA `assembleDebugAndroidTest` @ `f7d4f6e` | PASS (компиляция) | запуск instrumented-тестов — только на стенде/приёмке |
| Physical device | DEVICE GATE (8 smoke) | NOT RUN (OPEN) | пользовательский прогон; разрешающий witness R4-01 требует API 29–32 |
| Build/lint/release artifact | `lintDebug/assembleDebug` GA @ `f7d4f6e` | PASS | run 50659418986 |
| CI | [run 50659418986](https://github.com/first-agent-dev/test/actions/runs/50659418986) @ `f7d4f6e` | success | JVM lane + strict inventory + instrumented APK compile |

Не приписываем незапущенным слоям/девайсам прохождение (методология 002146Z).

## Open questions and next action

- **Decision needed:** апрув патчей R4-01 (signature-permission, P2), R4-02 (connection cap), R4-03 (NetworkSecurityConfig), R4-04 (лог-гигиена) — каждый с готовой спекой теста. R4-03 поведенчески нейтрален для продукта.
- **Exact next test:** device-witness R4-01 (`am broadcast` spoof на API 29–32) — можно выполнить в рамках приёмки (п. 18), если среди стендов есть старое устройство/эмулятор.
- **Remaining gates:** DEVICE GATE (8 smoke) — OPEN; релиз 0.6.1 и Q67 — после приёмки (п. 17–19).
