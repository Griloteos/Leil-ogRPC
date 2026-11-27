import logging
import sys
import threading
from dataclasses import dataclass
from pathlib import Path
from typing import Optional, List, Dict, Any

# Garante que o diretório de stubs gerados (client/gen) esteja no sys.path
GEN_DIR = Path(__file__).resolve().parent / "gen"
if str(GEN_DIR) not in sys.path:
    sys.path.insert(0, str(GEN_DIR))

import grpc
from grpc_health.v1 import health_pb2, health_pb2_grpc
import naming_pb2
import naming_pb2_grpc
import auction_pb2
import auction_pb2_grpc

# Configuração de logger
logger = logging.getLogger("LoadBalancer")


@dataclass
class CallResult:
    """Resultado tipado para operações gRPC do cliente."""
    ok: bool
    server_id: str
    message: str
    response: Optional[Any] = None
    error_kind: Optional[str] = None
    status_code: Optional[grpc.StatusCode] = None


class ServerEntry:
    """Representa uma conexão durável e reutilizável com um servidor de leilão."""
    def __init__(self, server_id: str, host: str, port: int):
        self.server_id = server_id
        self.host = host
        self.port = port
        self.target = f"{host}:{port}"
        # REGRA INEGOCIÁVEL: Um único canal gerenciado reutilizado para todas as chamadas
        self.channel = grpc.insecure_channel(self.target)
        self.auction_stub = auction_pb2_grpc.AuctionServiceStub(self.channel)
        self.health_stub = health_pb2_grpc.HealthStub(self.channel)

    def close(self):
        try:
            self.channel.close()
        except Exception:
            pass


class LoadBalancer:
    """
    Balanceador de carga do cliente com Round-Robin manual e Health Check ativo.

    DECISÃO DE CONCORRÊNCIA E ARQUITETURA (IMPORTANTE PARA A PROVA):
    1. Por que apenas o incremento do índice está sob o Lock (_lock)?
       O índice 'self._index' é o estado compartilhado entre threads do cliente.
       Ao proteger APENAS o incremento com 'with self._lock:', mantemos a região crítica
       extremamente curta (nanossegundos).
    2. Por que o Health.Check e as chamadas gRPC ficam FORA do Lock?
       Chamadas de rede têm latência imprevisível (milissegundos ou segundos se houver timeout).
       Se o Health.Check ficasse dentro do lock, qualquer thread esperando resposta de rede
       bloquearia todas as outras threads do cliente, serializando o sistema e destruindo
       a capacidade de paralelismo concorrente.
    3. Reutilização de canais:
       Criar e destruir canais gRPC a cada requisição é um antipattern que consome recursos
       e renegocia conexões TCP/HTTP2. Criamos o canal uma única vez por servidor descoberto.
    """

    def __init__(self, naming_address: str = "localhost:50050"):
        self.naming_address = naming_address
        self._servers: List[ServerEntry] = []
        self._server_map: Dict[str, ServerEntry] = {}
        self._lock = threading.Lock()
        self._index = 0

        # Conexão com o serviço de nomes
        self._naming_channel = grpc.insecure_channel(self.naming_address)
        self._naming_stub = naming_pb2_grpc.NameServiceStub(self._naming_channel)

        # Consulta inicial
        self.refresh()

    def refresh(self) -> bool:
        """
        Consulta o serviço de nomes com deadline e atualiza a lista de servidores,
        reaproveitando canais existentes e fechando os de servidores removidos.
        """
        try:
            request = naming_pb2.ListServersRequest()
            response = self._naming_stub.ListServers(request, timeout=3.0)

            new_servers_info = sorted(response.servers, key=lambda s: s.id)
            new_map: Dict[str, ServerEntry] = {}

            with self._lock:
                for info in new_servers_info:
                    if info.id in self._server_map:
                        existing = self._server_map[info.id]
                        # Se host ou porta mudaram, recria canal
                        if existing.host == info.host and existing.port == info.port:
                            new_map[info.id] = existing
                        else:
                            existing.close()
                            new_map[info.id] = ServerEntry(info.id, info.host, info.port)
                    else:
                        new_map[info.id] = ServerEntry(info.id, info.host, info.port)

                # Fecha servidores que não estão mais no registro
                for old_id, old_entry in self._server_map.items():
                    if old_id not in new_map:
                        old_entry.close()

                self._server_map = new_map
                self._servers = [new_map[s.id] for s in new_servers_info]
                if self._servers:
                    self._index = self._index % len(self._servers)
                else:
                    self._index = 0

            return True
        except grpc.RpcError as e:
            logger.warning(f"Falha ao consultar serviço de nomes ({self.naming_address}): {e.code()} - {e.details()}")
            return False

    def get_servers(self) -> List[ServerEntry]:
        """Retorna uma cópia da lista de servidores atuais."""
        with self._lock:
            return list(self._servers)

    def _advance_index(self, count: int) -> int:
        """
        Região crítica estrita: avança o índice do round-robin atomicamente.
        Nenhuma operação de rede é realizada aqui dentro.
        """
        with self._lock:
            if count == 0:
                return 0
            idx = self._index
            self._index = (self._index + 1) % count
            return idx

    def check_health(self, server: ServerEntry, service_name: str = "") -> tuple[bool, str]:
        """
        Executa Health.Check gRPC com deadline de 2 segundos.
        Retorna (is_healthy, status_string).
        """
        try:
            request = health_pb2.HealthCheckRequest(service=service_name)
            response = server.health_stub.Check(request, timeout=2.0)
            status_enum = response.status
            if status_enum == health_pb2.HealthCheckResponse.SERVING:
                return True, "SERVING"
            elif status_enum == health_pb2.HealthCheckResponse.NOT_SERVING:
                return False, "NOT_SERVING"
            else:
                return False, f"STATUS_{status_enum}"
        except grpc.RpcError as e:
            if e.code() == grpc.StatusCode.DEADLINE_EXCEEDED:
                return False, "DEADLINE_EXCEEDED (>2s)"
            elif e.code() == grpc.StatusCode.UNAVAILABLE:
                return False, "UNAVAILABLE"
            else:
                return False, f"ERROR_{e.code().name}"

    def next_healthy(self) -> Optional[ServerEntry]:
        """
        Percorre até N instâncias usando Round-Robin.
        Para cada instância, testa a saúde via Health.Check FORA do lock.
        Devolve o primeiro servidor com status SERVING, ou None se nenhum responder.
        """
        servers = self.get_servers()
        n = len(servers)
        if n == 0:
            return None

        for attempt in range(n):
            idx = self._advance_index(n)
            candidate = servers[idx]

            # Health Check realizado FORA de qualquer lock
            is_healthy, reason = self.check_health(candidate)
            if is_healthy:
                return candidate
            else:
                logger.info(f"Pulando {candidate.server_id}:{candidate.port} (Health: {reason})")

        return None

    def place_bid(self, bidder: str, amount: float, auction_id: str = "") -> CallResult:
        """
        Envia lance com round-robin e failover automático:
        1. Localiza servidor saudável via next_healthy().
        2. Tenta PlaceBid com timeout de 3s.
        3. Se falhar por timeout ou indisponibilidade, tenta o próximo servidor saudável.
        """
        server = self.next_healthy()
        if server is None:
            # Tenta um refresh emergencial caso a lista esteja defasada
            self.refresh()
            server = self.next_healthy()

        if server is None:
            return CallResult(
                ok=False,
                server_id="NENHUM",
                message="Nenhum servidor saudável disponível no momento.",
                error_kind="NO_HEALTHY_SERVER"
            )

        attempts = len(self.get_servers())
        while attempts > 0 and server is not None:
            try:
                request = auction_pb2.BidRequest(
                    auction_id=auction_id,
                    bidder=bidder,
                    amount=amount,
                    forwarded=False
                )
                response = server.auction_stub.PlaceBid(request, timeout=3.0)
                return CallResult(
                    ok=response.accepted,
                    server_id=response.server_id,
                    message=response.message,
                    response=response
                )
            except grpc.RpcError as e:
                code = e.code()
                details = e.details() or ""
                logger.warning(f"Falha na chamada PlaceBid em {server.server_id}: {code.name} - {details}")

                # Se falhou após o health ter passado, tenta failover para o próximo servidor
                attempts -= 1
                if attempts > 0:
                    server = self.next_healthy()
                else:
                    break

        return CallResult(
            ok=False,
            server_id=server.server_id if server else "DESCONHECIDO",
            message=f"Falha ao enviar lance em todos os servidores disponíveis.",
            error_kind="ALL_SERVERS_FAILED"
        )

    def call_server_direct(self, server_id: str, bidder: str, amount: float, auction_id: str = "") -> CallResult:
        """Chamada direta a um servidor específico (para testes manuais ou CLI)."""
        entry = self._server_map.get(server_id)
        if not entry:
            return CallResult(ok=False, server_id=server_id, message="Servidor não encontrado no registro", error_kind="NOT_FOUND")

        try:
            request = auction_pb2.BidRequest(auction_id=auction_id, bidder=bidder, amount=amount)
            response = entry.auction_stub.PlaceBid(request, timeout=3.0)
            return CallResult(ok=response.accepted, server_id=response.server_id, message=response.message, response=response)
        except grpc.RpcError as e:
            return self._handle_rpc_error(e, server_id)

    def get_state(self, server_id: Optional[str] = None, auction_id: str = "") -> CallResult:
        """Obtém estado do leilão em um servidor específico ou via balanceamento."""
        entry = self._server_map.get(server_id) if server_id else self.next_healthy()
        if not entry:
            return CallResult(ok=False, server_id=server_id or "NENHUM", message="Nenhum servidor disponível", error_kind="UNAVAILABLE")

        try:
            request = auction_pb2.StateRequest(auction_id=auction_id)
            response = entry.auction_stub.GetAuctionState(request, timeout=3.0)
            return CallResult(ok=True, server_id=response.server_id, message="Estado obtido", response=response)
        except grpc.RpcError as e:
            return self._handle_rpc_error(e, entry.server_id)

    def get_history(self, server_id: Optional[str] = None, auction_id: str = "") -> CallResult:
        """Obtém histórico de lances de um servidor específico ou via balanceamento."""
        entry = self._server_map.get(server_id) if server_id else self.next_healthy()
        if not entry:
            return CallResult(ok=False, server_id=server_id or "NENHUM", message="Nenhum servidor disponível", error_kind="UNAVAILABLE")

        try:
            request = auction_pb2.HistoryRequest(auction_id=auction_id)
            response = entry.auction_stub.GetHistory(request, timeout=3.0)
            return CallResult(ok=True, server_id=response.server_id, message="Histórico obtido", response=response)
        except grpc.RpcError as e:
            return self._handle_rpc_error(e, entry.server_id)

    def _handle_rpc_error(self, e: grpc.RpcError, server_id: str) -> CallResult:
        code = e.code()
        details = e.details() or ""
        if code == grpc.StatusCode.DEADLINE_EXCEEDED:
            msg = f"Servidor {server_id} demorou mais que o tempo limite (DEADLINE_EXCEEDED > 3s)."
            kind = "DEADLINE_EXCEEDED"
        elif code == grpc.StatusCode.UNAVAILABLE:
            msg = f"Servidor {server_id} está indisponível (UNAVAILABLE)."
            kind = "UNAVAILABLE"
        else:
            msg = f"Erro gRPC ({code.name}): {details}"
            kind = code.name

        return CallResult(ok=False, server_id=server_id, message=msg, error_kind=kind, status_code=code)

    def close(self):
        """Libera todos os canais gRPC."""
        with self._lock:
            for s in self._servers:
                s.close()
            self._servers.clear()
            self._server_map.clear()
        try:
            self._naming_channel.close()
        except Exception:
            pass
