#!/usr/bin/env python3
"""Testes locais do servidor JARVIS v34 (sem rede, memória temporária).

Rodar: python3 -m unittest test_jarvis_server -v   (nesta pasta)
"""
import importlib.util
import json
import os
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
            self.assertEqual(health["version"], 36)
            self.assertEqual(health["voz_perfil"], "filme")
            self.assertIn("voz do filme", health["voz"])
            self.assertEqual(health["server_version"], "36")
            self.assertIn("auto_update", health)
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

    # /voz: 401 sem token, mp3 com token, cache, erro honesto do Edge
    def test_voz_endpoint(self):
        old_token = srv.TOKEN
        old_cache_dir = srv.VOICE_CACHE_DIR
        srv.TOKEN = "token-de-teste"
        srv.VOICE_CACHE_DIR = Path(self.tmp.name) / "voz_cache"
        with srv._voice_mem_lock:
            srv._voice_mem.clear()
        server = ThreadingHTTPServer(("127.0.0.1", 0), srv.Handler)
        threading.Thread(target=server.serve_forever, daemon=True).start()
        base = f"http://127.0.0.1:{server.server_address[1]}"
        fake_mp3 = b"\xff\xfb" + b"\x00" * 2000
        calls = []

        def fake_edge(text, perfil=None):
            calls.append(text)
            return fake_mp3

        def post_voz(body, token=True):
            headers = {"Content-Type": "application/json"}
            if token:
                headers["Authorization"] = "Bearer " + srv.TOKEN
            req = urllib.request.Request(
                base + "/voz", data=json.dumps(body).encode(),
                headers=headers)
            return urllib.request.urlopen(req, timeout=5)

        try:
            with mock.patch.object(srv, "edge_tts", fake_edge):
                with self.assertRaises(urllib.error.HTTPError) as ctx:
                    post_voz({"text": "Feito, senhor."}, token=False)
                self.assertEqual(ctx.exception.code, 401)

                with post_voz({"text": "Feito, senhor."}) as resp:
                    self.assertEqual(resp.headers["Content-Type"],
                                     "audio/mpeg")
                    self.assertEqual(resp.headers["X-Jarvis-Cache"], "edge")
                    self.assertEqual(resp.read(), fake_mp3)
                # mesma frase sem pontuação final: cache, Edge não repete
                with post_voz({"text": "Feito, senhor"}) as resp:
                    self.assertEqual(resp.headers["X-Jarvis-Cache"],
                                     "cache-memoria")
                    self.assertEqual(resp.read(), fake_mp3)
                self.assertEqual(calls, ["Feito, senhor."])

                with self.assertRaises(urllib.error.HTTPError) as ctx:
                    post_voz({"text": "   "})
                self.assertEqual(ctx.exception.code, 400)

            def broken_edge(text, perfil=None):
                raise srv.VoiceFailure("Edge respondeu HTTP/1.1 403")

            with mock.patch.object(srv, "edge_tts", broken_edge):
                with self.assertRaises(urllib.error.HTTPError) as ctx:
                    post_voz({"text": "Frase nova, senhor."})
                self.assertEqual(ctx.exception.code, 502)
                body = json.loads(ctx.exception.read().decode())
                self.assertIn("403", body["detail"])
        finally:
            server.shutdown()
            server.server_close()
            srv.TOKEN = old_token
            srv.VOICE_CACHE_DIR = old_cache_dir
            with srv._voice_mem_lock:
                srv._voice_mem.clear()

    # autoatualização: recusa igual/menor/quebrado, troca com backup
    def test_auto_update_validation_and_apply(self):
        real = (Path(__file__).parent / "jarvis_server.py").read_text(
            encoding="utf-8")

        def candidate(version, extra=""):
            return real.replace('SERVER_VERSION = "36"',
                                f'SERVER_VERSION = "{version}"') + extra

        # igual e menor: não troca
        for version in ("36", "29"):
            new_v, refusal = srv.validate_candidate(candidate(version))
            self.assertIsNone(new_v)
            self.assertIn("já está", refusal)
        # quebrado: não compila
        new_v, refusal = srv.validate_candidate(
            candidate("37", "\ndef quebrado(:\n"))
        self.assertIsNone(new_v)
        self.assertIn("não compila", refusal)
        # sem SERVER_VERSION / tamanho implausível
        self.assertIsNone(srv.validate_candidate("x" * 20000)[0])
        self.assertIsNone(srv.validate_candidate(candidate("37")[:500])[0])
        # válido
        self.assertEqual(srv.validate_candidate(candidate("37")),
                         (37, None))

        tmp = Path(self.tmp.name)
        server_file = tmp / "jarvis_server.py"
        server_file.write_text(candidate("36"), encoding="utf-8")
        token_file = tmp / "token.txt"
        token_file.write_text("segredo-dele", encoding="utf-8")
        memory_file = tmp / "jarvis_memory.json"
        memory_file.write_text('{"facts": ["x"]}', encoding="utf-8")
        patched = {"SERVER_FILE": server_file,
                   "UPDATE_STATE_FILE": tmp / "jarvis_update_state.json",
                   "UPDATE_BACKUP_FILE": tmp / "jarvis_server.py.bak",
                   "UPDATE_OFF_FILE": tmp / "sem-auto-update.txt"}
        old = {k: getattr(srv, k) for k in patched}
        for k, v in patched.items():
            setattr(srv, k, v)
        restarts = []
        try:
            # desligado pelo ambiente: nem baixa
            with mock.patch.dict(os.environ,
                                 {"JARVIS_NO_AUTO_UPDATE": "1"}):
                result = srv.check_and_update(
                    fetch_fn=lambda: self.fail("não devia baixar"))
            self.assertEqual(result["reason"], "desligada")
            # desligado pelo arquivo interruptor
            (tmp / "sem-auto-update.txt").write_text("off")
            result = srv.check_and_update(
                fetch_fn=lambda: self.fail("não devia baixar"))
            self.assertEqual(result["reason"], "desligada")
            (tmp / "sem-auto-update.txt").unlink()

            # versão igual vinda do "GitHub": arquivo intacto
            result = srv.check_and_update(
                fetch_fn=lambda: candidate("36"),
                preflight_fn=lambda s, v: (True, ""),
                restart_fn=restarts.append)
            self.assertFalse(result["updated"])
            self.assertIn('SERVER_VERSION = "36"',
                          server_file.read_text(encoding="utf-8"))
            self.assertEqual(restarts, [])

            # pré-voo reprova: arquivo intacto
            result = srv.check_and_update(
                fetch_fn=lambda: candidate("37"),
                preflight_fn=lambda s, v: (False, "caiu ao subir"),
                restart_fn=restarts.append)
            self.assertFalse(result["updated"])
            self.assertIn('SERVER_VERSION = "36"',
                          server_file.read_text(encoding="utf-8"))

            # válido: troca, backup da antiga, estado, token/memória sãos
            result = srv.check_and_update(
                fetch_fn=lambda: candidate("37"),
                preflight_fn=lambda s, v: (True, ""),
                restart_fn=restarts.append)
            self.assertTrue(result["updated"])
            self.assertEqual(restarts, [37])
            self.assertIn('SERVER_VERSION = "37"',
                          server_file.read_text(encoding="utf-8"))
            self.assertIn('SERVER_VERSION = "36"',
                          (tmp / "jarvis_server.py.bak").read_text(
                              encoding="utf-8"))
            state = json.loads((tmp / "jarvis_update_state.json")
                               .read_text(encoding="utf-8"))
            self.assertEqual(state["last_update"]["from"], "36")
            self.assertEqual(state["last_update"]["to"], "37")
            self.assertEqual(token_file.read_text(encoding="utf-8"),
                             "segredo-dele")
            self.assertEqual(memory_file.read_text(encoding="utf-8"),
                             '{"facts": ["x"]}')
        finally:
            for k, v in old.items():
                setattr(srv, k, v)

    # /status autenticado com versão e autoatualização
    def test_painel_pc_sem_token_na_pagina(self):
        # v29: /painel abre sem auth (pagina sem segredo), mas /ask
        # continua exigindo token; hora responde local, sem cerebro.
        old_token = srv.TOKEN
        srv.TOKEN = "token-de-teste"
        server = ThreadingHTTPServer(("127.0.0.1", 0), srv.Handler)
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        base = f"http://127.0.0.1:{server.server_address[1]}"
        try:
            with urllib.request.urlopen(base + "/painel", timeout=5) as r:
                html = r.read().decode("utf-8")
            self.assertIn("J.A.R.V.I.S.", html)
            self.assertIn("SpeechRecognition", html)
            self.assertNotIn("token-de-teste", html)
            req = urllib.request.Request(
                base + "/ask",
                data=json.dumps({"text": "que horas são"}).encode(),
                headers={"Content-Type": "application/json",
                         "Authorization": "Bearer token-de-teste"})
            with urllib.request.urlopen(req, timeout=5) as resp:
                hora = json.loads(resp.read().decode())
            self.assertIn("horas", hora["reply"])
            self.assertIn("senhor", hora["reply"])
        finally:
            server.shutdown(); server.server_close(); srv.TOKEN = old_token

    def test_status_endpoint(self):
        old_token = srv.TOKEN
        srv.TOKEN = "token-de-teste"
        server = ThreadingHTTPServer(("127.0.0.1", 0), srv.Handler)
        threading.Thread(target=server.serve_forever, daemon=True).start()
        base = f"http://127.0.0.1:{server.server_address[1]}"
        try:
            with self.assertRaises(urllib.error.HTTPError) as ctx:
                urllib.request.urlopen(base + "/status", timeout=5)
            self.assertEqual(ctx.exception.code, 401)
            req = urllib.request.Request(
                base + "/status",
                headers={"Authorization": "Bearer " + srv.TOKEN})
            with urllib.request.urlopen(req, timeout=5) as resp:
                status = json.loads(resp.read().decode())
            self.assertEqual(status["server_version"], "36")
            self.assertEqual(status["version"], 36)
            self.assertIn("enabled", status["auto_update"])
            self.assertIn("last_update", status["auto_update"])
        finally:
            server.shutdown()
            server.server_close()
            srv.TOKEN = old_token

    def test_ask_stream_chunks(self):
        # v29 streaming: cérebro em fluxo vira pedaços faláveis e
        # fecha com done/reply; sem token, 401.
        old = srv.brain_stream
        srv.brain_stream = lambda q, mem, context="": iter([
            "A fotossíntese é o processo pelo qual as plantas ",
            "convertem luz solar, água e gás carbônico ",
            "em oxigênio e energia. Segunda frase não entra."])
        try:
            items = list(srv.ask_stream("o que é fotossíntese"))
        finally:
            srv.brain_stream = old
        chunks = [i["chunk"] for i in items if "chunk" in i]
        self.assertGreaterEqual(len(chunks), 1)
        self.assertTrue(items[-1]["done"])
        self.assertNotIn("Segunda frase", items[-1]["reply"])
        self.assertIn("fotossíntese", items[-1]["reply"])

    def test_consumo_real(self):
        # v32: comando de consumo mede de verdade e fala simples.
        for frase in ("quanto voce ta gastando de memoria",
                      "consumo", "uso do sistema"):
            cls = srv.classify(frase)
            self.assertEqual(cls["kind"], "consumo", frase)
        dados = srv.consumo_dados()
        self.assertGreater(dados["servidor_ram"], 0)
        self.assertGreater(dados["ram_total"], 0)
        self.assertGreater(dados["disco_jarvis"], 0)
        fala = srv.consumo_tool()
        self.assertIn("de memória aqui no PC", fala)
        self.assertIn("sobra", fala)
        # "memoria" sozinho continua sendo o que ele lembra.
        self.assertEqual(srv.classify("memoria")["kind"], "memory")

    def test_spotify_curtidos(self):
        # v32: curtidos + pausar/próxima/anterior.
        cls = srv.classify(
            "tocar minha playlist de curtidos no spotify")
        self.assertEqual(cls["kind"], "spotify_liked")
        self.assertEqual(
            srv.classify("pausa a musica")["kind"], "media")
        self.assertEqual(
            srv.classify("proxima musica")["kind"], "media")
        abertos = []
        old = srv._abrir_caminho
        srv._abrir_caminho = lambda uri: abertos.append(uri)
        try:
            fala = srv.spotify_liked_tool()
        finally:
            srv._abrir_caminho = old
        self.assertEqual(abertos, ["spotify:collection:tracks"])
        self.assertIn("curtidas", fala)

    def test_sync_backup_restore_v34(self):
        # v34: ajustes sobem, segredo nunca, backup+restaurar volta.
        old_sync, old_backup = srv.SYNC_FILE, srv.BACKUP_FILE
        srv.SYNC_FILE = Path(self.tmp.name) / "jarvis_sync.json"
        srv.BACKUP_FILE = Path(self.tmp.name) / "jarvis_backup.json"
        try:
            srv.save_memory({"facts": ["fato um"], "notes": [],
                             "tasks": [], "quotes": [],
                             "price_m2": 0, "history": []})
            data, err = srv.sync_push(
                {"jarvis_prefs": {"alias_minha mae": {"t": "s", "v": "Maria"},
                                  "agent_server_token": {"t": "s", "v": "x"},
                                  "senha_banco": "1234"}},
                updated_at=1000, device="celular velho")
            self.assertIsNone(err)
            guardado = json.dumps(data)
            self.assertIn("Maria", guardado)
            self.assertNotIn("agent_server_token", guardado)
            self.assertNotIn("senha_banco", guardado)
            # Ajuste mais velho não sobrescreve o novo.
            data2, err2 = srv.sync_push(
                {"jarvis_prefs": {"alias_minha mae": {"t": "s", "v": "Outra"}}},
                updated_at=500)
            self.assertIn("Maria", json.dumps(data2))
            # Backup guarda memória+ajustes; mexer depois e restaurar volta.
            srv.make_backup(reason="teste")
            srv.save_memory({"facts": [], "notes": [], "tasks": [],
                             "quotes": [], "price_m2": 0, "history": []})
            srv.sync_push({"jarvis_prefs": {"x": {"t": "i", "v": 1}}},
                          updated_at=2000)
            result, err3 = srv.restore_backup()
            self.assertIsNone(err3)
            self.assertEqual(srv.load_memory()["facts"], ["fato um"])
            self.assertIn("Maria", json.dumps(result["sync"]))
            # updated_at renovado: celular novo aplica por cima.
            self.assertGreater(result["sync"]["updated_at"], 2000)
        finally:
            srv.SYNC_FILE, srv.BACKUP_FILE = old_sync, old_backup


if __name__ == "__main__":
    unittest.main(verbosity=2)


class TestCurarOuvinte(unittest.TestCase):
    """v35: servidor cura ouvinte atrasado (v30 preso na v34)."""

    def test_cura_ouvinte_velho_e_recusa_quebrado(self):
        import tempfile
        from unittest import mock
        with tempfile.TemporaryDirectory() as tmp:
            here = Path(tmp)
            (here / "jarvis_ouvinte.py").write_text(
                'OUVINTE_VERSION = "30"\n' + "# velho\n" * 600,
                encoding="utf-8")
            novo = ('OUVINTE_VERSION = "36"\n'
                    "def detectar(t):\n    return t\n" + "# x\n" * 1500)
            religou = []
            with mock.patch.object(srv, "HERE", here):
                r = srv.curar_ouvinte(fetch_fn=lambda: novo,
                                      reiniciar_fn=lambda: religou.append(1))
                self.assertTrue(r["curado"])
                self.assertEqual((r["from"], r["to"]), (30, 36))
                self.assertEqual(religou, [1])
                self.assertIn('OUVINTE_VERSION = "36"',
                              (here / "jarvis_ouvinte.py").read_text())
                # ja curado: nao baixa de novo
                r2 = srv.curar_ouvinte(
                    fetch_fn=lambda: self.fail("nao devia baixar"))
                self.assertFalse(r2["curado"])
