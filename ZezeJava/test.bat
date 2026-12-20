@echo off
setlocal
cd /d "%~dp0" || exit /b 1

set "testRc=0"
for %%T in (allFastTest integrationTest bench) do (
    call gradlew.bat --continue --rerun-tasks :ZezeJavaTest:%%T
    if errorlevel 1 set "testRc=1"
)

pause
exit /b %testRc%
