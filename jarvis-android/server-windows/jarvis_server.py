#!/usr/bin/env python3
"""
Servidor do agente JARVIS (super IA, v27) — cérebro fora do celular.

Roda em qualquer lugar com Python 3 (PC de casa, Raspberry Pi, mini PC):
    JARVIS_TOKEN=um-segredo-so-do-lucas python3 jarvis_server.py
O app Android (boca/ouvido fino) fala com este servidor por HTTPS/HTTP
na rede dele, sempre com o token. Sem token certo, nada responde.
Nenhum pedido é publicado; a memória fica no arquivo jarvis_memory.json
ao lado deste script, na máquina do dono.

v27: coordenador real — pedido composto (2+ partes reconhecíveis) é
quebrado em subtarefas de agentes especialistas (Clima, Artefam,
Finanças, Tarefas, Segurança, Gi, Cérebro) rodando CONCORRENTE num
ThreadPoolExecutor (máx. 5, o resto espera na fila), com registro
verdadeiro de status, timeout por subtarefa e resposta única curta.
Ferramentas: memória, tarefas, orçamento Artefam por m², resumo,
clima de Várzea Paulista (Open-Meteo, sem chave), cotação (Yahoo,
sem chave) e cérebro na nuvem gratuito (Kilo :free). Cérebro local
OPCIONAL (Ollama) via JARVIS_LOCAL_BRAIN_URL + JARVIS_LOCAL_BRAIN_MODEL:
se configurado, tenta o local primeiro e cai pra nuvem se falhar.
"""
import json
import os
import re
import secrets
import threading
import time
import urllib.parse
import urllib.request
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

HERE = Path(__file__).resolve().parent
MEMORY_FILE = HERE / "jarvis_memory.json"
TOKEN = os.environ.get("JARVIS_TOKEN", "")
PORT = int(os.environ.get("JARVIS_PORT", "8765"))
# Windows/Tailscale: escuta so no proprio notebook; o Tailscale Serve
# (HTTPS, so dentro da rede privada dele) e quem entrega ao celular.
HOST = os.environ.get("JARVIS_HOST", "127.0.0.1")
LOCK = threading.Lock()  # só em volta de load/save/mutação da memória

VERSION = 27
MAX_WORKERS = 5
SUBTASK_TIMEOUT = 25      # s por subtarefa de pedido composto
SINGLE_TIMEOUT = 90       # pergunta única (cérebro local + nuvem cabem)
LOCAL_BRAIN_URL = os.environ.get("JARVIS_LOCAL_BRAIN_URL", "").rstrip("/")
LOCAL_BRAIN_MODEL = os.environ.get("JARVIS_LOCAL_BRAIN_MODEL", "")
LOCAL_BRAIN_TIMEOUT = 20

KNOWLEDGE = (
    "Você é o JARVIS, super IA própria do Lucas, personalidade do filme: "
    "calmo, educado, confiante, leve ironia britânica. Chame ele de 'senhor'. "
    "Responda em pt-BR em NO MÁXIMO 1 frase curta e direta, salvo explicação "
    "pedida. Nunca recapitule o pedido, nunca narre o processo. "
    "Negócio dele: Artefam Móveis Planejados, móveis sob medida (cozinhas, "
    "quartos, guarda-roupas, escritórios, closets), atende Jundiaí e região, "
    "orçamentos pelo WhatsApp da Artefam. Rotina: escola em Várzea Paulista, "
    "post da Artefam 1x por dia à noite, investe 10% de cada Pix na LIG "
    "Liquidez e R$10 por mês. Você tem um coordenador e agentes "
    "especialistas que trabalham em paralelo: Clima, Artefam, Finanças, "
    "Tarefas, Segurança, Gi e Cérebro; nunca diga que tem só um agente. "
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
    "resumo do dia/manhã", "clima de Várzea Paulista", "cotação",
    "agentes em paralelo", "segurança do celular",
    "controle do celular (local no app)", "ponte com a Gi",
    "cérebro local opcional (Ollama)",
    "autoevolução segura (aprende e propõe, mudança só com o sim)",
]


class ToolFailure(Exception):
    """Falha honesta de ferramenta; a mensagem é o fragmento curto."""


# ---------------------------------------------------------------- memória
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


def memory_snapshot():
    """Cópia da memória; o cérebro trabalha nela fora do lock."""
    with LOCK:
        return json.loads(json.dumps(load_memory()))


def norm(text):
    import unicodedata
    text = unicodedata.normalize("NFD", text.lower())
    return "".join(c for c in text if unicodedata.category(c) != "Mn")


def fmt_num(value, dec=2):
    s = f"{value:,.{dec}f}"
    return s.replace(",", "§").replace(".", ",").replace("§", ".")


# ----------------------------------------------------------------- cérebro
def _shorten(content):
    text = re.sub(r"\s+", " ", content).strip()
    first = re.split(r"(?<=[.!?])\s+", text)[0]
    return first[:220]


def local_brain_configured():
    return bool(LOCAL_BRAIN_URL and LOCAL_BRAIN_MODEL)


def local_brain_status():
    return "configurado" if local_brain_configured() else "desligado"


def _brain_local(messages):
    """Ollama local opcional (POST /api/chat). None = cai pra nuvem."""
    if not local_brain_configured():
        return None
    body = {"model": LOCAL_BRAIN_MODEL, "messages": messages,
            "stream": False, "options": {"num_predict": 160}}
    req = urllib.request.Request(
        LOCAL_BRAIN_URL + "/api/chat",
        data=json.dumps(body).encode(),
        headers={"Content-Type": "application/json"})
    try:
        with urllib.request.urlopen(
                req, timeout=LOCAL_BRAIN_TIMEOUT) as resp:
            data = json.loads(resp.read().decode())
        content = data["message"]["content"]
        if isinstance(content, str) and content.strip():
            return _shorten(content)
    except Exception:
        pass
    return None


def _brain_cloud(messages):
    """Cérebro gratuito (Kilo :free). Devolve texto curto ou None."""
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
                return _shorten(content)
        except Exception:
            continue
    return None


def brain(question, mem, context=""):
    """Local (se configurado) primeiro; nuvem Kilo de reserva."""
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
    return _brain_local(messages) or _brain_cloud(messages)


# ------------------------------------------------------- clima e cotação
WEATHER_CODES = {
    0: "céu limpo", 1: "quase limpo", 2: "parcialmente nublado",
    3: "nublado", 45: "neblina", 48: "neblina", 51: "garoa",
    53: "garoa", 55: "garoa forte", 61: "chuva fraca", 63: "chuva",
    65: "chuva forte", 80: "pancadas de chuva", 81: "pancadas de chuva",
    82: "pancadas fortes", 95: "trovoada", 96: "trovoada",
    99: "trovoada",
}


def weather_tool(text=""):
    """Clima de Várzea Paulista via Open-Meteo (sem chave)."""
    url = ("https://api.open-meteo.com/v1/forecast"
           "?latitude=-23.21&longitude=-46.83"
           "&current=temperature_2m,weather_code"
           "&daily=temperature_2m_max,temperature_2m_min,"
           "precipitation_probability_max"
           "&timezone=America%2FSao_Paulo&forecast_days=2")
    try:
        req = urllib.request.Request(
            url, headers={"User-Agent": "jarvis-servidor"})
        with urllib.request.urlopen(req, timeout=6) as resp:
            data = json.loads(resp.read().decode())
        daily = data["daily"]
        idx = 1 if "amanha" in norm(text) \
            and len(daily["temperature_2m_max"]) > 1 else 0
        tmax = round(daily["temperature_2m_max"][idx])
        tmin = round(daily["temperature_2m_min"][idx])
        rain = daily["precipitation_probability_max"][idx]
        if idx:
            frag = "amanhã em Várzea Paulista"
        else:
            cur = data["current"]
            temp = round(cur["temperature_2m"])
            desc = WEATHER_CODES.get(cur.get("weather_code"), "")
            frag = f"Várzea Paulista {temp}°C"
            if desc:
                frag += f", {desc}"
        frag += f"; máxima {tmax}°C, mínima {tmin}°C"
        if rain is not None:
            frag += f", chance de chuva {round(rain)}%"
        return frag
    except Exception:
        raise ToolFailure("clima indisponível agora")


SYMBOLS = {
    "petrobras": ("PETR4.SA", "Petrobras (PETR4)"),
    "petr4": ("PETR4.SA", "Petrobras (PETR4)"),
    "vale": ("VALE3.SA", "Vale (VALE3)"),
    "vale3": ("VALE3.SA", "Vale (VALE3)"),
    "ibovespa": ("^BVSP", "Ibovespa"),
    "ibov": ("^BVSP", "Ibovespa"),
    "dolar": ("BRL=X", "Dólar"),
    "dollar": ("BRL=X", "Dólar"),
    "euro": ("EURBRL=X", "Euro"),
    "bitcoin": ("BTC-BRL", "Bitcoin"),
    "btc": ("BTC-BRL", "Bitcoin"),
    "ethereum": ("ETH-BRL", "Ethereum"),
    "itau": ("ITUB4.SA", "Itaú (ITUB4)"),
    "itub4": ("ITUB4.SA", "Itaú (ITUB4)"),
    "magalu": ("MGLU3.SA", "Magalu (MGLU3)"),
    "mglu3": ("MGLU3.SA", "Magalu (MGLU3)"),
}


def find_symbol(t):
    for name in sorted(SYMBOLS, key=len, reverse=True):
        if re.search(r"\b" + re.escape(name) + r"\b", t):
            return SYMBOLS[name]
    return None


def quote_tool(text):
    """Cotação via Yahoo chart (sem chave). Nunca inventa número."""
    found = find_symbol(norm(text))
    if not found:
        return "cotação de qual ativo?"
    symbol, label = found
    url = ("https://query1.finance.yahoo.com/v8/finance/chart/"
           + urllib.parse.quote(symbol, safe="")
           + "?interval=1d&range=1d")
    try:
        req = urllib.request.Request(
            url, headers={"User-Agent": "Mozilla/5.0 jarvis-servidor"})
        with urllib.request.urlopen(req, timeout=6) as resp:
            data = json.loads(resp.read().decode())
        meta = data["chart"]["result"][0]["meta"]
        price = float(meta["regularMarketPrice"])
        prev = meta.get("previousClose") or meta.get("chartPreviousClose")
        if symbol == "^BVSP":
            frag = f"{label} em {fmt_num(price, 0)} pontos"
        else:
            frag = f"{label} a R$ {fmt_num(price)}"
        if prev:
            pct = (price / float(prev) - 1) * 100
            frag += f" ({'+' if pct >= 0 else ''}{fmt_num(pct, 1)}% hoje)"
        return frag
    except Exception:
        raise ToolFailure(f"cotação de {label} indisponível agora")


# ------------------------------------------------- registro de agentes
REGISTRY = []
REGISTRY_LOCK = threading.Lock()
_registry_seq = 0
EXECUTOR = ThreadPoolExecutor(max_workers=MAX_WORKERS,
                              thread_name_prefix="jarvis-agente")
FINISHED = ("concluída", "falhou", "cancelada")


def _now():
    return datetime.now().isoformat(timespec="seconds")


def _public(entry):
    return {k: entry[k] for k in
            ("id", "agent", "label", "status",
             "created_at", "started_at", "finished_at")}


def agents_snapshot():
    with REGISTRY_LOCK:
        entries = [_public(e) for e in REGISTRY]
    counts = {s: sum(1 for e in entries if e["status"] == s)
              for s in ("na fila", "rodando") + FINISHED}
    return {"version": VERSION,
            "running": counts["rodando"], "queued": counts["na fila"],
            "done": counts["concluída"], "failed": counts["falhou"],
            "cancelled": counts["cancelada"],
            "agents": entries[-20:]}


def agents_status_reply(which=False):
    snap = agents_snapshot()
    active = [e for e in snap["agents"]
              if e["status"] in ("rodando", "na fila")]
    if snap["running"] or snap["queued"]:
        names = "; ".join(f"{e['agent'].replace('Agente ', '')}: "
                          f"{e['label']} ({e['status']})" for e in active)
        reply = (f"Senhor, {snap['running']} rodando, "
                 f"{snap['queued']} na fila — {names}.")
        if snap["done"]:
            reply += f" {snap['done']} concluída(s) recente(s)."
        return reply
    reply = "Nenhum agente rodando agora, senhor."
    recent = []
    if snap["done"]:
        recent.append(f"{snap['done']} concluída(s)")
    if snap["failed"]:
        recent.append(f"{snap['failed']} falhou(aram)")
    if snap["cancelled"]:
        recent.append(f"{snap['cancelled']} cancelada(s)")
    if recent:
        reply += " Recentes: " + ", ".join(recent) + "."
    if which:
        reply += (" Especialistas: Clima, Artefam, Finanças, Tarefas, "
                  "Segurança, Gi e Cérebro.")
    return reply


def cancel_agents(exclude_id=None):
    """Cancela fila e marca rodando como cancelada (resultado fora)."""
    queued = running = 0
    with REGISTRY_LOCK:
        for entry in REGISTRY:
            if entry["id"] == exclude_id:
                continue
            if entry["status"] == "na fila":
                queued += 1
            elif entry["status"] == "rodando":
                running += 1
            else:
                continue
            entry["status"] = "cancelada"
            entry["finished_at"] = _now()
            entry["_sealed"] = True
            entry["_error"] = f"{entry['label']} cancelado"
            future = entry.get("_future")
            if future is not None:
                future.cancel()
    return {"cancelled_queued": queued, "cancelled_running": running,
            "cancelled": queued + running}


# ------------------------------------------- classificação / coordenador
def classify(segment):
    """Reconhece uma parte do pedido. None = não reconhecível."""
    t = norm(segment).strip(" .!?")
    if re.search(r"\b(cancela|cancelar|para|parar)\b.*\bagentes\b", t):
        return {"kind": "cancel", "agent": "Agente Segurança",
                "label": "cancelamento"}
    if ("quantos agentes" in t or "status dos agentes" in t
            or "quais agentes" in t or "agentes trabalhando" in t):
        return {"kind": "status", "agent": "Agente Voz",
                "label": "status dos agentes"}
    if re.search(r"\b(clima|temperatura|vai chover|previsao do tempo|"
                 r"como esta o tempo|tempo hoje|tempo em varzea|"
                 r"chuva hoje)\b", t) or t in ("o tempo", "tempo"):
        return {"kind": "weather", "agent": "Agente Clima",
                "label": "clima"}
    if re.search(r"\b(vai subir|vai cair|devo comprar|devo vender|"
                 r"vale a pena comprar|comprar ou vender|"
                 r"previsao da bolsa|preve a bolsa|"
                 r"recomenda comprar|recomenda vender)\b", t):
        return {"kind": "finance_refusal", "agent": "Agente Finanças",
                "label": "finanças"}
    symbol = find_symbol(t)
    if symbol and re.search(
            r"\b(cotacao|preco|quanto|valor|esta|vale)\b", t) \
            or (symbol and len(t.split()) <= 3):
        return {"kind": "quote", "agent": "Agente Finanças",
                "label": f"cotação {symbol[1]}"}
    if "cotacao" in t:
        return {"kind": "quote", "agent": "Agente Finanças",
                "label": "cotação"}
    if re.search(r"preco do metro( artefam)?\s+[\d.,]+", t):
        return {"kind": "artefam_price", "agent": "Agente Artefam",
                "label": "preço do metro Artefam"}
    if "orcamento" in t and re.search(
            r"[\d]+[.,][\d]+\s*(?:por|x)\s*[\d]+[.,][\d]+", t):
        return {"kind": "artefam", "agent": "Agente Artefam",
                "label": "orçamento Artefam"}
    if t.startswith("lembra que "):
        return {"kind": "fact", "agent": "Agente Tarefas",
                "label": "memória"}
    if re.match(r"anota( que)? ", t):
        return {"kind": "note", "agent": "Agente Tarefas",
                "label": "anotação"}
    if re.match(r"(nova tarefa|adiciona tarefa|tarefa) ", t):
        return {"kind": "task_add", "agent": "Agente Tarefas",
                "label": "nova tarefa"}
    if "minhas tarefas" in t or t == "tarefas":
        return {"kind": "tasks", "agent": "Agente Tarefas",
                "label": "tarefas"}
    if "o que voce lembra" in t or t == "memoria":
        return {"kind": "memory", "agent": "Agente Tarefas",
                "label": "memória"}
    if re.search(r"\bresumo\b", t):
        return {"kind": "summary", "agent": "Agente Tarefas",
                "label": "resumo"}
    if re.search(r"\b(manda|fala|pergunta|avisa)\b.*\bgi\b", t):
        return {"kind": "gi", "agent": "Agente Gi", "label": "ponte Gi"}
    if re.search(r"\b(seguranca|celular seguro|senha segura)\b", t):
        return {"kind": "security", "agent": "Agente Segurança",
                "label": "segurança"}
    if re.match(r"(quem|qual|quais|quando|onde|por ?que|como|o que|"
                r"explica|me explica|conta|me conta|fala sobre|"
                r"me fala sobre|quanto e|significa)\b", t) \
            or segment.strip().endswith("?"):
        return {"kind": "brain", "agent": "Agente Cérebro",
                "label": "pergunta"}
    return None


FILLERS = {"por favor", "senhor", "jarvis", "obrigado", "valeu"}


def split_composite(text):
    """Quebra só com 2+ partes reconhecíveis; senão None (pedido único).

    "lembra que gosto de futebol e pizza" é um fato só: comandos de
    guardar (lembra/anota/tarefa) nunca quebram, e frase comum com "e"
    sem 2 partes reconhecíveis também não.
    """
    t = norm(text)
    if t.startswith(("lembra que ", "anota ", "anota que ",
                     "nova tarefa ")):
        return None
    parts = re.split(r"\s*;\s*|,\s+(?:e\s+)?|\s+e\s+tambem\s+|"
                     r"\s+e\s+(?:depois\s+)?|\s+depois\s+", text)
    segments = []
    for part in parts:
        seg = part.strip(" .")
        if not seg or norm(seg) in FILLERS:
            continue
        if len(seg) < 3 and segments:
            segments[-1] += " " + seg
            continue
        segments.append(seg)
    if len(segments) < 2:
        return None
    classified = [classify(seg) for seg in segments]
    if sum(1 for c in classified if c) < 2:
        return None
    subtasks = []
    for seg, cls in zip(segments, classified):
        sub = cls or {"kind": "brain", "agent": "Agente Cérebro",
                      "label": "pergunta"}
        subtasks.append({**sub, "text": seg})
    return subtasks


# ------------------------------------------------------- ferramentas
def artefam_tool(text):
    t = norm(text)
    m = re.search(r"([\d]+[.,][\d]+)\s*(?:por|x)\s*([\d]+[.,][\d]+)", t)
    if not m:
        raise ToolFailure("orçamento Artefam sem as medidas")
    w = float(m.group(1).replace(",", "."))
    h = float(m.group(2).replace(",", "."))
    area = w * h
    with LOCK:
        mem = load_memory()
        price = mem.get("price_m2", 0)
        total = area * price if price else 0
        if price:
            mem["quotes"].append({"w": w, "h": h, "total": total,
                                   "at": datetime.now().isoformat()})
            save_memory(mem)
    if price:
        return (f"orçamento Artefam {fmt_num(area)} m², cerca de "
                f"R$ {fmt_num(total, 0)}")
    return f"orçamento Artefam {fmt_num(area)} m²; falta o preço do metro"


def dispatch(subtask, context="", snapshot=None):
    """Executa uma subtarefa no agente especialista. Devolve fragmento."""
    if subtask.get("fn") is not None:
        return subtask["fn"]()
    kind, text = subtask["kind"], subtask["text"]
    t = norm(text)
    if kind == "weather":
        return weather_tool(text)
    if kind == "quote":
        return quote_tool(text)
    if kind == "finance_refusal":
        return ("ninguém prevê a bolsa e não recomendo comprar ou "
                "vender; posso mostrar a cotação atual")
    if kind == "artefam":
        return artefam_tool(text)
    if kind == "artefam_price":
        m = re.search(r"preco do metro(?: artefam)?\s+([\d.,]+)", t)
        with LOCK:
            mem = load_memory()
            mem["price_m2"] = float(m.group(1).replace(",", "."))
            save_memory(mem)
        return "preço do metro guardado"
    if kind == "fact":
        fact = re.sub(r"^lembra que\s+", "", text, flags=re.I).strip()
        with LOCK:
            mem = load_memory()
            if fact and fact not in mem["facts"]:
                mem["facts"].append(fact)
                save_memory(mem)
        return "guardado"
    if kind == "note":
        note = re.sub(r"^anota( que)?\s+", "", text, flags=re.I).strip()
        with LOCK:
            mem = load_memory()
            if note:
                mem["notes"].append(note)
                save_memory(mem)
        return "anotado"
    if kind == "task_add":
        task = re.sub(r"^(nova tarefa|adiciona tarefa|tarefa)\s+", "",
                      text, flags=re.I).strip()
        with LOCK:
            mem = load_memory()
            if task:
                mem["tasks"].append({"text": task, "done": False,
                                      "at": datetime.now().isoformat()})
                save_memory(mem)
        return "tarefa guardada"
    if kind in ("tasks", "memory", "summary"):
        with LOCK:
            mem = load_memory()
        open_tasks = [x["text"] for x in mem["tasks"] if not x["done"]]
        if kind == "tasks":
            if not open_tasks:
                return "nenhuma tarefa aberta"
            return "tarefas abertas: " + "; ".join(open_tasks[:4])
        if kind == "memory":
            if not mem["facts"]:
                return "nada guardado ainda"
            return "lembro de: " + "; ".join(mem["facts"][-5:])
        parts = [datetime.now().strftime("%H:%M")]
        if open_tasks:
            parts.append("tarefas: " + "; ".join(open_tasks[:3]))
        if mem["notes"]:
            parts.append("última anotação: " + mem["notes"][-1])
        return "resumo: " + "; ".join(parts)
    if kind == "status":
        return agents_status_reply(which="quais agentes" in t)
    if kind == "cancel":
        result = cancel_agents(exclude_id=subtask.get("_entry_id"))
        if not result["cancelled"]:
            return "nenhum agente pra cancelar"
        return f"{result['cancelled']} agente(s) cancelado(s)"
    if kind == "gi":
        return ("não mando mensagem pra Gi sozinho; deixo o texto "
                "pronto pro senhor enviar")
    if kind == "security":
        return ("pelo servidor não vejo o celular; a segurança do "
                "aparelho fica no app")
    # Cérebro: snapshot fora do lock, nunca segura a memória.
    reply = brain(text, snapshot or memory_snapshot(), context)
    if not reply:
        raise ToolFailure("não consegui responder isso agora")
    return reply


# ------------------------------------------------------------- execução
def _run_entry(entry, subtask, context, snapshot):
    with REGISTRY_LOCK:
        if entry["_sealed"]:
            return
        entry["status"] = "rodando"
        entry["started_at"] = _now()
        entry["_started_mono"] = time.monotonic()
    reply, error = None, None
    try:
        reply = dispatch({**subtask, "_entry_id": entry["id"]},
                         context, snapshot)
    except ToolFailure as exc:
        error = str(exc)
    except Exception:
        error = f"{entry['label']} falhou agora"
    with REGISTRY_LOCK:
        if entry["_sealed"]:  # cancelada/timeout: resultado descartado
            return
        entry["status"] = "falhou" if error else "concluída"
        entry["finished_at"] = _now()
        entry["_reply"], entry["_error"] = reply, error


def run_subtasks(subtasks, context="", snapshot=None,
                 timeout=SUBTASK_TIMEOUT):
    """Despacha concorrente (máx. 5, fila pro resto) e espera o fim."""
    global _registry_seq
    entries = []
    with REGISTRY_LOCK:
        for sub in subtasks:
            _registry_seq += 1
            entry = {"id": _registry_seq, "agent": sub["agent"],
                     "label": sub["label"], "status": "na fila",
                     "created_at": _now(), "started_at": None,
                     "finished_at": None, "_sealed": False,
                     "_reply": None, "_error": None, "_future": None,
                     "_started_mono": None}
            REGISTRY.append(entry)
            entries.append(entry)
        # Registro enxuto: fora os finalizados mais velhos.
        while len(REGISTRY) > 120:
            old = next((e for e in REGISTRY if e["status"] in FINISHED),
                       None)
            if old is None:
                break
            REGISTRY.remove(old)
    for entry, sub in zip(entries, subtasks):
        entry["_future"] = EXECUTOR.submit(
            _run_entry, entry, sub, context, snapshot)
    overall_deadline = time.monotonic() + timeout * 4 + 30
    while True:
        pending = False
        now = time.monotonic()
        with REGISTRY_LOCK:
            for entry in entries:
                if entry["_sealed"] or entry["status"] in FINISHED:
                    continue
                started = entry["_started_mono"]
                if started is not None and now - started > timeout:
                    entry["status"] = "falhou"
                    entry["finished_at"] = _now()
                    entry["_sealed"] = True
                    entry["_error"] = f"{entry['label']} demorou demais"
                elif now > overall_deadline:
                    entry["status"] = "falhou"
                    entry["finished_at"] = _now()
                    entry["_sealed"] = True
                    entry["_error"] = f"{entry['label']} demorou na fila"
                else:
                    pending = True
        if not pending:
            break
        time.sleep(0.02)
    return [{"agent": e["agent"], "label": e["label"],
             "status": e["status"],
             "reply": e["_reply"], "error": e["_error"]}
            for e in entries]


def _clean_fragment(text):
    frag = re.sub(r"\s+", " ", str(text)).strip()
    frag = re.sub(r"^senhor,\s*", "", frag, flags=re.I)
    frag = frag.replace(", senhor", "")
    return frag.strip(" .")


def ask(text, context=""):
    t = norm(text)
    # Comandos meta respondem a verdade do registro, sem se registrar
    # (senão o status contaria ele mesmo rodando).
    if re.search(r"\b(cancela|cancelar|para|parar)\b.*\bagentes\b", t) \
            and not split_composite(text):
        result = cancel_agents()
        if result["cancelled"]:
            reply = (f"Cancelados, senhor: {result['cancelled_queued']} "
                     f"na fila e {result['cancelled_running']} rodando "
                     "(resultado descartado).")
        else:
            reply = "Nenhum agente rodando ou na fila, senhor."
        agent, results = "Agente Segurança", []
    elif ("quantos agentes" in t or "status dos agentes" in t
          or "quais agentes" in t or "agentes trabalhando" in t) \
            and not split_composite(text):
        reply = agents_status_reply(which="quais agentes" in t)
        agent, results = "Agente Voz", []
    else:
        subtasks = split_composite(text)
        composite = subtasks is not None
        if not composite:
            sub = classify(text) or {"kind": "brain",
                                     "agent": "Agente Cérebro",
                                     "label": "pergunta"}
            subtasks = [{**sub, "text": text}]
        snapshot = memory_snapshot()
        results = run_subtasks(
            subtasks, context, snapshot,
            timeout=SUBTASK_TIMEOUT if composite else SINGLE_TIMEOUT)
        fragments = [_clean_fragment(r["reply"] or r["error"] or
                                     f"{r['label']} falhou agora")
                     for r in results]
        if composite:
            reply = "; ".join(fragments) + ", senhor."
            agent = "Agente Coordenador"
        else:
            frag = fragments[0]
            reply = frag if "senhor" in norm(frag) else frag + ", senhor."
            agent = results[0]["agent"]
    with LOCK:
        mem = load_memory()
        mem["history"].append(["user", text])
        mem["history"].append(["assistant", reply])
        mem["history"] = mem["history"][-12:]
        save_memory(mem)
    return {"reply": reply, "agent": agent, "skills": SKILLS,
            "agents": {"parallel": len(results),
                       "total": len(results),
                       "agents": [{"agent": r["agent"],
                                   "label": r["label"],
                                   "status": r["status"]}
                                  for r in results]}}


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
        path = self.path.split("?")[0]
        if path == "/health":
            snap = agents_snapshot()
            return self._send(200, {"ok": True, "agent": "jarvis",
                                    "version": VERSION,
                                    "agents_running": snap["running"],
                                    "agents_queued": snap["queued"],
                                    "local_brain": local_brain_status(),
                                    "skills": SKILLS})
        if path == "/agents":
            if not self._authorized():
                return self._send(401, {"error": "unauthorized"})
            return self._send(200, agents_snapshot())
        if path == "/memory":
            if not self._authorized():
                return self._send(401, {"error": "unauthorized"})
            with LOCK:
                return self._send(200, load_memory())
        return self._send(404, {"error": "not found"})

    def do_POST(self):
        path = self.path.split("?")[0]
        if path not in ("/ask", "/cancel-agents"):
            return self._send(404, {"error": "not found"})
        if not self._authorized():
            return self._send(401, {"error": "unauthorized"})
        try:
            length = int(self.headers.get("Content-Length", "0"))
            payload = json.loads(self.rfile.read(length).decode() or "{}")
        except Exception:
            return self._send(400, {"error": "bad json"})
        if path == "/cancel-agents":
            return self._send(200, {"ok": True, **cancel_agents(),
                                    "agents": agents_snapshot()})
        text = str(payload.get("text", "")).strip()
        if not text:
            return self._send(400, {"error": "empty text"})
        return self._send(200, ask(text, str(payload.get("context", ""))))

    def log_message(self, *args):
        pass  # silêncio: pedidos dele não vão para log nenhum


if __name__ == "__main__":
    if not TOKEN:
        raise SystemExit("Defina JARVIS_TOKEN (segredo só do Lucas) antes.")
    print(f"JARVIS servidor v{VERSION} ouvindo em {HOST}:{PORT} "
          f"(token exigido, cérebro local: {local_brain_status()}).")
    ThreadingHTTPServer((HOST, PORT), Handler).serve_forever()
