@echo off
setlocal

cd /d "%~dp0"

echo ========================================================
echo    COMPILACAO DO PROJETO LEILAO DISTRIBUIDO (gRPC)
echo ========================================================

where mvn >nul 2>nul
if %errorlevel% equ 0 goto :has_mvn

if exist "C:\Program Files\Apache NetBeans\java\maven\bin\mvn.cmd" goto :setup_netbeans

echo [ERRO] Maven nao encontrado no PATH nem no Apache NetBeans.
pause
exit /b 1

:setup_netbeans
echo [INFO] Configurando Maven e JDK do Apache NetBeans...
set "JAVA_HOME=C:\Program Files\Apache NetBeans\jdk"
set "PATH=C:\Program Files\Apache NetBeans\java\maven\bin;C:\Program Files\Apache NetBeans\jdk\bin;%PATH%"

:has_mvn

:: Encontra uma letra de unidade virtual livre
set "VDRIVE="
for %%D in (X Y Z L M K) do (
    if not exist %%D:\ (
        if not defined VDRIVE set "VDRIVE=%%D:"
    )
)

if not defined VDRIVE goto :no_vdrive

echo [INFO] Mapeando diretorio para a unidade virtual %VDRIVE%...
subst %VDRIVE% "%~dp0"
cd /d %VDRIVE%\java
goto :do_compile

:no_vdrive
cd /d "%~dp0java"

:do_compile
echo [INFO] Executando Maven clean compile...
call mvn clean compile
set "MVN_STATUS=%errorlevel%"

cd /d "%~dp0"
if defined VDRIVE (
    subst %VDRIVE% /d >nul 2>nul
)

echo.
if %MVN_STATUS% equ 0 (
    echo ========================================================
    echo      COMPILACAO JAVA CONCLUIDA COM SUCESSO! (BUILD SUCCESS)
    echo ========================================================
) else (
    echo ========================================================
    echo      [ERRO] Ocorreu uma falha durante a compilacao.
    echo ========================================================
)

pause
