# Ревью планов I05 перед написанием кода: сверка с апстримом zapret и ByeDPI

**Дата:** 2026-12-10 (редакция 2 — после сверки с независимым аудитом `I05-SOURCE-AUDIT-FINDINGS-2026-12-10`, см. §8)
**Ветка / HEAD:** `arena/b475b162-test` @ `6ea83a6` (shallow, 1 commit); собственный коммит ревью `6afa90f`
**Тип:** план-ревью (docs review). Доказательств уровня device здесь не создаётся; host-гейты запускались (см. §8).

**Уровни доказательности использованных источников:**
- **ИСХОДНИКИ ДВИЖКА ПРОЧИТАНЫ** — закреплённый ByeDPI `e2684772` (`app/src/main/cpp/byedpi/`: `params.h`, `main.c`, `desync.c`, `extend.c`, `proxy.c`, `mpool.c`, `Makefile`).
- **АПСТРИМ-ДОКУМЕНТАЦИЯ ПРОЧИТАНА** — README `hufrea/byedpi` и README `bol-van/zapret` (получены 2026-12-10).
- **ПЛАНЫ ПРОЧИТАНЫ** — `roadmap.md`, `increment-05`, `increment-06`, `invariants-and-contracts.md`, `open-questions.md` (Q50–Q55 + сводная таблица), `strategy-adaptation-telemetry-and-candidates.md`, `research-strategy-engines-and-technology.md` §10–§11, приложенный `research-dpimech-android.md`.
- **DPIMech-ДОК СВЕРЕН ВЫБОРОЧНО** — 2 ключевых утверждения перепроверены по API GitHub на зафиксированном snapshot (см. §4).
- Сборка/запуск не выполнялись; JVM/Instrumentation/Device gates **NOT RUN**.

---

## 0. Вердикт

**Планы в текущем виде не готовы к написанию кода: блокируют не технические детали, а расхождения самих планов.**

1. **В репозитории сосуществуют две несовместимые версии I05.** Файл инкремента (авторитетный по скиллу) — «Composable Domain Lists, Strategy Pool, Quick Feedback & Shadow Telemetry» (3 слайса, routing/lab/search отложены в I06). Roadmap, INV1, сводная таблица Q50–Q55, `strategy-adaptation-…` и приложенный research-док описывают другую версию — «Per-App Routing, Isolated Candidate Lab, Strategy Search & Auto-Recovery» (слайсы 1…5, CT-I05-4.x/5.x). Артефакт `strategy-adaptation-docs-only.patch` в корне — третья, промежуточная версия, и **к дереву не применяется**.
2. **Отложенные из I05 функции не закреплены ни за одним инкрементом:** per-app routing (Q51 «deferred to I06»), изолированный lab (`127.0.0.1:1081`), `DpiStrategyGenerator` (Q55) объявлены отложенными в I06, но файл I06 их не содержит. INV1 при этом нормативно утверждает: «I05 adds whole-app routing selection».
3. **Статусы Q50/Q51/Q54 противоречат сами себе внутри `open-questions.md`** (сводная таблица — OPEN, развёрнутые секции — DECIDED/DEFERRED), и такие же противоречия между roadmap, strategy-доком и секциями.
4. Технически против апстрима найдены **блокер контракта CT-I05-2.4 (white-SNI vs INV4 `{sni}`)** и **три не прописанных в планах свойства `--hosts`/UDP закреплённого движка** (см. §3), которые прямо меняют поведение Slice 1/2.

5. **(добавлено после §8) CI-гейт красный уже на baseline:** обязательный шаг `Test Android acceptance runner harness` падает в каждом из последних 6 ранов `Android CI` (напр. run `48332586390`), и те же assert'ы падают локально. Причина — устаревшие ожидания API 37 / меток workflow / имени файла I06 в host-тестах (F-11). JVM-гейт не доходит до Gradle.
6. **(добавлено после §8) Два подтверждённых код-дефекта существующего I02-flow:** F-01 (нет терминальной ветки для кандидата в `ACTIVE` после смерти движка) и F-02 (журнал восстановления не типизирован: битый журнал ≡ «baseline не работал») — оба подтверждены по исходникам (§8).

**Рекомендация:** сначала зафиксировать авторитетную версию I05 и синхронизировать документы (чеклист §6), затем писать код. Из текущих слайсов **Slice 1 (DomainSetStore) можно начинать после правок T2–T5 и решения по F-05**; **Slice 2 заблокирован до переписывания CT-I05-2.4** (T1); Slice 3 (shadow telemetry) можно начинать после политики T6 и учёта F-07. Параллельно и независимо от I05 — починить красный CI (F-11).

---

## 1. Как работает апстрим (граундинг для ревью)

### 1.1 zapret (bol-van/zapret)

**Архитектура.** Три инструмента: `nfqws` — модификатор пакетов через NFQUEUE (нужен root + iptables/nftables; в README прямо: «Без рута забудьте про nfqws и tpws в режиме transparent proxy»), `tpws` — TCP-стримовый прокси (прозрачный или `--socks`), `winws` — Windows. Работает на уровне пакетов (nfqws) или TCP-потока (tpws); оба перехватывают трафик firewall-правилами и применяют «дурилку» (desync) к исходящему потоку.

**Модели DPI, которые объясняют методологию.** Пассивный DPI читает поток и инжектит RST/redirect; цель — **не допустить срабатывания триггера**, а не бороться с последствиями. Активный DPI (ТСПУ) дропает пакеты по критериям, включая целые TCP-потоки. Отсюда семейство атак: размытие сигнатуры сегментацией (`multisplit`, `multidisorder`), подмена заголовков (`--hostcase`, `--methodeol`, `--domcase`), фейки до/вместо оригинала (`fake`, `fakedsplit`, `hostfakesplit`, `fakeddisorder`), перекрытие sequence (`seqovl`), IP-фрагментация, `synack`/`syndata` (TCB turnaround / данные в SYN), `udplen`/`tamper` для UDP.

**Фазы.** 0 — установление соединения (synack/syndata/wsize/wssize; на этой фазе hostlist не действует, кроме ipcache-hostname); 1 — отправка до оригинала (`fake`, `rst`); 2 — модификация оригинала (`fakedsplit`, `ipfrag2`). Режимы комбинируются до трёх в `--dpi-desync` в порядке фаз.

**Ключевые уточняющие опции:** `--dpi-desync-autottl` (автоподбор TTL, чтобы фейк умер до сервера, но прошёл DPI; есть кэш хопов `--ipcache-lifetime`), `--dpi-desync-fooling=md5sig,badseq,badsum,datanoack,ts,…` (чтобы фейк не дошёл/не сломал сервер), `--dpi-desync-repeats`, `--dpi-desync-cutoff/start`, маркеры позиций `1,midsld,sniext+1,endhost-2,method+2`, `--dpi-desync-fake-tls-mod=rnd,rndsni,sni=,dupsid,padencap`, `--dpi-desync-skip-nosni=1` (по умолчанию — без SNI не дурим).

**Списки хостов.** `--hostlist` (include) + `--hostlist-exclude`; поддомены учитываются автоматически (`ru` ≡ `*.ru`, `^` отключает); **пустой include-лист = отсутствие листа = дурится всё**; хост извлекается из HTTP `Host:`, TLS SNI **и расшифрованного QUIC Initial**; листы include/exclude, gzip, авто-перечитка. Отдельный режим `--hostlist-auto` (autohostlist): эвристики «похоже на блокировку» — ≥3 ретрансмиссий первого запроса, RST на первый запрос, redirect на чужой 2LD в пределах 60 с, счётчик сброса при успешном ответе; ложные срабатывания вычищаются вручную через exclude.

**Мультистратегии.** Профили через `--new`, выбор первого совпадшего: жёсткие фильтры (L3/порты/ipset) доступны на фазе 0, мягкие (hostlist/L7) — после первого пакета; в конце цепочки пустой профиль 0 (catch-all). Профиль может смениться «на лету» при выяснении хоста/L7. Есть явный.WARNING: копировать выводы blockcheck в множество профилей без понимания — путь к «каше».

**Методология подбора (blockcheck.sh).** Сначала DNS-подмена (→ смена резолвера/DoH), затем `quick|standard|force` уровни сканирования по нескольким доменам; `REPEATS` — тест считается успешным, только если **все** попытки прошли (нестабильность из-за балансировки/нескольких DPI); autottl требует тестов на многих доменах и на части провайдеров «просто хаос»; **стратегии Wi-Fi и сотового оператора почти всегда разные**, при переносе правил на телефон TTL уменьшают на 1.

**Android-граница zapret.** Без root: только `tpws --socks`; nfqws на стоковых ядрах требует рута/iptables; ipset в стоковых ядрах нет. Т.е. выбор ByeDPI как движка для ByeZapret — это выбор tpws-socks-аналога, а не nfqws.

### 1.2 ByeDPI (hufrea/byedpi, pinned `e2684772`, VERSION `17.3`)

Бинарь апстрима называется **`ciadpi`** (`Makefile: TARGET = ciadpi`) — термин «ciadpi» в CT-I05-2.4 корректен и не является заимствованием из DPIMech.

**Модель.** Локальный SOCKS5/SOCKS4/HTTP/transparent-прокси (`MODE_*` в `params.h`); на TCP-соединении строится цепочка `desync()` (`desync.c:520`), которая режет/порядково отправляет данные первого запроса. Операции: `DESYNC_SPLIT/DISORDER/OOB/DISOOB/FAKE` (флаги `-s/-d/-o/-q/-f`), `-r` TLS-record, `-M` HTTP-модификаторы, `-m` TLS minor, `-t` TTL фейка (default 8), `-O` fake-offset, `-l` кастомный фейк, `-Q r,o,m<size>` (rand/orig/size), `-n` fake-SNI, `-e` OOB-символ, `-S` md5sig (ifdef `__linux__`), `-Y` drop-SACK (ifdef `__linux__`), `-a` UDP fakes, `-R` round, `-g` def-ttl, `-T/-W` таймауты, `-F` TFO.

**Скоуп по хостам (`-H`).** `parse_hosts` (`main.c:318`) принимает строки через space/CR/LF, **отбрасывает записи с заглавными буквами** (наш `ByedpiHostlist` уже приводит к lowercase — корректно), без wildcard/CIDR/комментариев. Матчинг — `host_cmp` (`mpool.c`): сравнение с конца с границей метки ⇒ **суффикс с точкой: запись `youtube.com` матчит `www.youtube.com`, но не `googlevideo.com`** — аналог поддоменного правила zapret. Хост берётся из TLS SNI или HTTP Host (`check_host` → `parse_tls`/`parse_http`); **QUIC не парсится**.

**Семантика «вне списка» (важно для DomainSet-обещания).** В `find_dp` (`extend.c:557`) группа с `-H` пропускается, если хост не совпал; после парсинга аргументов, если **все** группы имеют фильтр (`all_limited`, `main.c:760/1323`), движок **добавляет пустую catch-all группу** ⇒ несписанный хост проходит **без десинка, а не дропается**. Соединение при этом устанавливается до получения ClientHello (`delay_conn` включается только опцией `-C` out-proxy, `main.c:1300`), а скоупинг применяется при первом пакете данных в `setup_conn`. Без SNI/Host хост неизвестен → тоже catch-all → без десинка (аналог zapret `skip-nosni`).

**`-A` группы и встроенный авто-фейловер (в планах не упомянут!).** Опция `-A` (`main.c:874+`) создаёт связанную группу `desync_params` (`add_group`, лимит 64 группы); в группе задаются триггеры детекта `t`=torst, `r`=HTTP redirect, `s`=TLS-ошибка, `c`=connect-fail, `n`=без детекта, `p=` приоритет. Дальше движок сам:
- `on_trigger` (`extend.c:349`) при детекте увеличивает `fail_count`, пишет **пер-IP кэш** (`cache_add`, TTL `-u`, дамп `-y`, merge `/`), ищет следующую непробованную группу с подходящим триггером и может переподключить соединение (`-L onreconn|noreconn|sort`; `AUTO_SORT` меняет порядок групп через `swop_groups` по `pri`);
- `find_dp` при новом соединении обходит группы и выбирает первую подходящую по `l34/proto/hosts` и `client->detect` (детект-группы доступны только после срабатывания);
- вызовы `on_torst/on_fin/on_connerr` вешаются на ошибки сокета (`handle_err`: ECONNRESET/REFUSED/ETIMEDOUT/EHOSTUNREACH).

**Семантика `-A n` vs `-A t,…`:** группа с триггером — реактивный fallback после блокировки; группа **без** триггера — обычная «узкая» группа, выбираемая фильтром (примерно как профиль `--new` в zapret). Импортёр называет оба случая `FallbackTrigger` — модель семантически смешивает два разных механизма (см. T6).

**UDP.** `udp_hook` (`extend.c:812`) выбирает группу **только по `check_l34` (proto/порт/ipset) — проверки `-H`/хостов там НЕТ**, и `desync_udp` (`desync.c:706`) рассылает `udp_fake_count` фейков по всем UDP-потокам первой совпавшей группы. **Скоуп по доменам на UDP/QUIC отсутствует.**

**Раунды.** `check_round` по умолчанию (`rounds={0,0}`) ⇒ десинк применяется **только к первому запросу** соединения (`r <= 1`); keep-alive запросы идут сырыми (`tcp_send_hook`, `extend.c:706`).

**Фейк-SNI.** `-n` принимает повторяемые значения (`fake_sni_list`, `main.c:1150`), в `get_tcp_fake` выбирается `sni_list[rand() % count]` на каждый фейк (`desync.c:132`), плюс рандомизация `?/#/*` внутри строки. `msize<0` = «размер реального пакета + msize» с клампом (`desync.c:136-142`); диапазона `n:m` в pinned нет.

**Валидатор.** JNI-адаптер по контракту `UPSTREAM.md` вызывает только `parse_args()` — не `main()/init()/run()` — это уже зафиксировано и правильно.

### 1.3 Что из zapret переносимо, а что нет

| Переносимо (методология) | НЕ переносимо (пакетный уровень nfqws) |
|---|---|
| Философия «не дать триггеру сработать», а не чистить последствия | `autottl`/`orig-ttl`/`dup-ttl` и кэш хопов (в proxy нет контроля TTL пакетов; есть только TTL **фейка** `-t`) |
| Хост-листы include/exclude, поддомены, пустой include = всё, exclude-компенсация | `badseq/badsum/datanoack/ts/…` fooling, seqovl, IP-фрагментация, `synack/syndata`, `wssize/wsize`, `dup`, `rst/rstack` |
| target/control идея, повторы «все попытки», быстрый DNS-чек, уровни сканирования (blockcheck) | Мультипрофильность с phase-0 фильтрацией по ipset/портам на уровне пакетов |
| Разделение стратегий Wi-Fi/сотовый, пер-провайдерная калибровка TTL | QUIC-hostlist (zapret расшифровывает Initial; byedpi — нет) |
| Осторожность с auto-списками (ложные срабатывания), WARNING про «кашу» профилей | `--hostlist-auto` как в zapret (нужен входящий трафик и переписывание файла) |

**Вывод для CT-I05-2.1:** сид-пресеты必须 быть **byedpi-нативными** (корпуса ByeByeDPI/`proxytest_strategies.list` — уже проаудированы в `research-strategy-engines-and-technology.md` §11: 120/120 строк дошли до парсера). Формулировка README проекта «hostlist/strategy methodology из zapret» корректна только для методологии; флаги zapret в импортёр не попадут и не должны попадать. Формулировка roadmap «byedpi 17.3+» → фактически ровно `17.3` (`main.c:32`).

---

## 2. Блокирующие расхождения самих планов

### F1. Две несовместимые версии I05 (БЛОКЕР)

| Источник | Что утверждает о I05 |
|---|---|
| `increments/increment-05-…md` (файл-спека, H1) | Domain Lists + Strategy Pool/Ladder + Feedback + Shadow Telemetry; **«Deferred to I06»**: lab `1081`, `DpiStrategyGenerator` (Q55), per-app routing (Q51–Q53) |
| `roadmap.md`: constraints | «**I05 owns V1 per-app routing controls**» |
| `roadmap.md`: таблица инкрементов | «Per-app TUN routing, capability-aware candidate lab/search, monitor and recovery» |
| `roadmap.md`: «Active increment: I05» | lab `1081` обязателен, «I05 must close Q50–Q54 gates before dependent slices» |
| `invariants-and-contracts.md` INV1 (норматив) | «**I05 adds whole-app routing selection**» |
| `strategy-adaptation-…md` §1 | «Per-app routing **перенесён в I05** как основная пользовательская функция» |
| `open-questions.md` Q51 (секция) | «**DEFERRED TO I06** (2026-12-01)» |
| `open-questions.md` Q50–Q55 (Affected) | ссылаются на `CT-I05-2.1–2.4`, `CT-I05-3.1/.2`, `CT-I05-4.1–4.3`, `CT-I05-5.1/.2` — **контрактов 4.x/5.x в текущем increment-05 нет** |
| `increment-06-…md` | **не содержит** ни routing, ни lab, ни generator (только settings/lifecycle/update) |
| `strategy-adaptation-docs-only.patch` (корень) | промежуточная версия («Per-App Routing, Isolated Candidate Lab, …», слайсы 1…5), внутри — ремарка «routing is the first I05 user-facing slice … **not deferred to I06**» (т.е. зафиксировано пожелание пользователя держать routing в I05); **патч к дереву не применяется** (`git apply --check` — fail по всем файлам) |

Последствия для кода прямо сейчас:
- Нельзя понять, писать ли `AppRouteSelectionStore`/`AppRoute…` слайс в I05 или ждать I06 — **два взаимоисключающих указания** (INV1+roadmap vs increment+Q51).
- `Q50/Q54/Q55` ссылаются на несуществующие в текущем файле контракты; `CT-I05-3.1` в текущем increment — это `DpiTelemetryJournal`, а в Q55 — «candidate generation»: **коллизия ID с другой семантикой** (нарушает правило реестра «one TEST-ID → one CT»).
- Roadmap completion criteria №1/№4 требуют per-app routing в воротах I02–I05 — при отложении в I06 критерии нужно переписать.

**Варианты решения (нужен ответ пользователя):**
- **(A) Подтвердить текущий increment-05 (сузившийся V1: DomainSets + лестница + feedback + shadow-telemetry)** → синхронизировать roadmap (строка таблицы, constraints, active-секцию), INV1 («I05» → «I06»), сводную таблицу Q, статусы strategy-дока; **добавить routing/lab/generator явными слайсами в I06** (сейчас они там не значатся); переадресовать affected-CT в Q50–Q55.
- **(B) Вернуть I05 к версии из патча (routing = первый слайс, lab/search/monitor в I05)** → тогда переписать increment-05 заново (он сейчас — другая версия), синхронизировать Q51-секцию (DEFERRED → OPEN) и оставить roadmap/INV1 как есть.

До выбора (A)/(B) любой код по routing/lab — писать нельзя (скилл: «Stop… if an existing blocking question (Q#) remains unresolved»).

### F2. Противоречия статусов Q50/Q51/Q54 внутри одного файла и между документами

| Вопрос | Сводная таблица `open-questions.md` (строки 16/17/20) | Развёрнутая секция того же файла | `roadmap.md` | `strategy-adaptation-…` §9 |
|---|---|---|---|---|
| Q50 | **OPEN** — «user confirmation required» | **DECIDED (2026-12-01)**, рекомендация (B) | «remains **open for user confirmation**» / «Q50–Q54 open» | **OPEN** |
| Q51 | **OPEN** — «user choice required» | **DEFERRED TO I06** | «Q51–Q53 cover per-app routing… [в I05]» | «перенесён в I05», OPEN |
| Q54 | **OPEN** | **DECIDED FOR V1 + RESEARCH REQUIRED** | «Q54 covers the production-health signal» (в I05) | **OPEN** |

Это не стилистическая разница: от статуса зависит, что **разрешено писать**. Текущий increment-05 последовательно следует развёрнутым секциям (ladder-switch = V1 по Q50-DECIDED, shadow telemetry = V1 по Q54-DECIDED), но roadmap и strategy-док разрешают/требуют больше (lab, авто-допуск «после подтверждения»). Нужно выбрать одну линию и привести к ней все четыре документа + сводную таблицу.

Дополнения из сверки с аудитом (§8, F-09): **Q34/Q35** авторизуют только ручной временный candidate-тест с точным восстановлением — они не авторизуют лестницу, автоматически коммитящую кандидата в production (это отдельный вопрос Q50 как исключение из Q3); **Q36** (порядок Stop Proxy) не регулирует поведение TUN во время candidate-окна — политика «candidate × активный VPN» не закрыта ни одним Q и вынесена в вопрос Q3 ниже/в §8.

### F3. Артефакт-патч в корне репозитория

`strategy-adaptation-docs-only.patch` (954 строки, 10 Dec 09:54, «docs(i05): consolidate strategy adaptation design») — отслеживается git, лежит в корне, **не применяется** и содержит устаревшую версию планов. Риск: кто-то (агент или человек) применит его вслепую и откатит состояние. Действие: перенести в `notes/` как исторический артефакт с пометкой superseded или удалить; в корне он нарушает дух правила скилла про артефакты.

### F4. Статус I02

`increment-02` frontmatter: `status: BLOCKED`; roadmap-таблица: `IMPLEMENTED (device gate & refactor folded into I03)`. Приложенный research-док ссылается на BLOCKED (точно по файлу), roadmap — на IMPLEMENTED. Синхронизировать frontmatter I02 с фактическим состоянием (folded into I03/I04 закрыты), иначе каждый новый док будет цитировать разное.

---

## 3. Технические находки против апстрима (все — по исходникам pinned `e2684772`)

### T1. БЛОКЕР: CT-I05-2.4 (white-SNI) противоречит INV4 и принятому решению §11.5

- **INV4 (норматив):** «Only the exact `{sni}` placeholder is admitted and it must bind to an explicitly validated **target hostname** at test time».
- **Принятый direction (§11.5 research-дока):** «Resolve only the exact `{sni}` token using a separately validated **test target hostname**».
- **CT-I05-2.4 (текущий increment, строка 96):** «Strategies using `{sni}` fake-SNI templates resolve from a validated Kotlin **white-SNI list (default `google.com`)**… repeated `--fake-sni <host>` flags».

Три текста дают три разных смысла `{sni}`: (1) = реальный SNI цели, (2) = белый список. Семантически это противоположности: fake с SNI = реальному (заблокированному) домену — «same-SNI fake», white-SNI (`google.com`, у zapret по умолчанию `www.iana.org`) — «белый» фейк. Направление white-SNI **технически здравое** (стандарт zapret, отсекает «фейк с заблокированным SNI → RST от DPI»), но контракт как написан — невыполним без нарушения INV4.

Дополнительные факты для переписывания контракта:
- Движок принимает **литеральные** `-n` значения и повторяет их (`main.c:1150`), выбирая `rand()%count` на каждый фейк (`desync.c:132`); `?/#/*` рандомизация внутри строки тоже поддержана.
- **Импортёр (`ByedpiCliImporter`) сегодня отклоняет любой литерал** и принимает только `{sni}` → реализация CT-I05-2.4 требует **явного расширения импортёра** (новая операция `FakeSniWhite(list)` + валидация «не входит в активный RuntimeScope, не равен target» + RED-тесты) — этого в STEP-I05-2.1 нет.
- Валидация «white ∉ активный DomainSet» — правильная; уточнить, что матчинг нужно делать той же `host_cmp`-семантикой (суффикс с границей), иначе `google.com` не отсечёт `www.google.com`-варианты и т.п.
- Термин «ciadpi» в контракте **корректен** (бинарь апстрима) — оставить, но в коде классы проекта остаются `Byedpi*`.

**Вывод:** до переписывания CT-I05-2.4 (и, вероятно, точечной правки INV4 — «`{sni}` = target; литеральный white-SNI допускается как отдельная типизированная операция») Slice 2 не начинать.

### T2. Семантика `--hosts` — что подтверждено и что не прописано в планах

Подтверждено кодом и **поддерживает** обещание «вне DomainSet — без десинка, но в TUN»:
- суффикс-матчинг с границой метки (поддомены входят автоматически);
- несписанные TCP TLS/HTTP-хосты уходят в пустую catch-all группу → сырой проход;
- без SNI/Host → сырой проход.

Не прописано в Slice 1, но必须 быть в CT/EDGE:
1. **Пустой DomainSet = десинк ВСЕГО трафика.** При пустом hostlist `toNativeArgv` не эмитит `--hosts` вовсе (зафиксировано тестом `emptyHostlistPreservesStrategyArgvAndCanonicalEmptyList`) — это дословно та же ловушка, что описана у zapret («пустой include = нет ограничения»). UX «пользователь снял все чекбоксы» должен быть определён: блокировать запуск, подставлять сентинел-домен или честно показывать «обрабатывается весь трафик». Сейчас в контрактах CT-I05-1.1/1.2 — ничего.
2. **Матчинг только по TLS SNI / HTTP Host.** QUIC/UDP и не-TLS/не-HTTP трафик в `--hosts` не попадают (см. T3); eSNI/ECH-соединения тоже уйдут в сырой проход — это нормально (аналог `skip-nosni`), но должно быть явно задокументировано как ограничение RuntimeScope.
3. **`excludeDomains` — только compile-time.** В движке exclude-листа нет (есть `-H` и `-j`); контракт уже говорит «union minus excludes» — ок, но надо не подавать исключения как будто они повлияют на движок.

### T3. UDP/QUIC не скоупится DomainSet (пробел в планах)

`udp_hook` выбирает группу без проверки хостов, `desync_udp` шлёт фейки по всем UDP. Практическое следствие: **пресет с `-a` (udp-fake) в скоупленном профиле будет фейкать весь UDP трафик TUN** (QUIC других приложений, DNS-over-UDP, VoIP) — при том что пресет-корпуса ByeByeDPI содержат `-a` (§11: «lists also contain `-a` UDP fake count»). Варианты для плана: (а) запретить `-a` в пресетах DomainSet-скоупа (валидация импортёра/пула); (б) включать `-U` (deny UDP association) и честно сказать, что QUIC отключается и приложения падают на TCP; (в) принять «UDP фейкается глобально» как документированное поведение. Решение должно быть в Slice 1/2 EDGE, сейчас его нет.

### T4. Ёмкость: лимиты разъезжаются на порядок

- `ByedpiHostlist`: `MAX_ENTRIES = 256`, `MAX_INPUT_CHARS = 16_384`.
- `ByedpiConfiguration`: `MAX_NATIVE_ARGUMENTS = 128`, `MAX_NATIVE_ARGUMENT_CHARS = 4096` (суммарно по argv, hostlist считается строкой до ~16 КБ).
- Тест `rejectsCompositionThatExceedsNativeArgumentTransportLimit` подтверждает: ~80 доменов × ~57 символов → `require()` бросает `IllegalArgumentException`; UI это ловит (`MainActivity` try/catch), но **лимиты не согласованы**: parse принимает то, что compose отвергнет.

Slice 1 добавляет 5 групп из v2fly/opencck — типичные списки YouTube/Cloudflare легко превышают 256 записей и 4 КБ. Требуется: единая capacity-политика (поднять лимиты осознанно + INV4-тесты, или ужать курирование групп), типизированная ошибка **на шаге diff-preview**, а не на шаге запуска. `MAX_ENTRIES=256` при `host_cmp`-дереве — не проблема для движка (in-memory kavl), ограничение наше собственное.

### T5. Раунды и первый запрос

По умолчанию десинк применяется только к **первому запросу** соединения (`-R` default). Для evaluator (Slice 2/будущий lab) это означает: повторный запрос в одном keep-alive соединении пойдёт сырым и даст «ложный» результат, если проба переиспользует соединение. Пробы должны открывать свежее соединение на попытку (или явно задавать `-R`). В планах нигде не зафиксировано.

### T6. Встроенный авто-фейловер движка vs лестница/телеметрия (пробел в планах)

У движка есть собственный «auto-pick»: `-A`-группы с триггерами, пер-IP кэш (`-u/-y/`), `-L` сортировка по `pri`, `fail_count`, авто-reconnect. Импортёр **разрешает** `--auto` с триггерами (23/60 корпусных строк — §11). Если seeded-пресеты содержат триггерные группы, то:
- эффективная стратегия будет **меняться внутри движка per-IP** без ведома `DpiTelemetryJournal` → корреляция `sessionRunId ↔ strategyId` (Slice 3, CT-I05-3.1) станет ложной;
- «Следующая стратегия» (лестница) и `last-good` начнут спорить с `fail_count/pri` движка;
- лабораторные A/B-прогоны (будущие) станут недетерминированными.

Импортёр уже блокирует `-u/-y/-L` (нет в `longToShort`), но не блокирует `-A`-триггеры. **Нужна явная политика V1:** «пресеты пула — одногруппные (или только filter-группы `-A n`), без детект-триггеров и без кэша; авто-фейловер движка выключен; лестница — единственный механизм переключения». Заодно уточнить модель импортёра: `FallbackTrigger.NONE` — это не fallback, а filter-scoped группа (как `--new` в zapret); сейчас имя типа вводит в заблуждение.

### T7. TTL/фейки: переносимость между сетями

Фейк по умолчанию TTL=8 (`-t`); zapret предупреждает, что TTL-стратегии провайдер-специфичны («на третьих — полный хаос», при переносе на телефон «уменьшить TTL на 1»). Уже заложен ключ `(networkType, …)` в пуле (CT-I05-2.1) — правильно; дополнительно: TTL должен быть **редактируемым параметром профиля** (roadmap требует editable knobs — выполнить именно для `-t`), а сид-приоритет — split/disorder, где фейк-TTL не критичен. `-S`/`-Y` остаются capability-gated (TCP_MD5SIG на Android-ядрах часто недоступен) — механизм `requiredCapabilities` уже есть, сохранить.

### T8. Формулировка roadmap про `-Q msize` (неточность)

Roadmap (deferred item) требует при порте из `romanvht/ByeByeDPI#45` «исправить upstream-баг: одиночный отрицательный `msize=-100` не должен случайно рандомизировать `[-100..0]`». В **закреплённом** 17.3 бага такого нет: `msize=<int>` парсится (`main.c:1132`), отрицательное значение = «размер реального пакета + msize» (`desync.c:136-142`); диапазона `n:m` в pinned вообще нет — он придёт вместе с PR #45. Формулировку надо привязать к коду PR («при порте диапазонной формы ввести `has_fake_tls_size_max`»), иначе кто-то «починит» несуществующий баг в движке. Импортёр сегодня reject-ит `msize` (`parseFakeTlsModifiers` → только `r|o`) — это согласовано с «deferred до I06».

### T9. Прочее (мелкое, но к исправлению)

- **8–12 vs 16:** Goal/Scope/INTENT increment-05 говорят «8–12 audited presets», `CT-I05-2.1` — «**16** audited». Одно число в контракте.
- Roadmap «byedpi 17.3+» → `17.3` (`main.c:32`).
- Ссылка roadmap на `VpnModeService.kt:256` (`addDnsServer(HevVpnConfig.IPV4_DNS)`) и `HevVpnConfig.IPV4_DNS=10.203.0.2` — **проверено, корректно**.
- `ByedpiValidatorService` вызывает только `parse_args()` (UPSTREAM.md) — соответствует INV4; в STEP-I05-2.x держать это как есть.

---

## 4. Проверка приложенного `research-dpimech-android.md`

**Общее качество — высокое:** фиксированный snapshot, честные метки (КОД ПРОСМОТРЕН / ТЕСТ В ИСХОДНИКАХ / НЕ ПРОВЕРЯЛОСЬ), явный отказ «не разрешает auto-switch», корректный тезис «ценно проверять контракты, а не копировать реализацию», верное предупреждение о разном SHA ByeDPI.

**Подтверждено перепроверкой (api.github.com @ `6b25a094`):**
1. `.gitmodules` → `native/byedpi` = hufrea/byedpi; gitlink SHA в дереве: **`97bdf6b4735ae0d004bed76aee4af0372cd55ab7`**, HEV = `d9dca26c7ad0e494492244f0309e80ee583e739e` — утверждение про расхождение с нашим `e2684772` **верно**.
2. `LabRunner.checkSites()`: таймер `System.nanoTime()` оборачивает вызов `opens()`; `SiteCheck.measure()` читает тело до EOF/`bodySample = 16*1024` и возвращает отметку handshake только если прочитано >0 байт — вывод дока про **ложный `avgMs` (не TTFB, а полное завершение короткой пробы)** **верен**. Следствие для наших планов: не тащить `avgMs`-стиль метрику в будущий evaluator — уже покрыто нашими typed-outcome контрактами, но док это подтверждает независимо.

**Что в доке устарело/неточно:**
1. **Слайсы I05 (Slice 1 RuntimeScope/ProbeSet, Slice 2 Lab, Slice 5 routing) соответствуют версии планов из патча, а не текущему increment-05** (3 слайса, lab/routing отложены). Вся ROI-таблица §5 замаплена на несуществующие слайсы — перед использованием её нужно пере-базировать (см. F1).
2. Формулировка про «несогласованность по Q52» (I02 говорит исключать, Q52 открыт) — слегка преувеличена: INV1 уже содержит согласованную позицию (исключение — текущий default, override — открытый Q52, рекомендация A = hard-exclude в V1). Реальное несогласование вокруг Q52 — другое: статус routing (F1/F2).
3. Статус «I02 BLOCKED» — точен по frontmatter файла, но противоречит roadmap-таблице (F4).

**Что из дока брать / не брать** — выводы ROI-таблицы в целом разумны и совместимы с текущим increment-05: брать (UX-паттерн source/origin-badge уже у нас в provenance; per-site отчёт — только как отдельный UX-шаг после evaluator; quick-check поверх evaluator), не брать (per-site production-стратегии, произвольные feed'ы, provider lookup/auto-switch, полный DNS/QUIC) — всё это уже в «C/D» у дока и не конфликтует с планом. **Явного разрешения на auto-switch док не даёт — это остаётся за Q50.**

**Ре-база ROI-таблицы на принятую версию (2026-12-10):** все ссылки дока на «I05 Slice 5 (routing)», «I05 Slice 2 (lab)» и «I05 search/monitor» читать как **I06** — с возвратом increment-05 v4 эти функции закреплены в отложённом скоупе I06; сами ROI-выводы (A = уже предусмотрено и т.д.) от этого не меняются, меняется только номер инкремента-владельца.

---

## 5. Что уже есть в репо (не повторять при реализации)

- `research-strategy-engines-and-technology.md` §10–§11: CLI-смоук на pinned SHA (120/120 строк корпусов дошли до bind), грамматика модификаторов/знаковых смещений, `md5sig` capability-gate, лицензионный аудит корпусов, принятый conversion contract (в т.ч. `{sni}` → target hostname — что и делает T1 конфликтом).
- `research-byebyedpi-wiki-and-pr45.md`: макросы `{list:…}` BBD → отложены в I06.
- Импортёр/валидатор/hostlist-код уже реализуют значительную часть INV4 (typed AST, canonical JSON, caps, `parse_args`-only validation, inline `:str` hostlist без файловых путей).
- `ByedpiConfigurationTest` покрывает: повтор hostlist в каждой группе, отказ при переполнении argv, пустой hostlist.

---

## 6. Чеклист: что починить ДО написания кода

**Статус на конец фазы планов (2026-12-10, коммиты `6afa90f`…`d454a10`+):** п.1–9, 14–16 **выполнены** (v4-синхронизация, Q-статусы, CT-I05-2.4 two-forms + INV4, empty-set/UDP/exclude решения, capacity caps, single-group пресеты, 8–12, T8-коррекция, T5 перенесён в I06-lab, F-03/F-05/F-07/F-08 закрыты, F3-патч удалён, F4 I02 → IMPLEMENTED, ledger E310/E311).

**Статус фазы CI (2026-12-10):** п.10 **выполнен** — коммиты `5e6365d` (API-35 assert'ы, трёх-вариантная метка джобы в workflow, имя файла I06, rename `test_apk_prebuild_runs_before_emulator_startup`, docstring `run_vpn_acceptance_mutations.py`), `cf0f3d3` (env-изоляция push-тестов `test_android_log_publisher` от ambient `CI`/`GITHUB_ACTIONS` — паблишер в CI штатно пропускает push), `15e2ce8` (комментарий к метке). **Первый зелёный `Android CI` после6 красных: run `48756735978` — все шаги ✓ (harness×7, JDK, Gradle, lint/build/exact JVM selectors,3m17s).** П.11–13 — фаза кода (следующая).

**Статус код-фикса F-01 (2026-12-11):** п.11 **выполнен** — коммиты `758ca72` (чистая таблица решений `candidateEngineResultAction` + ветка ACTIVE→recovery, JVM-контракты `CandidateEngineResultTest`, acceptance `endActiveCandidateImmediatelyOnTerminalEngineCallback`, wiring инвентаря 25→26 и JVM-селекторов 8→10, compile-only шаг `assembleDebugAndroidTest` в push-джобе), `056d279` (мутация ACTIVE→IGNORE → красный `48777192886`: оба новых теста упали), `9439dc1` (возврат → зелёный `48777865552`). Базовый зелёный ран `48776544114`; host-харнесс локально 167/167. Слой-2 acceptance на эмуляторе/устройстве ещё не гонялся (по стоимости-политике). П.12–13 — следующие.

**Статус код-фикса F-02 (2026-12-11):** п.12 **выполнен** — коммиты `51b15d2` (типизированный ридер `readCandidateJournal`: все5 полей + типы + строгий парсинг обоих argv-снимков + «wasRunning ⇒ непустой снимок»; Corrupt ⇒ новая фаза `JOURNAL_CORRUPT` с held-ошибкой/retry без мутаций состояния и одноразовым status-query; без schemaVersion — формат не менялся), `42f5aaa` (фикс вывода типов `emptyMap` в тесте), `a9cebf2` (мутация — правило консистентности снято → красный `48784568513`: `damagedJournal… FAILED`, 13 тестов, 1 падение), `9fa76b6` (возврат → зелёный `48785206913`). Базовый зелёный `48783853362`; JVM-селекторы 10→13, инвентарь инструментации 26→27; host-харнесс 167/167. Якоря mutation-раннера и пин onResume не тронуты. Слой-2 — в общей пачке на устройстве. П.13 (F-04/F-06) — следующий.

**Статус код-фикса F-04/F-06 (2026-12-11):** п.13 **выполнен** — коммит `504a702`: F-04 — переименование селектора `DpiVpnAcceptanceTest#startHevVpnExcludeTelegramAndRelayAndRevoke` → `startHevVpnWithRoutedProbeStopCascadeAndSystemRevoke` (имя теперь соответствует реальным ассертам: consent/HEV, test-UID routed-пробы, не-VPN сеть приложения, cascade Stop Proxy, независимый Stop VPN, system revoke; telegram/relay-runtime остаётся device-E2E — план-строка TEST-I02-2.1 это уже честно описывала), прогон через все живые гейты (shell/FULL_EXPECTED/runner/summarizer-фикстуры/consistency-source-сплиты/readiness/mutations-раннер/план-строка), исторические записи не тронуты; F-06 — устаревший комментарий VpnModeService исправлен (TgRelayService объявлен в манифесте, его трафик покрыт исключением пакета приложения). Пинов под изменениями нет. Харнесс OK; ран `48788464814` зелёный (3m50s). Этап A (п.11–13) закрыт — далее Этап B (слайсы I05).

**Блокирующее (без этого не начинать):**
1. **Выбрать версию I05 (A/B из F1)** и синхронизировать: `roadmap.md` (constraints-буллет, строка таблицы, «Active increment»), INV1 («I05 adds…»), `open-questions.md` сводную таблицу (Q50/Q51/Q54), §1 и §9 `strategy-adaptation-…`.
2. **Закрепить отложенные функции** (routing, lab `1081`, generator) явными слайсами в `increment-06` (или вернуть их в I05 по варианту B); переадресовать affected-CT в Q50–Q55, устранить коллизию `CT-I05-3.1`.
3. **Переписать CT-I05-2.4** (T1): белый SNI как отдельная типизированная операция импортёра + валидация + RED-тесты; синхронизировать с INV4 и §11.5.
4. Добавить в Slice 1 **EDGE: пустой DomainSet** (T2.1) и **решение по UDP/-a** (T3); согласовать лимиты ёмкости (T4).
5. Зафиксировать **политику engine-auto** (T6): одногруппные пресеты без `-A`-триггеров в V1-пуле, лестница = единственный переключатель.

**Следующий эшелон:**
6. Число пресетов 8–12 vs 16 (T9); формулировка `-Q msize` в roadmap (T8); «17.3+» → `17.3`.
7. Перенести/удалить `strategy-adaptation-docs-only.patch` из корня (F3).
8. Обновить frontmatter I02 (F4); пере-базировать ROI-таблицу приложенного дока на принятую версию I05 (F4/§4).
9. Добавить в STEP-I05-2.x требование свежего TCP-соединения на пробу из-за `-R` default (T5).

**Можно начинать сразу после п.1,3,4,5:** Slice 1 (`DomainSetStore` + UI), Slice 2 без CT-I05-2.4, Slice 3 (`DpiTelemetryJournal`, shadow mode — уже согласован с Q54 DECIDED FOR V1).

**Добавлено после сверки с аудитом F-01…F-11 (§8):**
10. **Починить красный CI (F-11, highest ROI):** обновить устаревшие assert'ы в `test_android_acceptance_runner.py` («API 37 emulator acceptance» → фактическая метка API 35; отсутствующая вариация имени джобы «Full Android gate not selected (Q29 diagnostic)») и `test_plan_consistency.py` («Cache API 37…» → 35; `increment-05-ux-automation-and-release.md` → `increment-06-ux-automation-and-release.md`; `test_api37_build_load_is_removed_from_emulator_runtime_path` переименовать по фактическому утверждению) — **без** утверждения «API 35 утверждён как release baseline» (это отдельный вопрос Q6). Прогнать оба модуля локально до зелёного и убедиться, что ран CI становится зелёным.
11. **F-01 (код, если правки включают код):** ветка `RESULT_STOPPED`/`RESULT_FAILED` при `candidatePhase == ACTIVE` в `handleCandidateEngineResult` — немедленный выход из ACTIVE, сохранение терминального исхода, скрытие candidate-действий, вход в существующий recovery; + приёмочный тест с реальным терминальным колбэком после READY.
12. **F-02 (код):** fail-closed журнал восстановления — сначала проверка **обязательных существующих полей и консистентности снимка** (schema-версию добавлять только если формат действительно меняется): `recoveryWasRunning=true` ⇒ валидный непустой snapshot; битый журнал ⇒ held-error, не «baseline stopped», не пустой argv, не очистка last-good; семантика после смерти процесса — **restore, не resume** (не продолжать незавершённое переключение по последней фазе журнала) + негативные тесты.
13. **F-04/F-06 (мелкие правки):** привести имя/описание селектора `startHevVpnExcludeTelegramAndRelayAndRevoke` к его реальным ассертам (или добавить реальные telegram/relay-ассерты — но это device-уровень); исправить устаревший комментарий `VpnModeService.kt:261-263` (релей в том же пакете, покрыт `addDisallowedApplication(packageName)`).
14. **F-05 → решение по семантике exclude (вопрос пользователю):** до правки CT-I05-1.1/1.2 зафиксировать, что суффиксное включение движка делает «exclude потомка под включённым родителем» невыразимым, и что trailing-dot нормализация контракта (strip) расходится с текущим `ByedpiHostlist` (reject).
15. **F-07 → в STEP-I05-3.2:** до включения сэмплинга `nativeStats()` зафиксировать протокол безопасного snapshot (атомики/владелец/порядок с жизненным циклом native) — счётчики сейчас обычные `static size_t` без блокировки.
16. **F-08 → вопрос пользователю (Q6):** подтвердить API 35 и синхронизировать запись Q4 (сейчас в Q4 обе записи говорят API 37 DECIDED).

---

## 7. Источники и проверки

- Исходники движка: `app/src/main/cpp/byedpi/` (pinned `e2684772`, `VERSION "17.3"`): `main.c:32,318,640,760,874,1122,1150,1300,1323`; `desync.c:110-175,520,706`; `extend.c:309-400,450,557,615,706,812`; `mpool.c` (`host_cmp`); `params.h`; `Makefile` (`TARGET = ciadpi`); `UPSTREAM.md`.
- Апстрим-доки: https://github.com/hufrea/byedpi (README, примеры `ciadpi …`), https://github.com/bol-van/zapret (README: «Как это работает», nfqws, «Фильтрация по именам доменов», autohostlist, «Множественные стратегии», «Проверка провайдера», «Android»).
- Планы: `roadmap.md`, `increments/increment-05-auto-pick-and-autoswitch.md`, `increments/increment-06-ux-automation-and-release.md`, `notes/invariants-and-contracts.md`, `notes/open-questions.md` (Q50–Q55 + таблица), `notes/strategy-adaptation-telemetry-and-candidates.md`, `notes/research-strategy-engines-and-technology.md` §10–§11, `strategy-adaptation-docs-only.patch` (`git apply --check` — не применяется).
- Приложенный док: `research-dpimech-android.md`; сверка через api.github.com @ `6b25a094a99a5f90b2ca263963444af60e3d5671` (`.gitmodules`, gitlink `native/byedpi`/`native/hev-socks5-tunnel`, `LabRunner.kt`, `SiteCheck.kt`).
- Код-ориентиры: `ByedpiCliImporter.kt`, `ByedpiHostlist.kt`, `ByedpiConfigurationTest.kt`, `MainActivity.kt:475-500,1215-1245`, `HevVpnConfig.kt:6`, `VpnModeService.kt:256`.

**Не делалось:** сборка APK, JVM/инструментальные/device тесты, запуск движка, установка APK — всё **NOT RUN**. Host-проверки в этой редакции: `python3 -m unittest test_plan_consistency` и `test_android_acceptance_runner` **запускались** (падают — см. §8); статус CI-ранов читался через `gh run list/view`.

---

## 8. Сверка с независимым аудитом `I05-SOURCE-AUDIT-FINDINGS-2026-12-10`

Отчёт коллеги (F-01…F-11) перепроверен по исходникам на том же baseline `6ea83a6`. Статусы: **CONFIRMED** — утверждение подтверждено; **CONFIRMED+** — подтверждено и уточнено/усилено; **PARTIAL** — верно частично, содержит поправку.

| ID | Статус | Что проверено / уточнение |
|---|---|---|
| F-01 терминал кандидата в ACTIVE | **CONFIRMED+** | `handleCandidateEngineResult` (`MainActivity.kt:599-622`) не имеет ветки для `STOPPED/FAILED` при `candidatePhase == ACTIVE` — `when` молча проваливается. Уточнение: `handleEngineResult` (`:143-205`) **обновляет** `proxy_status` и чистит runtime-маркеры, поэтому дефект локализован в candidate-состоянии/кнопках и отложенном входе в recovery (дожидается таймера окна, `candidateStarted` → `candidateTimer`). Риск для пользователя: до срабатывания таймера UI показывает активного кандидата при мёртвом движке. |
| F-02 журнал восстановления | **CONFIRMED** | `decodeArguments` → `emptyList()` на битом JSON (`MainActivity.kt:869-875`); `recoverInterruptedCandidateIfNeeded` (`:799-823`) без схемы/версии; отсутствующий `KEY_RECOVERY_WAS_RUNNING` → `false` → `restorePriorRuntimeAfterEngineExit` трактует как «baseline не работал» и завершает recovery **без восстановления**; пустой `recoveryArguments` при `wasRunning=true` проходит через `persistRuntimeArguments(empty)` (очистка маркеров) до reject в `ByedpiEngineService.startEngine:111-115`. Fail-closed на уровне движка есть, но путь до него уже мутирует состояние. |
| F-03 candidate × VPN monitor | **CONFIRMED как риск** | `UPSTREAM_MONITOR_INTERVAL_MS = 5_000` (`VpnModeService.kt:584`), порог 2 (`VpnUpstreamHealthTracker`), probe = локальный SOCKS-greeting (`:226-238`), monitor активен, пока VPN READY (`:392-418`). `refreshCandidateActionEnabled` (`MainActivity.kt:869+`) **не проверяет VPN**. Коллеги правильно не называют это воспроизведённым дефектом: обычный рестарт 200–400 мс порог не достигает; материализуется на медленном/аварийном рестарте процесса (gap ≥ ~5–10 с). **Связь с планами:** именно эту гонку чинит `CT-I05-2.2` (SWITCHING_STRATEGY-guard) — вопрос только «сейчас или в I05» + политика (см. вопрос Q3). Q36 (порядок Stop Proxy) к candidate-окне неприменим — согласен с коллегой. |
| F-04 имя селектора | **CONFIRMED** | В `DpiVpnAcceptanceTest` ассертов про `org.telegram.messenger`/`TgRelayService` нет — только имя метода (`:67,131`). Покрытие = test-UID routing + non-VPN сеть приложения. |
| F-05 exclude vs суффиксный whitelist | **CONFIRMED+** | Углублено: `host_cmp` суффикс-матч + `mem_add` при добавлении более короткого родителя **удаляет** более длинных потомков (`mpool.c:104-123`) ⇒ `exclude sub.example.com` при `include example.com` **невыразим** вычитанием — движок продолжит матчить потомка по родителю. Дополнительно: CT-I05-1.1 требует «strips trailing dots», а текущий `ByedpiHostlist.canonicalDomain` **отклоняет** `endsWith('.')` — межслойный разнобой нормализации (сейчас не конфликт в рантайме только потому, что DomainSetStore ещё нет). Canonical hash должен считаться на **эффективном** множестве (после родительской редукции), независимо от порядка ввода. |
| F-06 устаревший комментарий | **CONFIRMED** | `VpnModeService.kt:261-263`: «The separate relay component is not present in this app yet» — при объявленном в манифесте `TgRelayService` (`:57-65`). Комментарий-кандидат на правку; поведение не сломано (релей в том же пакете). |
| F-07 счётчики HEV | **CONFIRMED как будущий риск** | `stat_tx/rx_*` — обычные `static size_t` (`hev-socks5-tunnel.c:67-70`), `hev_socks5_tunnel_stats` копирует без блокировки (`:924-940`), JNI `native_get_stats` (`hev-jni.c:194-210`). Продакшн-сэмплера нет: единственный вызов `nativeStats()` — в `DpiVpnAcceptanceTest:79`. Относится к Slice 3 (STEP-I05-3.2) — см. чеклист п.15. |
| F-08 API 35 vs 37 | **CONFIRMED** | Q4 и в сводной таблице (`open-questions.md:30`), и в секции (`:81-87`): «API 37 selected… DECIDED», дата 2026-11-25. Roadmap (`:28`, дата 12-05): API 35 «superseding API 37». `build.gradle.kts` и `android-ci.yml` — 35. Сборка/CI внутренне согласны; **каноничная запись решения Q4 не обновлена** — требуется подтверждение пользователя + синхронизация (вопрос Q6). |
| F-09 scope/Q-авторитет | **CONFIRMED** | Дублирует мои F1/F2. Принимаю их уточнения: (a) Q34/Q35 авторизуют только ручной временный кандидат с восстановлением — они **не** авторизуют лестницу, коммитящую кандидата в production (это отдельный вопрос Q50/Q3); (b) Q36 не покрывает поведение TUN во время candidate-окна. Добавлено в §2. |
| F-10 CT/трассируемость | **PARTIAL** | Пересекается с моими T1/T9/F3. **Поправка к коллеге:** утверждение «`--fake-sni` … although the selected engine is ByeDPI» вводит в заблуждение — **`ciadpi` и есть бинарь апстрима ByeDPI** (`Makefile: TARGET = ciadpi`), термин в CT-I05-2.4 корректен; реальный конфликт только один — `{sni}`/white-SNI против INV4 и §11.5 (мой T1). Их полезные дополнения приняты: DPI-трекера network-generation нет (`TgNetworkGenerationTracker` — TG-специфичный, не переиспользовать без контракта); `DpiControllerTest` — не доказательство real-caller для candidate-flow (в `MainActivity:30` используется `DpiControllerHolder` — глубину вызовов проверить при правках Slice 2). |
| F-11 host-тесты/CI | **CONFIRMED+ (повышен до CI-RED)** | Запущено локально: `test_plan_consistency` — 32 теста, **1 failure** (`assertIn("Cache API 37 Google APIs emulator image")` при workflow = API 35, `:913`) + **1 error** (`FileNotFoundError: increment-05-ux-automation-and-release.md`, `:987`); `test_android_acceptance_runner` — **failure** (`'Full Android gate not selected (Q29 diagnostic)' not found`; следующим по порядку упал бы и `assertIn("API 37 emulator acceptance")`, `:80`). Этот модуль выполняется в CI (`android-ci.yml:67`), и **все последние 6 ранов `Android CI` на `arena/7f2363ac-test` — failure** (напр. `48332586390`: джобы «JVM tests, lint, debug APK» — крест на шаге «Test Android acceptance runner harness» за 28 с; JVM-гейт не доходит до Gradle). Release-workflow гоняет `unittest discover` по всему каталогу (`android-release.yml:99`) — те же падения заблокируют релиз. **Вывод: это не косметика, а красный обязательный гейт — чеклист п.10, первый кандидат на правку.** |

**Итог по отчёту коллеги:** качество высокое, отдельные классификации точнее моих (F-01/F-02/F-05/F-11). Разногласия одно — F-10 ciadpi-терминология (поправка выше); плюс F-11 занижен до Medium, тогда как CI падает сейчас. Новых противоречий между двумя отчётами нет: F-09/F-10 идентичны моим F1/F2/T1/T9. Приоритет правок: **CI-гейт (п.10) → решения по I05-версии и Q-статусам (§6 п.1–2) → CT-I05-2.4 (п.3) → DomainSet-EDGE/F-05 (п.4,14) → код-фиксы F-01/F-02 по объёму (п.11–12)**.

---

## 9. Оценка второго саммари рекомендаций (по переключению стратегий, 2026-12-10)

Саммари независимого агента по архитектуре переключения сверено с кодом. **Принято** (подтверждено по исходникам):

1. **Узкий guard вместо паузы монитора целиком** — защита только от ожидаемого listener-gap: окно привязано к operation ID + generation, сброс счётчика проб, отбрасывание проб, начатых до перехода, завершение окна по `RESULT_READY` целевого run или терминальной ошибке, свежая проба после, тайм-бонд, снятие при cancel/timeout/смерти/rollback, VPN-revoke не подавляется; вне окна два реальных промаха по-прежнему рвут TUN. Guard не делает рестарт бесшовным. Записано в `CT-I05-2.2`.
2. **`RESULT_READY` уже включает SOCKS-greeting** (`ByedpiEngineService.kt:185-192`, `:280`) — VERIFY ждёт `RESULT_READY/runId`, дублирующая проверка готовности не нужна.
3. **Поколения перехода у проб нет** — монитор знает только VPN-`startupGeneration` (`VpnModeService.kt:45,403`) и `lifecyclePhase`; `VpnUpstreamHealthTracker.recordProbe` — голый булев-счётчик ⇒ stale-пробы сегодня не отбрасываются. Требование включено в CT-I05-2.2 и тест-матрицу STEP-I05-2.1.
4. **Тайминги ужесточают F-03:** `STOP_TIMEOUT_MS=2_000` + `READY_TIMEOUT_MS=8_000` (`ByedpiEngineService.kt:438-439`) ⇒ worst-case переход ≈10 с ≥ 2×5 с — **даже нормальный рестарт может дать ложный teardown TUN** (прежняя оценка «обычный рестарт не достигает порога» верна только для оптимистичных 200–400 мс). Обещаний 200–400 мс/атомарности в плане больше нет; время рестарта — замер на устройстве.
5. **Нет единого production-пути через `DpiController`** — `beginCandidateTest`/`onCandidatePhaseChanged` существуют (`DpiController.kt:149-155`), но MainActivity их не вызывает (фактический flow — своя state-machine `:599+`). Минимальный фикс = op ID + узкий сигнал в текущем flow; **новый coordinator/сервис сейчас не вводить**; перенос flow — отдельный, отдельно тестируемый шаг.
6. **Restore, не resume** после смерти процесса mid-transition; **F-02** — сначала проверка обязательных существующих полей/консистентности снимка, schema-версия только при реальном изменении формата (уточнение к п.12).
7. **Тест-матрица guard** (7 пунктов) и запреты: без автопродвижения (Q50 boundary), без объявления SWAP реализацией CT-I05-2.2, без дублирующего readiness — приняты в STEP-I05-2.1 / CT-I05-2.2.

**Поправки к саммари:** (a) «выход процесса до ~3 с» → фактически `STOP_TIMEOUT_MS=2_000`; (b) «нет подтверждения внедрения F-03» → в этой сессии подтверждение есть (выбор пользователя «Разрешить + внедрить guard сейчас», первый раунд ask_user); (c) «временный тест vs постоянное продвижение» частично уже в плане — I02-кандидат временный (Q34/Q35), I05-лестница = шаг с last-good rollback; семантика ручного шага лестницы вынесена на подтверждение пользователя.

**Ничего существенного не отвергнуто**; расхождение только в трактовке идемпотентности: журнал фаз нужен (F-02), но семантика — restore, а не продолжение.
