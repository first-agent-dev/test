# Windows: постоянная настройка Android SDK, JDK и локальные гейты

Настройка рассчитана на Windows и VS Code. **Пути к Android SDK и JDK задаются отдельно на каждом компьютере один раз**, сохраняются в переменных среды Windows и переживают закрытие терминала и перезагрузку. После этого повседневные команды гейтов не содержат путей к SDK/JDK.

Запускайте команды из корня репозитория. Откройте его в VS Code — тогда терминал обычно сразу окажется в нужной папке. Команды для полной проверки ниже запускают один и тот же PowerShell bootstrap из PowerShell, `cmd.exe` или Git Bash.

## 1. Установить необходимые инструменты

В PowerShell:

```powershell
winget install --id Git.Git -e
winget install --id EclipseAdoptium.Temurin.17.JDK -e
winget install --id Python.Python.3.12 -e
```

Перезапустите VS Code после установки, чтобы новые терминалы увидели обновлённый `PATH`. Android Studio не обязательна. Python должен быть версии 3.10 или новее; bootstrap проверит настоящий исполняемый Python и сам найдёт Git Bash.

## 2. Один раз сохранить переменные среды на этом компьютере

Откройте PowerShell и выполните блок. **На каждом ПК измените только значение `$SdkRoot`**, если SDK лежит в другом месте. Путь ниже — уже используемый пример для одного компьютера. Путь JDK определяется через `javac.exe` в `PATH`; если команда его не находит, пропишите `$JdkRoot` вручную — это каталог JDK, внутри которого есть `bin\java.exe` и `bin\javac.exe`.

```powershell
$ErrorActionPreference = 'Stop'
$SdkRoot = 'C:\Users\r.kolomeichuk.ao\Documents\GitHub\Android'
$Javac = (Get-Command javac.exe -ErrorAction Stop).Source
$JdkRoot = Split-Path (Split-Path $Javac -Parent) -Parent
$AvdHome = Join-Path $HOME '.android\avd'

if (-not (Test-Path (Join-Path $SdkRoot 'platform-tools\adb.exe'))) { throw "Не найден adb.exe в SDK: $SdkRoot" }
if (-not (Test-Path (Join-Path $JdkRoot 'bin\java.exe'))) { throw "Не найден java.exe в JDK: $JdkRoot" }
if (-not (Test-Path (Join-Path $JdkRoot 'bin\javac.exe'))) { throw "Не найден javac.exe в JDK: $JdkRoot" }

$PersistentValues = [ordered]@{
    ANDROID_HOME = $SdkRoot
    ANDROID_SDK_ROOT = $SdkRoot
    JAVA_HOME = $JdkRoot
    ANDROID_AVD_HOME = $AvdHome
    ANDROID_SERIAL = 'emulator-5554'
}
foreach ($Name in $PersistentValues.Keys) {
    $Value = [string]$PersistentValues[$Name]
    [Environment]::SetEnvironmentVariable($Name, $Value, [EnvironmentVariableTarget]::User)
    [Environment]::SetEnvironmentVariable($Name, $Value, [EnvironmentVariableTarget]::Process)
}

'Сохранённые пользовательские переменные:'
foreach ($Name in $PersistentValues.Keys) { "{0}={1}" -f $Name, [Environment]::GetEnvironmentVariable($Name, [EnvironmentVariableTarget]::User) }
& (Join-Path $env:JAVA_HOME 'bin\java.exe') -version
& (Join-Path $env:ANDROID_HOME 'platform-tools\adb.exe') version
```

Это **пользовательские** переменные Windows: они постоянны и не требуют прав администратора. Значения могут и должны различаться на двух ПК; на каждом задайте правильный `$SdkRoot`, а остальные команды оставьте одинаковыми. Мы намеренно не переписываем `PATH` и не используем `setx PATH` — так проще избежать его случайного повреждения или усечения. Закройте и заново откройте терминалы/VS Code после настройки; уже открытые процессы не перечитывают реестр автоматически.

Проверить сохранённые значения в новом терминале:

```powershell
'ANDROID_HOME','ANDROID_SDK_ROOT','JAVA_HOME','ANDROID_AVD_HOME','ANDROID_SERIAL' | ForEach-Object { "{0}={1}" -f $_, [Environment]::GetEnvironmentVariable($_, 'User') }
```

Если переменные обязательно должны быть общими для **всех учётных записей одного ПК**, тот же набор можно сохранить в системной области `Machine` из PowerShell, запущенного от администратора. Для обычной работы и двух ПК с разными путями используйте область `User`, как в блоке выше.

## 3. Установить Android SDK packages

Если ещё не установлены Android command-line tools, скачайте официальный **Command line tools only for Windows** ZIP со страницы <https://developer.android.com/studio#command-line-tools-only> и установите так, чтобы существовал файл `$env:ANDROID_HOME\cmdline-tools\latest\bin\sdkmanager.bat`. Затем выполните в PowerShell:

```powershell
$ErrorActionPreference = 'Stop'
$SdkManager = Join-Path $env:ANDROID_HOME 'cmdline-tools\latest\bin\sdkmanager.bat'
if (-not (Test-Path $SdkManager)) { throw "Не найден sdkmanager.bat: $SdkManager" }

& $SdkManager --licenses
if ($LASTEXITCODE -ne 0) { throw "sdkmanager --licenses завершился с кодом $LASTEXITCODE" }
& $SdkManager --install 'platform-tools' 'platforms;android-37.0' 'build-tools;37.0.0' 'ndk;27.2.12479018' 'cmake;3.22.1' 'emulator' 'system-images;android-37.0;google_apis;x86_64'
if ($LASTEXITCODE -ne 0) { throw "Установка SDK packages завершилась с кодом $LASTEXITCODE" }
```

Версии должны совпадать с проектом: Android platform `37.0`, Build Tools `37.0.0`, NDK `27.2.12479018`, CMake `3.22.1`, Gradle Wrapper `9.6.0`. Принимайте лицензии в интерактивном запросе.

## 4. Включить ускорение и создать AVD (один раз)

В PowerShell **от администратора** включите Windows Hypervisor Platform, проверьте, что аппаратная виртуализация включена в BIOS/UEFI, и перезагрузите ПК, если Windows попросит:

```powershell
Enable-WindowsOptionalFeature -Online -FeatureName HypervisorPlatform -All
```

В обычном PowerShell создайте эмулятор API 37, если его ещё нет. Путь AVD берётся из сохранённого `ANDROID_AVD_HOME`:

```powershell
$ErrorActionPreference = 'Stop'
$AvdManager = Join-Path $env:ANDROID_HOME 'cmdline-tools\latest\bin\avdmanager.bat'
$AvdPath = Join-Path $env:ANDROID_AVD_HOME 'i02-api37.avd'
if (-not (Test-Path $AvdPath)) {
    @('no') | & $AvdManager create avd --name 'i02-api37' --package 'system-images;android-37.0;google_apis;x86_64' --device 'pixel_2'
    if ($LASTEXITCODE -ne 0) { throw "Создание AVD завершилось с кодом $LASTEXITCODE" }
} else {
    'AVD i02-api37 уже существует; существующий AVD не изменён.'
}
```

Если Windows Hypervisor Platform недоступен на конкретном ПК, настройте доступный там Android Emulator hypervisor driver. Не создавайте второй AVD с тем же именем.

## 5. Запустить или остановить эмулятор

### Запуск и ожидание полной загрузки (PowerShell, рекомендуется)

Этот блок не запускает дубликат `emulator-5554`, ограничивает ожидание четырьмя минутами и проверяет API. Его можно выполнять после каждой перезагрузки ПК:

```powershell
& {
    $ErrorActionPreference = 'Stop'
    $Adb = Join-Path $env:ANDROID_HOME 'platform-tools\adb.exe'
    $Emulator = Join-Path $env:ANDROID_HOME 'emulator\emulator.exe'
    $Serial = $env:ANDROID_SERIAL

    $Devices = & $Adb devices
    if ($LASTEXITCODE -ne 0) { throw "adb devices завершился с кодом $LASTEXITCODE" }
    $Row = $Devices | Where-Object { $_ -match "^$([regex]::Escape($Serial))\s+" } | Select-Object -First 1
    if ($Row -and $Row -notmatch '\sdevice\s*$') { throw "Эмулятор найден, но не готов: $Row" }
    if (-not $Row) {
        Start-Process -FilePath $Emulator -ArgumentList @('-avd', 'i02-api37', '-no-snapshot', '-no-boot-anim', '-gpu', 'auto')
    }

    $Ready = $false
    for ($Attempt = 0; $Attempt -lt 120; $Attempt++) {
        $State = & $Adb -s $Serial get-state 2>$null
        if ($LASTEXITCODE -eq 0 -and "$State".Trim() -eq 'device') { $Ready = $true; break }
        Start-Sleep -Seconds 2
    }
    if (-not $Ready) { throw "$Serial не стал доступен за 240 секунд." }

    $Booted = $false
    for ($Attempt = 0; $Attempt -lt 120; $Attempt++) {
        $Boot = & $Adb -s $Serial shell getprop sys.boot_completed 2>$null
        if ($LASTEXITCODE -eq 0 -and "$Boot".Trim() -eq '1') { $Booted = $true; break }
        Start-Sleep -Seconds 2
    }
    if (-not $Booted) { throw "$Serial не завершил загрузку за 240 секунд." }
    $Api = (& $Adb -s $Serial shell getprop ro.build.version.sdk).Trim()
    if ($LASTEXITCODE -ne 0) { throw 'Не удалось прочитать Android API эмулятора.' }
    if ($Api -ne '37') { throw "Ожидался API 37, получен API $Api." }
    & $Adb devices -l
    if ($LASTEXITCODE -ne 0) { throw 'adb devices -l завершился с ошибкой.' }
}
```

### Короткая команда запуска из других терминалов

Если терминал уже в корне репозитория и переменные настроены, эмулятор можно стартовать из `cmd.exe`:

```bat
start "" "%ANDROID_HOME%\emulator\emulator.exe" -avd i02-api37 -no-snapshot -no-boot-anim -gpu auto
```

Или из Git Bash:

```bash
SDK_ROOT="$(cygpath -u "$ANDROID_HOME")"
"$SDK_ROOT/emulator/emulator.exe" -avd i02-api37 -no-snapshot -no-boot-anim -gpu auto >/dev/null 2>&1 &
```

После короткого запуска дождитесь готовности устройства перед тестом; надёжнее использовать полный PowerShell-блок выше. Не запускайте эмулятор второй раз, если `adb devices -l` уже показывает `emulator-5554 device`.

### Остановка

В PowerShell:

```powershell
$Adb = Join-Path $env:ANDROID_HOME 'platform-tools\adb.exe'
& $Adb -s $env:ANDROID_SERIAL emu kill
if ($LASTEXITCODE -ne 0) { throw "Остановка эмулятора завершилась с кодом $LASTEXITCODE" }
```

## 6. Запуск разных уровней проверки

Нужный эмулятор должен быть загружен для connected/instrumentation и полного I02 gate. Все команды Gradle ниже выполняются из корня репозитория. Не запускайте следующий блок после ошибки предыдущего, если команды составляют одну проверку.

### Быстрая проверка Python harness (без Android и эмулятора)

PowerShell:

```powershell
$ErrorActionPreference = 'Stop'
$env:PYTHONPATH = '.github/scripts;worklogs/android-dpi-tg-bypass/acceptance/tests'
py -3 -m unittest discover -s worklogs/android-dpi-tg-bypass/acceptance/tests -v
if ($LASTEXITCODE -ne 0) { throw "Host unittest завершился с кодом $LASTEXITCODE" }
```

Это проверяет Python harness/планировщики/отчётность, но не компилирует Android-код и не запускает приложение.

### Компиляция Kotlin и Android test sources

PowerShell:

```powershell
.\gradlew.bat :app:compileDebugKotlin :app:compileDebugAndroidTestKotlin
if ($LASTEXITCODE -ne 0) { throw "Компиляция завершилась с кодом $LASTEXITCODE" }
```

Эквивалент в `cmd.exe`:

```bat
gradlew.bat :app:compileDebugKotlin :app:compileDebugAndroidTestKotlin
```

Эквивалент в Git Bash:

```bash
./gradlew :app:compileDebugKotlin :app:compileDebugAndroidTestKotlin
```

**Важно:** в PowerShell не запускайте Unix launcher `./gradlew`; используйте именно `.\gradlew.bat`. Ошибка `python: can't open file 'C:\.github\scripts\run_gradle_with_logs.py'` после прогона — это отдельная ошибка разрешения пути wrapper/publisher, а не причина Kotlin compilation failure. Для `cmd.exe` используйте `gradlew.bat`, для Git Bash — `./gradlew`.

### JVM unit tests (без эмулятора)

PowerShell:

```powershell
.\gradlew.bat :app:testDebugUnitTest
if ($LASTEXITCODE -ne 0) { throw "JVM tests завершились с кодом $LASTEXITCODE" }
```

`cmd.exe`:

```bat
gradlew.bat :app:testDebugUnitTest
```

Git Bash:

```bash
./gradlew :app:testDebugUnitTest
```

JVM tests не являются Android instrumentation и не подтверждают поведение на эмуляторе.

### Один focused instrumentation selector

Пример для быстрого прогона native lifecycle selector на подключённом API 37 эмуляторе:

```powershell
.\gradlew.bat :app:connectedDebugAndroidTest '--project-prop=android.testInstrumentationRunnerArguments.class=dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest#engineReportsReadyAfterSocksGreetingAndStopReleasesPort'
if ($LASTEXITCODE -ne 0) { throw "Instrumentation selector завершился с кодом $LASTEXITCODE" }
```

Это ровно один selector, **не** полный Android gate. Прямой `connectedDebugAndroidTest` не поднимает host VPN HTTP fixture и не выполняет mutation/restoration phases; не используйте его как VPN или full-I02 acceptance.

### Полный локальный I02 gate (рекомендуемый Android gate)

Одна и та же команда из PowerShell, `cmd.exe` или Git Bash — запускайте её из корня репозитория:

```text
powershell.exe -NoLogo -NoProfile -ExecutionPolicy Bypass -File ".github/scripts/run_i02_hev_acceptance.ps1"
```

Bootstrap проверяет Python 3.10+, выбирает корректный JDK/SDK, находит Git Bash, затем запускает host fixture, VPN preflight/mutations, восстановленный baseline и полный строгий набор из 26 instrumentation selectors из общего manifest. Он собирает один лог-бандл после завершения gate, в том числе при ошибке. По умолчанию publisher отправляет **только log bundle** в текущую ветку; исходники он не коммитит. Чтобы оставить результаты локально и отключить публикацию бандла, добавьте аргумент:

```text
powershell.exe -NoLogo -NoProfile -ExecutionPolicy Bypass -File ".github/scripts/run_i02_hev_acceptance.ps1" --no-publish-logs
```

Не запускайте `.github/scripts/run_i02_hev_acceptance.sh` напрямую из PowerShell. В Windows используйте `.ps1` bootstrap: он проверяет Python и корректно передаёт обнаруженные пути дочерним процессам. Не прерывайте gate между mutation и restoration phases. После завершения сначала проверяйте `run-manifest.json`, exit code и точный JUnit XML; setup/compile/runtime failures — разные результаты.

## Как интерпретировать уровни доказательств

- Python host suite: только harness/static contracts.
- Kotlin compile: только успешная компиляция исходников.
- JVM unit tests: логика JVM, без устройства.
- Focused instrumentation: только запрошенный selector на данном эмуляторе.
- Full I02 gate: полный локальный сценарий на эмуляторе API 37 в указанной ревизии.

Эмулятор не доказывает работу на Nothing Phone, обход carrier/DPI, передачу файлов в Telegram, воспроизведение YouTube или release readiness.
