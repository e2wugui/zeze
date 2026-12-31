@echo off
setlocal
pushd %~dp0

cd ../ZezeJavaTest

call ..\gradlew.bat -p .. :ZezeJavaTest:writeTestClasspath %* || exit /b 1

:redo
java -Dlogname=TestDatabaseHalt -Dloglevel=INFO @build\test-runtime-classpath.args Temp.TestDatabaseHalt
if %errorlevel% == 1314 goto redo

pause
