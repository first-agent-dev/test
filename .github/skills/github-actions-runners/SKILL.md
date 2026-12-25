---
name: github-actions-runners
description: Run, diagnose, retrieve artifacts from, and safely modify this repository's GitHub-hosted Android Actions runners.
---

# GitHub Actions runners — рабочий порядок

## Перед запуском

1. Прочитай `.github/workflows/android-ci.yml`, `.github/scripts/summarize_android_test_results.py` и `worklogs/android-dpi-tg-bypass/acceptance/tests/README.md`.
2. Оставайся на текущей ветке. Проверь `git branch --show-current`, `git status --short` и `git diff --check`; не переключай и не переименовывай ветку.
3. Проверь точные test selectors, ожидаемое число тестов и файлы, которые workflow загружает как artifacts. Не называй сборку Android acceptance без соответствующего Android runner.
4. **Обязательный adversarial diff review до каждого Actions запуска:** прочитай весь diff относительно базового commit (включая workflow, тесты и summarizer), попробуй найти, как изменение могло ослабить acceptance: удалённые/пропущенные selectors, ослабленные assertion/timeout/status oracle, изменённый expected set, скрытый failure/exit code, небезопасная cleanup, неправильный scope/UID/маршрут, тесты, проходящие при сломанном producer/caller. Сверь новый и прежний test contract и mutation kill-targets. Зафиксируй результат review; если нашёл проблему — исправь и повтори review, не запускай Actions.
5. Сначала запусти доступные локальные проверки (harness/unit tests, `bash -n`, `git diff --check`), проверь diff и только затем commit/push или dispatch. Не запускай Actions при незакоммиченных изменениях: workflow проверит запушенный SHA.
6. Не утверждай, что в checkout нет Gradle wrapper: в репозитории закреплены `gradlew`, `gradlew.bat` и wrapper JAR.
7. **Не утверждай, что в песочнице Arena нет Java — это неправда, и на этом агенты путаются.** Локальный JVM-стенд поднимается за секунды: `bash scripts/restore.sh --env-only` ставит JDK 25 из pypi и Kotlin 2.5.0 из npm, стабы лежат в `scripts/local_jvm/stubs/`. **Собирай наш env и используй его:** `bash scripts/restore.sh --env-only`, затем `bash scripts/test_local.sh` (или `--jvm-class A B` / `--closure-gate`) — это настоящее локальное JVM evidence, а не его отсутствие. Недоступны в песочнице Android SDK, Gradle и NDK (`services.gradle.org` и `dl.google.com` закрыты), поэтому `:app:assembleDebug` / `lintDebug` / `testDebugUnitTest` и emulator даёт только GitHub-hosted runner — он сам ставит JDK 17, Gradle 9.6.0 и Android SDK. Про слои CI и что чем доказывается — скилл `local-jvm-and-ci-layers`.

## Запуск workflow

### Особенность закреплённого android-emulator-runner

Для текущего pin `reactivecircus/android-emulator-runner@a421e43855164a8197daf9d8d40fe71c6996bb0d` поле `with.script` разбирается построчно: action запускает строки в отдельных `/usr/bin/sh -c`. Поэтому shell-переменные, функции и `trap`, объявленные в одной строке, недоступны в следующей. Stateful setup/cleanup/Gradle нельзя раскладывать на несколько строк `script`; передавай одной строкой вызов репозиторного Bash-хелпера, например:

```yaml
script: bash .github/scripts/run_android_acceptance.sh
```

Внутри одного Bash-процесса хелпер должен владеть PID logcat, `trap`, вызовом Gradle и возвратом исходного exit status. Сначала сверь точные Android selectors в helper с workflow/test contract и строгим summarizer; не меняй selectors и не ослабляй нулевой/несовпадающий XML gate ради зелёного run.

Сбой вида `stop_logcat: not found`, после которого shell сообщает о незакрытом `if ... gradle` (`expecting then`), означает, что action сломал shell-контекст **до Gradle**: ни один instrumentation selector не исполнялся, и это не результат приложения/валидатора. QEMU-сообщение о размере logcat buffer само по себе не доказывает сбой ADB.

Перед CI запуском проверь runner adapter E2E (`worklogs/android-dpi-tg-bypass/acceptance/tests/test_android_acceptance_runner.py`): тест проходит от workflow-вызова до helper и проверяет точные selector argv, сохранённый logcat, cleanup дочернего процесса и сохранение Gradle exit status на success и failure. Workflow запускает его в JVM job до emulator job.

1. Измени код, тесты, manifest или `.github/workflows/**` локально и проверь diff.
2. Для JVM `@Test` не поддерживается ручная Gradle selector-регистрация: CI запускает полный `:app:testDebugUnitTest`, а `summarize_jvm_test_results.py` сравнивает source-discovery с фактическим JUnit XML. Для нового Android instrumentation selector обнови `.github/android-acceptance-manifest.json` (entry + profile) и связанный plan/host tests; `summarize_android_test_results.py` получает expected set из manifest. Сохраняй строгую проверку missing/unexpected/duplicate/skipped и полный test outcome.
3. Чтобы Actions видел изменения, закоммить и отправь их только в текущую ветку: `git push origin "$(git branch --show-current)"`. Push запускает workflow для путей из `paths` (включая `scripts/**`, `mypy.ini`, `.github/skills/**`); документационные изменения вне этих путей требуют ручного запуска после push:
   ```bash
   gh workflow run android-ci.yml --ref "$(git branch --show-current)"
   ```
   Workflow dispatch запускает **последний запушенный commit**, не незакоммиченный рабочий каталог.
4. Найди свежий запуск этой ветки и сверь его SHA с ожидаемым commit:
   ```bash
   gh run list --workflow android-ci.yml --branch "$(git branch --show-current)" --limit 5
   gh run view RUN_ID --json status,conclusion,headSha,headBranch,event,workflowName,url,jobs
   ```
5. **Сразу после получения нового RUN_ID начинай наблюдение** с интервалом 15 секунд; дождись завершения и сохрани фактический exit status команды (не запускай фоновое наблюдение, не переходи к unrelated работам и не делай вывод по промежуточному статусу):
   ```bash
   gh run watch RUN_ID --exit-status --interval 15
   ```
   Код возврата этой команды отражает итог workflow, а не обязательно числовой exit code команды Gradle. Не делай вывод по одному зелёному job: после завершения проверь каждый обязательный job и его conclusion.

## Алгоритм сбора картины run (главная страница / Checks — сначала)

Цель — классифицировать прогон по доступной странице run и Check-аннотациям; не скачивать ZIP «на всякий случай».

1. **Идентифицируй ровно тот run и SHA**, который анализируешь:
   ```bash
   gh run view RUN_ID --json databaseId,workflowName,event,headBranch,headSha,status,conclusion,createdAt,updatedAt,url,jobs
   ```
   Запиши branch, commit, workflow, event, общее состояние и время. Не смешивай результаты разных SHA/attempt.
2. **Разверни jobs и шаги**, чтобы отделить сборку, запуск тестов, summarizer и загрузку отчётов:
   ```bash
   REPO="$(gh repo view --json nameWithOwner --jq .nameWithOwner)"
   gh api "repos/$REPO/actions/runs/RUN_ID/jobs?per_page=100" \
     --jq '.jobs[] | {id,name,conclusion,started_at,completed_at,steps:[.steps[]|{name,conclusion,started_at,completed_at}]}'
   ```
   Зафиксируй каждый job/step с conclusion и длительностью. Успешный upload и успешный build — разные факты; если instrumentation step не запускался, это не Android feature result.
3. **Собери Check-аннотации для каждого failed/важного job** по его job/check ID из предыдущего ответа:
   ```bash
   gh api --paginate "repos/$REPO/check-runs/JOB_ID/annotations?per_page=100" \
     --jq '.[] | {annotation_level,title,message,path,start_line,end_line}'
   ```
   В этом workflow начни с `Android instrumentation summary`: она сообщает collected/pass/fail/error/skipped, missing/unexpected selectors и outcome каждого selector. Затем проверь per-test annotations (`Android instrumentation result`), `Gradle build diagnostics`, fixture/network, emulator setup/focus diagnostics и upload предупреждения. Перечисли точные исходы, не только общий conclusion. Если summary-аннотации нет, сравни per-test entries с exact selector set/summarizer contract; недостающая сводка сама по себе не доказывает, что тесты не собраны.
4. **Сверь runner/setup доказательства** из annotations и завершённых шагов: API/image/ABI/AVD, cache/SDK/KVM, emulator boot, diagnostics, fixture bind/request logs, focus snapshot. Разделяй наблюдаемое и вывод: например, host fixture GET не доказывает emulator UID route; shell TCP route не доказывает app-UID route; `RootViewWithoutFocusException` — instrumentation `ERROR`, не продуктовый `FAIL`.
5. **Проверь список артефактов по метаданным**, не скачивая их автоматически:
   ```bash
   gh api "repos/$REPO/actions/runs/RUN_ID/artifacts?per_page=100" \
     --jq '.artifacts[] | {name,expired,size_in_bytes,created_at}'
   ```
   Отметь, какие артефакты существуют, их размер/expiry. Успешный upload step при `if-no-files-found: warn` не гарантирует наличие ZIP.
6. **Логи/ZIP запрашивай только для конкретного нерешённого вопроса.** Если Check-аннотации дают полный selector verdict, для обычной классификации run они достаточны. Если нужен timeline/stack конкретного теста, один раз попробуй `gh run view RUN_ID --log-failed`; если нужен XML/HTML/logcat для root cause, один раз попробуй скачать только известный существующий artifact:
   ```bash
   mkdir -p /tmp/android-run-RUN_ID
   gh run download RUN_ID -n android-emulator-reports-RUN_ID -D /tmp/android-run-RUN_ID
   ```
   При `EOF` зафиксируй точный storage host без query/signature и тип сбоя (`LOG_TRANSPORT_FAILURE`), не повторяй ту же загрузку/endpoint. Если без файла root cause действительно заблокирован, попроси у пользователя только точный artifact/run, объяснив конкретный вопрос; не запрашивай ZIP для каждого прогона.
7. **Сформируй результат четырьмя категориями:** подтверждённые факты; классификация FAIL vs infrastructure/runner ERROR vs transport failure; неизвестное/не доказанное; следующий шаг. `RootViewWithoutFocusException`, missing XML, skipped/duplicate/mismatched selectors, отсутствующий required artifact или недоступность нужного oracle — не PASS. Expected-red отсутствующего producer показывает только чувствительность/отсутствие реализации, не acceptance. Эмулятор не доказывает physical-device, carrier/DPI, Telegram/YouTube или release efficacy.

## Различение ошибок

- Assertion/Gradle stack trace: сопоставь assertion с точным selector и acceptance contract.
- `Timeout waiting for emulator to boot` до старта tests: runner/setup infrastructure; selectors не запускались.
- Timeout внутри запущенного теста: исследуй route/fixture/test UID и runner; не классифицируй автоматически как продуктовую ошибку.
- `RootViewWithoutFocusException`: test execution ERROR; проверь focus/window snapshot отдельно от продуктовых assertions.
- `cancelled`: проверь concurrency/отмену.
- Не используй `gh run rerun` для Android CI: у попыток архивы с одинаковым именем, и в `run-logs/…-attempt-2-…` попадает архив первой попытки. Запускай новый run.
- В logcat отдельного теста нет буфера `system`. Отсутствие в нём строк `NotificationService` или `ActivityManager` ничего не доказывает; смотри `instrumentation-logcat.txt` и `live-device-failure-diagnostics.txt`.
- `gh run view --log-failed`/artifact `EOF`: только transport failure; используй доступные API metadata/Check annotations, не объявляй это причиной job failure.
- При старом shell-context симптоме (`stop_logcat: not found` плюс `expecting then`) action сломал shell до Gradle: instrumentation selectors не исполнялись.

## Получение отчёта/artifact

1. Эмуляторный job пытается загрузить artifact `android-emulator-reports-RUN_ID` (retention 14 дней): Gradle HTML reports, JUnit/device test results, connected-test additional output/logs и startup diagnostics. JVM job загружает `android-jvm-and-debug-RUN_ID`. Успешный шаг upload **не гарантирует наличие artifact**: при `if-no-files-found: warn` GitHub может только выдать предупреждение и не создать artifact. Сверяй список artifacts с upload annotations; если artifact отсутствует, выясни причину по предупреждениям и не запускай скачивание вслепую.
2. Узнай точные имена и сроки хранения:
   ```bash
   REPO="$(gh repo view --json nameWithOwner --jq .nameWithOwner)"
   gh api "repos/$REPO/actions/runs/RUN_ID/artifacts" \
     --jq '.artifacts[] | [.id,.name,.expired,.size_in_bytes] | @tsv'
   ```
3. Чтобы получить и распаковать artifact CLI-командой (CLI извлекает содержимое, не оставляет исходный ZIP):
   ```bash
   mkdir -p /tmp/android-run-RUN_ID
   gh run download RUN_ID -n android-emulator-reports-RUN_ID \
     -D /tmp/android-run-RUN_ID
   find /tmp/android-run-RUN_ID -type f
   ```
4. Для ручного получения **исходного ZIP** предложи пользователю открыть run в GitHub UI и скачать файл из **Artifacts** (если его браузер имеет доступ к storage-host). Не считай локально пересобранный ZIP оригинальным artifact. Храни доступные ZIP/отчёты в `/tmp`, не добавляй их в Git.
5. Сначала прочитай `TEST-*.xml` и summarizer output; затем смотри HTML report и logcat конкретного теста. Сверь имя artifact и `headSha`, чтобы не анализировать отчёт от другого commit.

## Изменение runner/workflow

1. Меняй **репозиторий**, не эфемерную GitHub VM: hosted runner уничтожается после job. Основные файлы — `.github/workflows/android-ci.yml`, `.github/workflows/android-release.yml`, `.github/scripts/summarize_android_test_results.py`, Gradle config и тесты.
2. Сохраняй минимальные permissions, таймауты, `if: always()` для отчётных/upload шагов, retention и проверку точной коллекции. Pin GitHub Actions по полному commit SHA; меняй pin осознанно и указывай версию комментарием.
3. Не печатай secrets, keystore, токены или подписанные значения в логах. Не выдавай secrets в PR из недоверенных fork.
4. Для нового output добавь его в `upload-artifact` `path`; для новых/переименованных selectors обнови workflow и summarizer синхронно. Проверь локально Python-скрипт/плановые тесты, YAML и `git diff --check`, затем push и прочитай реальный Actions run.
5. Для emulator startup failures собирай базовые runner/SDK/KVM diagnostics отдельным preflight-шагом и дополняй их AVD-specific diagnostics через hook. Если action завершится до hook, preflight всё равно должен оставить файл в upload paths. Проверь, что ожидаемые файлы действительно созданы. После изменения runner-кода проверь отчётный путь на успешном и известном failing/empty-selector сценарии. Не ослабляй summarizer, чтобы получить зелёный CI; исправь причину.
6. Для adapter/helper изменений добавь E2E-проверку и запусти три targeted kill-check: удалить/обойти Gradle producer (helper invocation), убрать logcat cleanup trap и обойти workflow→helper edge. Проверка обязана стать красной в каждом случае; восстанови файлы и повтори полный plan/schema-v2 suite. Эти локальные мутации проверяют чувствительность теста, но не заменяют Actions runtime evidence.
7. В ledger запиши commit, run ID/link, runner/job, точные selectors, conclusion/сводку, artifact name и путь к сохранённому отчёту; укажи отдельно assertion, инфраструктурную ошибку и недоступность log/artifact storage.

## Ограничения доказательств

GitHub-hosted emulator доказывает только то, что конкретно запускалось в указанном CI окружении. Не называй emulator PASS проверкой Nothing Phone, carrier/DPI bypass, Telegram upload/download, YouTube playback или release readiness без соответствующего реального E2E evidence.
