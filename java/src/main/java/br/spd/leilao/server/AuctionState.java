package br.spd.leilao.server;

import br.spd.leilao.auction.AuctionStateOrBuilder;
import br.spd.leilao.auction.BidRecord;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Representa o estado compartilhado de um leilão dentro de uma instância de servidor.
 *
 * DECISÃO DE CONCORRÊNCIA E REGIÃO CRÍTICA (IMPORTANTE PARA AVALIAÇÃO/PROVA):
 * 1. Por que usar ReentrantLock / sincronização explícita?
 *    As operações sobre o leilão dependem do padrão "check-then-act" (verificar-e-agir):
 *    - Lê-se o maior lance atual e o estado do leilão (CHECK);
 *    - Compara-se com o novo lance;
 *    - Se for válido, incrementa-se o contador de sequência 'seq', atualiza-se o maior lance,
 *      o vencedor e insere-se no histórico (ACT).
 *    Se o CHECK e o ACT não pertencerem à MESMA região crítica atômica, duas threads simultâneas
 *    podem ler o mesmo 'highestBid' (ex: 100), achar que 110 é válido ao mesmo tempo,
 *    e ambas realizarem o ACT. O resultado seria perda de atualização (lost update), inconsistência
 *    no histórico, números de sequência duplicados ou fora de ordem cronológica.
 *
 * 2. Cópia defensiva:
 *    Os métodos 'getSnapshot()' e 'getHistoryCopy()' adquirem o lock e produzem cópias dos dados.
 *    Nunca expomos a referência da lista interna 'history' diretamente para evitar que leituras
 *    externas sofram ConcurrentModificationException enquanto threads de lance estão escrevendo.
 *
 * 3. Demonstração de condição de corrida (--unsafe):
 *    Quando 'unsafe' for verdadeiro, o lock NÃO é adquirido e inserimos uma pequena pausa
 *    (Thread.yield ou sleep) propositalmente entre o CHECK e o ACT para ilustrar a quebra
 *    de integridade perante o teste de estresse de concorrência.
 */
public class AuctionState {

    public static class BidResult {
        private final boolean accepted;
        private final String message;
        private final long seq;
        private final double highestBid;
        private final String winner;

        public BidResult(boolean accepted, String message, long seq, double highestBid, String winner) {
            this.accepted = accepted;
            this.message = message;
            this.seq = seq;
            this.highestBid = highestBid;
            this.winner = winner;
        }

        public boolean isAccepted() { return accepted; }
        public String getMessage() { return message; }
        public long getSeq() { return seq; }
        public double getHighestBid() { return highestBid; }
        public String getWinner() { return winner; }
    }

    private final String auctionId;
    private final String item;
    private final double minBid;
    private final boolean unsafe;

    // Recurso compartilhado protegido pelo lock
    private final ReentrantLock lock = new ReentrantLock();

    private String status; // "OPEN" ou "CLOSED"
    private double highestBid;
    private String winner;
    private long seqCounter;
    private final List<BidRecord> history;

    public AuctionState(String auctionId, String item, double minBid, boolean unsafe) {
        this.auctionId = auctionId;
        this.item = item;
        this.minBid = minBid;
        this.unsafe = unsafe;

        this.status = "OPEN";
        this.highestBid = 0.0;
        this.winner = "";
        this.seqCounter = 0;
        this.history = new ArrayList<>();
    }

    /**
     * Tenta registrar um novo lance. Toda a checagem e atualização do estado
     * ocorre em uma única região crítica para garantir atomicidade.
     */
    public BidResult placeBid(String bidder, double amount) {
        if (unsafe) {
            return placeBidUnsafe(bidder, amount);
        }

        lock.lock();
        try {
            return executeBid(bidder, amount);
        } finally {
            lock.unlock();
        }
    }

    /**
     * Lógica central de validação e aplicação do lance.
     */
    private BidResult executeBid(String bidder, double amount) {
        // Validação 1: Estado do leilão
        if (!"OPEN".equals(status)) {
            return new BidResult(false, "Leilão está encerrado (CLOSED)", seqCounter, highestBid, winner);
        }

        // Validação 2: Identificação do ofertante
        if (bidder == null || bidder.trim().isEmpty()) {
            return new BidResult(false, "Nome do ofertante (bidder) não pode ser vazio", seqCounter, highestBid, winner);
        }

        // Validação 3: Validade matemática do valor do lance
        if (!Double.isFinite(amount) || amount <= 0) {
            return new BidResult(false, "Valor do lance deve ser um número positivo e finito", seqCounter, highestBid, winner);
        }

        // Validação 4: Regra de negócio de valor mínimo
        if (history.isEmpty()) {
            if (amount < minBid) {
                return new BidResult(false, String.format("Lance inicial R$ %.2f abaixo do mínimo exigido R$ %.2f", amount, minBid), seqCounter, highestBid, winner);
            }
        } else {
            if (amount <= highestBid) {
                return new BidResult(false, String.format("Lance R$ %.2f deve ser maior que o maior lance atual R$ %.2f", amount, highestBid), seqCounter, highestBid, winner);
            }
        }

        // Se o modo unsafe estiver ativo nesta execução, forçamos um yield/pausa
        if (unsafe) {
            try {
                Thread.sleep(5);
            } catch (InterruptedException ignored) {}
        }

        // Atualização atômica do estado
        seqCounter++;
        highestBid = amount;
        winner = bidder.trim();

        BidRecord record = BidRecord.newBuilder()
                .setSeq(seqCounter)
                .setBidder(winner)
                .setAmount(highestBid)
                .setTimestampMs(System.currentTimeMillis())
                .build();
        history.add(record);

        return new BidResult(true, "Lance aceito com sucesso!", seqCounter, highestBid, winner);
    }

    /**
     * Versão deliberadamente insegura (sem lock) com atraso artificial para demonstrar
     * condição de corrida (Race Condition) na apresentação/testes.
     */
    private BidResult placeBidUnsafe(String bidder, double amount) {
        // Leitura sem lock (CHECK)
        if (!"OPEN".equals(status)) {
            return new BidResult(false, "Leilão está encerrado (CLOSED)", seqCounter, highestBid, winner);
        }
        if (bidder == null || bidder.trim().isEmpty()) {
            return new BidResult(false, "Ofertante inválido", seqCounter, highestBid, winner);
        }
        if (!Double.isFinite(amount) || amount <= 0) {
            return new BidResult(false, "Valor inválido", seqCounter, highestBid, winner);
        }
        if (history.isEmpty() ? amount < minBid : amount <= highestBid) {
            return new BidResult(false, "Lance insuficiente", seqCounter, highestBid, winner);
        }

        // Pausa entre o check e o act para permitir que outras threads interfiram
        try {
            Thread.sleep(5);
        } catch (InterruptedException ignored) {}

        // Escrita concorrente desprotegida (ACT)
        seqCounter++;
        highestBid = amount;
        winner = bidder.trim();

        BidRecord record = BidRecord.newBuilder()
                .setSeq(seqCounter)
                .setBidder(winner)
                .setAmount(highestBid)
                .setTimestampMs(System.currentTimeMillis())
                .build();
        history.add(record);

        return new BidResult(true, "Lance aceito [UNSAFE]", seqCounter, highestBid, winner);
    }

    /**
     * Encerra o leilão atômica e definitivamente.
     */
    public void close() {
        lock.lock();
        try {
            this.status = "CLOSED";
        } finally {
            lock.unlock();
        }
    }

    public boolean isClosed() {
        lock.lock();
        try {
            return "CLOSED".equals(status);
        } finally {
            lock.unlock();
        }
    }

    /**
     * Retorna uma fotografia (snapshot) dos dados do leilão sem expor referências internas.
     */
    public br.spd.leilao.auction.AuctionState getSnapshot(String serverId) {
        lock.lock();
        try {
            return br.spd.leilao.auction.AuctionState.newBuilder()
                    .setAuctionId(auctionId)
                    .setItem(item)
                    .setStatus(status)
                    .setHighestBid(highestBid)
                    .setWinner(winner)
                    .setTotalBids(history.size())
                    .setServerId(serverId)
                    .build();
        } finally {
            lock.unlock();
        }
    }

    /**
     * Retorna uma cópia defensiva da lista de lances para consulta segura.
     */
    public List<BidRecord> getHistoryCopy() {
        lock.lock();
        try {
            return new ArrayList<>(history);
        } finally {
            lock.unlock();
        }
    }

    public String getAuctionId() { return auctionId; }
    public String getItem() { return item; }
    public double getMinBid() { return minBid; }
    public boolean isUnsafe() { return unsafe; }
}
