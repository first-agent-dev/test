# Release notes convention (curated)

Один файл на тег: `v<versionName>.md` в этом каталоге (имя = точное имя тега релиза).
`android-release.yml` при публикации использует этот файл как тело release-notes
(`gh release create --notes-file`); если файла нет — fallback на `--generate-notes`
(авто-changelog). Скрипт `scripts/bump_version.py` печатает рекомендуемое имя тега.

Формат файла: короткие секции **Highlights / Fixes / Notes** + строка
`**Full Changelog**: …/compare/<prev-tag>...<tag>` внизу (как в авто-notes).
Проверять перед публикацией: версия в `app/build.gradle.kts` == тег без `v`.
