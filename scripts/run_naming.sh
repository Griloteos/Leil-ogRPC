#!/usr/bin/env bash
set -e

# Navega para a raiz do projeto
cd "$(dirname "$0")/.."

PORT=${1:-50050}
echo "[START] Iniciando Serviço de Nomes na porta $PORT..."

cd java
mvn exec:java -Dexec.mainClass="br.spd.leilao.naming.NamingServer" -Dexec.args="--port $PORT"
