@echo off
setlocal
pushd "%~dp0..\..\ZezeJava" || exit /b 1

set "testRc=0"
for %%T in (allFastTest integrationTest bench) do (
    call gradlew.bat --continue --rerun-tasks :Dbh2:%%T
    if errorlevel 1 set "testRc=1"
)

popd
pause
exit /b %testRc%
