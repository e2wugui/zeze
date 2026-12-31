@echo off
setlocal
pushd %~dp0

rem -ea -XX:NativeMemoryTracking=detail
call ..\..\gradlew.bat -p ..\.. :ZezeJavaTest:writeTestClasspath -PzezeTestDatabase=Dbh2 %* || exit /b 1
java -Dlogname=SimulateWithDaemon @..\..\ZezeJavaTest\build\test-runtime-classpath.args Zeze.Services.Daemon ^
     java -Dlogname=Simulate      @..\..\ZezeJavaTest\build\test-runtime-classpath.args Infinite.Simulate

pause
