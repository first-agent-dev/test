# UX-R3: фидбек по странице «Настройки ByeDPI» (2026-12-13)

Источник: пользовательский фидбек с фото (порядок задач задан пользователем).
Статус: задачи 1–5 реализованы (STEP-I05-5.6); баг №6 → **Q62 FIXED (STEP-I05-5.7)**.

## Обратная связь (verbatim, сжато)

1. **Порядок страницы:** byezapret (заголовок) → «Настройки ByeDPI» → строка
   «Активна: #1 …» → «Стратегии обхода:» → интерактивный список → строка
   «Выбранная стратегия» + поле текущей стратегии → краткое описание
   (расшифровка флагов, РОВНО ОДИН раз).
2. **Анимация тапа по строке списка** — нужна мгновенная обратная связь
   («не понятно, куда я нажал»).
3. **Расшифровка флагов задваивается** (блок «ByeDPI 17.3 / ревизия-хеш /
   group 0: fake(offset=-1) …» виден дважды). Длинная строка-хеш = ENGINE_REVISION
   (код ревизии движка), group N = состав флагов пресета — это и есть
   «расшифровка», она должна быть одна.
4. **Легаси-поле** с редактируемой текущей стратегией — убрать (редактирование
   живёт в 🔧-редакторе, Q61/5.4).
5. **Поле «Домены hostlist — по одному на строку»** не на своём месте →
   перенести в секцию доменов и сделать **раскрывающимся по тапу**
   («не загромождать UI»).
6. **БАГ:** «пока я кликал, пропал список доменов» — были выбраны группы и
   применены, домены отображались в поле hostlist, потом исчезли (фото 2–3).

## Анализ (корневые причины)

- **Дубль:** `renderSessionState` писал ОДИН И ТОТ ЖЕ `configuration.summary()`
  в ДВА view: `active_strategy_label` и `strategy_preview_label`
  (+ `renderControllerState` повторно писал в первый) → блок на экране дважды.
- **Легаси:** `strategy_json_input` (EditText) остался с прошлых флоуов;
  его ввод больше НЕ участвует в тапе (stateForTap берёт строку из списка) —
  мёртвый input (подтверждено: DpiDataAcceptance вводил `-s 3` в пустую стену).
- **Порядок:** `strategy_pool_status` («Активна: #N») стоял ПОСЛЕ списка,
  `hostlist_input` — вверху панели.
- **Баг №6:** см. Q62 — гипотезы: (a) автосейв пустого набора групп стирает
  hostlist-поле («весь трафик» = пустой compile → renderSessionState("")),
  после чего финальный apply не прошёл (validation Rejected/Failed/preset==null)
  и поле осталось пустым при отмеченных группах; (b) activity-recreate после
  promote-свитча с пустым hostlist в target.state. Точный триггер не
  воспроизведён без устройства → **вопрос пользователю (Q62)**.

## Решения (контракт)

| # | Решение |
|---|---|
| D1 | Порядок панели: back → подзаголовок → `strategy_pool_status` («Активна: #N») → «Стратегии обхода:» → список → 🔧 → «Выбранная стратегия» → `strategy_json_input` (read-only) → `strategy_preview_label` (описание, 1 раз) → `validation_error` → секция доменов (заголовок → группы → статус → **hostlist-заголовок+поле (свёрнуто)** → 🔧 домены). Заголовок `app_title` (byezapret) — корневой, виден всегда. |
| D2 | Тап по строке: ripple-фон (`selectableItemBackground`) + вспышка alpha 0.55→1 (160 мс) + существующий bold активной строки. |
| D3 | Описание = `strategy_preview_label` ЕДИНСТВЕННЫЙ носитель summary; view `active_strategy_label` УДАЛЁН, все3 записи в MainActivity перенаправлены, androidTest репойнтованы (4 файла, прецедент 5.4). |
| D4 | `strategy_json_input` — read-only (`inputType=none`, focusable/clickable=false), позиция = поле «Выбранная стратегия». Мёртвый ввод `-s 2/-s 3` удалён из DpiDataAcceptance. |
| D5 | `hostlist_input` переехал в секцию доменов, `visibility=gone` по умолчанию; новый `hostlist_section_header` (тап → toggle, паттерн `toggleGroupDetail`); текст поля сохраняется при сворачивании (тап по строке пула читает его независимо от видимости). DpiData: +`expandHostlist()` перед4 интеракциями. |
| D6 | Баг №6 → **Q62 FIXED** (4 слоя, см. раздел ниже; recreate-сценарий — device-bulk). |

## Q62 — Пропажа доменов в поле hostlist (FIXED, STEP-I05-5.7)

**Корень (доказанная записывающая цепочка, без устройства):** в манифесте нет
`configChanges` → Activity реконструируется при возврате из фона/повороте →
framework восстанавливает текст `domain_set_custom_input` (view-state) → его
TextWatcher (`MainActivity`) вызывает `maybeAutosaveDomainSet`, когда
`domainSetDraftGroups` ещё `[]` (настройки не отрисовывались; init `=emptyList()`)
→ `collectDomainSetDraft` = `selectionOf([], custom)` → `validate` пуст валиден →
`autosaveAction`: draft≠stored → **Persist** → `saveDomainSet` →
`DomainSetStore.save` пишет `groups:[]` с самопоследовательным хешем, а
`persistSessionState` чистит hostlist → `load()` = Valid([]) → ноль строк групп,
редактор без чекбоксов, «Итого доменов: 0», пустой hostlist. Переключение
стратегий и редактирование — случайное совпадение окна реконструкции, а не
связанные сущности.

**Фикс — 4 слоя, стирание невозможно:**
1. `MainActivity.onCreate` сразу после создания store:
   `domainSetDraftGroups = storedDomainSelection().groups` — черновик существует
   до первого TextWatcher-события;
2. `SettingsMergeUi.autosaveAction`: первое правило
   `draft.groups.isEmpty() → Skip` (неинициализированный черновик не персистится);
3. `DomainSetStore.save`: `groups.isEmpty()` → `Rejected(EmptyGroups)` —
   легальный UI не может создать такой набор (выключенные группы = `enabled=false`);
4. `DomainSetStore.load`: `groups.isEmpty()` → `Corrupt` — уже стёртые устройства
   лечатся: built-in группы возвращаются, статус «повреждён — группы по умолчанию».

**Доказательство (CI, ветка arena/b475b162-test):** RED 3 JVM-теста
(gates 124→127, run `49246657320` — gradle FAILED) → GREEN `e939686`+compile-фикс
`76df102` (return в expression-body `load()` запрещён → block body), run
`49249755799` **SUCCESS 127/127** → мутации: MB1 `49250891681`,
MB2-соло `49252612490`, MB3-соло `49253214840` — каждая соло красная на
gradle-шаге → полный restore `923cba6`, run `49253689103` **SUCCESS**.

**Устройство (device-bulk):** сценарий — выбрать группы → свернуть/поворот →
вернуться: группы и домены на месте; чистая установка → «Обрабатывается весь
трафик» без ошибок.
