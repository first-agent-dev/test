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
6. Не рассчитывай на локальный Android build в этой Arena-среде: в checkout нет Gradle wrapper, а локальные JDK/Gradle/Android SDK/emulator/NDK недоступны. Workflow сам ставит JDK 17 и Gradle 9.6.0; используй GitHub-hosted runner для Android build/emulator evidence.

## Запуск workflow

### Особенность закреплённого android-emulator-runner

Для текущего pin `reactivecircus/android-emulator-runner@a421e43855164a8197daf9d8d40fe71c6996bb0d` поле `with.script` разбирается построчно: action запускает строки в отдельных `/usr/bin/sh -c`. Поэтому shell-переменные, функции и `trap`, объявленные в одной строке, недоступны в следующей. Stateful setup/cleanup/Gradle нельзя раскладывать на несколько строк `script`; передавай одной строкой вызов репозиторного Bash-хелпера, например:

```yaml
script: bash .github/scripts/run_android_acceptance.sh
```

Внутри одного Bash-процесса хелпер должен владеть PID logcat, `trap`, вызовом Gradle и возвратом исходного exit status. Сначала сверь точные Android selectors в helper с workflow/test contract и строгим summarizer; не меняй selectors и не ослабляй нулевой/несовпадающий XML gate ради зелёного run.

Сбой вида `stop_logcat: not found`, после которого shell сообщает о незакрытом `if ... gradle` (`expecting then`), означает, что action сломал shell-контекст **до Gradle**: ни один instrumentation selector не исполнялся, и это не результат приложения/валидатора. QEMU-сообщение о размере logcat buffer само по себе не доказывает сбой ADB.

Перед CI запуском проверь runner adapter E2E (`worklogs/android-dpi-tg-bypass/acceptance/tests/test_android_acceptance_runner.py`): тест проходит от workflow-вызова до helper и проверяет точные selector argv, сохранённый logcat, cleanup дочернего процесса и сохранение Gradle exit status на success и failure. Workflow запускает его в JVM job до emulator job.

1. Измени код, тесты или `.github/workflows/**` локально и проверь diff.
2. Если нужны новые тесты, обнови **вместе** Gradle selector в workflow и `EXPECTED` в `summarize_android_test_results.py`; сохрани строгую проверку отсутствующих, лишних, повторных и skipped тестов.
3. Чтобы Actions видел изменения, закоммить и отправь их только в текущую ветку: `git push origin "$(git branch --show-current)"`. Для Android CI push запускает workflow, если изменён путь из `paths` в workflow. Для документационных изменений вне этих путей используй ручной запуск после push:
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

## Чтение ошибок

1. Посмотри общий статус и jobs через `gh run view RUN_ID`; затем прочитай упавшие шаги:
   ```bash
   gh run view RUN_ID --log-failed
   gh run view RUN_ID --verbose
   ```
2. Если известен job ID, запроси его шаги через API:
   ```bash
   REPO="$(gh repo view --json nameWithOwner --jq .nameWithOwner)"
   gh api "repos/$REPO/actions/runs/RUN_ID/jobs" \
     --jq '.jobs[] | {name,conclusion,steps:[.steps[] | select(.conclusion != "success") | {name,conclusion,number}]}'
   gh run view RUN_ID --log --job JOB_ID
   ```
3. Различай причину по **step conclusions, тексту annotations и логам**, а не только по заключению job: assertion/Gradle stack trace — проверь код и тест; `Timeout waiting for emulator to boot` до старта тестов — runner/инфраструктура, даже если job имеет conclusion `failure`; timeout уже запущенного теста требует проверки и теста, и runner. `cancelled` — проверь concurrency/отмену. Ошибки setup, SDK, KVM, selector collection, отсутствие ожидаемых тестов или недоступность логов/artifacts — это **ERROR/BLOCKED**, не feature PASS. Отдельно классифицируй сбой получения логов как `LOG_TRANSPORT_FAILURE`, а не как причину падения workflow.
   Если видишь shell-context сигнатуру из раздела выше, сначала исправь адаптер runner-а; не интерпретируй такой запуск как Android runtime evidence.
4. Для этого проекта проверь сводку `Android instrumentation results` и annotations от summarizer. Требуй ровно объявленные selectors: пропуск, нулевой сбор, дубликат или mismatch не является PASS. При assertion failure изучи JUnit XML, HTML report и соответствующий logcat, а не только строку `Gradle failed`.
5. Если CLI показывает `EOF` при `gh run view --log` или `gh run download`, классифицируй это как `LOG_TRANSPORT_FAILURE`, а не как ошибку теста. Не повторяй ту же загрузку многократно и не утверждай, что сеть заблокирована, пока это не подтверждено: GitHub перенаправляет загрузки на отдельные storage-hosts, и `EOF` может означать сетевой сбой/ограничение на этом переходе. Получи доступные метаданные и annotations через GitHub API:
   ```bash
   REPO="$(gh repo view --json nameWithOwner --jq .nameWithOwner)"
   gh api "repos/$REPO/actions/runs/RUN_ID/jobs" \
     --jq '.jobs[] | {id,name,conclusion,steps:[.steps[] | {name,conclusion,number}]}'
   gh api "repos/$REPO/check-runs/JOB_ID/annotations" \
     --jq '.[] | {annotation_level,message,path,start_line}'
   gh api "repos/$REPO/actions/runs/RUN_ID/artifacts" \
     --jq '.artifacts[] | {name,expired,size_in_bytes}'
   ```
   При необходимости один раз проверь job-log endpoint напрямую (`gh api "repos/$REPO/actions/jobs/JOB_ID/logs"`), но он также может перенаправить на недоступный storage-host — это не обход сетевой проблемы. Если API метаданные доступны, а загрузка лога/artifact завершается `EOF`, сообщи о сбое транспорта, укажи точный host из ошибки (без query string/подписанной URL) и приложи доступные annotations. `gh run view RUN_ID --web` предлагай только как ручной вариант для пользователя; не считай его гарантированным способом получить лог из агентской среды.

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
