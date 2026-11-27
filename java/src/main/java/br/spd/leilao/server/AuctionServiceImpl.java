package br.spd.leilao.server;

import br.spd.leilao.auction.*;
import br.spd.leilao.naming.NameServiceGrpc;
import br.spd.leilao.naming.ServerInfo;
import br.spd.leilao.util.LoggerUtil;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Implementação do serviço gRPC de Leilão (AuctionService).
 *
 * Gerencia tanto o leilão local da instância ("leilao-<serverId>") quanto dá suporte
 * ao leilão global distribuído ("leilao-global" do bônus).
 */
public class AuctionServiceImpl extends AuctionServiceGrpc.AuctionServiceImplBase {

    private final String serverId;
    private final int port;
    private final String contextLog;
    private final AuctionState localAuction;
    private final String namingAddress;

    // Injeção de atraso artificial para teste de DEADLINE_EXCEEDED
    private final AtomicLong delayMs = new AtomicLong(0);

    // Suporte ao leilão global (Bônus Prompt 10)
    private final AuctionState globalAuction; // Presente caso este servidor seja o dono
    private final String globalOwnerId; // ID do dono definido ou descoberto
    private final ConcurrentHashMap<String, AuctionServiceGrpc.AuctionServiceBlockingStub> peerStubs = new ConcurrentHashMap<>();

    public AuctionServiceImpl(String serverId, int port, AuctionState localAuction,
                              String namingAddress, String globalOwnerId) {
        this.serverId = serverId;
        this.port = port;
        this.contextLog = serverId + ":" + port;
        this.localAuction = localAuction;
        this.namingAddress = namingAddress;
        this.globalOwnerId = globalOwnerId;

        // Se este servidor for o dono do leilão global, inicializa o estado global
        if (serverId.equals(globalOwnerId)) {
            this.globalAuction = new AuctionState("leilao-global", "Quadro Raro (Leilão Global)", 200.0, localAuction.isUnsafe());
            LoggerUtil.log(contextLog, "Este servidor é o DONO do leilão global ('leilao-global').");
        } else {
            this.globalAuction = null;
        }
    }

    public void setDelayMs(long delay) {
        this.delayMs.set(delay);
        LoggerUtil.log(contextLog, String.format("Atraso artificial de PlaceBid alterado para %d ms", delay));
    }

    public long getDelayMs() {
        return delayMs.get();
    }

    @Override
    public void placeBid(BidRequest request, StreamObserver<BidResponse> responseObserver) {
        // Simulação de lentidão / injeção de DEADLINE_EXCEEDED
        long delay = delayMs.get();
        if (delay > 0) {
            try {
                LoggerUtil.log(contextLog, String.format("Aplicando atraso artificial de %d ms no PlaceBid...", delay));
                Thread.sleep(delay);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        String targetAuctionId = request.getAuctionId();
        if (targetAuctionId == null || targetAuctionId.trim().isEmpty() || targetAuctionId.equals(localAuction.getAuctionId())) {
            // Processamento no LEILÃO LOCAL
            AuctionState.BidResult result = localAuction.placeBid(request.getBidder(), request.getAmount());

            String outcome = result.isAccepted() ? "ACEITO" : "RECUSADO";
            LoggerUtil.log(contextLog, String.format("PlaceBid [LOCAL] seq=%d bidder='%s' amount=%.2f [%s] msg='%s'",
                    result.getSeq(), request.getBidder(), request.getAmount(), outcome, result.getMessage()));

            BidResponse response = BidResponse.newBuilder()
                    .setAccepted(result.isAccepted())
                    .setMessage(result.getMessage())
                    .setServerId(serverId)
                    .setAuctionId(localAuction.getAuctionId())
                    .setBidSeq(result.getSeq())
                    .setHighestBid(result.getHighestBid())
                    .setWinner(result.getWinner())
                    .build();

            responseObserver.onNext(response);
            responseObserver.onCompleted();
            return;
        }

        if ("leilao-global".equals(targetAuctionId)) {
            // Processamento do LEILÃO GLOBAL (Bônus)
            if (globalAuction != null) {
                // Eu sou o dono do leilão global
                AuctionState.BidResult result = globalAuction.placeBid(request.getBidder(), request.getAmount());
                String outcome = result.isAccepted() ? "ACEITO" : "RECUSADO";
                LoggerUtil.log(contextLog, String.format("PlaceBid [GLOBAL-DONO] seq=%d bidder='%s' amount=%.2f [%s]",
                        result.getSeq(), request.getBidder(), request.getAmount(), outcome));

                BidResponse response = BidResponse.newBuilder()
                        .setAccepted(result.isAccepted())
                        .setMessage(result.getMessage())
                        .setServerId(serverId)
                        .setAuctionId("leilao-global")
                        .setBidSeq(result.getSeq())
                        .setHighestBid(result.getHighestBid())
                        .setWinner(result.getWinner())
                        .build();

                responseObserver.onNext(response);
                responseObserver.onCompleted();
                return;
            } else {
                // Não sou o dono: se já veio encaminhado, rejeita para evitar loop
                if (request.getForwarded()) {
                    responseObserver.onError(Status.FAILED_PRECONDITION
                            .withDescription("Loop de encaminhamento detectado para leilao-global")
                            .asRuntimeException());
                    return;
                }

                // Encaminha requisição ao dono do leilão global
                try {
                    LoggerUtil.log(contextLog, "Encaminhando PlaceBid [GLOBAL] para o dono: " + globalOwnerId);
                    AuctionServiceGrpc.AuctionServiceBlockingStub ownerStub = getPeerStub(globalOwnerId);
                    if (ownerStub == null) {
                        responseObserver.onError(Status.UNAVAILABLE
                                .withDescription("Dono do leilão global (" + globalOwnerId + ") indisponível.")
                                .asRuntimeException());
                        return;
                    }

                    BidRequest forwardedRequest = request.toBuilder().setForwarded(true).build();
                    BidResponse forwardedResponse = ownerStub.withDeadlineAfter(3, TimeUnit.SECONDS).placeBid(forwardedRequest);

                    // Retorna a resposta ao cliente indicando que este servidor encaminhou
                    BidResponse responseWithProxy = forwardedResponse.toBuilder()
                            .setMessage(forwardedResponse.getMessage() + " (via proxy " + serverId + ")")
                            .build();

                    responseObserver.onNext(responseWithProxy);
                    responseObserver.onCompleted();
                    return;
                } catch (Exception e) {
                    LoggerUtil.log(contextLog, "Falha ao encaminhar lance ao dono: " + e.getMessage());
                    responseObserver.onError(Status.UNAVAILABLE
                            .withDescription("Falha ao comunicar com o dono do leilão global: " + e.getMessage())
                            .asRuntimeException());
                    return;
                }
            }
        }

        // Leilão desconhecido
        responseObserver.onError(Status.NOT_FOUND
                .withDescription("Leilão com ID '" + targetAuctionId + "' não encontrado neste servidor.")
                .asRuntimeException());
    }

    @Override
    public void getAuctionState(StateRequest request, StreamObserver<br.spd.leilao.auction.AuctionState> responseObserver) {
        String targetAuctionId = request.getAuctionId();
        if (targetAuctionId == null || targetAuctionId.trim().isEmpty() || targetAuctionId.equals(localAuction.getAuctionId())) {
            br.spd.leilao.auction.AuctionState state = localAuction.getSnapshot(serverId);
            responseObserver.onNext(state);
            responseObserver.onCompleted();
            return;
        }

        if ("leilao-global".equals(targetAuctionId)) {
            if (globalAuction != null) {
                br.spd.leilao.auction.AuctionState state = globalAuction.getSnapshot(serverId);
                responseObserver.onNext(state);
                responseObserver.onCompleted();
                return;
            } else {
                try {
                    AuctionServiceGrpc.AuctionServiceBlockingStub ownerStub = getPeerStub(globalOwnerId);
                    if (ownerStub != null) {
                        br.spd.leilao.auction.AuctionState state = ownerStub.withDeadlineAfter(3, TimeUnit.SECONDS).getAuctionState(request);
                        responseObserver.onNext(state);
                        responseObserver.onCompleted();
                        return;
                    }
                } catch (Exception e) {
                    responseObserver.onError(Status.UNAVAILABLE.withDescription("Dono indisponível").asRuntimeException());
                    return;
                }
            }
        }

        responseObserver.onError(Status.NOT_FOUND.withDescription("Leilão não encontrado").asRuntimeException());
    }

    @Override
    public void getHistory(HistoryRequest request, StreamObserver<HistoryResponse> responseObserver) {
        String targetAuctionId = request.getAuctionId();
        if (targetAuctionId == null || targetAuctionId.trim().isEmpty() || targetAuctionId.equals(localAuction.getAuctionId())) {
            HistoryResponse response = HistoryResponse.newBuilder()
                    .addAllBids(localAuction.getHistoryCopy())
                    .setServerId(serverId)
                    .setAuctionId(localAuction.getAuctionId())
                    .build();

            responseObserver.onNext(response);
            responseObserver.onCompleted();
            return;
        }

        if ("leilao-global".equals(targetAuctionId)) {
            if (globalAuction != null) {
                HistoryResponse response = HistoryResponse.newBuilder()
                        .addAllBids(globalAuction.getHistoryCopy())
                        .setServerId(serverId)
                        .setAuctionId("leilao-global")
                        .build();

                responseObserver.onNext(response);
                responseObserver.onCompleted();
                return;
            } else {
                try {
                    AuctionServiceGrpc.AuctionServiceBlockingStub ownerStub = getPeerStub(globalOwnerId);
                    if (ownerStub != null) {
                        HistoryResponse response = ownerStub.withDeadlineAfter(3, TimeUnit.SECONDS).getHistory(request);
                        responseObserver.onNext(response);
                        responseObserver.onCompleted();
                        return;
                    }
                } catch (Exception e) {
                    responseObserver.onError(Status.UNAVAILABLE.withDescription("Dono indisponível").asRuntimeException());
                    return;
                }
            }
        }

        responseObserver.onError(Status.NOT_FOUND.withDescription("Leilão não encontrado").asRuntimeException());
    }

    /**
     * Localiza e reutiliza stub para comunicação entre instâncias (usado no bônus).
     */
    private AuctionServiceGrpc.AuctionServiceBlockingStub getPeerStub(String targetServerId) {
        if (targetServerId == null || targetServerId.isEmpty() || namingAddress == null) {
            return null;
        }

        return peerStubs.computeIfAbsent(targetServerId, id -> {
            try {
                ManagedChannel namingChannel = ManagedChannelBuilder.forTarget(namingAddress).usePlaintext().build();
                var listResponse = NameServiceGrpc.newBlockingStub(namingChannel)
                        .withDeadlineAfter(3, TimeUnit.SECONDS)
                        .listServers(br.spd.leilao.naming.ListServersRequest.getDefaultInstance());

                namingChannel.shutdown();

                for (ServerInfo s : listResponse.getServersList()) {
                    if (s.getId().equals(id)) {
                        ManagedChannel peerChannel = ManagedChannelBuilder.forAddress(s.getHost(), s.getPort()).usePlaintext().build();
                        return AuctionServiceGrpc.newBlockingStub(peerChannel);
                    }
                }
            } catch (Exception e) {
                LoggerUtil.log(contextLog, "Erro ao buscar servidor peer no serviço de nomes: " + e.getMessage());
            }
            return null;
        });
    }
}
