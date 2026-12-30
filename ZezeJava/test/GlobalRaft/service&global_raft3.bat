@echo off
setlocal
pushd %~dp0

start "ServiceManagerServer"   java -Dlogname=ServiceManagerServer   -cp .;..\..\ZezeJava\lib\*;..\..\ZezeJava\build\libs\ZezeJava-2.1.6-SNAPSHOT.jar Zeze.Services.ServiceManagerServer
start "GlobalCoordinatorRaft" java -Dlogname=GlobalCoordinatorRaft -cp .;..\..\ZezeJava\lib\*;..\..\ZezeJava\build\libs\ZezeJava-2.1.6-SNAPSHOT.jar Zeze.Services.GlobalCoordinatorServer -raft RunAllNodes
