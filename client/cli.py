import sys
import time
from pathlib import Path

# Adiciona o diretório client ao path
sys.path.insert(0, str(Path(__file__).resolve().parent))

from lb import LoadBalancer


def format_status(status: str) -> str:
    # Cores ANSI
    if status == "SERVING":
        return f"\033[92m{status}\033[0m"  # Verde
    elif "NOT_SERVING" in status:
        return f"\033[93m{status}\033[0m"  # Amarelo
    else:
        return f"\033[91m{status}\033[0m"  # Vermelho


def print_servers(lb: LoadBalancer):
    servers = lb.get_servers()
    print("\n--- SERVIDORES DESCOBERTOS NO SERVIÇO DE NOMES ---")
    if not servers:
        print("Nenhum servidor encontrado no serviço de nomes.")
        return

    for idx, s in enumerate(servers):
        healthy, status = lb.check_health(s)
        print(f"[{idx}] ID: {s.server_id:10s} | Endereço: {s.target:16s} | Health: {format_status(status)}")
    print("--------------------------------------------------")


def main():
    naming_host_port = "localhost:50050"
    if len(sys.argv) > 1:
        naming_host_port = sys.argv[1]

    print(f"[*] Conectando ao Serviço de Nomes em: {naming_host_port}")
    lb = LoadBalancer(naming_host_port)

    while True:
        print("\n=================== SISTEMA DE LEILÃO gRPC ===================")
        print("1. Listar servidores e verificar Health Status")
        print("2. Dar lance escolhendo servidor manualmente (Prompt 5)")
        print("3. Dar lance com Round-Robin + Health Check manual (Prompt 7)")
        print("4. Enviar N lances seguidos com Round-Robin (demonstração)")
        print("5. Consultar estado do leilão")
        print("6. Consultar histórico de lances")
        print("7. Atualizar lista de servidores (Refresh)")
        print("8. [Bônus] Operações no Leilão Global (leilao-global)")
        print("0. Sair")
        print("==============================================================")

        try:
            choice = input("Escolha uma opção: ").strip()
        except (KeyboardInterrupt, EOFError):
            break

        if choice == "0":
            break

        elif choice == "1":
            print_servers(lb)

        elif choice == "2":
            servers = lb.get_servers()
            if not servers:
                print("[!] Nenhum servidor registrado. Execute a opção 7 para tentar novamente.")
                continue

            print_servers(lb)
            try:
                s_idx = int(input("Informe o índice do servidor desejado: ").strip())
                if s_idx < 0 or s_idx >= len(servers):
                    print("[!] Índice inválido.")
                    continue

                target_server = servers[s_idx]
                bidder = input("Seu nome (bidder): ").strip()
                amount = float(input("Valor do lance: R$ ").strip())

                print(f"[*] Enviando lance para {target_server.server_id}...")
                result = lb.call_server_direct(target_server.server_id, bidder, amount)

                if result.ok:
                    res = result.response
                    print(f"\033[92m[SUCESSO]\033[0m Atendido por: {result.server_id} | Seq: {res.bid_seq} | Maior Lance: R$ {res.highest_bid:.2f} | Vencedor: {res.winner}")
                else:
                    print(f"\033[91m[RECUSADO/ERRO]\033[0m Servidor: {result.server_id} | Motivo: {result.message}")

            except ValueError:
                print("[!] Entrada inválida.")

        elif choice == "3":
            try:
                bidder = input("Seu nome (bidder): ").strip()
                amount = float(input("Valor do lance: R$ ").strip())

                print("[*] Enviando lance balanceado...")
                result = lb.place_bid(bidder, amount)

                if result.ok:
                    res = result.response
                    print(f"\033[92m[SUCESSO]\033[0m Atendido por: {result.server_id} | Leilão: {res.auction_id} | Seq: {res.bid_seq} | Maior Lance: R$ {res.highest_bid:.2f} | Vencedor: {res.winner}")
                else:
                    print(f"\033[91m[RECUSADO/ERRO]\033[0m Servidor: {result.server_id} | Motivo: {result.message} (Erro: {result.error_kind})")

            except ValueError:
                print("[!] Valor numérico inválido.")

        elif choice == "4":
            try:
                n = int(input("Quantidade de lances consecutivos a enviar (ex: 6): ").strip())
                base_val = float(input("Valor inicial do lance (ex: 150.0): ").strip())
                step = float(input("Incremento por lance (ex: 10.0): ").strip())

                print(f"\n[*] Disparando {n} lances alternados...")
                for i in range(n):
                    current_amount = base_val + (i * step)
                    bidder = f"DemoUser-{i+1}"
                    res = lb.place_bid(bidder, current_amount)
                    if res.ok:
                        print(f"  Lance #{i+1:02d} -> Servidor: \033[94m{res.server_id}\033[0m | Seq: {res.response.bid_seq} | Valor: R$ {current_amount:.2f} [ACEITO]")
                    else:
                        print(f"  Lance #{i+1:02d} -> Servidor: {res.server_id} | [FALHA: {res.message}]")
                    time.sleep(0.3)
            except ValueError:
                print("[!] Entrada inválida.")

        elif choice == "5":
            servers = lb.get_servers()
            print("1. Consultar de servidor específico")
            print("2. Consultar com balanceamento")
            sub = input("Escolha: ").strip()
            server_id = None
            if sub == "1" and servers:
                print_servers(lb)
                idx = int(input("Índice do servidor: ").strip())
                server_id = servers[idx].server_id

            res = lb.get_state(server_id=server_id)
            if res.ok:
                s = res.response
                print(f"\n--- ESTADO [{s.auction_id}] (Respondido por {res.server_id}) ---")
                print(f"Item: {s.item} | Status: {s.status}")
                print(f"Maior Lance: R$ {s.highest_bid:.2f} | Vencedor: {s.winner} | Total Lances: {s.total_bids}")
            else:
                print(f"[!] Erro ao consultar estado: {res.message}")

        elif choice == "6":
            servers = lb.get_servers()
            print("1. Histórico de servidor específico")
            print("2. Histórico balanceado")
            sub = input("Escolha: ").strip()
            server_id = None
            if sub == "1" and servers:
                print_servers(lb)
                idx = int(input("Índice do servidor: ").strip())
                server_id = servers[idx].server_id

            res = lb.get_history(server_id=server_id)
            if res.ok:
                h = res.response
                print(f"\n--- HISTÓRICO [{h.auction_id}] (Respondido por {res.server_id}) ---")
                if not h.bids:
                    print("Nenhum lance registrado.")
                for b in h.bids:
                    print(f"  Seq: #{b.seq:03d} | Ofertante: {b.bidder:12s} | Lance: R$ {b.amount:8.2f}")
            else:
                print(f"[!] Erro ao consultar histórico: {res.message}")

        elif choice == "7":
            if lb.refresh():
                print("[*] Lista de servidores atualizada com sucesso do serviço de nomes!")
                print_servers(lb)
            else:
                print("[!] Falha ao consultar o serviço de nomes.")

        elif choice == "8":
            print("\n--- OPERAÇÕES NO LEILÃO GLOBAL ('leilao-global') ---")
            print("1. Dar lance no leilão global (encaminhado ao dono)")
            print("2. Consultar estado do leilão global")
            print("3. Consultar histórico do leilão global")
            g_opt = input("Escolha: ").strip()

            if g_opt == "1":
                try:
                    bidder = input("Seu nome: ").strip()
                    amount = float(input("Valor do lance global: R$ ").strip())
                    res = lb.place_bid(bidder, amount, auction_id="leilao-global")
                    if res.ok:
                        print(f"\033[92m[GLOBAL SUCESSO]\033[0m Respondido por: {res.server_id} | Seq: {res.response.bid_seq} | Maior Lance: R$ {res.response.highest_bid:.2f} | {res.message}")
                    else:
                        print(f"\033[91m[GLOBAL RECUSADO]\033[0m {res.message}")
                except ValueError:
                    print("[!] Valor inválido.")
            elif g_opt == "2":
                res = lb.get_state(auction_id="leilao-global")
                if res.ok:
                    s = res.response
                    print(f"Item: {s.item} | Maior Lance: R$ {s.highest_bid:.2f} | Vencedor: {s.winner} | Total: {s.total_bids} (Via {res.server_id})")
                else:
                    print(f"[!] Erro: {res.message}")
            elif g_opt == "3":
                res = lb.get_history(auction_id="leilao-global")
                if res.ok:
                    h = res.response
                    print(f"Histórico Global ({len(h.bids)} lances via {res.server_id}):")
                    for b in h.bids:
                        print(f"  Seq: #{b.seq:03d} | {b.bidder:12s} | R$ {b.amount:.2f}")
                else:
                    print(f"[!] Erro: {res.message}")

    lb.close()
    print("[*] Cliente finalizado.")


if __name__ == "__main__":
    main()
