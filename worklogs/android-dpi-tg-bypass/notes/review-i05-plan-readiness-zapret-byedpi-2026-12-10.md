# Ревью планов I05 перед написанием кода: сверка с апстримом zapret и ByeDPI

**Дата:** 2026-12-10
**Ветка / HEAD:** `arena/b475b162-test` @ `6ea83a6` (shallow, 1 commit)
**Тип:** план-ревью (docs review). Доказательств уровня device/CI здесь не создаётся.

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

**Рекомендация:** сначала зафиксировать авторитетную версию I05 и синхронизировать документы (чеклист §6), затем писать код. Из текущих слайсов **Slice 1 (DomainSetStore) можно начинать после правок T2–T5**; **Slice 2 заблокирован до переписывания CT-I05-2.4** (T1); Slice 3 (shadow telemetry) можно начинать после политики T6.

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

---

## 5. Что уже есть в репо (не повторять при реализации)

- `research-strategy-engines-and-technology.md` §10–§11: CLI-смоук на pinned SHA (120/120 строк корпусов дошли до bind), грамматика модификаторов/знаковых смещений, `md5sig` capability-gate, лицензионный аудит корпусов, принятый conversion contract (в т.ч. `{sni}` → target hostname — что и делает T1 конфликтом).
- `research-byebyedpi-wiki-and-pr45.md`: макросы `{list:…}` BBD → отложены в I06.
- Импортёр/валидатор/hostlist-код уже реализуют значительную часть INV4 (typed AST, canonical JSON, caps, `parse_args`-only validation, inline `:str` hostlist без файловых путей).
- `ByedpiConfigurationTest` покрывает: повтор hostlist в каждой группе, отказ при переполнении argv, пустой hostlist.

---

## 6. Чеклист: что починить ДО написания кода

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

---

## 7. Источники и проверки

- Исходники движка: `app/src/main/cpp/byedpi/` (pinned `e2684772`, `VERSION "17.3"`): `main.c:32,318,640,760,874,1122,1150,1300,1323`; `desync.c:110-175,520,706`; `extend.c:309-400,450,557,615,706,812`; `mpool.c` (`host_cmp`); `params.h`; `Makefile` (`TARGET = ciadpi`); `UPSTREAM.md`.
- Апстрим-доки: https://github.com/hufrea/byedpi (README, примеры `ciadpi …`), https://github.com/bol-van/zapret (README: «Как это работает», nfqws, «Фильтрация по именам доменов», autohostlist, «Множественные стратегии», «Проверка провайдера», «Android»).
- Планы: `roadmap.md`, `increments/increment-05-auto-pick-and-autoswitch.md`, `increments/increment-06-ux-automation-and-release.md`, `notes/invariants-and-contracts.md`, `notes/open-questions.md` (Q50–Q55 + таблица), `notes/strategy-adaptation-telemetry-and-candidates.md`, `notes/research-strategy-engines-and-technology.md` §10–§11, `strategy-adaptation-docs-only.patch` (`git apply --check` — не применяется).
- Приложенный док: `research-dpimech-android.md`; сверка через api.github.com @ `6b25a094a99a5f90b2ca263963444af60e3d5671` (`.gitmodules`, gitlink `native/byedpi`/`native/hev-socks5-tunnel`, `LabRunner.kt`, `SiteCheck.kt`).
- Код-ориентиры: `ByedpiCliImporter.kt`, `ByedpiHostlist.kt`, `ByedpiConfigurationTest.kt`, `MainActivity.kt:475-500,1215-1245`, `HevVpnConfig.kt:6`, `VpnModeService.kt:256`.

**Не делалось:** сборка, JVM/инструментальные/.device тесты, запуск движка, установка APK — всё **NOT RUN**.
