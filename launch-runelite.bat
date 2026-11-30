@echo off
setlocal
cd /d "%~dp0"

set "JAR_PATH=build\libs\ge-terminal-0.1.0-SNAPSHOT-all.jar"
if not exist "%JAR_PATH%" (
    echo [GE Terminal] Missing fat JAR: %JAR_PATH%
    echo Run "gradlew.bat shadowJar" first to build the plugin.
    pause
    exit /b 1
)

set "JAVA_BIN=C:\Users\Jez\.jdks\temurin-17\bin\javaw.exe"
if not exist "%JAVA_BIN%" if defined JAVA_HOME set "JAVA_BIN=%JAVA_HOME%\bin\javaw.exe"
if not exist "%JAVA_BIN%" set "JAVA_BIN=javaw.exe"

start "RuneLite - GE Terminal" "%JAVA_BIN%" -ea --add-opens=java.base/java.lang=ALL-UNNAMED -jar "%JAR_PATH%" --developer-mode --debug
endlocal
