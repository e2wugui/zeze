@echo off
setlocal
pushd "%~dp0" || exit /b 1

set "classes=.;lib/*;../lib/*"
rem java -Dlogname=client -cp "%classes%" Zeze.Dbh2.BenchClient -masterIp 10.12.7.155 -masterPort 10999 -valueSize 100 -tableNumber 32 -threadNumber 8 -tableAccess 4

java -Dlogname=client2 -cp "%classes%" Zeze.Dbh2.BenchClient -masterIp 10.12.7.155 -masterPort 10999 -valueSize 100 -tableNumber 32 -threadNumber 8 -tableAccess 4
