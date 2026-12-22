#!/usr/bin/env python3
"""
Servidor do agente JARVIS (super IA, v28) — cérebro fora do celular.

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

v28: voz neural NO SERVIDOR — POST /voz (autenticado, mesmo token)
recebe {"text": "..."} e devolve o mp3 do Antônio
(pt-BR-AntonioNeural, rate -10%, pitch -4Hz, iguais ao app) gerado
aqui via Edge Read Aloud v2, com cache em memória e em disco
(voz_cache/ ao lado do script). O celular só toca o mp3: se a rede
do aparelho bloquear o Edge, quem fala com a Microsoft é o notebook.

v28: o servidor se ATUALIZA SOZINHO — na subida e a cada 6h busca a
versão nova DESTE arquivo no repositório do Lucas (URL fixa no
código, nada vindo de fora), valida (versão maior, compila, sobe em
porta reserva e responde /health), guarda backup, troca só este
arquivo, reinicia e confere o /health; se falhar, um vigia volta
pra versão anterior sozinho. Token e memória nunca são tocados.
Desligar: JARVIS_NO_AUTO_UPDATE=1 ou arquivo sem-auto-update.txt
ao lado do script.
"""
import base64
import hashlib
import json
import os
import re
import secrets
import shutil
import socket
import ssl
import subprocess
import sys
import threading
import time
import urllib.parse
import urllib.request
import uuid
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

HERE = Path(__file__).resolve().parent
MEMORY_FILE = HERE / "jarvis_memory.json"
TOKEN = os.environ.get("JARVIS_TOKEN", "")
# Windows/Tailscale: os .bat põem JARVIS_HOST=127.0.0.1 e o Tailscale
# Serve (HTTPS, só na rede privada dele) entrega ao celular. Sem a
# variável, escuta na rede local (PC/Raspberry em casa).
HOST = os.environ.get("JARVIS_HOST", "0.0.0.0")
PORT = int(os.environ.get("JARVIS_PORT", "8765"))
LOCK = threading.Lock()  # só em volta de load/save/mutação da memória

SERVER_VERSION = "28"
VERSION = int(SERVER_VERSION)
STARTED_AT = time.monotonic()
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
    "voz neural no servidor (Antônio, POST /voz)",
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


# ------------------------------------------- voz neural no servidor
# Mesmo protocolo v2 do app (CloudVoice.kt): Edge Read Aloud em
# api.msedgeservices.com, token Sec-MS-GEC "<16hex>-<64hex>", voz
# pt-BR-AntonioNeural, prosody pitch -4Hz / rate -10%. Só stdlib:
# websocket montado na mão sobre ssl, igual ao cliente Android.
# A chave abaixo é a pública do serviço Read Aloud (a mesma que o
# navegador Edge e o app usam) — NÃO é segredo do Lucas; o segredo
# dele continua sendo só o JARVIS_TOKEN que protege o /voz.
VOICE_NAME = "pt-BR-AntonioNeural"
VOICE_RATE = "-10%"
VOICE_PITCH = "-4Hz"
VOICE_MAX_CHARS = 600
VOICE_TIMEOUT = 8           # s no total por frase (curto de propósito)
VOICE_CACHE_DIR = HERE / "voz_cache"
VOICE_CACHE_MAX_FILES = 200
VOICE_MEM_MAX = 64          # frases guardadas em memória
_EDGE_HOST = "api.msedgeservices.com"
_EDGE_KEY = "6A5AA1D4EAFF4E9FB37E23D68491D6F4"
_EDGE_MUID = secrets.token_hex(16).upper()  # cookie aleatório, sem conta


class VoiceFailure(Exception):
    """Edge falhou; a mensagem é o detalhe curto e honesto."""


class VoiceTimeout(VoiceFailure):
    """Edge demorou além do teto; o celular cai pra reserva dele."""


def _u32(x):
    return x & 0xFFFFFFFF


def _rol16(x):
    x = _u32(x)
    return _u32((x << 16) | (x >> 16))


def _le32(b, off):
    return int.from_bytes(b[off:off + 4], "little")


_CS64_COEF = [
    (0xE82E91B1, 0xB32700D0), (0x44DE24C6, 0x88DFF51D),
    (0x3BEB65BC, 0x29514038), (0xC89C5933, 0xB328CBDF),
    (0x8D1EC211, 0xD405B4D5), (0x314EF5D5, 0x26E55F3C),
    (0xE92491B1, 0x607801C6), (0xF0A5B9D5, 0x82B2C1FB),
    (0x06064CF3, 0xFA51A3DA), (0xDA79FA60, 0x207CC464),
    (0xBED20560, 0x3C3C74F3), (0x89F9C9F8, 0xD2D14B61),
    (0x35FA38C6, 0xBB04A2C1), (0xCB49E3C6, 0xC5626167),
]


def _cs64_digest(data, sha):
    """Porta fiel do cs64Digest do CloudVoice.kt (overflow de 32 bits)."""
    key_a = _le32(sha, 0) | 1
    key_b = _le32(sha, 4) | 1
    factors = [_u32(key_a * 0x82893933), _u32(key_b * 0x82893933)]
    terms, offsets = [], []
    for i, (c0, c1) in enumerate(_CS64_COEF):
        terms.append(_u32(c0 * factors[i % 2]))
        offsets.append(c1)
    padded = bytearray(((len(data) + 1 + 7) // 8) * 8)
    padded[1:1 + len(data)] = data
    for i in range(len(padded) // 4):
        word = _le32(padded, i * 4)
        term = _u32(word * (key_a if i % 2 == 0 else key_b))
        offset = _u32(_rol16(word) *
                      (0xEF0569FB if i % 2 == 0 else 0xC31713DB))
        if i == 0:
            term = _u32(term + _u32(0xF2F90B1A * factors[0]))
            offset = _u32(offset + 0x0B1A0000)
        terms.append(term)
        offsets.append(offset)
    swap_acc = swap_last = state = acc = 0
    for i in range(0, len(terms), 2):
        x, y = terms[i], terms[i + 1]
        q = _u32(_rol16(offsets[i] + x) * 0x76F50F34)
        swap_acc = _u32(swap_acc + _u32(_rol16(q) * 0xC3EFEA97) + q)
        q = _u32(_rol16(offsets[i + 1] + y) * 0x1881CE3C)
        swap_last = _u32(_u32(_rol16(q) * 0x35BD1EC9) + q)
        swap_acc = _u32(swap_acc + swap_last)
        state = _u32(state * key_a + x)
        for k in (0xCF98B111, 0x87085B9F, 0x12CEB96D, 0x257E1D83):
            state = _u32(_rol16(state) * k)
        acc = _u32(acc + state)
        t = _u32(state * key_b + y)
        t = _u32(_rol16(t) * 0xA27416F5)
        t = _u32(_rol16(t) * 0xD38396FF)
        state = _u32(_rol16(_u32(_rol16(t) * 0x7C932B89)) * 0xBFA49F69)
        acc = _u32(acc + state)
    return (_u32(swap_last ^ state).to_bytes(4, "little")
            + _u32(swap_acc ^ acc).to_bytes(4, "little"))


def _sec_ms_gec_v2():
    epoch = int(time.time()) + 11644473600
    ticks = (epoch - epoch % 300) * 10_000_000
    data = f"{ticks}{_EDGE_KEY}".encode("ascii")
    sha = hashlib.sha256(
        b"Copyright (C) Microsoft Corporation. All rights reserved."
        + data).digest()
    return f"{_cs64_digest(data, sha).hex().upper()}-{sha.hex().upper()}"


def _ws_send(sock, opcode, payload):
    mask = secrets.token_bytes(4)
    head = bytearray([0x80 | opcode])
    if len(payload) < 126:
        head.append(0x80 | len(payload))
    elif len(payload) < 65536:
        head.append(0x80 | 126)
        head += len(payload).to_bytes(2, "big")
    else:
        head.append(0x80 | 127)
        head += len(payload).to_bytes(8, "big")
    head += mask
    masked = bytes(b ^ mask[i % 4] for i, b in enumerate(payload))
    sock.sendall(bytes(head) + masked)


def _read_exact(stream, n):
    data = stream.read(n)
    if data is None or len(data) < n:
        raise VoiceFailure("Edge fechou a conexão no meio")
    return data


_WEEKDAYS = ("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
_MONTHS = ("Jan", "Feb", "Mar", "Apr", "May", "Jun",
           "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")


def _edge_stamp():
    # Mesmo formato do app, sem depender do idioma do Windows.
    now = datetime.now(timezone.utc)
    return (f"{_WEEKDAYS[now.weekday()]} {_MONTHS[now.month - 1]} "
            f"{now.day:02d} {now.year} "
            f"{now:%H:%M:%S} GMT+0000")


def _edge_raw_socket():
    """TCP até o Edge: direto, ou túnel CONNECT se houver proxy no
    ambiente (HTTPS_PROXY) — o urllib do resto do servidor já usa o
    proxy sozinho; socket cru precisa pedir o túnel na mão. No
    notebook, sem proxy definido, é conexão direta igual à do app."""
    proxy = (os.environ.get("https_proxy")
             or os.environ.get("HTTPS_PROXY") or "")
    no_proxy = (os.environ.get("no_proxy")
                or os.environ.get("NO_PROXY") or "")
    if proxy and _EDGE_HOST not in no_proxy:
        parsed = urllib.parse.urlparse(
            proxy if "://" in proxy else "http://" + proxy)
        raw = socket.create_connection(
            (parsed.hostname, parsed.port or 8080), timeout=3)
        try:
            lines = [f"CONNECT {_EDGE_HOST}:443 HTTP/1.1",
                     f"Host: {_EDGE_HOST}:443"]
            if parsed.username:
                cred = base64.b64encode(
                    f"{urllib.parse.unquote(parsed.username)}:"
                    f"{urllib.parse.unquote(parsed.password or '')}"
                    .encode()).decode()
                lines.append(f"Proxy-Authorization: Basic {cred}")
            raw.sendall(("\r\n".join(lines) + "\r\n\r\n").encode())
            answer = b""
            while not answer.endswith(b"\r\n\r\n"):
                chunk = raw.recv(4096)
                if not chunk:
                    raise VoiceFailure("proxy fechou o túnel do Edge")
                answer += chunk
                if len(answer) > 8192:
                    raise VoiceFailure("resposta estranha do proxy")
            if b" 200" not in answer.split(b"\r\n", 1)[0]:
                raise VoiceFailure("proxy recusou o túnel do Edge")
        except Exception:
            raw.close()
            raise
        return raw
    # create_connection tenta cada endereço do DNS em ordem.
    return socket.create_connection((_EDGE_HOST, 443), timeout=3)


def edge_tts(text):
    """mp3 do Antônio direto do Edge Read Aloud v2. VoiceFailure se não."""
    deadline = time.monotonic() + VOICE_TIMEOUT
    path = ("/tts/cognitiveservices/websocket/v1"
            f"?Ocp-Apim-Subscription-Key={_EDGE_KEY}"
            f"&Sec-MS-GEC={_sec_ms_gec_v2()}"
            "&Sec-MS-GEC-Version=2-143.0.3650.75")
    try:
        raw = _edge_raw_socket()
    except VoiceFailure:
        raise
    except OSError as exc:
        raise VoiceFailure(f"sem conexão com o Edge ({exc.__class__.__name__})")
    try:
        sock = ssl.create_default_context().wrap_socket(
            raw, server_hostname=_EDGE_HOST)
    except OSError as exc:
        raw.close()
        raise VoiceFailure(f"TLS do Edge falhou ({exc.__class__.__name__})")
    try:
        sock.settimeout(max(0.5, deadline - time.monotonic()))
        stream = sock.makefile("rb")
        key = base64.b64encode(secrets.token_bytes(16)).decode()
        handshake = (
            f"GET {path} HTTP/1.1\r\n"
            f"Host: {_EDGE_HOST}\r\n"
            "Upgrade: websocket\r\nConnection: Upgrade\r\n"
            f"Sec-WebSocket-Key: {key}\r\nSec-WebSocket-Version: 13\r\n"
            "Origin: chrome-extension://jdiccldimpdaibmpdkjnbmckianbfold\r\n"
            f"Cookie: muid={_EDGE_MUID}\r\n"
            "User-Agent: Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
            "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 "
            "Safari/537.36 Edg/143.0.0.0\r\n\r\n")
        sock.sendall(handshake.encode("ascii"))
        header = b""
        while not header.endswith(b"\r\n\r\n"):
            chunk = stream.read(1)
            if not chunk:
                raise VoiceFailure("Edge fechou no handshake")
            header += chunk
            if len(header) > 8192:
                raise VoiceFailure("resposta estranha do Edge")
        status = header.split(b"\r\n", 1)[0].decode("latin-1")
        if " 101" not in status:
            raise VoiceFailure(f"Edge respondeu {status[:60]}")
        stamp = _edge_stamp()
        config = (
            f"X-Timestamp:{stamp}\r\n"
            "Content-Type:application/json; charset=utf-8\r\n"
            "Path:speech.config\r\n\r\n"
            '{"context":{"synthesis":{"audio":{"metadataoptions":'
            '{"sentenceBoundaryEnabled":false,"wordBoundaryEnabled":false},'
            '"outputFormat":"audio-24khz-48kbitrate-mono-mp3"}}}}')
        _ws_send(sock, 1, config.encode())
        escaped = (text.replace("&", "&amp;").replace("<", "&lt;")
                   .replace(">", "&gt;").replace('"', "&quot;"))
        ssml = (
            f"X-RequestId:{uuid.uuid4().hex}\r\n"
            "Content-Type:application/ssml+xml\r\n"
            f"X-Timestamp:{stamp}\r\nPath:ssml\r\n\r\n"
            "<speak version='1.0' "
            "xmlns='http://www.w3.org/2001/10/synthesis' xml:lang='pt-BR'>"
            f"<voice name='{VOICE_NAME}'>"
            f"<prosody pitch='{VOICE_PITCH}' rate='{VOICE_RATE}' "
            f"volume='+0%'>{escaped}</prosody></voice></speak>")
        _ws_send(sock, 1, ssml.encode())
        audio = bytearray()
        fragment = bytearray()
        fragment_opcode = -1
        while True:
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                raise VoiceTimeout(f"Edge passou de {VOICE_TIMEOUT}s")
            sock.settimeout(remaining)
            b0, b1 = _read_exact(stream, 2)
            fin, opcode = bool(b0 & 0x80), b0 & 0x0F
            length = b1 & 0x7F
            if length == 126:
                length = int.from_bytes(_read_exact(stream, 2), "big")
            elif length == 127:
                length = int.from_bytes(_read_exact(stream, 8), "big")
            mask = _read_exact(stream, 4) if b1 & 0x80 else None
            payload = _read_exact(stream, length) if length else b""
            if mask:
                payload = bytes(b ^ mask[i % 4]
                                for i, b in enumerate(payload))
            if opcode == 9:                      # ping -> pong
                _ws_send(sock, 10, payload)
            elif opcode == 8:                    # close
                break
            elif opcode in (0, 1, 2):
                if opcode != 0:
                    fragment, fragment_opcode = bytearray(), opcode
                fragment += payload
                if not fin:
                    continue
                if fragment_opcode == 2 and len(fragment) > 2:
                    head_len = int.from_bytes(fragment[:2], "big")
                    audio += fragment[2 + head_len:]
                elif fragment_opcode == 1 and \
                        b"Path:turn.end" in bytes(fragment):
                    break
                fragment, fragment_opcode = bytearray(), -1
    except (VoiceFailure, VoiceTimeout):
        raise
    except (socket.timeout, TimeoutError):
        raise VoiceTimeout(f"Edge passou de {VOICE_TIMEOUT}s")
    except OSError as exc:
        raise VoiceFailure(f"Edge caiu ({exc.__class__.__name__})")
    finally:
        try:
            sock.close()
        except Exception:
            pass
    if len(audio) <= 1000:
        raise VoiceFailure("Edge devolveu áudio vazio")
    return bytes(audio)


_voice_mem = {}                 # chave -> mp3 (frases recentes)
_voice_mem_lock = threading.Lock()
_voice_key_locks = {}           # chave -> lock (mesma frase 1x só)
_voice_gate = threading.Semaphore(3)   # no máx. 3 frases no Edge juntas


def _voice_normalize(text):
    # Igual ao app: espaço/pontuação final diferente = mesmo áudio.
    return re.sub(r"\s+", " ", text.strip()).rstrip(".!? ")


def _voice_key(text):
    raw = (f"v28jarvis|{VOICE_NAME}|{VOICE_RATE}|{VOICE_PITCH}|"
           f"{_voice_normalize(text)}")
    return hashlib.sha256(raw.encode()).hexdigest()


def _voice_mem_put(key, audio):
    with _voice_mem_lock:
        _voice_mem[key] = audio
        while len(_voice_mem) > VOICE_MEM_MAX:
            _voice_mem.pop(next(iter(_voice_mem)))


def _voice_disk_get(key):
    try:
        data = (VOICE_CACHE_DIR / f"{key}.mp3").read_bytes()
        return data if len(data) > 1000 else None
    except OSError:
        return None


def _voice_disk_put(key, audio):
    try:
        VOICE_CACHE_DIR.mkdir(exist_ok=True)
        tmp = VOICE_CACHE_DIR / f"{key}.tmp"
        tmp.write_bytes(audio)
        tmp.replace(VOICE_CACHE_DIR / f"{key}.mp3")
        files = sorted(VOICE_CACHE_DIR.glob("*.mp3"),
                       key=lambda p: p.stat().st_mtime)
        for old in files[:-VOICE_CACHE_MAX_FILES]:
            old.unlink(missing_ok=True)
    except OSError:
        pass    # cache em disco é bônus; a voz já saiu da memória


def voice_mp3(text):
    """(mp3, origem) — origem: cache-memoria | cache-disco | edge."""
    key = _voice_key(text)
    with _voice_mem_lock:
        hit = _voice_mem.get(key)
    if hit:
        return hit, "cache-memoria"
    hit = _voice_disk_get(key)
    if hit:
        _voice_mem_put(key, hit)
        return hit, "cache-disco"
    with _voice_mem_lock:
        key_lock = _voice_key_locks.setdefault(key, threading.Lock())
    with key_lock:      # mesma frase ao mesmo tempo: gera uma vez só
        with _voice_mem_lock:
            hit = _voice_mem.get(key)
        if hit:
            return hit, "cache-memoria"
        with _voice_gate:
            audio = edge_tts(text.strip())
        _voice_mem_put(key, audio)
        _voice_disk_put(key, audio)
        return audio, "edge"


# --------------------------------------- autoatualização do servidor
# Só baixa DESTA URL fixa (repositório do Lucas, mesmo padrão do
# update.json do app). Nenhuma URL vem de pedido externo.
UPDATE_URL = ("https://raw.githubusercontent.com/wxzbuenoo/ARTEFAM"
              "/main/jarvis-android/server/jarvis_server.py")
UPDATE_INTERVAL_S = int(os.environ.get(
    "JARVIS_AUTO_UPDATE_INTERVAL_S", str(6 * 3600)))
UPDATE_START_DELAY_S = int(os.environ.get(
    "JARVIS_AUTO_UPDATE_DELAY_S", "20"))
UPDATE_HEALTH_TIMEOUT_S = int(os.environ.get(
    "JARVIS_UPDATE_HEALTH_TIMEOUT_S", "45"))
SERVER_FILE = Path(__file__).resolve()
UPDATE_STATE_FILE = HERE / "jarvis_update_state.json"
UPDATE_BACKUP_FILE = HERE / "jarvis_server.py.bak"
UPDATE_CANDIDATE_DIR = HERE / ".jarvis-update-candidate"
UPDATE_OFF_FILE = HERE / "sem-auto-update.txt"
_update_lock = threading.Lock()


def auto_update_enabled():
    if os.environ.get("JARVIS_NO_AUTO_UPDATE", "").lower() \
            in ("1", "true", "sim"):
        return False
    return not UPDATE_OFF_FILE.exists()


def _update_state():
    try:
        return json.loads(UPDATE_STATE_FILE.read_text(encoding="utf-8"))
    except Exception:
        return {}


def _save_update_state(**changes):
    state = _update_state()
    state.update(changes)
    try:
        tmp = UPDATE_STATE_FILE.with_suffix(".tmp")
        tmp.write_text(json.dumps(state, ensure_ascii=False, indent=2),
                       encoding="utf-8")
        tmp.replace(UPDATE_STATE_FILE)
    except OSError:
        pass
    return state


def _record_check(result):
    return _save_update_state(last_check=_now(), last_result=result)


def fetch_remote_source():
    """Código novo da URL fixa. Levanta exceção se não der."""
    req = urllib.request.Request(
        UPDATE_URL, headers={"User-Agent": "jarvis-servidor"})
    with urllib.request.urlopen(req, timeout=15) as resp:
        final_host = urllib.parse.urlparse(resp.geturl()).hostname
        if final_host != "raw.githubusercontent.com":
            raise ValueError(f"redirecionou pra fora ({final_host})")
        raw = resp.read(2_000_001)
    if len(raw) > 2_000_000:
        raise ValueError("arquivo grande demais")
    return raw.decode("utf-8")


def parse_server_version(source):
    m = re.search(r'^SERVER_VERSION\s*=\s*"(\d+)"', source, re.M)
    return int(m.group(1)) if m else None


def validate_candidate(source):
    """(versão nova, None) ou (None, motivo da recusa). Não executa nada."""
    if not (10_000 < len(source) < 2_000_000):
        return None, f"tamanho implausível ({len(source)} caracteres)"
    new_version = parse_server_version(source)
    if new_version is None:
        return None, "sem SERVER_VERSION no código baixado"
    if new_version <= VERSION:
        return None, (f"remoto é v{new_version}, "
                      f"servidor já está na v{VERSION}")
    for marker in ("class Handler", "ThreadingHTTPServer", "/voz"):
        if marker not in source:
            return None, f"código sem {marker!r} — não parece o servidor"
    try:
        compile(source, "jarvis_server.py", "exec")  # = py_compile
    except SyntaxError as exc:
        return None, f"código não compila ({exc.msg}, linha {exc.lineno})"
    return new_version, None


def preflight_candidate(source, new_version):
    """Roda o candidato em porta reserva, sem o token de verdade, e
    exige /health com a versão nova. (True, '') ou (False, motivo)."""
    cand_dir = UPDATE_CANDIDATE_DIR
    proc = None
    try:
        shutil.rmtree(cand_dir, ignore_errors=True)
        cand_dir.mkdir(parents=True)
        cand_file = cand_dir / "jarvis_server.py"
        cand_file.write_text(source, encoding="utf-8")
        import py_compile
        py_compile.compile(str(cand_file), doraise=True)
        probe = socket.socket()
        probe.bind(("127.0.0.1", 0))
        scratch_port = probe.getsockname()[1]
        probe.close()
        env = {**os.environ, "JARVIS_HOST": "127.0.0.1",
               "JARVIS_PORT": str(scratch_port),
               "JARVIS_TOKEN": "pre-voo-descartavel",
               "JARVIS_NO_AUTO_UPDATE": "1"}
        proc = subprocess.Popen(
            [sys.executable, str(cand_file)], cwd=str(cand_dir), env=env,
            stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        deadline = time.monotonic() + 12
        while time.monotonic() < deadline:
            if proc.poll() is not None:
                return False, "candidato caiu ao subir no pré-voo"
            try:
                with urllib.request.urlopen(
                        f"http://127.0.0.1:{scratch_port}/health",
                        timeout=2) as resp:
                    health = json.loads(resp.read().decode())
                if int(health.get("version", 0)) == new_version:
                    return True, ""
                return False, (f"pré-voo respondeu versão "
                               f"{health.get('version')}, não {new_version}")
            except Exception:
                time.sleep(0.3)
        return False, "candidato não respondeu /health no pré-voo"
    except Exception as exc:
        return False, f"pré-voo falhou ({exc.__class__.__name__})"
    finally:
        if proc is not None and proc.poll() is None:
            proc.terminate()
            try:
                proc.wait(timeout=5)
            except Exception:
                proc.kill()
        shutil.rmtree(cand_dir, ignore_errors=True)


# Vigia pós-troca: processo separado, código inline (NÃO importa o
# servidor novo). Espera o /health com a versão nova; se não vier,
# mata o processo novo, restaura o backup, religa a versão antiga e
# registra o rollback no estado. Recebe: porta, versão nova, pid novo,
# arquivo do servidor, backup, arquivo de estado, versão antiga, prazo.
_WATCHDOG_CODE = r"""
import json, os, subprocess, sys, time, urllib.request
from datetime import datetime
from pathlib import Path
port, new_v, child_pid = int(sys.argv[1]), int(sys.argv[2]), int(sys.argv[3])
server_file, backup, state_file = sys.argv[4], sys.argv[5], sys.argv[6]
old_v, timeout = int(sys.argv[7]), float(sys.argv[8])

def now():
    return datetime.now().isoformat(timespec="seconds")

def health_version():
    try:
        with urllib.request.urlopen(
                "http://127.0.0.1:%d/health" % port, timeout=2) as r:
            return int(json.loads(r.read().decode()).get("version", 0))
    except Exception:
        return None

def save(**changes):
    try:
        state = json.loads(Path(state_file).read_text(encoding="utf-8"))
    except Exception:
        state = {}
    state.update(changes)
    tmp = state_file + ".tmp"
    Path(tmp).write_text(json.dumps(state, ensure_ascii=False, indent=2),
                         encoding="utf-8")
    os.replace(tmp, state_file)

def spawn_server():
    kwargs = {}
    if os.name == "nt":
        kwargs["creationflags"] = (getattr(subprocess, "CREATE_NO_WINDOW", 0)
            | getattr(subprocess, "CREATE_NEW_PROCESS_GROUP", 0))
    else:
        kwargs["start_new_session"] = True
    log = open(str(Path(server_file).parent / "jarvis-log.txt"), "ab")
    return subprocess.Popen([sys.executable, server_file],
        cwd=str(Path(server_file).parent), stdout=log,
        stderr=subprocess.STDOUT, **kwargs)

deadline = time.monotonic() + timeout
while time.monotonic() < deadline:
    if health_version() == new_v:
        save(last_result="atualizado pra v%d" % new_v,
             last_update={"from": str(old_v), "to": str(new_v),
                          "at": now(), "result": "ok", "pid": child_pid})
        print("auto-update: v%d online, confirmado no /health" % new_v,
              flush=True)
        sys.exit(0)
    time.sleep(0.5)

print("auto-update: v%d nao respondeu; rollback pra v%d" % (new_v, old_v),
      flush=True)
try:
    os.kill(child_pid, 15)
except OSError:
    pass
time.sleep(2)
Path(server_file).write_bytes(Path(backup).read_bytes())
proc = spawn_server()
deadline = time.monotonic() + 30
restored = False
while time.monotonic() < deadline:
    if health_version() == old_v:
        restored = True
        break
    time.sleep(0.5)
save(last_result=("rollback pra v%d (v%d nao subiu)" % (old_v, new_v)
                  if restored else
                  "rollback pra v%d sem confirmar /health" % old_v),
     last_update={"from": str(old_v), "to": str(new_v), "at": now(),
                  "result": "rollback", "pid": proc.pid})
sys.exit(0 if restored else 1)
"""


def _spawn_detached(args, log_name="jarvis-log.txt"):
    kwargs = {}
    if os.name == "nt":
        kwargs["creationflags"] = (
            getattr(subprocess, "CREATE_NO_WINDOW", 0)
            | getattr(subprocess, "CREATE_NEW_PROCESS_GROUP", 0))
    else:
        kwargs["start_new_session"] = True
    try:
        log = open(HERE / log_name, "ab")
    except OSError:
        log = subprocess.DEVNULL
    return subprocess.Popen(args, cwd=str(HERE), stdout=log,
                            stderr=subprocess.STDOUT, **kwargs)


def _spawn_new_and_watchdog(new_version):
    """Sobe o servidor novo (ele espera a porta liberar) + o vigia."""
    child = _spawn_detached([sys.executable, str(SERVER_FILE)])
    _spawn_detached([
        sys.executable, "-c", _WATCHDOG_CODE, str(PORT),
        str(new_version), str(child.pid), str(SERVER_FILE),
        str(UPDATE_BACKUP_FILE), str(UPDATE_STATE_FILE),
        str(VERSION), str(UPDATE_HEALTH_TIMEOUT_S)])
    return child


def apply_update(source, new_version, restart_fn=None):
    """Backup -> troca SÓ o jarvis_server.py -> reinicia com vigia.
    Token, memória e cache ao lado não são tocados."""
    backup_bytes = SERVER_FILE.read_bytes()
    UPDATE_BACKUP_FILE.write_bytes(backup_bytes)
    tmp = SERVER_FILE.with_suffix(".py.new")
    tmp.write_text(source, encoding="utf-8")
    os.replace(tmp, SERVER_FILE)
    _save_update_state(
        last_result=f"trocado pra v{new_version}, conferindo /health",
        last_update={"from": SERVER_VERSION, "to": str(new_version),
                     "at": _now(), "result": "pendente"})
    if restart_fn is not None:
        restart_fn(new_version)
        return {"updated": True, "to": new_version, "restart": "simulado"}
    _spawn_new_and_watchdog(new_version)
    # O processo novo espera a porta; este sai pra liberar.
    threading.Timer(1.0, lambda: os._exit(0)).start()
    return {"updated": True, "to": new_version, "restart": "real"}


def check_and_update(fetch_fn=None, preflight_fn=None, restart_fn=None):
    """Uma rodada de autoatualização. Devolve dict com o desfecho."""
    if not auto_update_enabled():
        _record_check("autoatualização desligada")
        return {"updated": False, "reason": "desligada"}
    if not _update_lock.acquire(blocking=False):
        return {"updated": False, "reason": "já conferindo"}
    try:
        try:
            source = (fetch_fn or fetch_remote_source)()
        except Exception as exc:
            _record_check(f"não baixou ({exc.__class__.__name__})")
            return {"updated": False, "reason": "download falhou"}
        new_version, refusal = validate_candidate(source)
        if refusal:
            _record_check(f"sem troca: {refusal}")
            return {"updated": False, "reason": refusal}
        ok, why = (preflight_fn or preflight_candidate)(source,
                                                         new_version)
        if not ok:
            _record_check(f"recusado no pré-voo: {why}")
            return {"updated": False, "reason": why}
        if restart_fn is None:
            # Não derruba no meio de um pedido: espera os agentes.
            deadline = time.monotonic() + 90
            while time.monotonic() < deadline:
                snap = agents_snapshot()
                if not snap["running"] and not snap["queued"]:
                    break
                time.sleep(1)
        return apply_update(source, new_version, restart_fn)
    finally:
        _update_lock.release()


def _auto_update_loop():
    time.sleep(UPDATE_START_DELAY_S)
    while True:
        try:
            check_and_update()
        except Exception:
            pass    # autoatualização nunca derruba o servidor
        time.sleep(UPDATE_INTERVAL_S)


def update_status():
    state = _update_state()
    return {"enabled": auto_update_enabled(),
            "interval_hours": UPDATE_INTERVAL_S // 3600,
            "last_check": state.get("last_check"),
            "last_result": state.get("last_result"),
            "last_update": state.get("last_update")}


class Handler(BaseHTTPRequestHandler):
    def _send(self, code, obj):
        body = json.dumps(obj, ensure_ascii=False).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def _send_mp3(self, audio, source):
        self.send_response(200)
        self.send_header("Content-Type", "audio/mpeg")
        self.send_header("Content-Length", str(len(audio)))
        self.send_header("X-Jarvis-Voz", "antonio-neural")
        self.send_header("X-Jarvis-Cache", source)
        self.end_headers()
        self.wfile.write(audio)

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
                                    "server_version": SERVER_VERSION,
                                    "agents_running": snap["running"],
                                    "agents_queued": snap["queued"],
                                    "local_brain": local_brain_status(),
                                    "voz": VOICE_NAME,
                                    "auto_update": auto_update_enabled(),
                                    "skills": SKILLS})
        if path == "/status":
            if not self._authorized():
                return self._send(401, {"error": "unauthorized"})
            snap = agents_snapshot()
            return self._send(200, {
                "ok": True, "agent": "jarvis",
                "version": VERSION, "server_version": SERVER_VERSION,
                "voz": VOICE_NAME, "local_brain": local_brain_status(),
                "agents_running": snap["running"],
                "agents_queued": snap["queued"],
                "uptime_s": int(time.monotonic() - STARTED_AT),
                "auto_update": update_status(),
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
        if path not in ("/ask", "/cancel-agents", "/voz"):
            return self._send(404, {"error": "not found"})
        if not self._authorized():
            return self._send(401, {"error": "unauthorized"})
        try:
            length = int(self.headers.get("Content-Length", "0"))
            payload = json.loads(self.rfile.read(length).decode() or "{}")
        except Exception:
            return self._send(400, {"error": "bad json"})
        if path == "/voz":
            text = str(payload.get("text") or payload.get("texto")
                       or "").strip()
            if not text:
                return self._send(400, {"error": "empty text"})
            if len(text) > VOICE_MAX_CHARS:
                return self._send(400, {
                    "error": f"texto longo demais (máx {VOICE_MAX_CHARS})"})
            try:
                audio, source = voice_mp3(text)
            except VoiceTimeout as exc:
                return self._send(504, {
                    "error": "voz neural demorou demais",
                    "detail": str(exc)})
            except VoiceFailure as exc:
                return self._send(502, {
                    "error": "voz neural indisponível agora",
                    "detail": str(exc)})
            return self._send_mp3(audio, source)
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
          f"(token exigido, cérebro local: {local_brain_status()}, "
          f"voz {VOICE_NAME} em POST /voz, autoatualização: "
          f"{'ligada' if auto_update_enabled() else 'desligada'}).",
          flush=True)
    threading.Thread(target=_auto_update_loop, daemon=True,
                     name="jarvis-auto-update").start()
    # Na troca de versão, o processo novo sobe antes do antigo sair:
    # espera a porta liberar por até 20s em vez de cair.
    deadline = time.monotonic() + 20
    while True:
        try:
            server = ThreadingHTTPServer((HOST, PORT), Handler)
            break
        except OSError:
            if time.monotonic() > deadline:
                raise
            time.sleep(0.5)
    server.serve_forever()
