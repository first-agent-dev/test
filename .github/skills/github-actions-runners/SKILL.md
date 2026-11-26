---
name: github-actions-runners
description: Run, diagnose, retrieve artifacts from, and safely modify this repository's GitHub-hosted Android Actions runners.
---

# GitHub Actions runners — рабочий порядок

## Перед запуском

1. Прочитай `.github/workflows/android-ci.yml`, `.github/scripts/summarize_android_test_results.py` и `worklogs/android-dpi-tg-bypass/acceptance/tests/README.md`.
2. Оставайся на текущей ветке. Проверь `git branch --show-current`, `git status --short` и `git diff --check`; не переключай и не переименовывай ветку.
3. Проверь точные test selectors, ожидаемое число тестов и файлы, которые workflow загружает как artifacts. Не называй сборку Android acceptance без соответствующего Android runner.
4. Не рассчитывай на локальный Android build в этой Arena-среде: в checkout нет Gradle wrapper, а локальные JDK/Gradle/Android SDK/emulator/NDK недоступны. Workflow сам ставит JDK 17 и Gradle 9.6.0; используй GitHub-hosted runner для Android build/emulator evidence.

## Запуск workflow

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
5. Дождись завершения и сохрани итоговый exit status:
   ```bash
   gh run watch RUN_ID --exit-status
   ```
   Код возврата этой команды отражает итог workflow, а не обязательно числовой exit code команды Gradle. Не делай вывод по одному зелёному job: проверь каждый обязательный job и его conclusion.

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
3. Различай причины: `failure` с assertion/Gradle stack trace — проверь продуктовый код и тест; `timed_out` — найди последний завершённый шаг и зависший процесс; `cancelled` — проверь concurrency/отмену; ошибка setup, SDK, KVM, selector collection, отсутствие тестов или загрузки artifact — это runner/инфраструктура и **ERROR/BLOCKED**, не feature PASS.
4. Для этого проекта проверь сводку `Android instrumentation results` и annotations от summarizer. Требуй ровно объявленные selectors: пропуск, нулевой сбор, дубликат или mismatch не является PASS. При assertion failure изучи JUnit XML, HTML report и соответствующий logcat, а не только строку `Gradle failed`.
5. Если CLI показывает `EOF` при `gh run view --log` или `gh run download`, не повторяй команду без изменений и не записывай это в ошибку теста. GitHub может отдавать логи/artifacts через отдельные storage-hosts, недоступные из среды. Открой `gh run view RUN_ID --web` и прочитай job logs / скачай artifact из браузера; зафиксируй, что CLI-download заблокирован сетью.

## Получение отчёта/artifact

1. Эмуляторный job всегда пытается загрузить artifact `android-emulator-reports-RUN_ID` (retention 14 дней): Gradle HTML reports, JUnit/device test results и connected-test additional output/logs. JVM job загружает `android-jvm-and-debug-RUN_ID`.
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
4. Чтобы получить **исходный ZIP**, открой run в GitHub UI и скачай нужный файл из **Artifacts** на странице run. Не считай локально пересобранный ZIP оригинальным artifact. Храни скачанные ZIP/отчёты в `/tmp`, не добавляй их в Git.
5. Сначала прочитай `TEST-*.xml` и summarizer output; затем смотри HTML report и logcat конкретного теста. Сверь имя artifact и `headSha`, чтобы не анализировать отчёт от другого commit.

## Изменение runner/workflow

1. Меняй **репозиторий**, не эфемерную GitHub VM: hosted runner уничтожается после job. Основные файлы — `.github/workflows/android-ci.yml`, `.github/workflows/android-release.yml`, `.github/scripts/summarize_android_test_results.py`, Gradle config и тесты.
2. Сохраняй минимальные permissions, таймауты, `if: always()` для отчётных/upload шагов, retention и проверку точной коллекции. Pin GitHub Actions по полному commit SHA; меняй pin осознанно и указывай версию комментарием.
3. Не печатай secrets, keystore, токены или подписанные значения в логах. Не выдавай secrets в PR из недоверенных fork.
4. Для нового output добавь его в `upload-artifact` `path`; для новых/переименованных selectors обнови workflow и summarizer синхронно. Проверь локально Python-скрипт/плановые тесты, YAML и `git diff --check`, затем push и прочитай реальный Actions run.
5. После изменения runner-кода обязательно проверь сам отчётный путь на успешном и известном failing/empty-selector сценарии. Не ослабляй summarizer, чтобы получить зелёный CI; исправь причину.
6. В ledger запиши commit, run ID/link, runner/job, точные selectors, conclusion/сводку, artifact name и путь к сохранённому отчёту; укажи отдельно assertion, инфраструктурную ошибку и недоступность log/artifact storage.

## Ограничения доказательств

GitHub-hosted emulator доказывает только то, что конкретно запускалось в указанном CI окружении. Не называй emulator PASS проверкой Nothing Phone, carrier/DPI bypass, Telegram upload/download, YouTube playback или release readiness без соответствующего реального E2E evidence.
