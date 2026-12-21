# Testing quickstart card (методичка)

Обновлено: 2026-12-19. Источники истины: `.github/skills/android-increment-workflow/SKILL.md`,
`.github/skills/android-adversarial-review/SKILL.md`. Эта карточка — короткий пульт, не замена скиллам.

## A. Пульт пользователя (VS Code, Windows)

| Зачем | Команда | Примечание |
|---|---|---|
| Быстрый локальный гейт (паритет push-лайна CI) | `.\gradlew.bat --no-daemon :app:lintDebug :app:assembleDebug :app:testDebugUnitTest :app:assembleDebugAndroidTest` | lint + APK + юнит-тесты + androidTest-APK. Правильная повседневная команда |
| Инструментация на эмуляторе (без мутаций) | `.\gradlew.bat :app:connectedDebugAndroidTest` (опц. фильтр класса) | эмулятор должен быть загружен (`adb devices` → `device`) |
| Полный device-гейт на эмуляторе (мутации + публикация логов) | `.\github\scripts\run_i02_hev_acceptance.ps1 -Adb 'D:\Android\Sdk\platform-tools\adb.exe'` | preflight → baseline → мутации; сам публикует `test logs: … [skip ci]` |
| Приёмка на телефоне (handshake) | `.\github\scripts\run_acceptance.ps1 -RunId <от агента> -ExpectSha <от агента>` | строку всегда выдаёт агент; одна команда → JSON-вердикт в репо |

Правила: (1) в один момент времени только один гейт (не параллелить python/jvm и
эмуляторные сессии); (2) после device-прогона сообщить агенту RUN_ID/итог — дальше
его работа; (3) `adb devices` перед любым device-прогоном; (4) телефон — только через
handshake-строку агента (там уже подставлены RUN_ID и SHA).

## B. Инструкция для новой сессии агента (вставить как есть)

```
Работай строго по скиллам .github/skills/android-increment-workflow (планы/код/операции)
и .github/skills/android-adversarial-review (code review). Ключевые правила:
1. Ветка arena/1a6b86a9-test — единственная. Не переключать/переименовывать ветки,
   не force-push, не reset --hard. При расхождении с remote — реалайн-рецепт из §5 скилла.
2. Гейты последовательно: bash scripts/test_local.sh → bash scripts/git_actions_ci.sh
   (пушить только при чистом дереве; НЕ пушить, пока lane=full в полёте — отменяет прогон).
3. Устройство/эмулятор: gh workflow run android-ci.yml --ref arena/1a6b86a9-test -f lane=full
   (эмуляторная истина ≠ push-лайн). Отказ CI — СНАЧАЛА scripts/triage_ci_run.py <run-id>,
   действуй по его VERDICT (0 среда / 1 продукт / 2 добирай доказательства).
4. Device-приёмка — handshake: выдай пользователю строку
   .\.github\scripts\run_acceptance.ps1 -RunId device-<UTC> -ExpectSha <полный SHA>
   и запусти scripts/await_device_evidence.sh <RUN_ID> --expect-sha <SHA>. Ничего не
   исполнять на машине пользователя. Exit-код watcher = вердикт (0/1/2/3/4/5);
   STALE/TIMEOUT/SCHEMA ⇒ device-гейт открыт, запрос повторить.
5. Каждый минимальный диф: гейт зелёный → запись в ledger.md (что/доказательства/остаток)
   → коммит → push. Мета-пины (test_plan_consistency) едут в том же коммите, что и тесты.
6. Контракты/инварианты менять только с обоснованием и решением пользователя;
   не ослаблять гейты ради зелёного. При неоднозначности — задать вопрос.
```

## C. Кто чем владеет (напоминание)

- `scripts/test_local.sh` (python 230 + mypy + journal JVM) — быстрая истина агента, каждый диф.
- `scripts/git_actions_ci.sh` — истина CI для закоммиченного HEAD (JVM-полный + аннотации).
- `run_i02_hev_acceptance.ps1` — истина эмулятора + мутационная чувствительность VPN-пути.
- `run_acceptance.ps1` + `await_device_evidence.sh` — истина физического устройства (handshake).
- `scripts/triage_ci_run.py` — классификация отказов CI (среда/продукт/непонятно).

## D. Правило размещения чистого кода (closure-истина, сага F1)

**Pure-фабрики событий и прочие чистые top-level функции кладите в файлы, входящие в ОБА
локальных closure, — практически: рядом с их DTO** (`NextAdmission` → в `EngineOrchestrator.kt`,
события `TelemetryEventType` → в `TelemetryEvent.kt`). Иначе локальная истина ломается тихо:
фиксированный journal-subset (`test_local.sh` [3/3]) компилирует свой закрытый список файлов
и не тянет зависимости извне, а `--jvm-class`-closure эвристически подключает файлы только по
именам классов (lowercase-символы сам не подтягивает) — функция из «чужого» файла даёт
`closure stalled; unresolved reference` и на новом тесте, и на существующих. Андорид-загрязнённые
файлы (`DpiTelemetry.kt` и т.п.) в JVM-closure не входят вовсе: чистый код из них не вызывать.
Проверка перед коммитом: `bash scripts/test_local.sh --jvm-class <КлассТеста>` — closure обязан
собраться. (Прецедент: F1 ревью 2026-12-21 — `nextAdmissionEvent` в Android-файле ломал
`EngineOrchestratorTest` целиком; GA при этом был зелёный.)
