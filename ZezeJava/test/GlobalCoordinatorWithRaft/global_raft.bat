@echo off
setlocal
pushd %~dp0

call ..\..\gradlew.bat -p ..\.. :ZezeJavaTest:runTestMain ^
    -PmainClass=Zeze.Raft.TestGlobalCoordinatorWithRaft ^
    -PworkDir="%CD%" ^
    -PjvmArgs="-ea -Dlogname=GlobalRaft" %*

pause
