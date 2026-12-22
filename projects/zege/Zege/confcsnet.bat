@echo off
setlocal
pushd "%~dp0"
rem Zege.csproj references confcs directly. Do not copy a second runtime into the application.
dotnet build ..\..\..\confcs\confcs.csproj -c Release
set result=%errorlevel%
popd
exit /b %result%
