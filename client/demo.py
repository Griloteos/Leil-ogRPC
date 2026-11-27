import sys
import time
from pathlib import Path

# Ajusta path para importar lb
sys.path.insert(0, str(Path(__file__).resolve().parent))

from lb import LoadBalancer


def wait_step(step_num: int, title: str, instructions: str):
    print("\n" + "=" * 70)
    print(f"  PASSO {step_num}: {title.upper()}")
    print("=" * 70)
    print(instructions)
    input("\n[Pressione ENTER para executar este passo...]")


def format_serving(status: str) -> str:
    if status == "SERVING":
        return f"\033[92m{status}\033[0m"
    elif "NOT_SERVING" in status:
        return f"\033[93m{status}\033[0m"
    else:
        return f"\033[91m{status}\033[0m"


def main():
    naming_addr = sys.argv[1] if len(sys.argv) > 1 else "localhost:50050"
    print("\n" + "#" * 70)
    print("       ROTEIRO DE DEMONSTRAÇÃO - SISTEMA DE LEILÃO DISTRIBUÍDO gRPC")
    print("                      SPD 2026-2 - Grupo 13")
    print("#" * 70)

    lb = LoadBalancer(naming_addr)

    # PASSO 1 e 2: Descoberta e Listagem de Servidores
    wait_step(1, "Verificação de Servidores no Serviço de Nomes",
              "Certifique-se de que o NamingServer (:50050) e 2 servidores\n"
              "(ex: server-1 :50051 e server-2 :50052) estejam em execução.\n"
              "O cliente irá consultar o NameService e listar as instâncias ativas.")

    lb.refresh()
    servers = lb.get_servers()
    print(f"\n[*] Servidores descobertos via NameService.ListServers ({len(servers)} encontrados):")
    for s in servers:
        healthy, status = lb.check_health(s)
        print(f"    - ID: \033[96m{s.server_id}\033[0m | Endereço: {s.target} | Health.Check: {format_serving(status)}")

    if len(servers) < 2:
        print("\n\033[93m[AVISO] Recomenda-se ter pelo menos 2 servidores rodando para a demonstração completa.\033[0m")

    # PASSO 3: Round-Robin com 6 lances alternados
    wait_step(2, "Round-Robin Manual (6 Lances Alternados)",
              "O cliente disparará 6 lances sequenciais.\n"
              "Observe a alternância estrita entre as instâncias (server-1, server-2, ...) e o log do Health Check.")

    for i in range(1, 7):
        target = lb.next_healthy()
        if target:
            healthy, h_status = lb.check_health(target)
            bidder = f"DemoUser-{i}"
            amount = 120.0 + (i * 10.0)
            res = lb.place_bid(bidder, amount)
            if res.ok:
                print(f"[cliente] bid #{i} -> health({target.server_id})={format_serving(h_status)} -> \033[94m{res.server_id}\033[0m ACEITO seq={res.response.bid_seq} valor=R${amount:.2f}")
            else:
                print(f"[cliente] bid #{i} -> FALHA: {res.message}")
        else:
            print(f"[cliente] bid #{i} -> Nenhum servidor saudável!")
        time.sleep(0.4)

    # PASSO 4: NOT_SERVING e recuperação
    wait_step(3, "Tolerância a Falhas: NOT_SERVING",
              "Vá até o terminal de uma das instâncias (ex: server-1) e digite:\n"
              "    notserving\n"
              "Isso altera o status no HealthStatusManager. O cliente irá pular essa instância.")

    print("\n[*] Enviando 4 lances... Observe que o servidor marcado como NOT_SERVING é pulado automaticamente:")
    for i in range(1, 5):
        bidder = f"FailoverUser-{i}"
        amount = 200.0 + (i * 10.0)
        res = lb.place_bid(bidder, amount)
        if res.ok:
            print(f"  [cliente] bid #{i} -> atendido por \033[94m{res.server_id}\033[0m (seq={res.response.bid_seq})")
        else:
            print(f"  [cliente] bid #{i} -> {res.message}")
        time.sleep(0.3)

    wait_step(3.1, "Recuperação: Retorno para SERVING",
              "Agora vá ao terminal do mesmo servidor e digite:\n"
              "    serving\n"
              "O servidor voltará a responder SERVING e entrará novamente no rodízio do cliente.")

    print("\n[*] Enviando 4 lances... Observe o retorno da alternância entre as instâncias:")
    for i in range(1, 5):
        bidder = f"RecoverUser-{i}"
        amount = 300.0 + (i * 10.0)
        res = lb.place_bid(bidder, amount)
        if res.ok:
            print(f"  [cliente] bid #{i} -> atendido por \033[94m{res.server_id}\033[0m (seq={res.response.bid_seq})")
        time.sleep(0.3)

    # PASSO 5: Queda abrupta (crash)
    wait_step(4, "Queda Abrupta de Instância (CRASH)",
              "Vá ao terminal de um servidor (ex: server-2) e digite:\n"
              "    crash\n"
              "O processo será abortado com Runtime.halt(1) SEM desregistrar no serviço de nomes.\n"
              "O cliente detectará a indisponibilidade via Health.Check e continuará funcionando com a instância restante.")

    print("\n[*] Enviando lances com failover automático...")
    for i in range(1, 5):
        res = lb.place_bid(f"SurvivorUser-{i}", 400.0 + (i * 10))
        if res.ok:
            print(f"  [cliente] Lance atendido com sucesso por: \033[94m{res.server_id}\033[0m (seq={res.response.bid_seq})")
        else:
            print(f"  [cliente] Falha: {res.message}")
        time.sleep(0.3)

    # PASSO 6: Deadline
    wait_step(5, "Injeção de Atraso e Tratamento de DEADLINE_EXCEEDED",
              "No servidor que restou no ar, digite:\n"
              "    delay 5000\n"
              "O PlaceBid demorará 5 segundos. Como o cliente tem deadline de 3s,\n"
              "a chamada sofrerá DEADLINE_EXCEEDED e será tratada graciosamente sem travar o cliente.")

    print("\n[*] Enviando lance com servidor atrasado...")
    res = lb.place_bid("DeadlineUser", 999.0)
    print(f"  Resultado: ok={res.ok} | Erro={res.error_kind} | Mensagem: {res.message}")

    print("\n[*] Para restaurar, digite 'delay 0' no terminal do servidor.")

    # PASSO 7: Demonstração de Estado Local vs Global
    wait_step(6, "Estado Local vs Global",
              "Demonstração de que cada instância gerencia sua própria memória.\n"
              "Consultaremos o estado de cada instância para provar independência de seq e maior lance.")

    lb.refresh()
    for s in lb.get_servers():
        state_res = lb.get_state(server_id=s.server_id)
        if state_res.ok:
            snap = state_res.response
            print(f"  Instância \033[96m{s.server_id}\033[0m: Item='{snap.item}', Maior Lance=R${snap.highest_bid:.2f}, Vencedor='{snap.winner}', Total Lances={snap.total_bids}")
        else:
            print(f"  Instância {s.server_id}: Indisponível ({state_res.message})")

    # PASSO 8: Bônus Leilão Global
    wait_step(7, "Bônus: Leilão Global Encaminhado ao Dono",
              "No leilão global ('leilao-global'), as requisições que chegam a qualquer instância\n"
              "são encaminhadas ao dono (server-1). O histórico e 'seq' são únicos e globais.")

    print("\n[*] Enviando lances para o leilão global:")
    for i in range(1, 4):
        res = lb.place_bid(f"GlobalBidder-{i}", 500.0 + (i * 50.0), auction_id="leilao-global")
        if res.ok:
            print(f"  [GLOBAL] Atendido por {res.server_id} -> Seq: {res.response.bid_seq} | Maior Lance: R$ {res.response.highest_bid:.2f} | {res.message}")
        else:
            print(f"  [GLOBAL] Falha: {res.message}")
        time.sleep(0.3)

    lb.close()
    print("\n" + "=" * 70)
    print("      DEMONSTRAÇÃO CONCLUÍDA COM SUCESSO!")
    print("=" * 70)


if __name__ == "__main__":
    main()
