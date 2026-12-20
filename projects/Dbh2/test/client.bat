@echo off
setlocal
pushd "%~dp0" || exit /b 1

set "classes=.;lib/*;../lib/*"

java -Dlogname=client -Dloglevel=INFO -Xmx4g -cp "%classes%" Zeze.Dbh2.BenchClient -valueSize 100 -masterPort 10999 -tableNumber 1 -tableAccess 1 -threadNumber 64
