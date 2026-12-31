@echo off
setlocal
pushd %~dp0

rem -ea -XX:NativeMemoryTracking=detail
call ..\..\gradlew.bat -p ..\.. :ZezeJavaTest:runTestMain ^
    -PmainClass=Infinite.TwoTestBug ^
    -PworkDir="%CD%" ^
    -PjvmArgs="-Dlogname=TwoTestBug" ^
    -PzezeTestDatabase=Dbh2 %*

pause
