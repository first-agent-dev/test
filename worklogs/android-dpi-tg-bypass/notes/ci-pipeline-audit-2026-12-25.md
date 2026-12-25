# Аудит CI-пайплайна: дефекты, легаси, хрупкие места (2026-12-25)

Задача владельца: «внятный, maintainable, надёжный CI-пайплайн без легаси и хрупких систем,
что разрослись». Ниже — что нашёл, что исправлено, что я сначала назвал дефектом и забрал назад,
и что осталось предложением.

Проверял по коду и по API GitHub Actions. Каждый пункт либо воспроизведён, либо снят.

---

## 1. Исправлено

### D1. CI гонял 15 python-модулей из 33 — 18 не запускались никогда
`android-ci.yml` перечислял модули поимённо, и список тихо устарел по мере добавления тестов.
Не гонялись в том числе тесты самой обвязки CI: `test_emulator_runtime_dependencies`,
`test_emulator_setup_diagnostics`, `test_emulator_runner_disk_space`, `test_avd_userdata_normalization`
(все четыре — pre-launch эмулятора), `test_android_attempt_journal` (его зовёт `run_android_acceptance.sh`),
`test_android_target_state`, `test_android_test_result_merge`, `test_gradle_launcher`,
`test_gradle_auto_log_publishing`, `test_full_gate_log_publication`, `test_run_test_with_logs`,
`test_device_evidence_scripts`, `test_local_toolchain_discovery`, `test_version_bump_script`,
`test_windows_android_orchestrator`, `test_gradle_github_fallback`, `test_android_test_results`.

Доказано: прогнал все 18 по одному — все OK; полный `discover` даёт `Ran 250 tests … OK`.
Локальные ворота были шире CI.

**Исправлено:** 12 отдельных шагов `python3 -m unittest <имя>` заменены одним
`python3 -m unittest discover -s worklogs/android-dpi-tg-bypass/acceptance/tests`. Шагов стало
меньше, покрытие — полное. Пять ручных пинов на имена модулей в `test_plan_consistency.py` заменены
на проверку, что discovery наведён на каталог, где эти модули лежат.

### D2. `run-name` был сломан: каждый ручной прогон назывался `true`
Выражение `… || github.event_name == 'workflow_dispatch' || 'Android CI'` для dispatch сворачивалось
в булево. Проверено по API: `51707612381`, `51705933411`, `51702319158`, `51684555774` — у всех
`display_title == "true"`. В списке Actions это выглядит как мусор.

**Исправлено:** `run-name: ${{ github.event_name == 'workflow_dispatch' && 'Android acceptance (full)' || 'Android CI' }}`.
Заодно имена джоб стали статическими строками вместо выражений.

### D3. Обычный пуш убивал идущую эмуляторную приёмку
Группа конкурентности была одна на всё (`android-ci-<ref>`) с `cancel-in-progress: true`.
Дважды за один день мой собственный пуш отменял 20-минутную джобу на середине: `51702319158`
(отменён в 01:38:19, через 8 секунд после пуша) и `51705933411` (отменён в 02:12:50).

**Исправлено:** группа разведена по типу события — `android-ci-${{ github.event_name }}-<ref>`.
Пуш отменяет только пуши, ручной прогон — только ручные.

### D4. Пуш правок в документы жёг раннеры
В `on.push.paths` и `on.pull_request.paths` стояли `.github/skills/**` и
`worklogs/android-dpi-tg-bypass/**`. Любая правка скилла или записки запускала полный
`jvm-and-build` минуты на четыре. За 2026-12-25 так сгорело пять push-прогонов, три отменены
следующим же пушем.

**Исправлено:** гейтим только то, что может изменить вердикт — `app/**`, `gradle/**`, `gradlew*`,
`*.gradle.kts`, `gradle.properties`, `mypy.ini`, `scripts/**`, `.github/workflows|scripts|actions/**`
и `worklogs/android-dpi-tg-bypass/acceptance/tests/**` (это и есть python-ворота). Скиллы, записи
в worklogs и `*.md` CI больше не запускают. Классификатор `GATED` в `scripts/git_actions_ci.sh`
поправлен тем же изменением — иначе скрипт начал бы отвечать `CI: MISSING` на каждый доковый пуш.
Решение владельца закреплено тестом
`test_documentation_and_skill_pushes_do_not_spend_runner_minutes`.

### D5. `cancelled` выдавался за провал
`git_actions_ci.sh` на любом `conclusion != success` печатал аннотации упавших джоб и выходил с 1.
На этой ветке 3 из 5 push-прогонов — `cancelled`, то есть скрипт регулярно кричал «CI красный»
там, где прогон просто не дошёл до конца.

**Исправлено:** отдельная ветка для `cancelled` с внятным объяснением.

### D6. Отдельная джоба `q29-diagnostic` — легаси, которое ничего не добавляло
Владелец видел в Actions строку «Q29 two-selector emulator diagnostic (non-gating)», которая
всегда `skipped`. Проверка по манифесту показала: её два селектора — **A08**
`DpiNativeLifecycleAcceptanceTest#engineReportsReadyAfterSocksGreetingAndStopReleasesPort` и **A15**
`DpiVpnAcceptanceTest#hevNativeBridgeLoadsPinnedRevisionAndExposesStats` — уже входят в гейтящий
профиль `full` (9 селекторов: A01, A07, A08, A10, A15, A17, A18, A19, A20). То есть отдельная джоба
перезапускала два из тех же девяти. Покрытие не теряется вообще.

**Исправлено:** удалены джоба, её профиль в манифесте, вход `lane` (единственное значение `full`
было чистым легаси; вызов теперь `gh workflow run "Android CI" --ref <ветка>` без `-f`),
условия в именах и `needs` соседних джоб, упоминания в четырёх скриптах GA и четырёх скиллах.
Механизм не-гейтящих профилей **сохранён обобщённо**: загрузчик требует, чтобы `full` был
гейтящим, а любой другой профиль — не-гейтящим подмножеством `full`; runner и суммарайзер берут
признак `gating` из манифеста, а не из имени профиля. Чтобы это оставалось проверяемым без
постоянного мёртвого профиля в репозитории, добавлено переопределение
`ANDROID_ACCEPTANCE_MANIFEST`, и тесты гоняют не-гейтящий профиль на синтетическом манифесте.

### D7. Устаревшее описание входа `lane`
«Run full acceptance, **the A24 retained-vote selector**, or the fixed Q29 diagnostic subset» —
опции были только `full` и `q29-diagnostic`, никакого A24 не существовало. Ушло вместе с D6.

### D8. Пустой `bundle` красил зелёную сборку
Все три upload-шага стояли `if: always()` с `if-no-files-found: error`. Если шаг паблишера логов
падал, output `bundle` пуст → upload падает → зелёная сборка становится красной не по делу.

**Исправлено:** `if: ${{ always() && steps.<id>.outputs.bundle != '' }}`. Строгость сохранена
там, где бандл обязан существовать.

### D9. Устаревшие инструкции в скиллах
`android-pocock` и `android-pstack` описывали профиль `q29-diagnostic`; `strategy-lab` и
`local-jvm-and-ci-layers` давали команду `-f lane=full`; `local-jvm-and-ci-layers` предупреждал,
что прогоны одной ветки отменяют друг друга. Всё приведено в соответствие с новым поведением.

---

## 2. Забрал назад: я назвал это дефектом, проверил — не дефект

### W1. «Релиз не проверяет Android-приёмку, сторож не подключён»
Утверждение верно фактически: `publish-release-apk.yml:43` берёт первый прогон с
`conclusion == "success"`, а на push/PR джоба `emulator-acceptance` пропущена по конструкции,
так что такой `success` означает только JVM/lint/APK. И `verify_same_sha_android_acceptance.py`
действительно не вызывается ни одним workflow — только своим юнит-тестом.

Но это **не недосмотр, а задокументированное решение владельца**. Шапка `android-release.yml`
говорит прямым текстом: «Distribution is intentionally fast… Full API 35 Android acceptance
remains a separate lane… **a successful release does not claim acceptance**». Подключить сторож —
значит противоречить этому решению и сделать публикацию релиза невозможной без ручного
`workflow_dispatch` на точном SHA.

Что здесь действительно стоит поправить — формулировку комментария в `publish-release-apk.yml`:
«only packages what a GREEN Android CI run already built for the very same commit» звучит сильнее,
чем есть, потому что зелёный push-прогон приёмки не выполнял. Это правка текста, не гейта.

### W2. «Мёртвая ссылка `.github/actions/**`»
Каталога действительно нет, и glob сейчас ничего не ловит. Но он безвреден и работает на будущее:
если появится composite action, гейт уже готов. Убирать его — значит получить обратный дефект.
Оставил.

### W3. «Ветка `must be drawn from the full profile` недостижима»
Обнаружил при написании теста: она и правда не может сработать — неизвестный ID отсекается раньше
(«unknown selector ID»), а `full` обязан содержать каждый селектор манифеста. Оставил как
защиту в глубину, но тест теперь проверяет те два инварианта, которые всё и обеспечивают,
и это отражено в комментарии. Заодно поймал настоящую ошибку в своей же правке: `--manifest`
имел default `DEFAULT_MANIFEST`, из-за чего переопределение через env из CLI не действовало;
исправлено на `default=None`.

---

## 3. Предлагаю, но не делал

### P1. Вынести повторяющуюся обвязку в composite action
«Configure Android SDK» (25 строк) повторён 3 раза, «Enable KVM access» 2, «Set up Gradle 9.6.0» 3
с одним и тем же комментарием, «Set up JDK 17» 3. После удаления q29 осталось по 2–3 раза.
Напрашивается `.github/actions/setup-android/`.

**Пока не сделал сознательно.** Это рефакторинг работающего CI, а проверить его локально
невозможно: GitHub Actions в песочнице не запускаются (`services.gradle.org` и `dl.google.com`
закрыты, Gradle и Android SDK не скачиваются). Единственная проверка — yaml-разбор и пины в
тестах, то есть я доказываю синтаксис, а не работоспособность. Такое изменение надо делать
отдельным шагом и с последующим прогоном CI, а не вперемешку с исправлениями.

### P2. `cancel-in-progress` для push-прогонов
Сейчас пуш-прогоны по-прежнему отменяют друг друга. После D4 доковые пуши CI не запускают, так
что массовых отмен не будет, но при частых коммитах в `app/**` отмены возможны. Можно для `push`
ставить `cancel-in-progress: false` — тогда каждый коммит получит свой вердикт, ценой большего
расхода минут. Решение за владельцем.

---

## 4. Что проверено и оказалось в порядке

- `mypy==2.5.0` — пин совпадает в CI и в `scripts/_setup_local_jvm_env.sh`, расхождения версий нет.
- `mypy.ini` накрывает `files = .github/scripts,scripts` — то есть сами CI-скрипты под типами.
- `run_gradle_with_logs.py` выглядит незадействованным, но его вызывает сам `gradlew`
  (строка 258) и `gradlew.bat` — живой.
- `run_hev_smoke_mutations.py` не подключён к воротам намеренно, и это закреплено
  `assertNotIn` в двух тестах.
- Kotlin-слой (`app/**`) не упоминает ни `q29`, ни имена профилей манифеста — удаление профиля
  его не задевает.
- `summarize_jvm_test_results.py` в релизном workflow и в CI — один и тот же скрипт, фильтров
  `--tests` нет ни там, ни там.
