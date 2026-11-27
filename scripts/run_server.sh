#!/usr/bin/env bash
set -e

# Navega para a raiz do projeto
cd "$(dirname "$0")/.."

ID=${1:-server-1}
PORT=${2:-50051}
NAMING=${3:-localhost:50050}
EXTRA_ARGS="${@:4}"

echo "[START] Iniciando Servidor de Leilão '$ID' na porta $PORT (Naming: $NAMING)..."

cd java
mvn exec:java -Dexec.mainClass="br.spd.leilao.server.AuctionServer" -Dexec.args="--id $ID --port $PORT --naming $NAMING $EXTRA_ARGS"
