package br.spd.leilao.naming;

import br.spd.leilao.util.LoggerUtil;
import io.grpc.Server;
import io.grpc.ServerBuilder;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

/**
 * Servidor gRPC do Serviço de Nomes.
 * Ponto central conhecido onde servidores se registram e clientes descobrem servidores.
 */
public class NamingServer {

    private final int port;
    private Server server;

    public NamingServer(int port) {
        this.port = port;
    }

    public void start() throws IOException {
        String context = "naming:" + port;
        NameServiceImpl nameService = new NameServiceImpl(port);

        server = ServerBuilder.forPort(port)
                .addService(nameService)
                .build()
                .start();

        LoggerUtil.log(context, "Serviço de Nomes inicializado e escutando na porta " + port);

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            LoggerUtil.log(context, "Recebido sinal de encerramento (Ctrl+C). Finalizando Serviço de Nomes...");
            NamingServer.this.stop();
            LoggerUtil.log(context, "Serviço de Nomes finalizado com sucesso.");
        }));
    }

    public void stop() {
        if (server != null) {
            try {
                server.shutdown().awaitTermination(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                server.shutdownNow();
            }
        }
    }

    public void blockUntilShutdown() throws InterruptedException {
        if (server != null) {
            server.awaitTermination();
        }
    }

    public static void main(String[] args) throws IOException, InterruptedException {
        int port = 50050; // Porta padrão recomendada

        for (int i = 0; i < args.length; i++) {
            if ("--port".equals(args[i]) && i + 1 < args.length) {
                port = Integer.parseInt(args[++i]);
            }
        }

        NamingServer namingServer = new NamingServer(port);
        namingServer.start();
        namingServer.blockUntilShutdown();
    }
}
