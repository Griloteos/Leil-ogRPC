@echo off
cd /d "%~dp0\.."

set PORT=%1
if "%PORT%"=="" set PORT=50050

echo [START] Iniciando Servico de Nomes na porta %PORT%...

cd java
mvn exec:java -Dexec.mainClass="br.spd.leilao.naming.NamingServer" -Dexec.args="--port %PORT%"
