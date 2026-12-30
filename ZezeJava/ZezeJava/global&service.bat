@echo off
setlocal
pushd %~dp0

start ..\gradlew.bat startServiceManager
start ..\gradlew.bat startGlobalCoordinator

rem start "ServiceManagerServer"          java -Dlogname=ServiceManagerServer          -cp lib\*;build\classes\java\main;build\resources\main Zeze.Services.ServiceManagerServer
rem start "GlobalCoordinatorServer" java -Dlogname=GlobalCoordinatorServer -cp lib\*;build\classes\java\main;build\resources\main Zeze.Services.GlobalCoordinatorServer -raft RunAllNodes
rem start "GlobalCoordinatorServer" java -Dlogname=GlobalCoordinatorServer -cp lib\*;build\classes\java\main;build\resources\main Zeze.Services.GlobalCoordinatorServer
