@echo off
setlocal
pushd %~dp0

rem Run Infinite.Simulate via Gradle testRuntimeClasspath (no ZezeJavaTest\lib sync needed).
rem ascii-only comments: cmd parses this file as ANSI, utf-8 chinese gets shredded into commands.
call ..\..\gradlew.bat -p ..\.. :ZezeJavaTest:runTestMain ^
    -PmainClass=Infinite.Simulate ^
    -PworkDir="%CD%" ^
    -PjvmArgs="-Dlogname=Simulate -DuseUnlimitedVirtualThread=false -Dloglevel=INFO" ^
    -PzezeTestDatabase=Dbh2 %*

pause
