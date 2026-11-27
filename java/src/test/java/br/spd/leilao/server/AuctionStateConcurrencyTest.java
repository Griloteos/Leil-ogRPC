package br.spd.leilao.server;

import br.spd.leilao.auction.BidRecord;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Teste de concorrência para demonstrar a robustez do controle de concorrência
 * no AuctionState e evidenciar a condição de corrida quando o modo unsafe é usado.
 */
public class AuctionStateConcurrencyTest {

    @Test
    @DisplayName("Concorrência segura: 50 threads x 200 lances simultâneos preservam integridade")
    public void testSafeConcurrentBids() throws InterruptedException {
        int numThreads = 50;
        int bidsPerThread = 200;
        int totalRequests = numThreads * bidsPerThread;

        AuctionState state = new AuctionState("test-auction", "Item Teste", 10.0, false);

        ExecutorService executor = Executors.newFixedThreadPool(numThreads);
        CountDownLatch startGate = new CountDownLatch(1);
        CountDownLatch endGate = new CountDownLatch(totalRequests);

        List<AuctionState.BidResult> allResults = Collections.synchronizedList(new ArrayList<>());

        for (int t = 0; t < numThreads; t++) {
            final int threadId = t;
            executor.submit(() -> {
                try {
                    startGate.await(); // Todas as threads iniciam rigorosamente juntas
                    for (int i = 0; i < bidsPerThread; i++) {
                        // Valores de lance calculados de forma variada
                        double bidAmount = 10.0 + (threadId * 10) + (i * 1.5) + (Math.random() * 5.0);
                        String bidder = "User-" + threadId;
                        AuctionState.BidResult result = state.placeBid(bidder, bidAmount);
                        allResults.add(result);
                        endGate.countDown();
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
        }

        startGate.countDown(); // Libera todas as threads
        assertTrue(endGate.await(30, TimeUnit.SECONDS), "O teste excedeu o tempo limite");
        executor.shutdown();

        // Análise dos resultados
        List<AuctionState.BidResult> acceptedBids = allResults.stream()
                .filter(AuctionState.BidResult::isAccepted)
                .toList();

        List<BidRecord> history = state.getHistoryCopy();
        var snapshot = state.getSnapshot("test-server");

        // (1) history.size() == total de aceitos
        assertEquals(acceptedBids.size(), history.size(), "O tamanho do histórico deve ser igual ao número de lances aceitos");
        assertEquals(acceptedBids.size(), snapshot.getTotalBids(), "O snapshot deve refletir o total de lances aceitos");

        // (2) seq dos lances aceitos é único e contíguo (1..N sem repetidos nem perdidos)
        List<Long> seqs = history.stream().map(BidRecord::getSeq).toList();
        for (int i = 0; i < seqs.size(); i++) {
            assertEquals((long) (i + 1), seqs.get(i), "Seq deve ser estritamente contíguo de 1 até N sem falhas ou repetições");
        }

        // (3) Maior lance final == máximo entre os lances aceitos
        double maxAcceptedAmount = acceptedBids.stream()
                .mapToDouble(AuctionState.BidResult::getHighestBid)
                .max()
                .orElse(0.0);
        assertEquals(maxAcceptedAmount, snapshot.getHighestBid(), 0.001, "O maior lance deve corresponder ao valor máximo aceito");

        // (4) Vencedor corresponde ao do último lance aceito com maior valor
        if (!history.isEmpty()) {
            BidRecord lastRecord = history.get(history.size() - 1);
            assertEquals(lastRecord.getBidder(), snapshot.getWinner(), "O vencedor deve ser o ofertante do maior lance final");
            assertEquals(lastRecord.getAmount(), snapshot.getHighestBid(), 0.001);
        }
    }

    /**
     * Teste demonstrativo com modo inseguro (--unsafe).
     * Por padrão está desabilitado (@Disabled) no build automático para não quebrar a compilação,
     * mas pode ser executado para comprovar visualmente a ocorrência de condições de corrida (Lost Updates).
     */
    @Test
    @Disabled("Demonstração de falha por concorrência desprotegida (race condition)")
    @DisplayName("Demonstração de falha: modo unsafe sem sincronização causa inconsistência")
    public void testUnsafeConcurrentBidsDemonstration() throws InterruptedException {
        int numThreads = 20;
        int bidsPerThread = 50;
        int totalRequests = numThreads * bidsPerThread;

        // Modo unsafe = true (sem lock e com yield/sleep entre check e act)
        AuctionState state = new AuctionState("test-unsafe", "Item Inseguro", 1.0, true);

        ExecutorService executor = Executors.newFixedThreadPool(numThreads);
        CountDownLatch startGate = new CountDownLatch(1);
        CountDownLatch endGate = new CountDownLatch(totalRequests);

        for (int t = 0; t < numThreads; t++) {
            final int threadId = t;
            executor.submit(() -> {
                try {
                    startGate.await();
                    for (int i = 0; i < bidsPerThread; i++) {
                        state.placeBid("User-" + threadId, 2.0 + i);
                        endGate.countDown();
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
        }

        startGate.countDown();
        endGate.await(15, TimeUnit.SECONDS);
        executor.shutdown();

        List<BidRecord> history = state.getHistoryCopy();
        // Em um ambiente sem lock, sequências duplicadas ou histórico corrompido ocorrerão com alta probabilidade
        Set<Long> uniqueSeqs = new HashSet<>(history.stream().map(BidRecord::getSeq).toList());
        System.out.printf("Total registros no histórico: %d | Sequências únicas: %d%n", history.size(), uniqueSeqs.size());
    }
}
