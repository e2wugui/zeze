@echo off
setlocal
pushd %~dp0

start "ServiceManagerServer" ^
java -Dlogname=service ^
-Xlog:gc=info,gc+heap=info:service_gc.log:time ^
-cp .;lib\* ^
Zeze.Services.ServiceManagerServer ^
-port 5001

start "GlobalCoordinatorServer" ^
java -Dlogname=global ^
-Xlog:gc=info,gc+heap=info:global_gc.log:time ^
-cp .;lib\* ^
Zeze.Services.GlobalCoordinatorServer ^
-port 5002
-tryNextSync
