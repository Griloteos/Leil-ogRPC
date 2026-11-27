@echo off
cd /d "%~dp0\.."

echo [SETUP] Criando ambiente virtual Python...
python -m venv client\venv
if %errorlevel% neq 0 (
    echo Falha ao criar venv. Verifique se o Python esta instalado.
    exit /b %errorlevel%
)

echo [SETUP] Ativando ambiente virtual...
call client\venv\Scripts\activate.bat

echo [SETUP] Instalando dependencias...
python -m pip install --upgrade pip
pip install -r client\requirements.txt

echo [SETUP] Gerando stubs gRPC em client/gen...
if not exist client\gen mkdir client\gen
type nul > client\gen\__init__.py

python -m grpc_tools.protoc -Iproto --python_out=client/gen --grpc_python_out=client/gen proto/naming.proto proto/auction.proto

echo [SETUP] Stubs gerados com sucesso em client/gen!
pause
