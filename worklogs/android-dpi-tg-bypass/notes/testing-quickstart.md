# Testing quickstart card (методичка)

Обновлено: 2026-12-19. Источники истины: `.github/skills/android-increment-workflow/SKILL.md`,
`.github/skills/android-adversarial-review/SKILL.md`. Эта карточка — короткий пульт, не замена скиллам.

## A. Пульт пользователя (VS Code, Windows)

| Зачем | Команда | Примечание |
|---|---|---|
| Быстрый локальный гейт (паритет push-лайна CI) | `.\gradlew.bat --no-daemon :app:lintDebug :app:assembleDebug :app:testDebugUnitTest :app:assembleDebugAndroidTest` | lint + APK + юнит-тесты + androidTest-APK. Правильная повседневная команда |
| Инструментация на эмуляторе (без мутаций) | `.\gradlew.bat :app:connectedDebugAndroidTest` (опц. фильтр класса) | эмулятор должен быть загружен (`adb devices` → `device`) |
| Полный device-гейт на эмуляторе (мутации + публикация логов) | `.\github\scripts\run_i02_hev_acceptance.ps1 -Adb 'D:\Android\Sdk\platform-tools\adb.exe'` | preflight → baseline → мутации; сам публикует `test logs: … [skip ci]` |
| Приёмка на телефоне (handshake) | `.\github\scripts\run_acceptance.ps1 -RunId <от агента> -ExpectSha <от агента>` | строку всегда выдаёт агент; одна команда → JSON-вердикт в репо | — полный прогон (по умолчанию): unit-гейт целиком (`:app:testDebugUnitTest`, включая Tg*) + instrumented на устройстве, один вердикт

Правила: (1) в один момент времени только один гейт (не параллелить python/jvm и
эмуляторные сессии); (2) после device-прогона сообщить агенту RUN_ID/итог — дальше
его работа; (3) `adb devices` перед любым device-прогоном; (4) телефон — только через
handshake-строку агента (там уже подставлены RUN_ID и SHA).

## B. Инструкция для новой сессии агента (вставить как есть)

```
Работай строго по скиллам .github/skills/android-increment-workflow (планы/код/операции)
и .github/skills/android-adversarial-review (code review). Ключевые правила:
1. Ветка arena/4c83a3ed-test — единственная. Не переключать/переименовывать ветки,
   не force-push, не reset --hard. При расхождении с remote — реалайн-рецепт из §5 скилла.
2. Гейты последовательно: bash scripts/test_local.sh → bash scripts/git_actions_ci.sh
   (пушить только при чистом дереве; НЕ пушить, пока lane=full в полёте — отменяет прогон).
3. Устройство/эмулятор: gh workflow run android-ci.yml --ref arena/4c83a3ed-test -f lane=full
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

- `scripts/test_local.sh` (python 230 + mypy + релей и журнал на JVM) — быстрая истина агента, каждый диф.
- `scripts/git_actions_ci.sh` — истина CI для закоммиченного HEAD (JVM-полный + аннотации).
- `run_i02_hev_acceptance.ps1` — истина эмулятора + мутационная чувствительность VPN-пути.
- `run_acceptance.ps1` + `await_device_evidence.sh` — истина физического устройства (handshake).
- `scripts/triage_ci_run.py` — классификация отказов CI (среда/продукт/непонятно).

## D. Где держать чистый код

`--jvm-class` и шаг [3/3] полного прогона собирают тест вместе с файлами, до которых дотягиваются
по именам классов. Файл с `android.net`, `android.util.Log` и подобным так не соберётся, а функцию
с маленькой буквы из чужого файла сборщик сам не найдёт (`unresolved reference`).

- Логику держите в файле без Android, рядом с её типами.
- Вызовы Android держите отдельно и тонко (`SaveVote.kt`, `ByedpiEngineService.kt`).
- Перед коммитом: `bash scripts/test_local.sh --jvm-class <КлассТеста>`.
