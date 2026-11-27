#!/usr/bin/env bash
set -e

# Navega para a raiz do repositório
cd "$(dirname "$0")/.."

echo "[SETUP] Criando ambiente virtual Python..."
python -m venv client/venv || python3 -m venv client/venv

echo "[SETUP] Ativando ambiente virtual..."
if [ -f "client/venv/bin/activate" ]; then
    source client/venv/bin/activate
elif [ -f "client/venv/Scripts/activate" ]; then
    source client/venv/Scripts/activate
fi

echo "[SETUP] Instalando dependências..."
pip install --upgrade pip
pip install -r client/requirements.txt

echo "[SETUP] Gerando stubs gRPC em client/gen..."
mkdir -p client/gen
touch client/gen/__init__.py

python -m grpc_tools.protoc \
    -Iproto \
    --python_out=client/gen \
    --grpc_python_out=client/gen \
    proto/naming.proto proto/auction.proto

echo "[SETUP] Stubs gerados com sucesso em client/gen!"
