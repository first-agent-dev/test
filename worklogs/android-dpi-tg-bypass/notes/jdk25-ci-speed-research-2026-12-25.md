# JDK 17 → 25 и ускорение сборки/CI — исследование (2026-12-25)

Вопрос владельца: перейти с JDK 17 на JDK 25 с новейшими оптимизациями; цель —
ускорить все этапы сборки и CI; найти и другие способы. Это исследование, код не менялся.

## 0. База (замерено, не литература)

CI, run 51838865805 (коммит rc2), job «JVM tests, lint, debug APK» — 4m23s wall:

| Шаг | Время |
|---|---|
| Python unittest discovery (279 тестов) | 19 s |
| mypy (31 файл) | 5 s |
| Set up JDK 17 | ~0 s (предустановлен в образе) |
| Set up Gradle 9.6.0 (setup-gradle v6) | 7 s |
| Configure Android SDK + ensure packages | 19 s |
| **Gradle: lintDebug + assembleDebug + testDebugUnitTest** | **171 s** |
| **Gradle: assembleDebugAndroidTest (2-й холодный вызов)** | **26 s** |

Релизный run 51839695489: провизия раннера 73 s, ensure packages 22 s, JVM-тесты 142 s,
assembleDebug вторым холодным вызовом 36 s. Итого релиз ~5m35s.

Локально: гейт `scripts/test_local.sh` уже работает на **Temurin 25.0.5.1**
(toolchain в `/tmp/jdkdl`, `restore.sh`). CI — единственное место на 17
(`java-version: "17"` ×3: android-ci ×2, android-release ×1).

Стек: Gradle wrapper 9.6.0, AGP 9.5.1 (built-in Kotlin, kotlin-android плагин не применяется),
`compileOptions VERSION_17`, `org.gradle.jvmargs=-Xmx4g`, parallel+caching=true,
**каждый gradle-вызов в CI — `--no-daemon`** (`.github/scripts/run_gradle_with_diagnostics.sh` обёртка).

Sandbox-замеры kotlinc (JDK 25, 1 маленький файл): голый старт `-version` ≈ 2.8 s;
компиляция ≈ 6.4–7.1 s; с AOT-кэшем (JEP 483, двухшаговый record/create) ≈ 5.5 s (−15%),
кэш 102 MB. Одношаговый JEP 514 (`-XX:AOTCacheOutput`) через shell-launcher kotlinc
файл не создал — работает двухшаговый путь.

## 1. Совместимость: перехода «Gradle на JDK 25» ничего не ломает по версиям

- Gradle 9.6.0 ≥ 9.1.0 — JDK 25 поддерживается и для демона, и для toolchain'ов.
  Наш wrapper уже 9.6.0: апгрейд Gradle не нужен.
- AGP 9.5.1: официальная строка в release notes — JDK 17 (min/default), но AGP 9.5 + Gradle 9.6
  на JDK 25 — это ровно то, что поставляет актуальная Android Studio (JBR 25); публичные
  апгрейды на AGP 9.5.x с daemon-JVM 25 собираются и тестируются. Риск низкий, но не нулевой:
  «min/default 17» означает, что 25 менее формально протестирован именно в этой паре.
  Смягчение: полная CI-проверка в том же срезе; байткод не меняется.
- **Байткод остаётся 17**: `compileOptions VERSION_17` и jvmTarget не трогаем (D8/R8 и потребители
  не видят разницы). Меняется только JVM, на которой крутятся Gradle/Kotlin/lint/тесты.
  Kotlin-компилятор AGP 9.5 сидит на демоне; компилятор на JDK 25 поддерживается
  (лаунчер kotlinc сам добавляет `--enable-native-access=ALL-UNNAMED` при Java ≥24).
- Встречается на JDK 25 и в Gradle 9.6+: JEP 472 (native access) — для Tooling API/file-watching
  нужен `--enable-native-access=ALL-UNNAMED`; без него только warning, с ним — тишина и путь JNI.

## 2. Что даёт сам JDK 25 (честные ожидания)

- Сквозной прирост компиляции/тестов против 17 — единицы процентов (JIT, GC, classloading
  за 8 лет; голый 25 против 21 без опций — это ~−3% на старте, остальное дают флаги).
  Реалистично закладывать −5–10% на главном gradle-шаге (≈ −9–17 s из 171 s).
- **`-XX:+UseCompactObjectHeaders` (JEP 519, в JDK 25 — product-опция, без unlock)**: заголовок
  объекта 96/128 → 64 бит; куча −10–20% у мелкообъектных нагрузок, Gradle/Kotlin-демоны именно
  такие. Меньше GC-давления на тех же 4 GB → ещё несколько процентов сверху и запас под `-Xmx6g`.
  Кандидат в `org.gradle.jvmargs` (и в `kotlin.daemon.jvmargs`, если понадобится).
- **AOT-кэш JEP 483/514/515**: для долгоживущего демона почти ничего; для коротких JVM — заметно.
  У нас короткоживущий kotlinc в локальном гейте: 2.8 s старта × число раундов итеративного
  closure (каждый раунд — свежий процесс и перекомпиляция всего накопленного!). Замер выше:
  −15% на малой компиляции. В CI AOT почти не применим (демон + `--no-daemon` холодные старты
  платим один раз на вызов; см. §3а — лучше их вообще убрать).
- ZGC/Shenandoah генерационные: для пропускной способности компилятора нейтральны, для пауз
  нам всё равно. Не рекомендую трогать GC beyond compact headers + heap.

Вывод по §1–2: переход на JDK 25 дешёвый и безопасный, но сам по себе это −5–10%, а не ×2.
Главные выигрыши — в устройстве вызовов и параллелизме (§3).

## 3. Остальные способы ускорения (по убыванию отдачи для этого репозитория)

### а. Убрать лишние холодные `--no-daemon` вызовы — главный резерв
CI: второй вызов `assembleDebugAndroidTest` — 26 s; релиз: `assembleDebug` после тестов — 36 s.
Каждый — новый JVM-демон, перекомпиляция скриптов, холодный Kotlin-демон.
Лечение: задачи в один вызов (`lintDebug assembleDebug testDebugUnitTest assembleDebugAndroidTest`),
в релизе (`testDebugUnitTest assembleRelease assembleDebug`), либо снять `--no-daemon`
внутри job (раннер эфемерный, демон живёт только до конца job — риск почти нулевой;
`run_gradle_with_diagnostics.sh` при ретраях на transient-сбоях перезапустит тот же вызов).
Ожидаемо: −25–35 s на job, плюс общий прогрев кэшей компилятора.

### б. Распараллелить job'ы вместо последовательных шагов
Сейчас python-гейт (24 s) и gradle (197 s) идут последовательно в одном job.
Отдельный job `python-gate` параллельно с `jvm-and-build` режет wall на ~24 s.
Дальше можно вынести lint в свой job (lint ≈ треть главного шага) — wall упадёт
до max(test+assemble, lint). Минуты расходуются те же суммарно; wall — меньше.

### в. Параллельные форки unit-тестов (`maxParallelForks`)
`testDebugUnitTest` сейчас на дефолтном одном форке. На 4-core раннере
`maxParallelForks = 2` (процессоров/2 + heap на форк) обычно даёт −20–40% времени тестов.
Главный шаг 171 s включает тесты+lint+assemble; доля тестов не измерена отдельно —
перед включением проверить, что тесты не биндятся на фикс-порты/общие файлы
(RelayBench берёт свободные порты — смотреть в срезе).

### г. Кэш setup-gradle не пишется с не-default веток
setup-gradle v6 пишет кэш только с default-ветки; наша arena-ветка только читает
(зависимости качаются заново каждый раз — у нас их мало, боль небольшая, но
build-cache-1 между запусками тоже не накапливается). Варианты: разрешить запись
с этой ветки (параметр/политика в v6 — уточнить в срезе) либо actions/cache
на `~/.gradle/caches` с ключом по хешам build-файлов. Плюс для реранов после
rebased CI-log'ов.

### д. Configuration cache — попробовать, но не ждать много
AGP 9.5 ещё не полностью config-cache-совместим (полная совместимость — AGP 10.0);
Gradle 9.6 поднял hit-rate через точный трекинг env/system properties (у нас signing
через env vars — трекаться будет). У однмодульной сборки фаза конфигурации — секунды;
реальный выигрыш мал. Эксперимент за `problems=warn`, замер до/после; не блокирует §3а.

### е. Локальный гейт: два дешёвых фикса поверх JDK 25
1. **Heap kotlinc**: гейт не задаёт `JAVA_OPTS` → лаунчер даёт `-Xmx512M` на компиляцию
   всего closure. Поднять до `-Xmx2g` (наш замер 512M vs 2g на малом файле разницы не дал —
   на полном closure с GC будет; замерять в срезе).
2. **Инкрементальность раундов**: `compile_closure` каждый раунд перекомпилирует всё с нуля
   в чистый каталог. `-incremental` с сохранением out-dir между раундами или AOT-кэш
   (замер: −15% на вызов; обучение — одна компиляция ~11 s, кэш ~100 MB в /tmp по хешу
   kotlin-compiler-embeddable.jar). Суммарно локальный JVM-сегмент гейта может дать −20–40%.

### ж. Нативная часть (CMake/NDK)
byedpi собирается на arm64+x86_64 в каждом job с нуля; ccache (ключ по исходникам)
режет повторные сборки в CI при том же коммите/ребейзах. Долю native-времени внутри
171 s не измеряли — сначала profile (`--profile` даёт task-время), потом решать.

### з. Эмуляторный job (manual-only)
Уже: x86_64, кэш system-image, KVM, prebuild APK до старта эмулятора. Осталось:
`-no-snapshot` → snapshot-кэш (холодный бут каждый раз ~30–60 s), `cores: 2` → 4.

### и. Пины демона (dev-паритет, не CI)
`gradle/gradle-daemon-jvm.properties` + foojay resolver: любая JAVA_HOME ≥17 сама
поднимает демон на JDK 25 у разработчика локально. Для CI проще `setup-java: 25`.
Опционально; полезно, чтобы локально и в CI был один JDK.

## 4. Предлагаемый план (если владелец даст добро)

**Срез S1 — JDK 25 (минимальный):** `java-version: "17"→"25"` ×3; в `org.gradle.jvmargs`
добавить `-XX:+UseCompactObjectHeaders --enable-native-access=ALL-UNNAMED`, `-Xmx4g→6g`
(раннер 16 GB; Kotlin-демон отдельно — контролировать); байткод 17 не трогать.
Проверка: полный CI + релизный workflow на теге-кандидате; сверить wall с 4m23s/5m35s.

**Срез S2 — быстрые победы CI:** один gradle-вызов на job (задачи склеить, `--no-daemon`
убрать внутри job); python-gate отдельным параллельным job; `maxParallelForks=2`
после проверки портов; запись кэша с arena-ветки. Ожидаемо: CI wall 4m23s → ~2m30–3m00s.

**Срез S3 — локальный гейт:** `JAVA_OPTS=-Xmx2g` для kotlinc; инкрементал раундов
или AOT-кэш по хешу компилятора. Замер до/после на полном гейте.

**Срез S4 (опционально):** configuration cache эксперимент; ccache для CMake;
snapshot эмулятора. Только после profile-замеров.

## 5. Риски

- AGP 9.5.1 официально «JDK 17 min/default»: JDK 25 — поддерживаемый де-факто (Studio JBR 25),
  но формально менее протестированный в этой паре. Страховка — CI-прогон среза целиком
  и неизменный байткод; откат = вернуть `java-version: 17`.
- JUnit 4.13.2 и старые рефлексивные пути на JDK 25: тесты крутятся на JVM демона —
  смотреть warnings (illegal reflective access) в первом прогоне.
- `--no-daemon` могли поставить от какой-то боли (память демона на раннере?):
  причина в истории не зафиксирована — в S2 проверить первым прогоном; при OOM —
  вернуть флаг, оставив склейку задач (она даёт большую часть выигрыша и без демона).
- `maxParallelForks`: тесты с фикс-портами/файлами могут начать конфликтовать —
  гейт перед включением: grep по тестам на фиксированные порты/пути.

## Источники

- Gradle 9.1.0 release notes (JDK 25 support): docs.gradle.org/9.1.0/release-notes.html
- Gradle compatibility matrix (JDK 25 ← Gradle 9.1+): docs.gradle.org/current/userguide/compatibility.html
- AGP 9.5.0 release notes (JDK 17 min/default): developer.android.com/build/releases/agp-9-5-0-release-notes
- AGP roadmap / config cache в AGP 10.0: developer.android.com/build/releases/gradle-plugin-roadmap
- JDK 25 significant changes (JEP 502/514/515/519): docs.oracle.com/en/java/javase/25/migrate/significant-changes-jdk-25.html
- Java 25 vs 21 замеры (AOT −48% startup, COH −28% heap на мелких объектах): javahandson.com/java-25-vs-java-21-key-differences
- setup-gradle v6 кэширование (только default-ветка пишет): blog.gradle.org/github-actions-for-gradle-v6
- Практика AGP 9.5 + Gradle 9.6 + JDK 25 daemon (сборка+тесты зелёные): PR Accendere/AdonisOpen-Android#2, hoodies-network#18
