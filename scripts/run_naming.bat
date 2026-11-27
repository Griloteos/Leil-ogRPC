@echo off
setlocal

cd /d "%~dp0.."

set PORT=%1
if "%PORT%"=="" set PORT=50050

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
echo [START] Iniciando Servico de Nomes na porta %PORT%...
call mvn exec:java -Dexec.mainClass="br.spd.leilao.naming.NamingServer" -Dexec.args="--port %PORT%"

cd /d "%~dp0"
if defined VDRIVE subst %VDRIVE% /d >nul 2>nul
