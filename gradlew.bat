@rem
@rem Copyright 2015 the original author or authors.
@rem
@rem Licensed under the Apache License, Version 2.0 (the "License");
@rem you may not use this file except in compliance with the License.
@rem You may obtain a copy of the License at
@rem
@rem      https://www.apache.org/licenses/LICENSE-2.0
@rem
@rem Unless required by applicable law or agreed to in writing, software
@rem distributed under the License is distributed on an "AS IS" BASIS,
@rem WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
@rem See the License for the specific language governing permissions and
@rem limitations under the License.
@rem
@rem SPDX-License-Identifier: Apache-2.0
@rem

@if "%DEBUG%"=="" @echo off
@rem ##########################################################################
@rem
@rem  gradlew startup script for Windows
@rem
@rem ##########################################################################

@rem Set local scope for the variables, and ensure extensions are enabled
setlocal EnableExtensions

set DIRNAME=%~dp0
if "%DIRNAME%"=="" set DIRNAME=.
@rem This is normally unused
set APP_BASE_NAME=%~n0
set APP_HOME=%DIRNAME%

@rem Resolve any "." and ".." in APP_HOME to make it shorter.
for %%i in ("%APP_HOME%") do set APP_HOME=%%~fi

@rem Add default JVM options here. You can also use JAVA_OPTS and GRADLE_OPTS to pass JVM options to this script.
set DEFAULT_JVM_OPTS=-Dfile.encoding=UTF-8 "-Xmx64m" "-Xms64m"

@rem Find java.exe
if defined JAVA_HOME goto findJavaFromJavaHome

set JAVA_EXE=java.exe
%JAVA_EXE% -version >NUL 2>&1
if %ERRORLEVEL% equ 0 goto initGradle

echo. 1>&2
echo ERROR: JAVA_HOME is not set and no 'java' command could be found in your PATH. 1>&2
echo. 1>&2
echo Please set the JAVA_HOME variable in your environment to match the 1>&2
echo location of your Java installation. 1>&2

"%COMSPEC%" /c exit 1

:findJavaFromJavaHome
set JAVA_HOME=%JAVA_HOME:"=%
set JAVA_EXE=%JAVA_HOME%/bin/java.exe

if exist "%JAVA_EXE%" goto initGradle

echo. 1>&2
echo ERROR: JAVA_HOME is set to an invalid directory: %JAVA_HOME% 1>&2
echo. 1>&2
echo Please set the JAVA_HOME variable in your environment to match the 1>&2
echo location of your Java installation. 1>&2

"%COMSPEC%" /c exit 1

:initGradle
@rem Setup the command line



@rem The Windows bootstrap passes an execution-probed absolute Python in GATE_PYTHON.
@rem Log publishing is optional; a Store alias must never replace the Gradle invocation.
if /I "%GRADLE_AUTO_LOG_PUBLISH%"=="0" goto runGradle
if /I "%ANDROID_LOG_BUNDLE_MANAGED%"=="1" goto runGradle
if defined GATE_PYTHON goto probeGatePython
where py.exe >NUL 2>&1
if not errorlevel 1 goto probePythonLauncher
where python.exe >NUL 2>&1
if errorlevel 1 goto runGradle
python -c "import sys" >NUL 2>&1
if errorlevel 1 goto runGradle
goto executeWithPathPython

:probePythonLauncher
py -3 -c "import sys" >NUL 2>&1
if errorlevel 1 goto probePathPython
goto executeWithPythonLauncher

:probePathPython
where python.exe >NUL 2>&1
if errorlevel 1 goto runGradle
python -c "import sys" >NUL 2>&1
if errorlevel 1 goto runGradle
goto executeWithPathPython

:probeGatePython
"%GATE_PYTHON%" -c "import sys" >NUL 2>&1
if errorlevel 1 goto runGradle
goto executeWithLogPublisher

:runGradle
endlocal & "%JAVA_EXE%" %DEFAULT_JVM_OPTS% %JAVA_OPTS% %GRADLE_OPTS% "-Dorg.gradle.appname=%APP_BASE_NAME%" -jar "%APP_HOME%\gradle\wrapper\gradle-wrapper.jar" %* & call :exitWithErrorLevel

goto :eof

:executeWithLogPublisher
endlocal & "%GATE_PYTHON%" "%APP_HOME%\.github\scripts\run_gradle_with_logs.py" -- "%JAVA_EXE%" %DEFAULT_JVM_OPTS% %JAVA_OPTS% %GRADLE_OPTS% "-Dorg.gradle.appname=%APP_BASE_NAME%" -jar "%APP_HOME%\gradle\wrapper\gradle-wrapper.jar" %* & call :exitWithErrorLevel
goto :eof

:executeWithPythonLauncher
endlocal & py -3 "%APP_HOME%\.github\scripts\run_gradle_with_logs.py" -- "%JAVA_EXE%" %DEFAULT_JVM_OPTS% %JAVA_OPTS% %GRADLE_OPTS% "-Dorg.gradle.appname=%APP_BASE_NAME%" -jar "%APP_HOME%\gradle\wrapper\gradle-wrapper.jar" %* & call :exitWithErrorLevel
goto :eof

:executeWithPathPython
endlocal & python "%APP_HOME%\.github\scripts\run_gradle_with_logs.py" -- "%JAVA_EXE%" %DEFAULT_JVM_OPTS% %JAVA_OPTS% %GRADLE_OPTS% "-Dorg.gradle.appname=%APP_BASE_NAME%" -jar "%APP_HOME%\gradle\wrapper\gradle-wrapper.jar" %* & call :exitWithErrorLevel
goto :eof

:exitWithErrorLevel
@rem Use "%COMSPEC%" /c exit to allow operators to work properly in scripts
"%COMSPEC%" /c exit %ERRORLEVEL%
