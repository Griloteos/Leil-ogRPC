# Sistema de Leilão Distribuído com gRPC (SPD 2026-2) — Grupo 13

Sistema de leilão distribuído desenvolvido para a disciplina de **Sistemas Paralelos e Distribuídos (SPD)**, demonstrando balanceamento de carga manual (Round-Robin), verificação ativa de saúde (Health Checking), controle de concorrência com threads em memória e tolerância a falhas com gRPC.

---

## 1. Visão Geral e Arquitetura

O sistema é composto por:
1. **Serviço de Nomes (NameService - Java):** Registra as instâncias de servidor ativas e fornece a lista de servidores aos clientes.
2. **Servidores de Leilão (AuctionService - Java, 2+ instâncias):** Gerenciam os leilões locais (`leilao-<id>`) e expõem a interface de saúde oficial `grpc.health.v1.Health` usando `HealthStatusManager`.
3. **Cliente (Python 3.10+):** Consulta o serviço de nomes e implementa **manualmente** o algoritmo de Round-Robin e a verificação ativa de saúde (`Health.Check`) antes de cada requisição.

### Diagrama da Arquitetura

```
                 +-------------------+
   registra  --> |  Serviço de Nomes | <-- consulta lista (ONDE)
   (ao subir)    |   (Java, :50050)  |
                 +-------------------+
                          ^
 +----------+  Health.Check (QUAIS saudáveis)   +---------------------+
 | Cliente  | --------------------------------> | Servidor 1 (:50051) |
 | Python   |  Round-Robin (PARA QUAL)          | Leilão local + Health|
 |          | --------------------------------> | Servidor 2 (:50052) |
 +----------+                                   +---------------------+
```

---

## 2. Pré-requisitos

- **Java:** OpenJDK 17 ou superior
- **Maven:** 3.8+
- **Python:** 3.10 ou superior
- **Git**

---

## 3. Estrutura do Repositório

```
leilao-grpc/
├── proto/                         # Contratos de interface gRPC
│   ├── naming.proto               # NameService (Register, Unregister, ListServers)
│   └── auction.proto              # AuctionService (PlaceBid, GetAuctionState, GetHistory)
├── java/                          # Projeto Maven (Servidor + Nomes)
│   ├── pom.xml
│   └── src/
│       ├── main/java/br/spd/leilao/
│       │   ├── naming/            # NamingServer, NameServiceImpl
│       │   ├── server/            # AuctionServer, AuctionState, AuctionServiceImpl
│       │   └── util/              # LoggerUtil
│       └── test/java/br/spd/leilao/
│           └── server/            # AuctionStateConcurrencyTest (JUnit 5)
├── client/                        # Cliente Python
│   ├── requirements.txt           # Dependências (grpcio, grpcio-health-checking)
│   ├── lb.py                      # LoadBalancer com Round-Robin manual e Health Check
│   ├── cli.py                     # Menu interativo do cliente
│   ├── stress_test.py             # Teste de carga e concorrência multithread
│   └── demo.py                    # Roteiro automatizado para apresentação
├── scripts/                       # Scripts de automação (.sh e .bat)
│   ├── setup_client.sh / .bat     # Criação de venv e compilação dos protos Python
│   ├── run_naming.sh / .bat       # Inicialização do serviço de nomes
│   └── run_server.sh / .bat       # Inicialização de instâncias do servidor
└── README.md
```

---

## 4. Instruções de Compilação e Configuração

### 4.1 Compilar o Projeto Java e Gerar Stubs
Na pasta raiz do projeto:
```bash
cd java
mvn clean compile
```

### 4.2 Configurar o Ambiente do Cliente Python e Gerar Stubs
Na raiz do projeto:
- **No Linux / macOS:**
  ```bash
  chmod +x scripts/*.sh
  ./scripts/setup_client.sh
  ```
- **No Windows:**
  ```cmd
  scripts\setup_client.bat
  ```

---

## 5. Ordem de Execução dos Componentes

Para o correto funcionamento, inicie os componentes em terminais separados na seguinte ordem:

### Passo 1: Iniciar o Serviço de Nomes
```bash
# Porta padrão: 50050
./scripts/run_naming.sh 50050
# No Windows: scripts\run_naming.bat 50050
```

### Passo 2: Iniciar a Instância 1 do Servidor de Leilão
```bash
./scripts/run_server.sh server-1 50051 localhost:50050
# No Windows: scripts\run_server.bat server-1 50051 localhost:50050
```

### Passo 3: Iniciar a Instância 2 do Servidor de Leilão
```bash
./scripts/run_server.sh server-2 50052 localhost:50050
# No Windows: scripts\run_server.bat server-2 50052 localhost:50050
```

### Passo 4: Executar o Cliente
Ative o ambiente virtual e execute o CLI ou a demonstração:
```bash
# Ativação do venv:
source client/venv/bin/activate       # Linux/macOS
# ou: client\venv\Scripts\activate    # Windows

# Execução da interface interativa:
python client/cli.py

# Ou execução da demonstração guiada do roteiro:
python client/demo.py
```

---

## 6. Comandos do Console Interativo dos Servidores

Cada instância do servidor de leilão disponibiliza um console interativo no `stdin`:

| Comando | Descrição |
|---|---|
| `status` | Exibe estado de saúde (`SERVING` ou `NOT_SERVING`), atraso artificial e status do leilão. |
| `serving` | Define o status no `HealthStatusManager` para `SERVING`. Clientes voltam a utilizá-lo. |
| `notserving` | Define o status no `HealthStatusManager` para `NOT_SERVING`. Clientes pulam esta instância. |
| `delay <ms>` | Injeta atraso artificial no método `PlaceBid` (ex: `delay 5000`) para simular `DEADLINE_EXCEEDED`. |
| `delay 0` | Desativa o atraso artificial. |
| `state` | Exibe o estado e o histórico do leilão local daquela instância. |
| `close` | Encerra o leilão local. Novos lances passam a ser recusados. |
| `crash` | Invoca `Runtime.getRuntime().halt(1)` **sem desregistrar** do serviço de nomes, simulando falha catastrófica. |
| `quit` | Desligamento limpo: remove o registro no serviço de nomes, marca `NOT_SERVING` e encerra. |
| `help` | Imprime a lista de comandos. |

---

## 7. Decisões de Concorrência e Arquitetura (Material para a Prova)

### 7.1 Região Crítica e Atomicidade no Servidor (`AuctionState.java`)
- **Padrão Check-then-Act:** O método de envio de lance precisa verificar se o leilão está aberto, se o valor é maior que o lance atual (`CHECK`), e em seguida atribuir o novo número de sequência `seq`, atualizar o maior lance/vencedor e salvar no histórico (`ACT`).
- **Por que um único lock?** Se a checagem e a escrita ficassem em sincronizações separadas, duas threads concorrentes poderiam ler o mesmo `highestBid` ao mesmo tempo, ambas considerariam seus lances válidos e ambas realizariam o `ACT`, gerando **atualização perdida (lost update)**, números de `seq` duplicados ou lances menores sobrescrevendo lances maiores.
- **Cópias defensivas:** Os métodos `getSnapshot()` e `getHistoryCopy()` realizam cópias sob o lock, impedindo que iterações externas sofram `ConcurrentModificationException`.
- **Modo `--unsafe`:** Permite executar o servidor sem lock e com um atraso proposital entre o check e o act para demonstrar e comprovar a ocorrência da condição de corrida.

### 7.2 Concorrência no Cliente e o Round-Robin (`lb.py`)
- **Região crítica curta:** O balanceador de carga possui um lock (`_lock`) que protege **apenas** o avanço do índice `self._index = (self._index + 1) % N`. Essa operação dura nanossegundos na CPU.
- **Por que o Health.Check e chamadas de rede ficam FORA do lock?** Chamadas de rede possuem latência imprevisível. Se a checagem de saúde ficasse dentro do lock, qualquer lentidão de rede travaria todas as threads do cliente, serializando a aplicação e impedindo o envio concorrente de lances.
- **Reutilização de Canais:** O cliente cria um único `grpc.insecure_channel` por servidor no momento da descoberta e o mantém aberto enquanto o servidor existir, evitando overhead de reconexão TCP/HTTP2.

---

## 8. Estado Local × Global e Bônus

- **Leilões Locais (`leilao-<serverId>`):** Cada instância de servidor roda em seu próprio processo e possui sua própria instância de `AuctionState` na memória da JVM. Locks como `synchronized` e `ReentrantLock` controlam concorrência **apenas entre threads do mesmo processo**. Por isso, cada instância possui contadores `seq` e maiores lances independentes.
- **Bônus — Leilão Global (`leilao-global`):** Para demonstrar a serialização distribuída, implementamos um leilão compartilhado onde uma instância designada é a **dona** do leilão global (`server-1`). Quando um cliente envia um lance para `leilao-global` através de qualquer outra instância (ex: `server-2`), essa instância encaminha a requisição via gRPC ao dono com `forwarded=true`. O dono processa sob seu lock único, garantindo `seq` e histórico unificados sem condições de corrida distribuídas.

---

## 9. Como Rodar os Testes de Concorrência

### 9.1 Teste Java (JUnit 5)
Executa 50 threads disparando simultaneamente 200 lances contra o `AuctionState`:
```bash
cd java
mvn test
```

### 9.2 Teste de Carga Python (`stress_test.py`)
Dispara 200 lances concorrentes em 20 threads distribuídos entre os servidores ativos via Round-Robin:
```bash
python client/stress_test.py
```
O teste valida automaticamente para cada instância:
1. `history.size() == total_bids`
2. `seq` único e contíguo (1..N sem buracos ou repetições)
3. Maior lance registrado confere com o máximo do histórico.

---

## 10. Mapeamento "Requisito do Enunciado → Implementação"

| Requisito do Enunciado | Onde está implementado |
|---|---|
| Servidor Java com 2+ instâncias em portas diferentes por argumento | `br.spd.leilao.server.AuctionServer` (`--port`, `--id`) |
| Serviço de nomes para registro e consulta de servidores | `br.spd.leilao.naming.NamingServer` e `NameServiceImpl` |
| Cliente descobre servidores pelo serviço de nomes | `client/lb.py` (`LoadBalancer.refresh()`) |
| Controle de concorrência com recurso compartilhado | `br.spd.leilao.server.AuctionState` (`ReentrantLock`, check-then-act atômico) |
| gRPC Health Check no servidor (`grpc.health.v1.Health`) | `AuctionServer` (`HealthStatusManager`) |
| Round-robin manual no cliente | `client/lb.py` (`LoadBalancer._advance_index()`) |
| Health.Check antes de cada requisição (fora do lock) | `client/lb.py` (`LoadBalancer.next_healthy()`) |
| Reutilização de canais/stubs | `client/lb.py` (`ServerEntry`) |
| Deadline e tratamento de `DEADLINE_EXCEEDED` e `UNAVAILABLE` | `client/lb.py` (`place_bid`, timeouts de 2s e 3s) |
| Injeção de falhas no console (`serving`, `notserving`, `crash`, `delay`) | `AuctionServer` (`startConsoleThread()`) |
| Testes de concorrência automatizados | `AuctionStateConcurrencyTest.java` e `client/stress_test.py` |
| Roteiro e scripts de demonstração | `client/demo.py`, `scripts/run_naming.*`, `scripts/run_server.*` |
| Bônus: Leilão global compartilhado | `AuctionServiceImpl.java` (roteamento e proxy para o dono) |

---

## 11. Integrantes do Grupo 13

- Kerem e integrantes do Grupo 13 — SPD 2026-2
