import concurrent.futures
import sys
import time
from pathlib import Path
from typing import List, Dict

# Garante path correto
sys.path.insert(0, str(Path(__file__).resolve().parent))

from lb import LoadBalancer, CallResult


def run_stress_test(naming_addr: str = "localhost:50050", total_bids: int = 200, workers: int = 20, auction_id: str = ""):
    print(f"\n=======================================================")
    print(f"       INICIANDO TESTE DE ESTRESSE DE CONCORRÊNCIA")
    print(f"  Total de Lances: {total_bids} | Threads Paralelas: {workers}")
    print(f"  Alvo: {'Leilão Local balanceado' if not auction_id else auction_id}")
    print(f"=======================================================")

    lb = LoadBalancer(naming_addr)
    servers = lb.get_servers()
    if not servers:
        print("[ERRO] Nenhum servidor registrado no serviço de nomes!")
        return False

    print(f"[*] Servidores detectados ({len(servers)}): {[s.server_id for s in servers]}")

    results: List[CallResult] = []
    start_time = time.time()

    def send_bid(index: int):
        bidder = f"StressUser-{index % workers}"
        # Gera valores crescentes com variação
        amount = 100.0 + (index * 2.5)
        return lb.place_bid(bidder=bidder, amount=amount, auction_id=auction_id)

    with concurrent.futures.ThreadPoolExecutor(max_workers=workers) as executor:
        futures = [executor.submit(send_bid, i) for i in range(total_bids)]
        for f in concurrent.futures.as_completed(futures):
            results.append(f.result())

    elapsed = time.time() - start_time
    print(f"[*] {total_bids} lances processados em {elapsed:.2f}s ({total_bids / elapsed:.1f} lances/s)")

    # Agrupa respostas por servidor
    server_accepted: Dict[str, List[CallResult]] = {s.server_id: [] for s in servers}
    failures = 0

    for r in results:
        if r.ok:
            server_accepted.setdefault(r.server_id, []).append(r)
        else:
            failures += 1

    print(f"\n--- RELATÓRIO DE DISTRIBUIÇÃO E VALIDAÇÃO ---")
    print(f"Lances com erro/falha: {failures}")

    all_passed = True

    # Validação para cada servidor
    for s in servers:
        s_id = s.server_id
        accepted_for_server = server_accepted.get(s_id, [])

        state_res = lb.get_state(server_id=s_id, auction_id=auction_id)
        hist_res = lb.get_history(server_id=s_id, auction_id=auction_id)

        if not state_res.ok or not hist_res.ok:
            print(f"[{s_id}] FALHA: Não foi possível obter estado/histórico do servidor.")
            all_passed = False
            continue

        state = state_res.response
        history = hist_res.response.bids

        print(f"\n[Validação da Instância: {s_id}]")
        print(f"  Lances aceitos via LB: {len(accepted_for_server)}")
        print(f"  Total registrado no estado (total_bids): {state.total_bids}")
        print(f"  Total no histórico gRPC: {len(history)}")
        print(f"  Maior lance registrado: R$ {state.highest_bid:.2f} (Vencedor: {state.winner})")

        # 1. Valida tamanho do histórico == total aceitos registrados
        if len(history) != state.total_bids:
            print(f"  \033[91m[FALHOU]\033[0m Histórico ({len(history)}) != total_bids no estado ({state.total_bids})")
            all_passed = False
        else:
            print(f"  \033[92m[OK]\033[0m Tamanho do histórico confere com o estado.")

        # 2. Valida se números de sequência (seq) são únicos e contíguos (1..N)
        seqs = [b.seq for b in history]
        expected_seqs = list(range(1, len(history) + 1))
        if seqs != expected_seqs:
            print(f"  \033[91m[FALHOU]\033[0m Quebra de integridade no contador seq!")
            print(f"    Esperado: 1..{len(history)}")
            print(f"    Obtido (primeiros 10): {seqs[:10]}... (total únicos: {len(set(seqs))})")
            all_passed = False
        else:
            print(f"  \033[92m[OK]\033[0m Sequências 'seq' 1..N rigorosamente únicas e contíguas.")

        # 3. Valida maior lance contra máximo do histórico
        if history:
            max_hist_bid = max(b.amount for b in history)
            if abs(max_hist_bid - state.highest_bid) > 0.001:
                print(f"  \033[91m[FALHOU]\033[0m Maior lance divergente: Histórico={max_hist_bid} != Estado={state.highest_bid}")
                all_passed = False
            else:
                print(f"  \033[92m[OK]\033[0m Maior lance confere com o histórico.")

    print("\n=======================================================")
    if all_passed:
        print("  \033[92mRESULTADO FINAL DO TESTE DE CONCORRÊNCIA: PASSOU (OK)\033[0m")
    else:
        print("  \033[91mRESULTADO FINAL DO TESTE DE CONCORRÊNCIA: FALHOU\033[0m")
    print("=======================================================\n")

    lb.close()
    return all_passed


if __name__ == "__main__":
    naming = sys.argv[1] if len(sys.argv) > 1 else "localhost:50050"
    target_auction = sys.argv[2] if len(sys.argv) > 2 else ""
    run_stress_test(naming_addr=naming, auction_id=target_auction)
