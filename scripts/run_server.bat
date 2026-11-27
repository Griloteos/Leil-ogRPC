@echo off
setlocal

cd /d "%~dp0.."

set ID=%1
if "%ID%"=="" set ID=server-1

set PORT=%2
if "%PORT%"=="" set PORT=50051

set NAMING=%3
if "%NAMING%"=="" set NAMING=localhost:50050

shift
shift
shift

where mvn >nul 2>nul
if %errorlevel% equ 0 goto :has_mvn

if exist "C:\Program Files\Apache NetBeans\java\maven\bin\mvn.cmd" goto :setup_netbeans

echo [ERRO] Maven nao encontrado no PATH nem no Apache NetBeans.
exit /b 1

:setup_netbeans
set "JAVA_HOME=C:\Program Files\Apache NetBeans\jdk"
set "PATH=C:\Program Files\Apache NetBeans\java\maven\bin;C:\Program Files\Apache NetBeans\jdk\bin;%PATH%"

:has_mvn
set "VDRIVE="
for %%D in (X Y Z L M K) do (
    if not exist %%D:\ (
        if not defined VDRIVE set "VDRIVE=%%D:"
    )
)

if not defined VDRIVE goto :no_vdrive

subst %VDRIVE% .
cd /d %VDRIVE%\java
goto :do_run

:no_vdrive
cd /d "%~dp0..\java"

:do_run
echo [START] Iniciando Servidor de Leilao '%ID%' na porta %PORT% (Naming: %NAMING%)...
call mvn exec:java -Dexec.mainClass="br.spd.leilao.server.AuctionServer" -Dexec.args="--id %ID% --port %PORT% --naming %NAMING% %*"

cd /d "%~dp0"
if defined VDRIVE subst !VDRIVE! /d >nul 2>nul
