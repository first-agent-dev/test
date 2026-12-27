---
Plan-Format: AI-NATIVE-PLAN-V2
Kind: repair-increment (rc16)
date: 2026-12-27
status: DONE (A+B+C+review)
source: notes/adversarial-review-tg-rc14-round2-2026-12-27.md (adjudicated in §33 of the defect register)
---

# rc16 — план исправления открытых дефектов (группами, по порядку)

Владелец решил три вопроса 2026-12-27:

| Q | Решение |
|---|---|
| `tg://` allowlist | **не нужен.** Код не меняем; риск фиксируется как принятый решением владельца |
| same-port, другой конфиг | **честный отказ с сообщением** |
| persist-сбой | **уведомить, записать в журнал, продолжить работу** |

Правила, которые план соблюдает: лестница маршрутов, таймауты (`HANDSHAKE_TIMEOUT_MS`), кулдаун 300 с и
HEV/DPI-контур не трогаются; каждый дефект получает JVM-свидетеля там, где политика чистая, и
Android-witness там, где нужен порядок событий; каждая правка закрывается мутацией; один осмысленный
коммит на группу.

## Группировка

### Группа A — авторитет конфига и честный Stop (rc16, этот инкремент)

| ID | Дефект | Механизм правки | Свидетель | Мутация |
|---|---|---|---|---|
| `D-rc16-1` | `RC14-09`: same-port adopt сравнивает только порт → false READY на другом конфиге | чистое решение `TgBusyStart.decide(active, incoming)`; сервис вызывает его, отказ идёт в `RESULT_FAILED` с текстом | JVM `TgBusyStartTest` (таблица: равный конфиг → ADOPT; другой секрет/домены/H2/fakeTls → REFUSE; другой порт → REFUSE с портом) | «сравнивать только порт» убита |
| `D-rc16-2` | `RC14-13`: persist-сбой (в rc15 — исключение из `save()` в UI-путь) | `save()` возвращает `persisted`; `TgConfigLoad.persisted`; notice `PERSIST_FAILED`; журнал `config{...,persisted:false}`; работа продолжается | JVM: MemoryStorage с падающей записью → `CREATED`/`LOADED`, `persisted=false`, notice, секрет вернулся | «игнорировать результат записи» убита |
| `D-rc16-3` | `RC14-05`: миграция считает мусор валидным значением и удаляет legacy-владельца | `TgConfigMigration(..., isUsable)`; `SINGLE_ALREADY` только для читаемого значения; при мусоре — adopt legacy поверх, иначе `EMPTY` без удаления | JVM: мусор + валидный legacy → ADOPTED (или EMPTY, если legacy тоже мусор) и legacy **не** удалён | «`!current.isNullOrBlank()` вместо декодирования» убита |
| `D-rc16-4` | `RC14-01`: Stop во время STARTING не доходит до сервиса | `TgRunLifecycle.stopAction(instanceAlive)` → DISPATCH/ANSWER; accept-задача публикует сокет и `isActive` под одним локом через `mayPublish(stopRequested, owns)` | JVM: таблица истинности `mayPublish`/`stopAction`; Android: два селектора в `TgRelayServiceInstrumentationTest` | «остановить, только если уже active» убита |
| `D-rc16-5` | найдено при разборе: busy-старт при `activeConfig == null` не отвечает ничем (UI висит в STARTING) | тот же `TgBusyStart.decide` — отказ вместо тишины | JVM (в `TgBusyStartTest`) | входит в мутацию D-rc16-1 |

### Группа B — изоляция сессии и атомарность приборов (следующий инкремент)

| ID | Дефект | Что делать |
|---|---|---|
| `RC14-07` | upstream не закрывается при rejection пула | обернуть submit в try/catch → `tearDownBoth`; JVM-свидетель с отвергающим исполнителем для H2 и obf2; отдельный DIRECT_TCP случай |
| `RC14-10` | `TgDialProbe` без атомарности | `AtomicLong` + CAS; детерминированный конкурентный свидетель |
| `RC14-11` | `TgRouteCooldown.allow` без лока и без резервирования probe | единый synchronized-снимок; конкурентный свидетель с детерминированными часами |

### Группа C — журнал и hardening (последний, по остаточному приоритету)

| ID | Дефект | Что делать |
|---|---|---|
| `RC14-12` | несколько `TgJournal` со своими локами, общий `.tmp` | один владелец (или файловый лок), уникальные tmp-имена |
| `H1–H3` | run-scoped диагностика, эвристика формы отказа, cleanup до accept-loop | пометить эвристику как эвристику; остальное — по мере надобности |

## Порядок и статус

- [x] План зафиксирован
- [x] `D-rc16-3` миграция — `TgConfigText.isConfigValue` + `isUsable`; свидетели 3, мутации 2/2
- [x] `D-rc16-2` persist-сбой — `save(): Boolean`, `PERSIST_FAILED`, `config{...,persisted}`; свидетели 3, мутации 3/3
- [x] `D-rc16-1`/`D-rc16-5` busy-start — `TgBusyStart.decide` + `sameRunAs`; свидетели 9, мутации 2/2
- [x] `D-rc16-4` Stop во время STARTING — `TgRunLifecycle` + `claimListener`/`claimActive`; свидетели 6, мутации 3/3
- [x] Гейт (python 302, mypy, JVM 439/0/0, closure 0 BROKEN), INV16.12–13/INV17, §34, release rc16, bump rc16
- [ ] Android-селектор `stopBeforeReadyLeavesNoListenerAndNoActiveFlag` — **названный долг**: в манифест
      не зарегистрирован, потому что регистрация делает его гейтовым для приёмки
- [ ] Приёмка на телефоне (владелец)
- [x] Группа B: `RC14-07` (`submitPump`), `RC14-10` (CAS), `RC14-11` (`allow`/`claimProbe`) — мутации 3/3
- [x] Группа C: `RC14-12` (файловый лок + уникальный tmp), `H1` (run-scoped счётчики), `H2` (эвристика
      названа), `H3` (guard между bind и accept-loop) — мутация 1/1 + структурные пины
- [x] Adversarial diff review (`reviews/adversarial-review-rc16-rc17-diff-2026-12-27.md`): 3 дефекта в
      моих же правках найдены и закрыты, 2 дефекта качества тестов закрыты
- [ ] Приёмка на телефоне (владелец)

## Границы

Не входит в этот инкремент: `tg://` allowlist (решение владельца — не нужен), группы B и C, любые
изменения лестницы/таймаутов, изменение политики local-only якоря.
