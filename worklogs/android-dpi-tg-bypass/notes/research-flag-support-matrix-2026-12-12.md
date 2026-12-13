# Research: матрица поддержки флагов — наш импортёр ↔ движок ↔ BBD ↔ DPIMech

**Дата:** 2026-12-12 (по запросу пользователя во время device-тестирования STEP-I05-3.2).
**Источники (все пины проверены через api.github.com/raw):**

- **Движок (наш пин):** `hufrea/byedpi @ e2684772` — `main.c` `options[]` :131-198 (52 опции), help :77+; `params.h` (`TIMEOUT_SUPPORT=1`), `TCP_FASTOPEN_CONNECT` **не определён** в нашем дереве (опция `-F` в сборку может не попасть).
- **Наш импортёр:** `ByedpiCliImporter.kt` `longToShort` :23-40 — **16 опций** `A M O Q S a d e f m n o q r s t`, `noArgumentOptions={'S'}`; белый SNI — форма (b) literal через `n` (CT-I05-3.4).
- **BBD (`romanvht/ByeByeDPI`, master):** `app/src/main/assets/proxytest_strategies.list` (60 строк), `data/Command.kt` + `utility/ArgumentsUtils.kt` — **allowlist-UI нет**, строки — free-text (`shellSplit`), «поддержка флагов» = фактическая по корпусу.
- **DPIMech (`halilkhrmn/dpimech-android @ 6b25a094`):** `core/ArgPolicy.kt` — allowlist из 39 `Opt` (политики ALLOW/MANAGED/INLINE_OR_FILE/STDOUT_ONLY, «ciadpi 0.17 Linux»); `core/ByeDpiCommand.kt` (билдер + плейсхолдеры `{sni}/{hostlist}/{lists}`, дефолт `-c4096`); `core/resources/strategies/default.json` (12 bye_dpi-пресетов + кросс-движковые zapret/goodbye_dpi/spoof_dpi); их byedpi-gitlink `97df6b4` — **не наш пин**.

## 1. Матрица (эвейшн-ядро)

| Источник | Что поддерживает |
|---|---|
| Наш импортёр (16) | `A M O Q S a d e f m n o q r s t` |
| Движок, наш пин (эвейшн-кандидаты из 52) | `s d o q f S n t l O Q e M r m a g F T W Y Z z 0 R L A u B y` + `#` + operational `i p E I b c x N X U H j C P V K` + daemon/misc `D w h v /` |
| BBD-корпус (60 строк) | **ровно те же 16** (set-equality: 0 лишних, 0 недостающих) → наш импортёр покрывает **100%** корпуса BBD |
| DPIMech ArgPolicy (39) | ALLOW/managed: `i p P c N U I b x g F A L u y T K H j V R s d o q f S n t O l Q e M r m a Y` |
| DPIMech, их12 bye_dpi-пресеты | `{r d s o f t n Q a A M q}` ⊂ **наши16** — все их шипинг-стратегии мы импортируем |

**Не даёт и DPIMech** (нет в их ArgPolicy): `-Z wait-send`, `-z await-int`, `-0 rst`, `-B copy`, `-# comment`, `-/ cache-merge`, `-w/-D/-h/-v/-E/-X` — timing/RST-механики и daemon-мусор не даёт никто из троицы.

## 2. Методы DPIMech, которых нет у нас, + вердикт

### Флаги

| Флаг | dpimech | У нас | Вердикт |
|---|---|---|---|
| **`-c max-conn`** | ALLOW, дефолт **4096** (комментарий в `ByeDpiCommand`: «default 512 fills up after hours of use») | нейтральные аргументы = только `--ip/--port` → висим на дефолте **512** | **HIGH — предложить.** Не стратегия, а operational-фолбэк: долгие device-сессии + частые переключения лестницы сжигают пул соединений. Кандидат: `-c 4096` в `ByedpiEngineClient.neutralDefaultArguments()` (проверить capacity-caps argv, T4) |
| `-Y drop-sack` | ALLOW | отклоняет импортёр; движок `case 'Y'` поддерживает | **уже предложен**, ждёт «да» после 3.2 |
| `-R round`, `-L auto-mode` | ALLOW | нет в импортёре | **LOW.** Нужны только мультигрупповым импортам с `-A`-цепочками (наш парсер `-A` уже знает, пул — одногруппный по T6-политике). Кандидат при жалобах на импорт чужих строк |
| `-l fake-data` | ALLOW (`:inline` или файл) | нет (файлы — INV4-запрет) | **LOW.** Возможен `:inline`-вариант как расширение evasion-разнообразия; пулу не нужен |
| `-g def-ttl` | ALLOW | нет | **Не нужно (YAGNI):** ни один корпус (BBD60, их12 пресетов) `-g` для bye_dpi не использует |
| `-F tfo` | ALLOW | нет; в нашей сборке `TCP_FASTOPEN_CONNECT` не определён → опции может не быть в `options[]` | **Не предлагать** без предварительной проверки сборки |
| `-u cache-ttl`, `-T tcp-timeout` (`TIMEOUT_SUPPORT=1` ✓ у нас), `-W tls-timeout`, `-K proto`, `-b buf-size`, `-I conn-ip`, `-x debug` | ALLOW (операционные) | нет | **Не нужно в стратегиях** — это не evasion-механики пула; при необходимости — нейтральные/конфиг, отдельным решением |
| `-H hosts`, `-j ipset` | ALLOW (INLINE_OR_FILE) | `-H` покрыт нашим `ByedpiHostlist` (`:str` inline, без файлов); ipset — дубль той же функции | **Уже покрыто / не нужно** |
| `-P protect-path` | MANAGED (их loop-guard для VPN) | петля решена у нас `addDisallowedApplication(packageName)` (трафик приложения мимо туннеля) | **Не нужно** — эквивалент уже есть |
| `-N/-U` (no-domain/no-udp), `-X/-E` | ALLOW у них | нет | **Не нужно** — scope/hosts решает иначе (наш RuntimeScope) |
| `-V pf` | ALLOW | нет | Семантика не проверена (help не раскрыт); низкий приоритет, не трогаем |

### Не-флаговые методы/фичи

| Фича dpimech | У нас | Вердикт |
|---|---|---|
| **Per-site стратегии** (issue #52: site-groups через `-A n` + per-site hostlist в одном ciadpi) | multi-group с триггерами импортём парсится, но V1-пул одногруппный; per-site production = review §4 «не брать» | **Вне скоупа** — закреплено в отложенном I06 (routing/lab) |
| **Strategy Lab** (SiteCheck/LabRunner, прогресс в уведомлении) | наш отложенный I06-lab; их `avgMs`-метрика уже отвергнута (review §4: меряет полное чтение пробы, не TTFB) | **I06**, метрику не тащить |
| `{sni}` → фиксированный `www.google.com` | у нас **строго лучше**: `{sni}` биндится на валидированный целевой хост (CT-I05-3.4 решение (a)) | Не менять |
| `{hostlist}`/`{lists}` — файловые плейсхолдеры | наш inline-`:str` hostlist без файловых путей (INV4) | Уже эквивалентно и безопаснее |
| Кросс-движковый каталог (zapret/goodbye_dpi/spoof_dpi в default.json) | один движок (byedpi-пин) | Вне скоупа |
| DNS/DoT-серверы, blocklists, provider lookup, QR, widget/tile | — | Review §4: «не брать» / вне скоупа I05 |

## 3. Выводы

> **CI-урок (2026-12-12):** merge-коммит с литеральным токеном пропуска CI в message подавляет ран всего push, а пустой коммит не проходит `paths:`-фильтр workflow — retrigger только реальной правкой файла под фильтр.

1. **BBD:** добирать нечего — их60-строчный корпус = ровно наши16 опций (полное покрытие); у них нет собственного allowlist, наш typed-гейт строже их free-text.
2. **DPIMech:** все их shipping-стратегии bye_dpi ⊂ наши16 — потерь нет. Их добавки — operational-флаги; **единственный concrete high-ROI — `-c 4096`** (дефолт512 исчерпывается «через часы» — их же комментарий). Второй по списку — уже согласованный `-Y`. Всё остальное: YAGNI / уже покрыто нашими механизмами / отложено в I06.
3. **Timing/RST (`-Z/-z/-0`)** не даёт ни BBD, ни DPIMech — оставляем осознанно неподдерживаемыми (как и `-l`-файлы, `-P` и пр.).

## 4. Решения по импорту (2026-12-12, подтверждены пользователем)

**Очередь:** после device-отчёта STEP-I05-3.2 → **слот A (skip_now)** → **слот B (область стратегии)**, подряд. `-Y` — вернуться к отложенному решению после 3.2 (новое доказательство: 2 из 9 комьюнити-примеров используют `-Y`).

**Слот A — частичная совместимость (skip + warning):**
- неизвестные опции → skip по **arity-таблице всех 52 опций движка** (значение съедается парой: `-V853`/`-V 853`, у `-Y` сосед не жрётся) + warning «флаги X, Y не поддерживаются и пропущены» → `preset.warnings` (канал уже в notices `MainActivity:944` и в provenance JSON);
- мусор/комментарии на позиции опции («Обход чисто DNS over TLS») → skip + warn, не reject;
- tokenizer: join `\`+newline (многострочный ввод), **кавычки `"`/`'` = группировка** (снимаются; нужны для `-H:"a b c"` и `-n "…"`, по прямому указанию пользователя), запрет `; | & $ `` ` остаётся, backslash — литерал (убран из бана метасимволов);
- `-H` в слоте A → жёсткий reject с подсказкой (область — из слота B); INV4-файловые пути → reject; skipped-токены инертны (не доходят до движка) — INV4-линия для v1 саморазрешается;
- `{sni}`-формы, лимиты, capability-gate `-S` — без изменений.

**Слот B — область стратегии (упрощённый дизайн пользователя):**
- **отдельный контейнер доменов**: все значения `-H` (inline `:…`, кавычки сняты; форма без `:` = файл → INV4-reject) → один `ByedpiHostlist` на стратегию (валидация/капы 256/16К переиспользуем), union всех `-H`;
- **«всегда включена»**: при наличии применяется ко всем группам стратегии **вместо** сессионного hostlist (сессионный выбор для этой стратегии игнорируется); без `-H` — сессия как сегодня;
- **«оценивается отдельно, ничего не протечёт»**: свой хеш области (по доменам стратегии) для `PoolProfileKey`/feedback/ladder-cursor (`PoolLadderPort:25`)/conflict-check CT-I05-3.2; домены стратегии не попадают в `DomainSetStore` сессии и наоборот; notice «область стратегии: N доменов»;
- **последствие упрощения (согласено):** пер-групповой `-H` не делается — в примере №5 все группы получают union-область → youtube-домен выберет первую группу (ytimg-операцыи) — per-site разделение сглаживается. Если точность понадобится — B2: per-group hostlist в `ByeDpiGroup` (движок поддерживает: `dp->hosts` принадлежит группе, `extend.c find_dp` проверяет hosts каждой группы по порядку).
