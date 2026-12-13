@echo off
setlocal

set "JAVA_HOME=D:\yx\java25"
set "MAVEN_OPTS=--enable-native-access=ALL-UNNAMED"

where mvn.cmd >nul 2>&1
if %ERRORLEVEL% EQU 0 (
    set "MVN_CMD=mvn.cmd"
) else (
    set "MVN_CMD=D:\yx\IntelliJ IDEA Community Edition 2024.3.1.1\plugins\maven\lib\maven3\bin\mvn.cmd"
)

"%MVN_CMD%" %*
exit /b %ERRORLEVEL%
