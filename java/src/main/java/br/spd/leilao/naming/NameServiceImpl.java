package br.spd.leilao.naming;

import br.spd.leilao.util.LoggerUtil;
import io.grpc.stub.StreamObserver;

import java.util.Comparator;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Implementação do serviço gRPC de nomes (NameService).
 *
 * NOTA TEÓRICA SOBRE CONCORRÊNCIA E TOLERÂNCIA A FALHAS:
 * 1. Concorrência no registro: Utilizamos ConcurrentHashMap para permitir que múltiplas
 *    instâncias se registrem/desregistrem concorrentemente de forma segura (thread-safe)
 *    sem locks globais desnecessários.
 *
 * 2. Ausência de TTL/Heartbeat:
 *    Este serviço de nomes NÃO implementa expiração automática (TTL/Heartbeat).
 *    Portanto, se uma instância do servidor de leilão sofrer uma queda abrupta (crash com halt)
 *    sem executar seu shutdown hook, seu registro ficará "velho" (stale) no NameService.
 *    Isso é proposital segundo a arquitetura do projeto: a responsabilidade de verificar a
 *    disponibilidade e vivacidade dos servidores é do CLIENTE através da verificação ativa
 *    de saúde (Health.Check) antes de cada requisição. O cliente descobre quais instâncias
 *    existem via NameService e descarta as indisponíveis via Health Check.
 */
public class NameServiceImpl extends NameServiceGrpc.NameServiceImplBase {

    private final String contextLog;
    // Tabela hash concorrente para mapear id do servidor -> ServerInfo
    private final ConcurrentHashMap<String, ServerInfo> registry = new ConcurrentHashMap<>();

    public NameServiceImpl(int port) {
        this.contextLog = "naming:" + port;
    }

    @Override
    public void register(RegisterRequest request, StreamObserver<RegisterResponse> responseObserver) {
        ServerInfo server = request.getServer();
        registry.put(server.getId(), server);

        LoggerUtil.log(contextLog, String.format("REGISTER %s %s:%d", server.getId(), server.getHost(), server.getPort()));

        RegisterResponse response = RegisterResponse.newBuilder().setOk(true).build();
        responseObserver.onNext(response);
        responseObserver.onCompleted();
    }

    @Override
    public void unregister(UnregisterRequest request, StreamObserver<UnregisterResponse> responseObserver) {
        String id = request.getId();
        ServerInfo removed = registry.remove(id);

        if (removed != null) {
            LoggerUtil.log(contextLog, String.format("UNREGISTER %s (%s:%d)", removed.getId(), removed.getHost(), removed.getPort()));
        } else {
            LoggerUtil.log(contextLog, String.format("UNREGISTER (não encontrado) %s", id));
        }

        UnregisterResponse response = UnregisterResponse.newBuilder().setOk(removed != null).build();
        responseObserver.onNext(response);
        responseObserver.onCompleted();
    }

    @Override
    public void listServers(ListServersRequest request, StreamObserver<ListServersResponse> responseObserver) {
        // Ordena por ID para fornecer ordem determinística e estável ao algoritmo de Round-Robin do cliente
        ListServersResponse.Builder builder = ListServersResponse.newBuilder();
        registry.values().stream()
                .sorted(Comparator.comparing(ServerInfo::getId))
                .forEach(builder::addServers);

        ListServersResponse response = builder.build();
        LoggerUtil.log(contextLog, String.format("LIST_SERVERS retornando %d servidor(es)", response.getServersCount()));

        responseObserver.onNext(response);
        responseObserver.onCompleted();
    }
}
