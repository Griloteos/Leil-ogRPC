package br.spd.leilao.server;

import br.spd.leilao.naming.NameServiceGrpc;
import br.spd.leilao.naming.RegisterRequest;
import br.spd.leilao.naming.ServerInfo;
import br.spd.leilao.naming.UnregisterRequest;
import br.spd.leilao.util.LoggerUtil;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.grpc.Server;
import io.grpc.ServerBuilder;
import io.grpc.health.v1.HealthCheckResponse;
import io.grpc.protobuf.services.HealthStatusManager;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Servidor gRPC de Leilão.
 *
 * Suporta múltiplas instâncias em portas dinâmicas passadas por linha de comando.
 * Registra-se no NameService, expõe o serviço de Health Check (HealthStatusManager)
 * e fornece uma thread de console interativo para teste de tolerância a falhas.
 */
public class AuctionServer {

    private final String id;
    private final int port;
    private final String namingHostPort;
    private final boolean unsafe;
    private final String globalOwner;
    private final String contextLog;

    private Server server;
    private HealthStatusManager healthStatusManager;
    private AuctionServiceImpl auctionService;
    private AuctionState localAuction;
    private ManagedChannel namingChannel;

    private final AtomicBoolean isServing = new AtomicBoolean(true);
    private final AtomicBoolean running = new AtomicBoolean(true);

    public AuctionServer(String id, int port, String namingHostPort, boolean unsafe, String globalOwner) {
        this.id = id;
        this.port = port;
        this.namingHostPort = namingHostPort;
        this.unsafe = unsafe;
        this.globalOwner = globalOwner;
        this.contextLog = id + ":" + port;
    }

    public void start() throws IOException {
        // 1. Inicializa o estado compartilhado do leilão local
        String localAuctionId = "leilao-" + id;
        localAuction = new AuctionState(localAuctionId, "Item Leiloado por " + id, 100.0, unsafe);

        // 2. Inicializa o serviço gRPC de Leilão
        auctionService = new AuctionServiceImpl(id, port, localAuction, namingHostPort, globalOwner);

        // 3. Inicializa o HealthStatusManager (padrão oficial gRPC Health Check)
        healthStatusManager = new HealthStatusManager();
        setHealthStatus(HealthCheckResponse.ServingStatus.SERVING);

        // 4. Constrói e inicializa o servidor gRPC
        server = ServerBuilder.forPort(port)
                .addService(auctionService)
                .addService(healthStatusManager.getHealthService())
                .build()
                .start();

        LoggerUtil.log(contextLog, String.format("Servidor de Leilão iniciado na porta %d (unsafe=%b)", port, unsafe));

        // 5. Registra-se no Serviço de Nomes
        registerInNamingService();

        // 6. Registra Shutdown Hook para desligamento limpo no Ctrl+C
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            LoggerUtil.log(contextLog, "Shutdown hook disparado. Encerrando servidor graciosamente...");
            shutdownGracefully();
        }));

        // 7. Inicia thread de leitura de comandos do console (stdin)
        startConsoleThread();
    }

    private void setHealthStatus(HealthCheckResponse.ServingStatus status) {
        healthStatusManager.setStatus("", status);
        healthStatusManager.setStatus("auction.AuctionService", status);
        isServing.set(status == HealthCheckResponse.ServingStatus.SERVING);
    }

    private void registerInNamingService() {
        try {
            namingChannel = ManagedChannelBuilder.forTarget(namingHostPort).usePlaintext().build();
            NameServiceGrpc.NameServiceBlockingStub stub = NameServiceGrpc.newBlockingStub(namingChannel)
                    .withDeadlineAfter(3, TimeUnit.SECONDS);

            ServerInfo info = ServerInfo.newBuilder()
                    .setId(id)
                    .setHost("localhost")
                    .setPort(port)
                    .build();

            stub.register(RegisterRequest.newBuilder().setServer(info).build());
            LoggerUtil.log(contextLog, "Registrado com sucesso no Serviço de Nomes (" + namingHostPort + ")");
        } catch (Exception e) {
            LoggerUtil.log(contextLog, "AVISO: Não foi possível registrar no Serviço de Nomes (" + namingHostPort + "): " + e.getMessage());
        }
    }

    private void unregisterFromNamingService() {
        if (namingChannel != null && !namingChannel.isShutdown()) {
            try {
                NameServiceGrpc.NameServiceBlockingStub stub = NameServiceGrpc.newBlockingStub(namingChannel)
                        .withDeadlineAfter(3, TimeUnit.SECONDS);
                stub.unregister(UnregisterRequest.newBuilder().setId(id).build());
                LoggerUtil.log(contextLog, "Desregistrado do Serviço de Nomes com sucesso.");
                namingChannel.shutdown().awaitTermination(2, TimeUnit.SECONDS);
            } catch (Exception e) {
                LoggerUtil.log(contextLog, "Erro ao desregistrar do Serviço de Nomes: " + e.getMessage());
            }
        }
    }

    public synchronized void shutdownGracefully() {
        if (!running.compareAndSet(true, false)) {
            return;
        }

        // Marca como NOT_SERVING para que novos clientes parem de direcionar requisições
        if (healthStatusManager != null) {
            setHealthStatus(HealthCheckResponse.ServingStatus.NOT_SERVING);
        }

        // Remove do serviço de nomes
        unregisterFromNamingService();

        // Finaliza o servidor gRPC aguardando chamadas pendentes
        if (server != null) {
            try {
                server.shutdown().awaitTermination(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                server.shutdownNow();
            }
        }
        LoggerUtil.log(contextLog, "Servidor finalizado completamente.");
    }

    public void blockUntilShutdown() throws InterruptedException {
        if (server != null) {
            server.awaitTermination();
        }
    }

    /**
     * Console interativo para simulação de falhas e controle do servidor em tempo de execução.
     */
    private void startConsoleThread() {
        Thread consoleThread = new Thread(() -> {
            printHelp();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(System.in))) {
                String line;
                while (running.get() && (line = reader.readLine()) != null) {
                    line = line.trim();
                    if (line.isEmpty()) continue;

                    String[] parts = line.split("\\s+");
                    String cmd = parts[0].toLowerCase();

                    switch (cmd) {
                        case "status":
                            LoggerUtil.log(contextLog, String.format("STATUS: Health=%s | Delay=%d ms | Leilão=%s",
                                    isServing.get() ? "SERVING" : "NOT_SERVING",
                                    auctionService.getDelayMs(),
                                    localAuction.isClosed() ? "CLOSED" : "OPEN"));
                            break;

                        case "serving":
                            setHealthStatus(HealthCheckResponse.ServingStatus.SERVING);
                            LoggerUtil.log(contextLog, "Health alterado para SERVING. Clientes voltam a usar esta instância.");
                            break;

                        case "notserving":
                            setHealthStatus(HealthCheckResponse.ServingStatus.NOT_SERVING);
                            LoggerUtil.log(contextLog, "Health alterado para NOT_SERVING. Clientes devem pular esta instância.");
                            break;

                        case "delay":
                            if (parts.length > 1) {
                                try {
                                    long ms = Long.parseLong(parts[1]);
                                    auctionService.setDelayMs(ms);
                                    LoggerUtil.log(contextLog, "Delay configurado para " + ms + " ms.");
                                } catch (NumberFormatException e) {
                                    System.out.println("Uso: delay <milissegundos>");
                                }
                            } else {
                                System.out.println("Delay atual: " + auctionService.getDelayMs() + " ms. Uso: delay <ms>");
                            }
                            break;

                        case "state":
                            var snap = localAuction.getSnapshot(id);
                            System.out.printf("--- ESTADO DO LEILÃO [%s] ---%n", snap.getAuctionId());
                            System.out.printf("Item: %s | Status: %s%n", snap.getItem(), snap.getStatus());
                            System.out.printf("Maior Lance: R$ %.2f | Vencedor: %s | Total Lances: %d%n",
                                    snap.getHighestBid(), snap.getWinner(), snap.getTotalBids());
                            System.out.println("-------------------------------------");
                            break;

                        case "close":
                            localAuction.close();
                            LoggerUtil.log(contextLog, "Leilão local ENCERRADO (CLOSED). Novos lances serão recusados.");
                            break;

                        case "crash":
                            LoggerUtil.log(contextLog, "SIMULAÇÃO DE CRASH: Invocando Runtime.halt(1) SEM desregistrar!");
                            System.out.flush();
                            Runtime.getRuntime().halt(1);
                            break;

                        case "quit":
                            LoggerUtil.log(contextLog, "Comando 'quit' recebido. Encerrando limpo...");
                            shutdownGracefully();
                            System.exit(0);
                            return;

                        case "help":
                            printHelp();
                            break;

                        default:
                            System.out.println("Comando desconhecido: " + cmd + ". Digite 'help' para ajuda.");
                    }
                }
            } catch (IOException e) {
                // Fim da leitura do stdin
            }
        }, "ConsoleThread-" + id);
        consoleThread.setDaemon(true);
        consoleThread.start();
    }

    private void printHelp() {
        System.out.println("=================================================================");
        System.out.println("  Comandos do Console (" + id + ":" + port + "):");
        System.out.println("    status       - Exibe saúde, atraso e status do leilão");
        System.out.println("    serving      - Define Health para SERVING");
        System.out.println("    notserving   - Define Health para NOT_SERVING (simula falha suave)");
        System.out.println("    delay <ms>   - Configura atraso artificial em PlaceBid (ex: delay 5000)");
        System.out.println("    state        - Exibe o estado e maior lance do leilão local");
        System.out.println("    close        - Encerra o leilão local");
        System.out.println("    crash        - Simula queda abrupta sem desregistrar (Runtime.halt)");
        System.out.println("    quit         - Desligamento gracioso (desregistra e finaliza)");
        System.out.println("    help         - Exibe esta mensagem");
        System.out.println("=================================================================");
    }

    public static void main(String[] args) throws IOException, InterruptedException {
        String id = "server-1";
        int port = 50051;
        String naming = "localhost:50050";
        boolean unsafe = false;
        String globalOwner = "server-1";

        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--id":
                    if (i + 1 < args.length) id = args[++i];
                    break;
                case "--port":
                    if (i + 1 < args.length) port = Integer.parseInt(args[++i]);
                    break;
                case "--naming":
                    if (i + 1 < args.length) naming = args[++i];
                    break;
                case "--unsafe":
                    unsafe = true;
                    break;
                case "--global-owner":
                    if (i + 1 < args.length) globalOwner = args[++i];
                    break;
            }
        }

        AuctionServer server = new AuctionServer(id, port, naming, unsafe, globalOwner);
        server.start();
        server.blockUntilShutdown();
    }
}
