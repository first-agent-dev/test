# Обзор и план доработки скилла `android-increment-workflow`

**Статус:** только анализ и планирование. Правки `SKILL.md`, кода и новых файлов НЕ вносятся.
**Цель:** усилить скилл так, чтобы он стал универсальным скиллом Android-разработки для среды `arena.ai` + `ga`.
**Дата:** 2026-12-22. Ветка: `arena/9671c3b1-test`.

---

## 0. Что мы имеем

`android-increment-workflow/SKILL.md` — **822 строки, ~57 КБ, один файл**. Содержит вперемешку:

1. Систему планирования (AI-NATIVE-PLAN-V2, worklogs, ledger) — §1.
2. Гибридную тестовую пирамиду + Test-Writing Contract — §2.
3. Engineering Contract + архитектурные паттерны — §3.
4. Windows/PowerShell/USB workflow — §4.
5. Git & Reporting Discipline (включая огромный snippet восстановления) — §5.
6. Standard Ops: agent loop, CI triage, device-evidence handshake — §6.
7. Efficiency Playbook — §7.

Плюс два соседних скилла: `android-adversarial-review` (192 строки, project-agnostic) и `github-actions-runners` (130 строк, про CI).

---

## 1. Базовая линия индустрии: как пишут скиллы Matt Pocock и pstack

### 1.1 Matt Pocock (`mattpocock/skills`)
- **Философия:** маленькие, компонуемые, адаптируемые скиллы, работают с любой моделью. "Approaches like GSD, BMAD, Spec-Kit try to own the process… they take away your control."
- **Длина культуры:** каждый скилл — несколько сотен слов. `tdd` — ~80 строк. `architect` — ~20 строк. Скилл — это *справочник, который читают в процессе цикла*, а не конституция.
- **Ключевые приёмы:**
  - Выравнивание перед кодом (`grill-me`/`grill-with-docs`), общий язык (`GLOSSARY.md` + ADR).
  - TDD: тест = спецификация; **seams согласуются с пользователем до написания**; названы анти-паттерны (implementation-coupled, tautological, mock drift, horizontal slicing).
  - `code-review`: две оси (Standards + Spec) параллельными субагентами + "smell baseline" (Фаулер).
  - Setup-once-per-repo; скиллы не зависят друг от друга.

### 1.2 pstack / Poteto (`backnotprop/pstack`)
- **Философия:** "Write less, but higher quality code." Скиллы — крошечные принципы.
- **Стек "кодируй в структуре, а не в прозе":**
  - `correct`: нашёл повторяющуюся ошибку агента → сделай её невозможной. Порядок: **architecture → types → lint (чья ошибка называет фикс) → test → docs last**. Держи таблицу "правило → чем обеспечивается"; правило выкидывается, когда ошибка невозможна.
  - `no-prose`: аудит неструктурированного текста; заменяемые правила → код/типы/lint/тесты; остаток прозы — blinded ablation.
  - `principle-encode-lessons-in-structure`: если уроку нужен суд, кодируй в структуру; проза — только симптом.
  - `reflect`: копаем транскрипт → маршрутизируем в правку скилла; то, что может обеспечить lint/скрипт, идёт в backlog, а не в прозу.
  - `arena`: N параллельных кандидатов, cross-judge, graft сильнейших частей.
- **Ключ:** docs — последний резерв, только для суждений, которые нельзя закодировать. Короткие промпты *рядом с точкой решения*.

### 1.3 В чём они согласны
- **КОРОТКО, компонуемо, рядом с работой.**
- **Кодируй в структуру/CI/тесты, а не в прозу.** Проза гниёт; проверки — нет.
- **Тест = спецификация;** seams согласуются заранее.
- Не борись с моделью длинными страницами — положи ключевое свойство в независимую проверку.

---

## 2. Вердикт: ваш скилл против базовой линии

### 2.1 Где вы УЖЕ соответствуете / опережаете лидеров

Субстанция рекомендаций "другого агента" из чата **уже в скилле и коде**:

| Рекомендация чата | Статус в коде/скилле |
|---|---|
| Precondition = контрактный сценарий (не «всегда ждать READY») | §2 правило 2: «Do not always wait for a settled/READY state: a Busy or in-flight state may itself be the contract.» — **есть** |
| Red-gate triage-порядок | §6 «Red-gate triage (normative)» — **есть** |
| Кодируй в структуру (manifest gate, parity, meta-pins, attempt journal, SSOT) | **есть и развито** |
| Production-код в main только если нужен продукту | §3 layering: «Do not put code in production `main` solely to make test code JVM-testable» — **есть** |
| Таксономия runner-результатов (expected/launched/reported) | `android_attempt_journal.py::classify_selectors` — **реализовано** (8 статусов) |
| Отдельный Gradle-вызов на селектор | `run_android_acceptance.sh:229` — **есть** |
| Q67 ждёт `awaitPromotedWatch()` | `DpiVpnAcceptanceTest.kt:421` — **есть** |

Вывод: метод пользователя **звучен**, и значительная часть «предложений» — это описание уже сделанного. Это сильное свидетельство в пользу текущего подхода.

### 2.2 Где вы расходитесь с лидерами (настоящие дыры)

1. **Монолит / длина.** 822 строки против ~80-строчных скиллов Matt Pocock. Один файл смешивает нормативный контракт + проектные пути/скрипты + CI-runbook + доки планирования + review-промпты. Это бьёт по: адаптивности (переиспользование на другом Android-проекте), обнаружимости (агент читает весь файл), и принципу «рядом с работой».
2. **Проза-первым, а не структура-первым, на уровне скилла.** Внутри скилла вы верно говорите «проза одна гниёт», но сам скилл — 57 КБ прозы. Дисциплина encode-in-structure применена к *репозиторию* (гейты/парсеры), но не к *скиллу*. `no-prose` от pstack сократил бы большую часть.
3. **Дублирование между скиллами.** Одна и та же классификация исходов / red-gate triage продублирована в `android-increment-workflow` §6, `android-adversarial-review` §7–8 и `github-actions-runners`. Три копии гниют независимо.
4. **Амбиция «универсальный» против проектной зашитости.** Front-matter говорит «adapt to another Android project», но ~60% содержимого — ByeZapret / Nothing Phone 3a / конкретные пути worklog. Для универсального использования arena+GA нормативное ядро должно отделяться от проектной обвязки.
5. **Нет одного чёткого review-вопроса.** Принцип чата («какое наблюдаемое состояние перед действием подтверждает сценарий?») есть как идея, но не как однострочный review-промпт. `android-adversarial-review` (естественный дом) его не содержит.

### 2.3 Остаточные кодовые дыры (4 пункта чата)

1. **Таксономия runner** — готова на 90%. Остаток: **один** лейбл `HARNESS INCOMPLETE` (`summarize_android_test_results.py:245`) → сделать факто-ориентированным (`NOT LAUNCHED: no started/finished record in attempt journal`). Не переименовывать каждый mismatch в HARNESS (явное предупреждение чата) — остальные статусы уже факто-ориентированные.
2. **«Отсутствует» против «канал слепой»** — **РЕАЛЬНАЯ ДЫРА.** 64 КиБ лимит захвата shell: вызывающий код не получает признак усечения. Некоторые скрипты метят усечение (`run_vpn_acceptance_mutations.py:246`), но harness-capture path не выставляет `completed/truncated/timedOut/error` в тест. Действие: добавить метаданные захвата + regression-тест «усечённый захват ⇒ отсутствие UNDETERMINED, не ABSENT».
3. **Аудит `DpiVpnAcceptanceTest`** — **СДЕЛАНО** (`awaitPromotedWatch`). Оформить в ledger как *узкий контрактный аудит*, а не «добавь ожидание перед каждым действием».
4. **Парсер dumpsys в main** — корректно **отвергнут** (§3 layering). Действий нет.

---

## 3. Рекомендованный план

### Принцип переписывания
Применить собственную методологию пользователя к самому скиллу: **encode in structure, write prose last, keep it short and located next to the work**. Разбить монолит на нормативное ядро + references + проектную обвязку, по образу компонуемых скиллов Matt Pocock и крошечных принцип-скиллов pstack.

### Phase 0 — Определить целевую форму (планирование, этот документ)
- **Нормативное универсальное ядро (arena+GA Android):** тестовая пирамида, Test-Writing Contract (с правилом precondition=scenario), Engineering/Architecture contract, honest reporting, agent verification loop. Project-agnostic.
- **Проектная обвязка (инстанс ByeZapret):** пути worklog, device/PowerShell, имена скриптов, manifest. Компактное приложение или отдельный «instance»-док.
- **`references/`** (как у `android-adversarial-review`): вынести длинные операционные runbook'и (CI-forensics ladder, evidence handshake, recovery snippet) в reference-файлы, чтобы `SKILL.md` оставался коротким и агент тянул их по требованию.
- Кросс-срезовые проверки (manifest gate, attempt journal, parity, meta-pins) остаются в коде — они уже там.

### Phase 1 — Рефакторинг структуры скилла (без изменения поведения)
- Разбить `SKILL.md` на: `SKILL.md` (≤ ~250 строк: нормативное ядро + указатели), `references/test-writing-contract.md`, `references/ci-forensics.md`, `references/evidence-handshake.md`, `references/recovery.md`.
- Дедублицировать triage: **один** канонический triage-спецификатор (в `references/ci-forensics.md` или в `android-adversarial-review`), workflow + runners ссылаются на него. Принять red-gate triage-порядок чата как каноническую короткую форму.
- Добавить один чёткий review-вопрос в `android-adversarial-review` (и ссылку из workflow-скилла).

### Phase 2 — Заточка формулировок/лейблов (малые, хирургические)
- Переименовать `HARNESS INCOMPLETE` → факто-ориентированный `NOT LAUNCHED`. Не переименовывать все mismatch'ы в HARNESS.
- Уточнить архитектурную инструкцию по чату: конкретные границы, не ритуал Clean Architecture; «production-код в main только если продукту нужен» уже есть — сделать явным правилом.

### Phase 3 — Метаданные завершённости захвата (настоящая кодовая работа)
- Добавить `completed/truncated/timedOut/error` метаданные в capture-wrapper, который использует `run_android_acceptance.sh` (`phase_capture`) + в путь чтения тестом.
- Тесты сообщают: `TRUNCATED` ⇒ отсутствие UNDETERMINED (никогда ABSENT, никогда PASS); `COMPLETED` + нет записи ⇒ ABSENT; запись найдена ⇒ PRESENT.
- Regression-тест: усечённый захват не считается успехом.
- «Слепой канал» утверждается только при независимом доказательстве (другой канал видит, этот — нет).

### Phase 4 — Ledger решений, а не шума
- Записать Q67-аудит `DpiVpnAcceptanceTest` как узкий контрактный аудит.
- Сохранить `@Test` count-pin как **осознанный tripwire** (ваша оговорка про тихое удаление тестов) — задокументировать как сознательный компромисс, не как «pin implementation».
- Добавить **rule-table** (в стиле pstack `correct`): каждое правило скилла → чем обеспечивается; правила, которые теперь покрыты проверкой, выкидываются из прозы.

### Phase 5 — Универсализация (arena+GA)
- Вынести проектные литералы в чётко помеченную секцию «instance wiring»; нормативное ядро должно читаться без изменений для любого Android-проекта на arena+GA.
- Описать arena.ai + GA интеграционные точки (PowerShell/USB workflow, device-evidence handshake) как универсальный «agent ⇄ user device» протокол, а не как специфику ByeZapret.

---

## 4. Что я НЕ делаю сейчас (по вашему «только анализ и планирование»)
- Без правок `SKILL.md`.
- Без кодовых изменений (метаданные захвата, лейблы).
- Без записи новых reference-файлов (пока только предложенный layout).

---

## 5. Открытые вопросы к вам
1. **Целевая длина** универсального ядра — стремиться к ≤250 строк `SKILL.md` + references? Или оставить один файл, но проредить?
2. Должен ли `android-adversarial-review` **стать единственным владельцем** triage/классификации исходов, а workflow + runners ссылаться на него?
3. Универсальный скилл задуман как **шаблон, копируемый в другие репо**, или как **один общий скилл, на который ссылаются многие**? (Влияет на то, сколько проектной обвязки выносить.)

---

## 6. Приложение: карта «рекомендация чата → факт в коде»
- Red-gate triage → §6 «Red-gate triage (normative)» + `github-actions-runners`. ✅ есть, можно уплотнить.
- Semantic precondition → §2 rule 2. ✅ есть.
- Review-вопрос про state precondition → ❌ нет как однострочного промпта (добавить в `android-adversarial-review`).
- Witness/KDoc/ledger → §2, §7.5. ✅ адекватно.
- Архитектурная инструкция → §3 «Android Architecture Patterns». ✅ есть, уточнить по чату.
- Runner taxonomy → `android_attempt_journal.py::classify_selectors`. ✅ реализовано; остаток — 1 лейбл.
- Absent vs blind → захват-метаданные. ❌ реальная дыра (Phase 3).
- DpiVpn аудит → `awaitPromotedWatch()`. ✅ сделано.
- dumpsys parser в main → отвергнут §3. ✅ не делать.
