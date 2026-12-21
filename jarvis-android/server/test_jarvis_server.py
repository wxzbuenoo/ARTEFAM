#!/usr/bin/env python3
"""Testes locais do servidor JARVIS v27 (sem rede, memória temporária).

Rodar: python3 -m unittest test_jarvis_server -v   (nesta pasta)
"""
import importlib.util
import json
import tempfile
import threading
import time
import unittest
import urllib.error
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from unittest import mock

_spec = importlib.util.spec_from_file_location(
    "jarvis_server", Path(__file__).parent / "jarvis_server.py")
srv = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(srv)


class FakeResponse:
    def __init__(self, payload):
        self._body = json.dumps(payload).encode()

    def read(self):
        return self._body

    def __enter__(self):
        return self

    def __exit__(self, *args):
        return False


class JarvisTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.mem_file = Path(self.tmp.name) / "jarvis_memory.json"
        self._old_mem = srv.MEMORY_FILE
        srv.MEMORY_FILE = self.mem_file
        with srv.REGISTRY_LOCK:
            srv.REGISTRY.clear()

    def tearDown(self):
        srv.MEMORY_FILE = self._old_mem
        self.tmp.cleanup()

    # (a) prova de concorrência: 3 handlers lentos em paralelo
    def test_concurrency_parallel_not_sum(self):
        def slow_weather(text=""):
            time.sleep(0.6)
            return "clima falso 25°C"

        def slow_quote(text):
            time.sleep(0.6)
            return "Petrobras a R$ 38,00"

        def slow_brain(question, mem, context=""):
            time.sleep(0.6)
            return "CDI é a taxa dos bancos, senhor."

        with mock.patch.object(srv, "weather_tool", slow_weather), \
                mock.patch.object(srv, "quote_tool", slow_quote), \
                mock.patch.object(srv, "brain", slow_brain):
            start = time.monotonic()
            out = srv.ask("vê o clima, me fala a cotação da Petrobras "
                          "e explica o que é CDI")
            elapsed = time.monotonic() - start
        print(f"\n[concorrência] 3x0,6s em paralelo: {elapsed:.2f}s "
              f"(soma seria 1,8s)")
        self.assertLess(elapsed, 1.2)
        self.assertGreaterEqual(elapsed, 0.55)
        self.assertEqual(out["agents"]["parallel"], 3)
        self.assertTrue(all(a["status"] == "concluída"
                            for a in out["agents"]["agents"]))

    # (b) pedido composto ponta a ponta, clima/cotação/brain mockados
    def test_composite_end_to_end(self):
        srv.save_memory({**srv.load_memory(), "price_m2": 1000})
        with mock.patch.object(srv, "weather_tool",
                               return_value="Várzea Paulista 25°C"), \
                mock.patch.object(
                    srv, "quote_tool",
                    return_value="Petrobras (PETR4) a R$ 38,42"), \
                mock.patch.object(srv, "brain",
                                  return_value="CDI rende perto da Selic."):
            out = srv.ask("vê o clima, calcula orçamento Artefam 2,20 "
                          "por 2,52, me fala uma cotação da Petrobras "
                          "e explica o que é CDI")
        print(f"\n[composto] {out['reply']}")
        self.assertEqual(out["agent"], "Agente Coordenador")
        self.assertEqual(out["agents"]["parallel"], 4)
        for frag in ("25°C", "5,54 m²", "R$ 5.544", "38,42", "CDI"):
            self.assertIn(frag, out["reply"])
        self.assertTrue(out["reply"].endswith(", senhor."))
        mem = json.loads(self.mem_file.read_text(encoding="utf-8"))
        self.assertEqual(len(mem["quotes"]), 1)      # orçamento gravado
        self.assertEqual(len(mem["history"]), 2)     # 1 par só

    # (c) status durante e depois, verdade do registro
    def test_status_during_and_after(self):
        def slow_weather(text=""):
            time.sleep(0.8)
            return "clima falso"

        def slow_quote(text):
            time.sleep(0.8)
            return "cotação falsa"

        result = {}
        with mock.patch.object(srv, "weather_tool", slow_weather), \
                mock.patch.object(srv, "quote_tool", slow_quote):
            worker = threading.Thread(
                target=lambda: result.update(srv.ask(
                    "vê o clima e me fala a cotação da Vale")))
            worker.start()
            deadline = time.monotonic() + 3
            while srv.agents_snapshot()["running"] < 2 \
                    and time.monotonic() < deadline:
                time.sleep(0.02)
            during = srv.ask("quantos agentes trabalhando")["reply"]
            worker.join(timeout=5)
        after = srv.ask("status dos agentes")["reply"]
        print(f"\n[status durante] {during}\n[status depois] {after}")
        self.assertIn("2 rodando", during)
        self.assertIn("Nenhum agente rodando", after)
        self.assertIn("2 concluída", after)

    # (d) cancelamento: fila + rodando, resultado descartado
    def test_cancel_agents(self):
        def slow_weather(text=""):
            time.sleep(2)
            return "clima que não deve aparecer"

        def slow_quote(text):
            time.sleep(2)
            return "cotação que não deve aparecer"

        result = {}
        with mock.patch.object(srv, "weather_tool", slow_weather), \
                mock.patch.object(srv, "quote_tool", slow_quote):
            worker = threading.Thread(
                target=lambda: result.update(srv.ask(
                    "vê o clima e me fala a cotação da Vale")))
            worker.start()
            deadline = time.monotonic() + 3
            while srv.agents_snapshot()["running"] < 2 \
                    and time.monotonic() < deadline:
                time.sleep(0.02)
            start = time.monotonic()
            cancel_reply = srv.ask("cancela os agentes")["reply"]
            worker.join(timeout=5)
            elapsed = time.monotonic() - start
        print(f"\n[cancelamento] {cancel_reply} | composto voltou em "
              f"{elapsed:.2f}s | {result['reply']}")
        self.assertIn("2 rodando", cancel_reply)
        self.assertLess(elapsed, 1.5)  # não esperou os 2s dos handlers
        self.assertIn("cancelado", result["reply"])
        self.assertNotIn("não deve aparecer", result["reply"])
        snap = srv.agents_snapshot()
        self.assertEqual(snap["cancelled"], 2)
        self.assertEqual(snap["running"], 0)

    # (e) frase com "e" que não quebra
    def test_phrase_with_e_does_not_split(self):
        self.assertIsNone(
            srv.split_composite("lembra que gosto de futebol e pizza"))
        out = srv.ask("lembra que gosto de futebol e pizza")
        self.assertEqual(out["agents"]["total"], 1)
        mem = json.loads(self.mem_file.read_text(encoding="utf-8"))
        self.assertEqual(mem["facts"], ["gosto de futebol e pizza"])
        # frase comum sem 2 partes reconhecíveis também não quebra
        self.assertIsNone(srv.split_composite("gosto de futebol e pizza"))

    # (f) 401 sem token + /health v27 + /agents autenticado
    def test_http_auth_and_health(self):
        old_token = srv.TOKEN
        srv.TOKEN = "token-de-teste"
        server = ThreadingHTTPServer(("127.0.0.1", 0), srv.Handler)
        thread = threading.Thread(target=server.serve_forever,
                                  daemon=True)
        thread.start()
        base = f"http://127.0.0.1:{server.server_address[1]}"
        try:
            req = urllib.request.Request(
                base + "/ask", data=b'{"text":"oi"}',
                headers={"Content-Type": "application/json"})
            with self.assertRaises(urllib.error.HTTPError) as ctx:
                urllib.request.urlopen(req, timeout=5)
            self.assertEqual(ctx.exception.code, 401)

            req = urllib.request.Request(base + "/agents")
            with self.assertRaises(urllib.error.HTTPError) as ctx:
                urllib.request.urlopen(req, timeout=5)
            self.assertEqual(ctx.exception.code, 401)

            with urllib.request.urlopen(base + "/health",
                                        timeout=5) as resp:
                health = json.loads(resp.read().decode())
            self.assertEqual(health["version"], 27)
            self.assertIn("agents_running", health)
            self.assertEqual(health["local_brain"], "desligado")

            req = urllib.request.Request(
                base + "/agents",
                headers={"Authorization": "Bearer token-de-teste"})
            with urllib.request.urlopen(req, timeout=5) as resp:
                agents = json.loads(resp.read().decode())
            self.assertIn("agents", agents)

            req = urllib.request.Request(
                base + "/cancel-agents", data=b"{}",
                headers={"Authorization": "Bearer token-de-teste",
                         "Content-Type": "application/json"})
            with urllib.request.urlopen(req, timeout=5) as resp:
                cancelled = json.loads(resp.read().decode())
            self.assertTrue(cancelled["ok"])
        finally:
            server.shutdown()
            server.server_close()
            srv.TOKEN = old_token

    # timeout por subtarefa + resultado parcial honesto
    def test_subtask_timeout_partial(self):
        def slow_weather(text=""):
            time.sleep(1.2)
            return "clima atrasado"

        with mock.patch.object(srv, "SUBTASK_TIMEOUT", 0.3), \
                mock.patch.object(srv, "weather_tool", slow_weather), \
                mock.patch.object(srv, "quote_tool",
                                  return_value="Vale a R$ 60,00"):
            out = srv.ask("vê o clima e me fala a cotação da Vale")
        print(f"\n[timeout parcial] {out['reply']}")
        self.assertIn("clima demorou demais", out["reply"])
        self.assertIn("Vale a R$ 60,00", out["reply"])
        statuses = {a["label"]: a["status"]
                    for a in out["agents"]["agents"]}
        self.assertEqual(statuses["clima"], "falhou")
        time.sleep(1.1)  # deixa a thread atrasada terminar e descartar
        self.assertEqual(srv.agents_snapshot()["done"], 1)

    # fila: máx. 5 rodando, resto espera
    def test_queue_max_five(self):
        lock = threading.Lock()
        state = {"now": 0, "peak": 0}

        def make_fn():
            def fn():
                with lock:
                    state["now"] += 1
                    state["peak"] = max(state["peak"], state["now"])
                time.sleep(0.4)
                with lock:
                    state["now"] -= 1
                return "ok"
            return fn

        subtasks = [{"kind": "custom", "agent": "Agente Cérebro",
                     "label": f"tarefa {i}", "text": "", "fn": make_fn()}
                    for i in range(7)]
        start = time.monotonic()
        results = srv.run_subtasks(subtasks)
        elapsed = time.monotonic() - start
        print(f"\n[fila] 7 tarefas, pico {state['peak']} rodando, "
              f"{elapsed:.2f}s")
        self.assertLessEqual(state["peak"], 5)
        self.assertTrue(all(r["status"] == "concluída" for r in results))

    # finanças seguras: previsão/compra recusadas, sem cotação inventada
    def test_finance_refusal(self):
        with mock.patch.object(srv, "quote_tool") as quote:
            out = srv.ask("a Petrobras vai subir? devo comprar?")
        quote.assert_not_called()
        self.assertIn("ninguém prevê a bolsa", out["reply"])

    # clima/cotação: parse real com urlopen mockado + falha honesta
    def test_weather_and_quote_parsing(self):
        weather_payload = {
            "current": {"temperature_2m": 24.6, "weather_code": 1},
            "daily": {"temperature_2m_max": [29.4],
                      "temperature_2m_min": [18.2],
                      "precipitation_probability_max": [10]}}
        with mock.patch.object(
                srv.urllib.request, "urlopen",
                return_value=FakeResponse(weather_payload)):
            frag = srv.weather_tool()
        self.assertIn("25°C", frag)
        self.assertIn("máxima 29°C", frag)

        quote_payload = {"chart": {"result": [{"meta": {
            "regularMarketPrice": 38.42, "previousClose": 37.96}}]}}
        with mock.patch.object(
                srv.urllib.request, "urlopen",
                return_value=FakeResponse(quote_payload)):
            frag = srv.quote_tool("cotação da Petrobras")
        self.assertIn("R$ 38,42", frag)
        self.assertIn("+1,2% hoje", frag)

        with mock.patch.object(srv.urllib.request, "urlopen",
                               side_effect=OSError("sem rede")):
            with self.assertRaises(srv.ToolFailure):
                srv.weather_tool()
            with self.assertRaises(srv.ToolFailure):
                srv.quote_tool("cotação do dólar")

    # cérebro local opcional: usa local; se falhar, nuvem (mockada)
    def test_local_brain_and_fallback(self):
        state = {"fail": False, "seen": None}

        class OllamaFake(BaseHTTPRequestHandler):
            def do_POST(self):
                length = int(self.headers.get("Content-Length", "0"))
                state["seen"] = json.loads(
                    self.rfile.read(length).decode())
                if state["fail"]:
                    self.send_response(500)
                    self.end_headers()
                    return
                body = json.dumps({"message": {
                    "content": "Resposta do cérebro local, senhor. "
                               "Segunda frase fora."}}).encode()
                self.send_response(200)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)

            def log_message(self, *args):
                pass

        server = ThreadingHTTPServer(("127.0.0.1", 0), OllamaFake)
        threading.Thread(target=server.serve_forever, daemon=True).start()
        cloud_calls = []

        def fake_cloud(messages):
            cloud_calls.append(messages)
            return "Resposta da nuvem, senhor."

        try:
            with mock.patch.object(
                    srv, "LOCAL_BRAIN_URL",
                    f"http://127.0.0.1:{server.server_address[1]}"), \
                    mock.patch.object(srv, "LOCAL_BRAIN_MODEL",
                                      "gemma3:4b"), \
                    mock.patch.object(srv, "_brain_cloud", fake_cloud):
                self.assertEqual(srv.local_brain_status(), "configurado")
                reply = srv.brain("quem é você?", srv.load_memory())
                self.assertEqual(
                    reply, "Resposta do cérebro local, senhor.")
                self.assertEqual(cloud_calls, [])  # nuvem nem chamada
                self.assertEqual(state["seen"]["model"], "gemma3:4b")
                self.assertFalse(state["seen"]["stream"])

                state["fail"] = True
                reply = srv.brain("quem é você?", srv.load_memory())
                self.assertEqual(reply, "Resposta da nuvem, senhor.")
                self.assertEqual(len(cloud_calls), 1)
        finally:
            server.shutdown()
            server.server_close()
        # sem variáveis: desligado, comportamento atual (só nuvem)
        self.assertEqual(srv.local_brain_status(), "desligado")


if __name__ == "__main__":
    unittest.main(verbosity=2)
