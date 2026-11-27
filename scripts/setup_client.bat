@echo off
setlocal
cd /d "%~dp0\.."

echo ========================================================
echo       CONFIGURACAO DO CLIENTE PYTHON (gRPC)
echo ========================================================

REM Detecta comando Python (python ou py)
set "PY_CMD="
python --version >nul 2>nul
if %errorlevel% equ 0 (
    set "PY_CMD=python"
) else (
    py --version >nul 2>nul
    if %errorlevel% equ 0 (
        set "PY_CMD=py"
    )
)

if "%PY_CMD%"=="" (
    echo [ERRO] Python nao encontrado no sistema.
    echo Por favor, certifique-se de que o Python 3.10+ esta instalado e marcado para adicionar ao PATH.
    pause
    exit /b 1
)

echo [INFO] Utilizando interpretador: %PY_CMD%

echo [SETUP 1/4] Criando ambiente virtual em client\venv...
if not exist "client\venv" (
    %PY_CMD% -m venv client\venv
    if %errorlevel% neq 0 (
        echo [ERRO] Falha ao criar ambiente virtual.
        pause
        exit /b 1
    )
) else (
    echo [INFO] Ambiente virtual client\venv ja existe.
)

echo [SETUP 2/4] Ativando ambiente virtual...
call client\venv\Scripts\activate.bat

echo [SETUP 3/4] Instalando dependencias (grpcio, protobuf)...
python -m pip install --upgrade pip
pip install -r client\requirements.txt

echo [SETUP 4/4] Gerando stubs gRPC em client\gen...
if not exist client\gen mkdir client\gen
type nul > client\gen\__init__.py

python -m grpc_tools.protoc -Iproto --python_out=client/gen --grpc_python_out=client/gen proto/naming.proto proto/auction.proto

if %errorlevel% equ 0 (
    echo.
    echo ========================================================
    echo      CLIENTE PYTHON CONFIGURADO COM SUCESSO!
    echo ========================================================
) else (
    echo.
    echo [ERRO] Falha ao gerar stubs Python.
)

pause
