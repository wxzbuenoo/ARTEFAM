#!/usr/bin/env python3
"""
Servidor do agente JARVIS (super IA, v21) — cérebro fora do celular.

Roda em qualquer lugar com Python 3 (PC de casa, Raspberry Pi, mini PC):
    JARVIS_TOKEN=um-segredo-so-do-lucas python3 jarvis_server.py
O app Android (boca/ouvido fino) fala com este servidor por HTTPS/HTTP
na rede dele, sempre com o token. Sem token certo, nada responde.
Nenhum pedido é publicado; a memória fica no arquivo jarvis_memory.json
ao lado deste script, na máquina do dono.

Ferramentas/skills do agente: memória (fatos/anotações), tarefas,
orçamento Artefam por m², resumo, agentes nomeados e cérebro na nuvem
gratuito (Kilo Gateway :free, sem chave) com conhecimento da Artefam e
da rotina do Lucas. Respostas curtas, diretas, personalidade do filme.
"""
import json
import os
import re
import secrets
import threading
import urllib.request
from datetime import datetime
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

HERE = Path(__file__).resolve().parent
MEMORY_FILE = HERE / "jarvis_memory.json"
TOKEN = os.environ.get("JARVIS_TOKEN", "")
PORT = int(os.environ.get("JARVIS_PORT", "8765"))
LOCK = threading.Lock()

KNOWLEDGE = (
    "Você é o JARVIS, super IA própria do Lucas, personalidade do filme: "
    "calmo, educado, confiante, leve ironia britânica. Chame ele de 'senhor'. "
    "Responda em pt-BR em NO MÁXIMO 1 frase curta e direta, salvo explicação "
    "pedida. Nunca recapitule o pedido, nunca narre o processo. "
    "Negócio dele: Artefam Móveis Planejados, móveis sob medida (cozinhas, "
    "quartos, guarda-roupas, escritórios, closets), atende Jundiaí e região, "
    "orçamentos pelo WhatsApp da Artefam. Rotina: escola em Várzea Paulista, "
    "post da Artefam 1x por dia à noite, investe 10% de cada Pix na LIG "
    "Liquidez e R$10 por mês. Agentes ativos: Voz, Celular, Tarefas, "
    "Artefam, Segurança e Gi; nunca diga que tem só um agente. "
    "Nunca invente preço, medida ou compromisso; dinheiro e mensagem a "
    "terceiros só com autorização dele. Finanças: ninguém prevê a bolsa; "
    "nunca prometa previsão nem recomende comprar ou vender ativo "
    "específico, nem day trade; ele é menor, Conta Kids com o "
    "responsável. Cotação, tendência passada, risco, conceitos e "
    "simulação de aportes são o caminho seguro (modo finanças do app). "
    "Autoevolução: aprende hábitos/atalhos/preferências com o uso e "
    "propõe melhorias, mas nunca reescreve o próprio código, nunca "
    "muda permissões e só aplica mudança grande com o sim dele."
)

SKILLS = [
    "memória", "tarefas", "lembretes", "orçamento Artefam",
    "resumo do dia/manhã", "busca", "segurança do celular",
    "controle do celular (local no app)", "ponte com a Gi",
    "autoevolução segura (aprende e propõe, mudança só com o sim)",
]


def load_memory():
    if MEMORY_FILE.exists():
        try:
            return json.loads(MEMORY_FILE.read_text(encoding="utf-8"))
        except Exception:
            pass
    return {"facts": [], "notes": [], "tasks": [], "quotes": [],
            "price_m2": 0, "history": []}


def save_memory(mem):
    MEMORY_FILE.write_text(
        json.dumps(mem, ensure_ascii=False, indent=2), encoding="utf-8")


def norm(text):
    import unicodedata
    text = unicodedata.normalize("NFD", text.lower())
    return "".join(c for c in text if unicodedata.category(c) != "Mn")


def brain(question, mem, context=""):
    """Cérebro gratuito (Kilo :free). Devolve texto curto ou None."""
    facts = "; ".join(mem["facts"][-10:])
    system = KNOWLEDGE
    if facts:
        system += " Fatos guardados: " + facts + "."
    if context:
        system += " Contexto do celular: " + context
    messages = [{"role": "system", "content": system}]
    for role, content in mem["history"][-6:]:
        messages.append({"role": role, "content": content})
    messages.append({"role": "user", "content": question})
    models = [
        ("nvidia/nemotron-3-nano-omni-30b-a3b-reasoning:free",
         {"reasoning": {"effort": "none"}}),
        ("liquid/lfm-3-1.7b:free",
         {"chat_template_kwargs": {"enable_thinking": False}}),
        ("kilo-auto/free", {}),
    ]
    for model, extra in models:
        body = {"model": model, "messages": messages, "max_tokens": 320}
        body.update(extra)
        req = urllib.request.Request(
            "https://ai-gateway.kilo.ai/api/v1/chat/completions",
            data=json.dumps(body).encode(),
            headers={"Content-Type": "application/json"})
        try:
            with urllib.request.urlopen(req, timeout=20) as resp:
                data = json.loads(resp.read().decode())
            content = data["choices"][0]["message"]["content"]
            if isinstance(content, str) and content.strip():
                text = re.sub(r"\s+", " ", content).strip()
                # Só a primeira frase curta: silêncio e direto ao ponto.
                first = re.split(r"(?<=[.!?])\s+", text)[0]
                return first[:220]
        except Exception:
            continue
    return None


def tool_route(text, mem):
    """Ferramentas determinísticas do agente. None = vai pro cérebro."""
    t = norm(text)
    if t.startswith("lembra que "):
        fact = text[len("lembra que "):].strip()
        if fact and fact not in mem["facts"]:
            mem["facts"].append(fact)
        return "Guardado, senhor.", "Agente Tarefas"
    if t.startswith(("anota que ", "anota ")):
        note = re.sub(r"^anota( que)? ", "", text, flags=re.I).strip()
        if note:
            mem["notes"].append(note)
        return "Anotado, senhor.", "Agente Tarefas"
    if t.startswith(("nova tarefa ", "tarefa ")):
        task = re.sub(r"^(nova )?tarefa ", "", text, flags=re.I).strip()
        if task:
            mem["tasks"].append({"text": task, "done": False,
                                  "at": datetime.now().isoformat()})
        return "Tarefa guardada, senhor.", "Agente Tarefas"
    if "minhas tarefas" in t or t == "tarefas":
        open_tasks = [x["text"] for x in mem["tasks"] if not x["done"]]
        if not open_tasks:
            return "Nenhuma tarefa aberta, senhor.", "Agente Tarefas"
        return ("Tarefas: " + "; ".join(open_tasks[:4]) + ", senhor.",
                "Agente Tarefas")
    if "quantos agentes" in t or "quais agentes" in t:
        return ("Seis agentes ativos, senhor: Voz, Celular, Tarefas, "
                "Artefam, Segurança e Gi.", "Agente Voz")
    m = re.search(r"preco do metro artefam\s+([\d.,]+)", t)
    if m:
        mem["price_m2"] = float(m.group(1).replace(",", "."))
        return "Preço do metro guardado, senhor.", "Agente Artefam"
    m = re.search(r"orcamento artefam.*?([\d]+[.,][\d]+)\s*(?:por|x)\s*"
                  r"([\d]+[.,][\d]+)", t)
    if m:
        w = float(m.group(1).replace(",", "."))
        h = float(m.group(2).replace(",", "."))
        area = w * h
        price = mem.get("price_m2", 0)
        if price:
            total = area * price
            mem["quotes"].append({"w": w, "h": h, "total": total,
                                   "at": datetime.now().isoformat()})
            return (f"{area:.2f} metros quadrados, cerca de "
                    f"R$ {total:,.0f}, senhor.").replace(",", ".") \
                .replace(".", ",", 1), "Agente Artefam"
        return (f"{area:.2f} metros quadrados, senhor. Falta o preço "
                "do metro.").replace(".", ",", 1), "Agente Artefam"
    if "resumo" in t:
        open_tasks = [x["text"] for x in mem["tasks"] if not x["done"]]
        parts = [datetime.now().strftime("%H:%M")]
        if open_tasks:
            parts.append("tarefas: " + "; ".join(open_tasks[:3]))
        if mem["notes"]:
            parts.append("última anotação: " + mem["notes"][-1])
        return "Resumo, senhor: " + ". ".join(parts) + ".", "Agente Tarefas"
    if "o que voce lembra" in t or t == "memoria":
        if not mem["facts"]:
            return "Nada guardado ainda, senhor.", "Agente Tarefas"
        return ("Lembro de: " + "; ".join(mem["facts"][-5]) + ", senhor.",
                "Agente Tarefas")
    return None


def ask(text, context=""):
    with LOCK:
        mem = load_memory()
        routed = tool_route(text, mem)
        if routed:
            reply, agent = routed
        else:
            reply = brain(text, mem, context) or "Não consegui agora, senhor."
            agent = "Agente Voz"
        mem["history"].append(["user", text])
        mem["history"].append(["assistant", reply])
        mem["history"] = mem["history"][-12:]
        save_memory(mem)
        return {"reply": reply, "agent": agent, "skills": SKILLS}


class Handler(BaseHTTPRequestHandler):
    def _send(self, code, obj):
        body = json.dumps(obj, ensure_ascii=False).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def _authorized(self):
        if not TOKEN:
            return False
        given = self.headers.get("Authorization", "")
        return secrets.compare_digest(given, "Bearer " + TOKEN)

    def do_GET(self):
        if self.path == "/health":
            return self._send(200, {"ok": True, "agent": "jarvis",
                                    "skills": SKILLS})
        if self.path == "/memory":
            if not self._authorized():
                return self._send(401, {"error": "unauthorized"})
            with LOCK:
                return self._send(200, load_memory())
        return self._send(404, {"error": "not found"})

    def do_POST(self):
        if self.path != "/ask":
            return self._send(404, {"error": "not found"})
        if not self._authorized():
            return self._send(401, {"error": "unauthorized"})
        try:
            length = int(self.headers.get("Content-Length", "0"))
            payload = json.loads(self.rfile.read(length).decode() or "{}")
        except Exception:
            return self._send(400, {"error": "bad json"})
        text = str(payload.get("text", "")).strip()
        if not text:
            return self._send(400, {"error": "empty text"})
        return self._send(200, ask(text, str(payload.get("context", ""))))

    def log_message(self, *args):
        pass  # silêncio: pedidos dele não vão para log nenhum


if __name__ == "__main__":
    if not TOKEN:
        raise SystemExit("Defina JARVIS_TOKEN (segredo só do Lucas) antes.")
    print(f"JARVIS servidor ouvindo na porta {PORT} (token exigido).")
    ThreadingHTTPServer(("0.0.0.0", PORT), Handler).serve_forever()
