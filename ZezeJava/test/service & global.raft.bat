@echo off
setlocal
pushd %~dp0

set classes=../ZezeJava/build/classes/java/main;../ZezeJava/build/resources/main

start "ServiceManagerServer" java -Dlogname=ServiceManagerServer -cp %classes%;../ZezeJava/lib/*;. Zeze.Services.ServiceManagerServer
start "GlobalCoordinatorRaft" java -Dlogname=GlobalCoordinatorRaft -cp %classes%;../ZezeJava/lib/*;. Zeze.Services.GlobalCoordinatorServer -raft RunAllNodes -raftConf ./GlobalRaft/global.raft.xml
