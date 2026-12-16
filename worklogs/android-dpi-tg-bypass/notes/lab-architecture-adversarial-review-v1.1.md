# Adversarial review архитектуры ByeZapret Lab

**Дата review:** 2026-12-14  
**Проверенный документ:** `lab-architecture-walking-skeleton-mvp.md`, первоначальный draft, 811 строк, SHA-256 `59b6c26c12a298d10bb611e6f8a5df140ab1087091bb57373eda81c2ba056448`.  
**Метод:** отдельный критический проход **после** написания архитектурного документа; сверка внутренних state/data contracts, pinned C/Kotlin baseline `b2d7b544…` и Android 15 AOSP lifecycle/persistence semantics.  
**Границы доказательности:** APK и новый Lab код не запускались; device-only замечания сформулированы как code-derived риски и обязательные gates, а не наблюдённые на Nothing Phone сбои.

---

## 1. Вердикт

**Направление — сохранить; исходный draft к выдаче агентам — NO-GO до обязательных поправок.**

Сильная часть архитектуры остаётся правильной:

- отдельный same-UID disposable `:lab` вместо переноса `ProcessBuilder` DPIMech;
- один arm-trial на чистый native process и последовательный запуск;
- `NEUTRAL / INCUMBENT / CANDIDATE` с общим SOCKS5h/native DNS путём;
- явный запрет trigger-group composition, overlapping scopes и promote-on-READY;
- process-lifetime actionable evidence, честные HTTPS-only claims и отдельный official-app oracle;
- walking skeleton как диагностика incumbent, а не одноразовый demo.

Однако обзор нашёл **2 критических системных дефекта, 6 высоких correctness/product рисков и 12 средних пробелов**. Наиболее опасные: `BIND_ABOVE_CLIENT` способен понизить/заморозить именно main-process owner, а `SharedPreferences.commit()` не обеспечивает предполагавшуюся транзакционную семантику при ошибке. Оба дефекта возникают не на happy path, поэтому обычный UI smoke их не поймает.

---

## 2. Критические findings

### AR-01 — CRITICAL: `BIND_ABOVE_CLIENT` направлен против владельца main process

**Где в исходном draft:** §5.1 diagram, §7.1, sequence §7.2.  
**Исходное решение:** main `LabSessionService` binds к `:lab` с `BIND_AUTO_CREATE | BIND_ABOVE_CLIENT`.

**Почему это опасно:**

1. Android документирует `BIND_ABOVE_CLIENT` как намерение сделать **service важнее клиента** и при нехватке памяти предпочесть убить клиента [1](https://developer.android.com/topic/performance/memory/guide/service-bindings).
2. В Android 15 AOSP `ProcessServiceRecord.modifyRawOomAdj()` при `mHasAboveClient` опускает adj клиента вплоть до `CACHED_APP_MIN_ADJ` (`900`): [`ProcessServiceRecord.java:375-396`](https://android.googlesource.com/platform/frameworks/base/+/android-15.0.0_r1/services/core/java/com/android/server/am/ProcessServiceRecord.java#L375-L396).
3. Есть воспроизведённый на Android 15 случай, где FGS-клиент после ухода в background получил `hasAboveClient=true`, `cur=900` и `isFrozen=true` [Nextcloud SingleSignOn #1081](https://github.com/nextcloud/Android-SingleSignOn/issues/1081). Это внешний device report, не наш Nothing Phone result, но он точно согласуется с AOSP-механизмом.

**Сценарий отказа у нас:** пользователь запускает Lab и гасит экран. Main process — одновременно владелец LabOrchestrator, `VpnModeService` и `TgRelayService`. Если он понижен до cached/frozen, замирают state machine, Messenger callbacks и, что хуже, production VPN/Telegram в том же процессе. Disposable worker при этом остаётся более важным — ровно обратное требуемой модели.

**Обязательная поправка:**

- Использовать **`BIND_AUTO_CREATE` без `BIND_ABOVE_CLIENT`**. Обычное binding inheritance уже поднимает memory importance worker до клиента; дополнительный флаг здесь не нужен.
- Не заменять его автоматически на `BIND_IMPORTANT` без отдельного AOSP/device обоснования.
- В LAB-S0 добавить screen-off gate: `adb shell dumpsys activity processes <pkg>` показывает `hasAboveClient=false`, отсутствие cached freeze main/worker на всём run и дополнительном 15-min test-only bound-idle soak (чтобы покрыть отложенный OEM cached freezer), корректные oom/procstate и продолжающийся TG heartbeat/file transfer.

**Тест-ловушка:** статический lint/test запрещает `BIND_ABOVE_CLIENT` в Lab client; device test фонит Activity и гасит экран минимум на полный медленный fixture run.

---

### AR-02 — CRITICAL: `SharedPreferences.commit()` не даёт предполагавшейся Apply-атомарности при ошибке

**Где в исходном draft:** §10.3 (`CONFIG_PREFS`), §11.2 («одним Editor», «если commit не удался — rollback»), §12.1.

**Что показывает AOSP:** [`SharedPreferencesImpl.commit()`](https://android.googlesource.com/platform/frameworks/base/+/android-15.0.0_r1/core/java/android/app/SharedPreferencesImpl.java#L602-L627) сначала вызывает `commitToMemory()`, затем ждёт disk write. `catch (InterruptedException)` возвращает `false` без отката памяти и без доказательства, что queued/sync disk write не завершился. Ошибки rename/open/fsync также происходят уже после изменения in-memory map ([`:750-825`](https://android.googlesource.com/platform/frameworks/base/+/android-15.0.0_r1/core/java/android/app/SharedPreferencesImpl.java#L750-L825)).

**Сценарий отказа:**

1. Canary прошёл; `Editor{SessionPlan=target, clear PendingApply}.commit()` возвращает `false`.
2. Draft предписывает rollback, исходя из того, что сохранён incumbent. Но readers этого же процесса уже могут видеть `target` в `mMap`; последующая unrelated prefs-запись сериализует весь map и может закрепить target на диске.
3. Обратная ситуация: `false` после interrupt, но XML уже записан. Безусловная «восстановительная» запись incumbent может перезаписать фактически совершённый commit.

Проверять Boolean обязательно, но одного Boolean недостаточно для транзакционной модели «память и durable truth согласованы после любого исхода».

**Обязательная поправка — и почему одного `AtomicFile` тоже мало:**

Первый кандидат-исправление «положить envelope в `AtomicFile`» был отдельно проверен по AOSP и **отклонён как недостаточный**: Android 15 [`AtomicFile.finishWrite()`](https://android.googlesource.com/platform/frameworks/base/+/android-15.0.0_r1/core/java/android/util/AtomicFile.java#L172-L187) лишь логирует `false` из `FileUtils.sync()` и `IOException` из `close()`, а затем всё равно вызывает `rename`; [`FileUtils.sync()`](https://android.googlesource.com/platform/frameworks/base/+/android-15.0.0_r1/core/java/android/os/FileUtils.java#L275-L284) проглатывает `IOException` в boolean. Значит, возврат из `finishWrite()` не доказывает durable sync.

Для v2 runtime truth нужен небольшой **checked single-writer generationed envelope** в `noBackupFilesDir/engine-plan-v2/`:

- Один immutable payload на generation: `schemaVersion + generation + txId + committedPlan + pendingTransition? + requestedExecution? + SHA-256`. Raw argv не является вторым SSOT: хранится typed target и execution receipt (`runId/planHash/role/argsDigest`), а argv детерминированно materialize-ится и сверяется.
- Порядок записи: unique `.tmp` → checked `FileOutputStream.fd.sync()` → same-directory atomic `Os.rename` → checked `fsync` parent directory → bounded read-back + checksum/generation verification. Только исход `APPLIED` меняет authoritative memory. Хранятся максимум две valid generations; orphan `.tmp` не участвуют в выборе.
- Исходы строго `APPLIED | NOT_APPLIED | UNKNOWN`. После любой неопределённости **запрещён blind rollback по старой памяти**: writer блокируется, startup/in-place recovery сканирует highest valid generation и сверяет фактический `runId/planHash/argsDigest` живого engine. Новая повреждённая generation не «лечится» молчаливым откатом на старую: `CONFIG_CORRUPT`, неизвестный engine останавливается.
- Crash до rename оставляет прежнюю generation; crash после rename даёт либо целую старую, либо целую новую запись. Если committed-target record был написан только после canary, оба исхода безопасны; потерянный после reboot rename помечается `COMMIT_UNKNOWN_RECONCILED`, а не выдаётся за гарантированный commit.
- При любом interrupted Apply, если engine уже мёртв/его судьба не доказана, same-boot recovery **не перезапускает incumbent вслепую**: сохраняет committed incumbent, оставляет engine stopped и просит явный Start. Это также гарантирует `USER_STOP_WINS` в crash window до записи Stop. Explicit Stop сначала пытается durable-записать `USER_STOP_REQUESTED`, но останавливает engine даже при storage failure.
- `:engine` файлы не читает — получает exact argv через explicit Intent и возвращает receipt; main/VPN/UI используют один store. Legacy prefs и `domain-sets.json` читаются один раз при миграции; прямые writers после неё запрещены (AR-08).

**Тест-ловушка:** fault injection до/после file sync, rename, directory sync и read-back; simulated `UNKNOWN` с обоими видимыми generations; main death/reboot до и после commit; Stop до persistence callback. Проверяются authoritative memory, cold scan и фактический engine receipt/argv.

---

## 3. High-severity findings

### AR-03 — HIGH: per-bucket excludes нарушают существующую семантику и byte-parity

**Где:** §10.4 шаг 1 и обещание byte-identical `Scoped(overrides=[])` в §10.3.

Текущий `DomainSetStore.compile()` вычитает **все enabled excludes из объединённого списка includes**. Существующий тест `DomainSetStoreTest` прямо закрепляет executable parent exclude (`include=shop.example.com`, `exclude=example.com`).

Контрпример к draft:

- group A включает `shop.example.com`, override A;
- group B имеет `excludeDomains=[example.com]`, base B;
- старый global compile удаляет `shop.example.com`;
- вычитание только собственных excludes группы A оставит его в override A.

Это одновременно меняет legacy argv и может обработать стратегией домен, который пользователь глобально исключил.

**Поправка:** сначала вычислить существующий **global enabled exclude set**; применить его к includes **каждого** bucket и custom residual; затем делать `distinct().sorted()`, coalescing и overlap checks. Проверить равенство union buckets старому `compiled.scope.effectiveDomains` на property/golden tests, включая cross-group parent exclude.

---

### AR-04 — HIGH: если `NEUTRAL` работает, нельзя рекомендовать новый desync override

**Где:** §9.3 `RESTORES_DIRECT_REACHABILITY`, который всё ещё вёл к full composition и Apply.

Если `NEUTRAL` проходит 3/3, а incumbent — нет, доказано лишь, что **текущая обработка вредит probe**, а direct path работает. Выбор fake/disorder/OOB кандидата по latency добавляет необязательное вмешательство, fake amplification и collateral risk, хотя desync для этого probe не нужен.

**Поправка для MVP:**

- `NEUTRAL=3/3, INCUMBENT=3/3` → `KEEP_INCUMBENT / HTTPS_EQUIVALENT`.
- `NEUTRAL=3/3, INCUMBENT≠3/3` → `INCUMBENT_HARMS_TARGET / NEUTRAL_HEALTHY`, **без staged desync winner**. Единственно допустимый Apply здесь — явный typed `PASSTHROUGH` override для этой группы: он использует уже измеренный `NEUTRAL` arm и не выдаёт отсутствие обработки за bypass desync.
- `PASSTHROUGH` не требует нового candidate/generator: composer просто не помещает этот scope в desync blocks, оставляя его implicit empty passthrough group; assignment/UI/host snapshot обязаны хранить это решение явно. Local fixture доказывает unchanged bytes для scoped-neutral group.
- Staged desync winner допускается только при стабильно failing `NEUTRAL`, failing/unstable `INCUMBENT` и `3/3` candidate с валидными controls.

---

### AR-05 — HIGH: глобальный Next/Pool tap/Import может неявно уничтожить overrides

**Где:** §10.3 «меняют глобальный base и очищают overrides с явным UI notice».

Notice **после** нажатия не является подтверждением. У Next есть notification/shade entry points, где диалог невозможен; пользователь одним привычным tap потеряет несколько настроенных групп.

**Поправка:**

- В приложении при `isPerGroup` любое destructive global действие требует **pre-action confirmation** с числом/именами сбрасываемых overrides.
- Shade/notification Next при `isPerGroup` не сбрасывает план: открывает приложение с объяснением либо временно блокируется с truthful action result. Молчаливый fallback «меняем только base» тоже запрещён, потому что ломает ожидаемую semantics Next.
- DomainSet save заранее показывает удаляемые disabled-override bindings; `Revert` принимает только exact current planHash и не затирает более поздние правки.

---

### AR-06 — HIGH / PRODUCT GATE: жёсткий `VALIDATED` может сделать Lab непригодной на censored network

**Где:** §3, §6.2 admission.

Android `VALIDATED` означает успешную **системную** проверку Интернета, а не достижимость целевых сайтов. Если connectivity-check endpoint заблокирован/перехвачен, сеть может быть `unvalidated`, хотя DNS, controls и HTTPS через bypass работают. Кроме того, Android может выбрать LTE как default, пока пользователь смотрит на значок Wi-Fi.

Нельзя просто убрать `VALIDATED`: Q50/текущий I05 явно формулируют validated underlay, а captive portal без этого gate опаснее. Но нельзя и считать полевой риск закрытым формулировкой «отказ безопасен» — безопасный, но всегда отказывающий Lab не решает задачу пользователя.

**Поправка:** оставить fail-closed `VALIDATED` в `PolicyV1`, но добавить в P0/G0 отдельный сценарий с заблокированным connectivity-check:

- UI показывает фактический default transport и различает `SYSTEM_VALIDATION_UNAVAILABLE` от `CAPTIVE_PORTAL`;
- на устройстве проверяется, не ушёл ли собственный UID незаметно на LTE;
- если этот случай воспроизводится на целевых сетях и делает Lab бесполезной, выносится явное Q-решение об альтернативном gate `INTERNET + proven non-VPN route + both controls + DNS`, с отдельным captive safety test. До решения ослабление запрещено.

---

### AR-07 — HIGH: Java route smoke ещё не доказывает маршрут фактического native upstream socket

**Где:** §6.3 шаг 3 и device proof.

Java socket после `bindProcessToNetwork` проверяет binding процесса для Java-вызова. Это сильный аргумент, но не непосредственное наблюдение FD, который ByeDPI открыл из C. INV5 требует доказать путь **Lab probes**, а не соседнего smoke socket.

**Поправка:**

- В LAB-S0 добавить **test/debug-only native route diagnostic**: после реального `connect()` upstream в pinned `create_conn` (или эквивалентном diagnostic JNI hook в том же fresh `:lab`) выполняется `getsockname(fd)` и возвращается только boolean `matchesCapturedLinkProperties + family`, не IP в export.
- Release config не включает diagnostic payload/поведение; production C logic не меняется. Wi-Fi LAN fixture дополнительно видит source на сервере, LTE фиксирует actual native local-address match до NAT.
- Если OEM/SELinux делает этот proof невозможным, verdict остаётся `UNPROVEN`, а не повышается до PASS по одному `bindProcessToNetwork()==true`.

---

### AR-08 — HIGH: миграция на один SSOT неполна, пока существуют прямые legacy readers/writers

**Где:** §10.3, §12.1, allowed files LAB-S3/S4.

В baseline `getSharedPreferences` вызывается не только в `AppContainer`: 13 мест в `MainActivity`, 5 в `ByeZapretApplication`, 1 в `VpnModeService`; `SharedSessionStateWriter` используется напрямую UI flows. Новый envelope рядом с работающими legacy writers немедленно создаст split-brain. Если `SessionPlan.Scoped.selection` копирует `domain-sets.json`, но DomainSet UI продолжает отдельно сохранять JSON, появляется второй SSOT даже без SharedPreferences.

**Поправка:**

- LAB-S3 должен включать миграцию **всех** config consumers: pool tap/import, DomainSet save, feedback, `StrategySnapshot`, `VpnModeService` host snapshot, ladder, shade sync, cold start.
- Добавить mechanical gate: после миграции ни один production caller, кроме `LegacySessionMigration`, не пишет `KEY_SESSION_STATE_JSON`, legacy last-good и runtime args напрямую.
- Один `MaterializedPlan` snapshot атомарно поставляет base/overrides/selection/argv/label/planHash всем views и contours; никаких повторных чтений двух источников в середине render/switch.
- `DomainSetStore` остаётся pure validator/compiler/codec, а его mutable persistence перестаёт быть runtime owner: draft сохраняется только вместе с новым envelope generation. Обычные manual switches используют тот же serialized transition writer, а не обходной legacy путь.

---

## 4. Medium-severity findings

### AR-09 — MEDIUM-HIGH: заявлен `E` (exposure), но в модели outcome его нет

§2 обещает сохранить `C/A/E/Y/V`, однако `ProbeOutcome` содержит только request outcome. Synthetic SNI + host-scoped argv — это **ожидаемая** маршрутизация, а не наблюдение `dp->id/calls`. Даже differential pass — косвенное доказательство эффекта engine path.

**Поправка:** добавить в `TrialResult` `ExposureEvidence`:

- `STATIC_HOST_SCOPED_EXPECTATION` — production synthetic arm;
- `DIFFERENTIAL_ENGINE_EFFECT` — paired neutral/candidate differential;
- `LOCAL_RAW_GROUP_VERIFIED` — только composer fixture;
- `UNKNOWN`.

Не вводить значение `DESYNC_APPLIED_CONFIRMED`, пока нет атомарного native per-group snapshot. Для MVP это честное ограничение, не повод спешно менять C.

---

### AR-10 — MEDIUM-HIGH: control только перед target не защищает decisive negative trial от сетевого обрыва «после control»

Сеть может умереть в течение 8 s target timeout после успешного pre-control. Тогда общий outage будет записан как `TARGET_FAILURE`. Для quick это лишь непретензионный shortlist miss, но в confirmation/canary такой исход меняет решение.

**Поправка:** в **confirmation, full composition и canary** каждый plausibly-target negative bracket-ируется alternate post-control. Post-control failure → `INVALID_ENVIRONMENT/ABORTED_INCONCLUSIVE`, не 👎. Пересчитать caps: `≤112` Lab attempts и `≤3,5 MiB` bounded reads; canary остаётся `≤6` attempts. Не добавлять post-control к каждому успешному probe.

---

### AR-11 — MEDIUM: не вся admission matrix и не все terminal branches описаны явно

1. Для Search должны быть **предварительно** отклонены multi-group/trigger base и strategy-owned `-H`: для них нельзя корректно извлечь single-group `targetAssignment`. Diagnose может запускать exact full incumbent, если probe принадлежит effective scope, но обязан маркировать `scopeOrigin`.
2. В §9.2 ветка `no candidate passed quick → NO_WINNER` срабатывает даже если incumbent quick-passed. Нужен отдельный `NO_CONFIRMED_ALTERNATIVE / INCUMBENT_QUICK_PASS`, не похожий на отказ текущей стратегии.
3. `NO_WINNER` в UI должен означать «не найдено подтверждённого решения в пределах policy budget», а не «все стратегии не работают».

---

### AR-12 — MEDIUM: actionable staged result требует защиты от main-process freeze и более строгого Revert

Когда Lab FGS остановлен после `STAGED` и VPN/TG не удерживают main, процесс может стать cached/frozen. После unfreeze один sync `activeNetwork` check не доказывает, что не были пропущены промежуточные changes.

**Поправка:** на `LabActivity.onResume` и непосредственно перед Apply заново захватить полный default/caps/route fingerprint; большой looper/scheduling gap или отсутствие непрерывного tracker coverage делает staged result `STALE_REVALIDATE`. `Revert` допускается только если `currentCommittedPlanHash == revertedTargetPlanHash`, network/config preconditions пройдены; иначе не перезаписывает более новые edits.

---

### AR-13 — MEDIUM: собственный bounded HTTP/1.1 parser — новая security-поверхность

**Поправка к §8.2/тестам:**

- Явно разделить target modes `READ_TO_CAP` и `COMPLETE_SMALL_BODY`; большой homepage с `Content-Length > cap` не должен становиться `BODY_SHORT`, если profile требует только cap.
- Отклонять ambiguous/conflicting `Content-Length`, `Transfer-Encoding + Content-Length`, malformed/overflow chunk sizes, excessive line/header counts; ограничить число `1xx`; никогда не выделять buffer по remote `Content-Length`.
- Добавить deterministic stream/fuzz-like table tests: split headers по 1 байту, chunk extensions, EOF mid-chunk, header/body caps, gzip вопреки `identity`, 100/103, duplicate headers.

---

### AR-14 — MEDIUM: network revision недоопределён для worker и чувствителен к IPv6/metered edge cases

`capabilitiesRevision` существует только в main; worker не может самостоятельно вычислить и сверить его. Одновременно полный diff `LinkProperties` будет ловить безобидную ротацию IPv6 privacy addresses, а изменение metered status в списке invalidation явно не названо.

**Поправка:** передавать в spec internal salted `routeFingerprint`, вычисленный из transport/interface/default routes/DNS/MTU/validation/metered policy, исключая ephemeral address list churn; actual source address проверяется live отдельно. Worker сверяет fingerprint до bind, main — после trial/перед Apply. Смена metered = `NETWORK_POLICY_CHANGED` + cancel.

---

### AR-15 — MEDIUM: expected-gap guard и VPN state должны оставаться согласованными на всём Apply

`VpnModeService` находится в main и наблюдает `DpiUiState.expectedGapOpen`. Если закрыть gap на первом target READY, canary/rollback restart будет выглядеть как неожиданный production outage.

**Поправка:** `expectedGapOpen=true` удерживается непрерывно от первого stop incumbent до `COMMIT`, `ROLLED_BACK(READY)` или truthful terminal `ROLLBACK_FAILED/STOPPED`. Переход VPN mode во время Apply запрещён shared admission либо немедленно abort-ит canary по явно описанному пути; старый VPN callbacks не закрывают новую transaction generation.

---

### AR-16 — MEDIUM: quick shortlist подвержен временному drift, а верхний бюджет не равен ожидаемой стоимости

Static sequential quick проверяет кандидатов в разные моменты. Target-specific временная поломка не обязана сломать control и может выбросить хорошего кандидата до interleaved confirmation. С другой стороны, 30 fresh processes и до 112 attempts — жёсткий worst-case, но без device p50/p95 нельзя обещать «лёгкий» run.

**Поправка:** сохранить satisficing и не раздувать MVP новыми раундами до измерений, но:

- не показывать quick fail как устойчивое поражение;
- в LAB-S2 отдельно измерить false-shortlist на повторяемых fault fixtures, process-start p50/p95, реальные bytes/time/energy;
- если drift значим, следующей версией policy рассмотреть rotating quick order или neutral sentinel, а не скрытно повышать parallelism/лимиты.


### AR-17 — MEDIUM-HIGH: исходное paired schedule систематически смещает позиции финалистов

В §9.2 исходные строки `N-I-F1-F2`, `I-F1-F2-N`, `F1-F2-N-I` дают суммы позиций: `N=8, I=7, F1=6, F2=9`. `F1` всегда идёт в среднем раньше (`mean=2,0`), а `F2` — позже (`mean=3,0`). При temporal drift это не «rotation», а встроенное преимущество одного финалиста.

Три раунда для четырёх arms не могут дать всем одинаковую среднюю позицию (суммы позиций обязаны быть `7/7/8/8`), но можно убрать грубый перекос `6/9`:

```text
Schedule A (runId even)          Schedule B (runId odd, F1/F2 mirrored)
R1: N → I → F1 → F2              R1: N → I → F2 → F1
R2: F1 → F2 → N → I              R2: F2 → F1 → N → I
R3: F2 → I → N → F1              R3: F1 → I → N → F2
```

В A/B суммы позиций `7/7/8/8`; оба финалиста посещают три разные позиции; каждая unordered pair встречается в обоих направлениях хотя бы раз. `runId` и выбранная schedule revision записываются, поэтому run воспроизводим, а mirror не даёт постоянного преимущества quick-rank между запусками. Для одного финалиста используется точный 3×3 Latin square `N-I-F1 / I-F1-N / F1-N-I`.

---

### AR-18 — MEDIUM: `dataSync` при `targetSdk 35` требует явного 6-hour budget/timeout контракта

Исходный §7.1 просто называет `foregroundServiceType="dataSync"`, не описывая Android 15 behavior. Для target 35 у app есть общий лимит **6 часов `dataSync` за 24 часа**; при исчерпании новый start может бросить `ForegroundServiceStartNotAllowedException`, а running service получает `Service.onTimeout(startId, fgsType)` и обязан за несколько секунд вызвать `stopSelf()`, иначе система завершит процесс с `RemoteServiceException` ([Android 15 behavior changes](https://developer.android.com/about/versions/15/behavior-changes-15#data-sync-timeout)).

**Поправка:** сохранить короткий user-visible `dataSync` как обоснованный fetch/probe FGS, но явно добавить `FOREGROUND_SERVICE_DATA_SYNC`, typed start failure на exhausted budget, API-35 `onTimeout(int,int)` → cancel + быстрый `stopForeground/stopSelf` + worker self-kill fallback. Запуск только от видимого пользовательского действия использует reset/full-budget правило; FGS останавливается до `STAGED`. Существующие `:engine`/TG `specialUse` и VPN `systemExempted` не комбинируются в тот же service declaration и не расходуют этот type-specific budget. Сокращённый `device_config data_sync_fgs_timeout_duration` — обязательный device test. `specialUse` для Lab не выбирается лишь ради обхода лимита: это потребовало бы отдельного Play subtype justification и противоречило бы YAGNI/policy точности.

---


### AR-19 — MEDIUM: `≤128 KiB` PendingApply не покрывает легальный v1 DomainSet

Pinned `FileDomainSetPersistence.MAX_PERSISTENCE_BYTES = 1_048_576`; native `256 entries / 16_384 chars` ограничивает **effective** hostlist, но serialized selection может содержать disabled groups и excludes вплоть до file cap. Исходный bounded `≤128 KiB` PendingApply с incumbent + target plans может отклонить или, хуже, попытаться урезать ранее легальную конфигурацию.

**Поправка:** вывести persistence cap из baseline, а не из typical built-in: `2 × 1 MiB` на committed + manual target selection плюс `256 KiB` на escaped AST/provenance/receipts/schema = **`MAX_ENVELOPE_BYTES = 2_359_296` (2,25 MiB)**. Это верхний fail-closed bound, не ожидаемый размер; обычный Lab envelope намного меньше. Worker Bundle остаётся `≤32 KiB`, native argv — `128 / 4096`. Truncate/drop запрещён; добавить test ровно на max legal v1 и oversize+1.

---

### AR-20 — MEDIUM-HIGH: 180 s run-deadline несовместим с обещанным sequential путём на timeout-heavy сети

Caps `30 workers / 112 attempts / 180 s` — альтернативные first-hit ограничения, а не гарантия, что все они одновременно достижимы. Более того, правдоподобный путь уже превышает 180 s: 12 quick arms с failing target (`8 s target + fast control + process overhead`) ≈105–110 s; 3 confirmation rounds с failing N/I + post-controls ≈55–65 s; full composition с failing incumbent target и 4 healthy collateral groups ≈20–35 s; плюс preflight/cleanup. Итого ≈185–210 s даже без неисправности controls.

**Поправка:** не скрывать это за «безопасным» систематическим `BUDGET_EXHAUSTED`. В PolicyV1 поставить **300 s hard whole-run deadline**, прогресс по фазам и всегда доступный Cancel; 180 s оставить только гипотезой UX p-target для LAB-S2 измерений, не обещанным worst-case. Полный математический worst-case всех attempt/readiness caps намного больше и по-прежнему обрывается первым лимитом без partial winner. Если на Nothing Phone p95 успешного пути не укладывается в приемлемый UX бюджет, менять catalog/schedule/timeout только версией `LabPolicyV2` по измерениям, а не повышать parallelism.

---

---

## 5. Что выдержало атаку

| Область | Почему решение достаточно защищено на уровне design |
|---|---|
| JNI globals | Fresh `:lab` + запрет validate→run в одном process + ожидание death/port release закрывает основной native reset риск |
| Same-UID vs isolated UID | Совместим с hard package exclusion и не создаёт известный TUN loop isolated UID |
| Trigger composition | Прямо подтверждённый `on_trigger()` без host check исключён грамматикой MVP |
| Hostlist injection | Canonical ASCII IDN + inline `:...`, без file paths и shell |
| Group-count overflow | 8 blocks / 16 native groups далеко ниже опасного `1 << id` диапазона |
| TLS identity | `endpointIdentificationAlgorithm=HTTPS` + default trust/verifier закрывает ошибку DPIMech |
| `-R` | Fresh TCP на каждый attempt и отдельный fixture test |
| Stale evidence | Process-lifetime staged token + epoch/fingerprint/TTL + cold-start non-adoption |
| Privacy | Public catalog probes only, bundle allowlist, нет raw custom hostlists/URLs/ASN/cell IDs |
| Telegram | Отдельный contour и явные INV6 transfer gates |
| Dependency discipline | Нет Room/Hilt/Compose/WorkManager/ML ради первой версии |

---

## 6. YAGNI-проверка исправлений

**Не раздуваем систему ради review:**

- Для AR-02 достаточно **одного** checked generationed JSON codec и двух retained files — не Room, не distributed 2PC, не event sourcing; дополнительная сложность ограничена одним storage adapter и fault tests.
- Для AR-01 достаточно удалить флаг — новый процесс/scheduler не нужен.
- Для AR-03 достаточно переиспользовать global exclude set — новый DomainSet движок не нужен.
- Для AR-04 MVP отказывается от лишнего desync и переиспользует уже обязательный `NEUTRAL` arm как явный `PASSTHROUGH` — отдельный candidate/generator не добавляется.
- Для AR-09 записываем неизвестность — не вставляем спешный неатомарный native counter.
- Для AR-16 сначала измеряем — не добавляем параллельность, адаптивные бандиты или больше раундов «на всякий случай».

**Что действительно нельзя выкинуть:** checked envelope с `UNKNOWN` recovery, device freeze gate, global-exclude parity, pre-action override confirmation и actual native upstream route proof. Это не premature infrastructure, а минимальные условия truthful Apply и INV5/INV7.

---

## 7. Обновлённые go/no-go gates

1. **Design gate после поправок:** закрыты AR-01…AR-05, AR-08…AR-15, AR-17…AR-20 в тексте и contracts; AR-06 вынесен в явный product gate; AR-07/AR-16 имеют обязательные device measurements.
2. **LAB-S0 gate:** `BIND_AUTO_CREATE` без freeze main/TG; фактический native upstream source match; fresh PID/death/port proof; raw-HTTP A/B/outside/global-exclude parity.
3. **Walking skeleton gate:** Diagnose проходит UI→owner→FGS→worker→verified HTTPS→journal без единой записи production config.
4. **Evaluator gate:** neutral-healthy никогда не даёт desync Apply; decisive failures bracketed controls; все invalidity classes censored корректно.
5. **Migration gate:** ни одного legacy writer в обход envelope; byte-parity на no-override и deterministic plan identity во всех snapshots.
6. **Apply gate:** fault injection на каждом persistence/lifecycle переходе, включая failed/ambiguous storage, main death, reboot, user Stop, stale Revert и uninterrupted expected gap.
7. **Field gate:** Nothing Phone (3a), Wi-Fi/LTE отдельно, VPN off/on, screen off/background, forced short `dataSync` timeout, blocked connectivity-check scenario, активная TG передача и отдельный official-app oracle.

**Итоговая рекомендация:** поправки внесены в v1.1 (карта ниже). Сохранить первоначальный walking-skeleton план и не начинать LAB-S2/S4 раньше соответствующих S0/S1 доказательств.

---

## 8. Disposition после review

**Исправленная версия:** `lab-architecture-walking-skeleton-mvp.md` **v1.1**, 915 строк, SHA-256 `a1d77ed32de4d1451ba7f84e6039aec7fe68a9753c0ce731a3973f725c21f7bc`.  
**Disposition status:** **DESIGN SYNC COMPLETE / IMPLEMENTATION GATED**. Все 20 findings отражены в архитектурном тексте; это не означает implemented/tested PASS.

| Findings | Disposition в v1.1 | Остаточный gate |
|---|---|---|
| AR-01 | **Fixed in design:** только `BIND_AUTO_CREATE` (§3, §7.1–7.2), static ban + dumpsys gate | LAB-S0/D01: полный screen-off run + 15-min bound-idle soak, TG continuity |
| AR-02, AR-08, AR-19 | **Fixed in design:** один typed `SessionPlan`/selection owner, checked generationed envelope, `APPLIED/NOT_APPLIED/UNKNOWN`, receipt-checked cold scan, derived 2,25-MiB cap, non-blind Stop/recovery (§10.3, §11–12) | LAB-S3/S4 fault injection, max-v1 migration, mechanical no-legacy-writer gate |
| AR-03 | **Fixed in design:** global enabled excludes на каждый bucket до coalescing; cross-group parity tests (§10.4–10.5) | Golden/property tests + raw-HTTP spike |
| AR-04 | **Fixed in design:** neutral-healthy никогда не даёт desync winner; допускается только явный measured `PASSTHROUGH` (§1, §9–10, §13) | Composer fixture + evaluator/canary tests |
| AR-05 | **Fixed in design:** pre-action destructive confirmation, non-destructive shade Next, planHash-guarded Revert (§10.3, §11.4, §13) | UI/instrumented selectors |
| AR-06 | **Product-gated, не ослаблено:** PolicyV1 сохраняет `VALIDATED`; typed system-validation/captive split | P0/LAB-S0/D04 + возможный отдельный Q |
| AR-07 | **Design gate усилен:** actual C upstream FD local-address proof, не Java smoke | LAB-S0 test/debug instrumentation; иначе STOP/REPLAN |
| AR-09 | **Fixed in design:** `ExposureEvidence`, нет ложного `DESYNC_APPLIED_CONFIRMED` (§8.4) | Contract tests |
| AR-10, AR-20 | **Fixed in design:** post-control bracketing, явная арифметика ≤109 schedule / 112 hard cap / 3,5 MiB; 300-s hard run cap вместо недостижимого 180-s promise (§8–9) | LAB-S2/D11 p50/p95 и timeout-heavy fixtures; PolicyV2 только по измерениям |
| AR-11 | **Fixed in design:** legacy admission matrix, `NO_CONFIRMED_ALTERNATIVE`, truthful budget wording (§9–10, §13) | JVM branch matrix |
| AR-12, AR-14 | **Fixed in design:** continuous tracker coverage, ordered callback snapshots, HMAC route fingerprint + worker key, metered invalidation, stale-on-resume/Revert guards (§6, §11–13) | Wi-Fi/LTE/IPv6/freeze device tests |
| AR-13 | **Fixed in design:** response completion modes, strict bounded framing, owned socket closure (§8.2–8.4) | Parser table/fuzz-like + repeated canary FD tests |
| AR-15 | **Fixed in design:** continuous expected gap и generation-scoped VPN transition handling (§11.2) | LAB-S4/D07–D09 |
| AR-16 | **Measurement-gated:** quick остаётся non-accusatory shortlist, никакого premature parallelism | LAB-S2 drift/cost/energy measurements |
| AR-17 | **Fixed in design:** mirrored A/B schedules с position sums 7/7/8/8 + exact 3×3 для одного finalist (§9.2–9.3) | Schedule property tests |
| AR-18 | **Fixed in design:** explicit API-35 `dataSync` permission/budget/`onTimeout`/non-sticky lifecycle; existing FGS types не смешиваются (§7.1, §13) | LAB-D11 forced timeout + обязательный device_config reset |

**Что всё ещё блокирует production implementation:** I06/INV5/Q50 activation decisions, blocked-connectivity-check product gate, LAB-S0 route/reset/freeze spikes и Nothing Phone (3a) Wi-Fi/LTE evidence. Production repo в ходе review не изменялся.
