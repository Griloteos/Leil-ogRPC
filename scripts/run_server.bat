@echo off
cd /d "%~dp0\.."

set ID=%1
if "%ID%"=="" set ID=server-1

set PORT=%2
if "%PORT%"=="" set PORT=50051

set NAMING=%3
if "%NAMING%"=="" set NAMING=localhost:50050

shift
shift
shift

echo [START] Iniciando Servidor de Leilao '%ID%' na porta %PORT% (Naming: %NAMING%)...

cd java
mvn exec:java -Dexec.mainClass="br.spd.leilao.server.AuctionServer" -Dexec.args="--id %ID% --port %PORT% --naming %NAMING% %*"
