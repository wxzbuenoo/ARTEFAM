#!/usr/bin/env python3
"""
Servidor do agente JARVIS (super IA, v32) — cérebro fora do celular.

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
(pt-BR-AntonioNeural grave, rate -6%, pitch -14%, iguais ao app) gerado
aqui via Edge Read Aloud v2, com cache em memória e em disco
(voz_cache/ ao lado do script). O celular só toca o mp3: se a rede
do aparelho bloquear o Edge, quem fala com a Microsoft é o notebook.

v28: o servidor se ATUALIZA SOZINHO — na subida e a cada 15 min busca a
versão nova DESTE arquivo no repositório do Lucas (URL fixa no
código, nada vindo de fora), valida (versão maior, compila, sobe em
porta reserva e responde /health), guarda backup, troca só este
arquivo, reinicia e confere o /health; se falhar, um vigia volta
pra versão anterior sozinho. Token e memória nunca são tocados.
Desligar: JARVIS_NO_AUTO_UPDATE=1 ou arquivo sem-auto-update.txt
ao lado do script.

v29: presença no PC — GET /painel serve a página do painel (reator
ARC tela cheia, luz por estado, relógio, status real) embutida
neste arquivo, pra autoatualização trazer ela junto. No Chrome do
notebook, o reconhecimento de voz (Web Speech API, pt-BR) ouve a
palavra JARVIS em sentinela, manda o comando pro /ask e toca a
resposta do /voz nas caixas do PC. A página NÃO contém o token:
ele é digitado uma vez no painel e fica só no navegador do dono;
sem token certo, /ask, /voz e /status continuam 401.

v30: painel centralizado (canvas sem tamanho CSS esticava com a
escala do Windows e o reator ia pra direita/baixo, cortado — foto
do Lucas), voz parecida com a do JARVIS do filme (Antônio grave,
rate -6% / pitch -14%, sem clonar ninguém) e ouvinte nativo no PC
(jarvis_ouvinte.py: segundo plano, modelo offline pt, sem aba).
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
# v33: sincronização dos ajustes do celular + backup. Arquivos
# próprios ao lado da memória: atualização troca só o código,
# então sync/backup sobrevivem a qualquer versão nova.
SYNC_FILE = HERE / "jarvis_sync.json"
BACKUP_FILE = HERE / "jarvis_backup.json"
TOKEN = os.environ.get("JARVIS_TOKEN", "")
# Windows/Tailscale: os .bat põem JARVIS_HOST=127.0.0.1 e o Tailscale
# Serve (HTTPS, só na rede privada dele) entrega ao celular. Sem a
# variável, escuta na rede local (PC/Raspberry em casa).
HOST = os.environ.get("JARVIS_HOST", "0.0.0.0")
PORT = int(os.environ.get("JARVIS_PORT", "8765"))
LOCK = threading.Lock()  # só em volta de load/save/mutação da memória

SERVER_VERSION = "36"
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
    "voz neural no servidor (Antônio grave estilo filme, POST /voz)",
    "painel e voz no PC (GET /painel, ouve JARVIS no notebook)",
    "ouvinte nativo no PC (segundo plano, modelo offline pt)",
    "cérebro local opcional (Ollama)",
    "autoevolução segura (aprende e propõe, mudança só com o sim)",
    "ferramentas do PC (status, abrir programa/arquivo a pedido)",
    "cálculo, pesquisa na web, timer com aviso falado no PC",
    "mensagens do celular por notificação (resposta só com o envia dele)",
    "ligação por voz com autorização na hora",
    "consumo real medido na hora (RAM, disco, CPU, bateria)",
    "Spotify curtidos por voz (tocar, pausar, próxima, anterior)",
    "sincronização de ajustes e backup (trocar de celular sem perder nada)",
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


# ------------------------------------------------- v33 sync e backup
# Trocar de celular sem perder nada: os ajustes do app (perfil de
# voz, apelidos de contato, calibração do microfone, preferências,
# comandos aprendidos, fatos/notas/tarefas locais, Artefam) sobem
# pro servidor e descem ao conectar num celular novo com
# endereço+chave. Memória/notas/tarefas do cérebro já moram aqui
# (jarvis_memory.json). Senha/código/token NUNCA sincroniza: o
# servidor recusa qualquer chave que pareça segredo.
SYNC_MAX_BYTES = 512_000
_SYNC_SECRET_WORDS = ("token", "senha", "password", "secret",
                      "codigo", "otp", "credential", "auth_key")


def _sync_clean(obj, depth=0):
    """Remove chaves de segredo em qualquer nível; limita profundidade."""
    if depth > 6:
        return None
    if isinstance(obj, dict):
        out = {}
        for key, value in obj.items():
            k = str(key)
            if any(w in norm(k) for w in _SYNC_SECRET_WORDS):
                continue
            cleaned = _sync_clean(value, depth + 1)
            if cleaned is not None:
                out[k[:120]] = cleaned
        return out
    if isinstance(obj, list):
        return [c for c in (_sync_clean(v, depth + 1) for v in obj[:500])
                if c is not None]
    if isinstance(obj, (str, int, float, bool)) or obj is None:
        return obj[:20000] if isinstance(obj, str) else obj
    return None


def load_sync():
    try:
        data = json.loads(SYNC_FILE.read_text(encoding="utf-8"))
        if isinstance(data, dict) and isinstance(data.get("settings"), dict):
            return data
    except Exception:
        pass
    return {"updated_at": 0, "device": "", "settings": {}}


def save_sync(data):
    SYNC_FILE.write_text(json.dumps(data, ensure_ascii=False),
                         encoding="utf-8")


def load_backup():
    try:
        data = json.loads(BACKUP_FILE.read_text(encoding="utf-8"))
        if isinstance(data, dict):
            return data
    except Exception:
        pass
    return {}


def make_backup(reason="manual"):
    with LOCK:
        return _make_backup_locked(reason)


def _make_backup_locked(reason="manual", target=None):
    """Foto completa: memória do cérebro + ajustes sincronizados.
    Backup manual vai pra jarvis_backup.json (e o anterior é
    guardado ao lado); foto automática de segurança vai direto pra
    jarvis_backup_anterior.json, sem atropelar o manual dele.
    Chamar já dentro do LOCK."""
    target = target or BACKUP_FILE
    if True:
        if target == BACKUP_FILE and BACKUP_FILE.exists():
            try:
                shutil.copyfile(
                    BACKUP_FILE, HERE / "jarvis_backup_anterior.json")
            except OSError:
                pass
        backup = {"created_at": int(time.time() * 1000),
                  "reason": reason,
                  "memory": load_memory(),
                  "sync": load_sync()}
        target.write_text(json.dumps(backup, ensure_ascii=False),
                          encoding="utf-8")
        return backup


def sync_push(settings, updated_at, device=""):
    """Aceita ajustes só se mais novos que os guardados (o celular
    que mexeu por último manda). Antes de trocar, foto de segurança
    automática — restaurar volta pra ela."""
    clean = _sync_clean(settings)
    if not isinstance(clean, dict) or not clean:
        return None, "ajustes vazios ou inválidos"
    if len(json.dumps(clean, ensure_ascii=False).encode()) > SYNC_MAX_BYTES:
        return None, "ajustes grandes demais"
    with LOCK:
        current = load_sync()
        if updated_at and updated_at < int(current.get("updated_at", 0)):
            return current, "servidor já tem ajuste mais novo"
        if current.get("settings"):
            _make_backup_locked(reason="antes de sincronizar",
                                target=HERE / "jarvis_backup_anterior.json")
        data = {"updated_at": int(updated_at or time.time() * 1000),
                "device": str(device)[:80], "settings": clean}
        save_sync(data)
        return data, None


def restore_backup():
    """Volta memória + ajustes pra última foto. A foto atual vira
    backup antes, então restaurar também tem volta."""
    backup = load_backup()
    if not backup:
        return None, "nenhum backup ainda, senhor"
    with LOCK:
        _make_backup_locked(reason="antes de restaurar",
                            target=HERE / "jarvis_backup_anterior.json")
        memory = backup.get("memory")
        if isinstance(memory, dict):
            save_memory(memory)
        sync = backup.get("sync")
        if isinstance(sync, dict) and isinstance(sync.get("settings"), dict):
            # updated_at novo: o celular aplica por cima do que tem.
            sync = dict(sync)
            sync["updated_at"] = int(time.time() * 1000)
            save_sync(sync)
        return {"created_at": backup.get("created_at", 0),
                "sync": load_sync()}, None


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


def _brain_messages(question, mem, context=""):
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
    return messages


def brain_stream(question, mem, context=""):
    """v29 STREAMING: gera a resposta em fluxo (deltas de texto).

    Nuvem Kilo com stream=true (SSE); Ollama local em fluxo se
    configurado. Quem chama corta na primeira frase/cláusula e a
    voz começa enquanto o resto ainda gera.
    """
    messages = _brain_messages(question, mem, context)
    if local_brain_configured():
        body = {"model": LOCAL_BRAIN_MODEL, "messages": messages,
                "stream": True, "options": {"num_predict": 160}}
        req = urllib.request.Request(
            LOCAL_BRAIN_URL + "/api/chat",
            data=json.dumps(body).encode(),
            headers={"Content-Type": "application/json"})
        try:
            with urllib.request.urlopen(
                    req, timeout=LOCAL_BRAIN_TIMEOUT) as resp:
                got = False
                for raw in resp:
                    try:
                        data = json.loads(raw.decode())
                    except Exception:
                        continue
                    delta = (data.get("message") or {}).get("content") or ""
                    if delta:
                        got = True
                        yield delta
                    if data.get("done"):
                        break
                if got:
                    return
        except Exception:
            pass
    models = [
        ("nvidia/nemotron-3-nano-omni-30b-a3b-reasoning:free",
         {"reasoning": {"effort": "none"}}),
        ("liquid/lfm-3-1.7b:free",
         {"chat_template_kwargs": {"enable_thinking": False}}),
        ("kilo-auto/free", {}),
    ]
    for model, extra in models:
        body = {"model": model, "messages": messages,
                "max_tokens": 320, "stream": True}
        body.update(extra)
        req = urllib.request.Request(
            "https://ai-gateway.kilo.ai/api/v1/chat/completions",
            data=json.dumps(body).encode(),
            headers={"Content-Type": "application/json",
                     "Accept": "text/event-stream"})
        try:
            with urllib.request.urlopen(req, timeout=20) as resp:
                got = False
                for raw in resp:
                    line = raw.decode("utf-8", "replace").strip()
                    if not line.startswith("data:"):
                        continue
                    data_str = line[5:].strip()
                    if data_str == "[DONE]":
                        break
                    try:
                        data = json.loads(data_str)
                    except Exception:
                        continue
                    delta = ((data.get("choices") or [{}])[0]
                             .get("delta") or {}).get("content")
                    if isinstance(delta, str) and delta:
                        got = True
                        yield delta
                if got:
                    return
        except Exception:
            continue


def _stream_chunks(deltas):
    """Corta o fluxo em pedaços faláveis: frase fechada ou
    cláusula longa; para no fim da primeira frase (resposta curta,
    igual ao _shorten)."""
    buf = ""
    for delta in deltas:
        buf += delta
        while True:
            cut = -1
            sentence_end = False
            for i, c in enumerate(buf):
                if c in ".!?" and i + 1 >= 18 and \
                        (i == len(buf) - 1 or buf[i + 1] == " "):
                    cut, sentence_end = i + 1, True
                    break
                if c in ",;:" and i + 1 >= 42:
                    cut = i + 1
                    break
            if cut < 0 and len(buf) >= 95:
                space = buf.rfind(" ", 0, 95)
                if space >= 40:
                    cut = space
            if cut < 0:
                break
            if not sentence_end and len(buf) - cut < 12:
                break
            chunk = re.sub(r"\s+", " ", buf[:cut]).strip()
            buf = buf[cut:]
            if chunk:
                yield chunk
            if sentence_end:
                return
    tail = re.sub(r"\s+", " ", buf).strip()
    if tail:
        yield _shorten(tail)


def ask_stream(text, context=""):
    """v29: resposta em fluxo. Pergunta livre pro cérebro flui de
    verdade; verdade local/ferramenta/composto vai num pedaço só
    (mesmo caminho do ask). Gera dicts {"chunk": ...} e fecha com
    {"done": True, "reply": ...}."""
    t = norm(text)
    plain_brain = not (
        voice_profile_from_command(t) or voice_catalog_command(t)
        or re.search(r"\b(que horas|hora agora|horas sao|que dia|data de hoje)\b", t)
        or re.search(r"\b(que versao|qual sua versao|versao voce esta)\b", t)
        or re.search(r"\b(cancela|cancelar|para|parar)\b.*\bagentes\b", t)
        or "quantos agentes" in t or "status dos agentes" in t
        or "quais agentes" in t or "agentes trabalhando" in t
        or split_composite(text)
        or (classify(text) or {}).get("kind") not in (None, "brain"))
    if not plain_brain:
        result = ask(text, context)
        yield {"chunk": result["reply"]}
        yield {"done": True, "reply": result["reply"],
               "agent": result["agent"]}
        return
    snapshot = memory_snapshot()
    parts = []
    for chunk in _stream_chunks(brain_stream(text, snapshot, context)):
        parts.append(chunk)
        yield {"chunk": chunk}
    if not parts:
        result = ask(text, context)
        yield {"chunk": result["reply"]}
        yield {"done": True, "reply": result["reply"],
               "agent": result["agent"]}
        return
    reply = " ".join(parts)
    with LOCK:
        mem = load_memory()
        mem["history"].append(["user", text])
        mem["history"].append(["assistant", reply])
        mem["history"] = mem["history"][-12:]
        save_memory(mem)
    yield {"done": True, "reply": reply, "agent": "Agente Cérebro"}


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

# v31: "vários servidores igual nos filmes", sem custo: servidores
# LÓGICOS no mesmo notebook, cada um com fila própria (executor
# próprio), coordenador dividindo pedidos compostos. Preparado pra
# depois ligar outra máquina de verdade na mesma rede: basta ela
# rodar este servidor e entrar em JARVIS_NODES (nome=endereço);
# hoje só este notebook aparece, sem fingir máquina que não existe.
SERVIDORES = {
    "Voz": "escuta, fala e conversa",
    "Mensagens": "WhatsApp/Facebook/Messenger/Instagram por notificação",
    "Artefam": "orçamentos, medidas e marcenaria",
    "Pesquisa": "web, clima, cotações e cálculo",
    "Celular": "telefone, apps, arquivos e PC",
    "Segurança": "diagnóstico, cancelamento e limites",
    "Tarefas": "memória, notas, timers e resumo",
    "Cérebro": "perguntas e raciocínio",
}
_AGENTE_SERVIDOR = {
    "Agente Voz": "Voz", "Agente Mensagens": "Mensagens",
    "Agente Artefam": "Artefam", "Agente Clima": "Pesquisa",
    "Agente Finanças": "Pesquisa", "Agente Pesquisa": "Pesquisa",
    "Agente Celular": "Celular", "Agente PC": "Celular",
    "Agente Segurança": "Segurança", "Agente Tarefas": "Tarefas",
    "Agente Cérebro": "Cérebro", "Agente Gi": "Mensagens",
    "Agente Coordenador": "Cérebro",
}
_EXECUTORES = {
    nome: ThreadPoolExecutor(max_workers=2,
                             thread_name_prefix=f"jarvis-{nome.lower()}")
    for nome in SERVIDORES
}


def servidor_do_agente(agent):
    return _AGENTE_SERVIDOR.get(agent, "Cérebro")


def servidores_snapshot(entries=None):
    if entries is None:
        with REGISTRY_LOCK:
            entries = [_public(e) for e in REGISTRY]
    out = []
    for nome, papel in SERVIDORES.items():
        meus = [e for e in entries
                if servidor_do_agente(e["agent"]) == nome]
        out.append({
            "nome": nome, "papel": papel, "maquina": "este notebook",
            "rodando": sum(1 for e in meus if e["status"] == "rodando"),
            "fila": sum(1 for e in meus if e["status"] == "na fila"),
            "concluidas": sum(1 for e in meus
                              if e["status"] == "concluída"),
        })
    # Outras máquinas dele na rede (quando existirem): só nome e
    # endereço configurados, sem inventar status.
    for item in os.environ.get("JARVIS_NODES", "").split(","):
        if "=" in item:
            nome, endereco = item.split("=", 1)
            out.append({"nome": nome.strip(), "papel": "máquina na rede",
                        "maquina": endereco.strip(), "rodando": 0,
                        "fila": 0, "concluidas": 0})
    return out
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
            "servidores": servidores_snapshot(entries),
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
        reply += (" Servidores lógicos neste notebook: " +
                  ", ".join(SERVIDORES) +
                  ", cada um com fila própria.")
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
            or "quais agentes" in t or "agentes trabalhando" in t
            or t in ("agentes", "servidores", "quais servidores")):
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
    if (t == "consumo" or re.search(
            r"\b(gastando de memoria|gasta de memoria|"
            r"uso do sistema|consumo de memoria|quanto voce usa|"
            r"quanto voce gasta|quanto ta usando|"
            r"quanto esta usando|memoria voce usa)\b", t)):
        return {"kind": "consumo", "agent": "Agente Celular",
                "label": "consumo"}
    if "spotify" in t and re.search(
            r"\b(curtid\w*|favorit\w*|liked|toca|tocar|playlist)\b", t) \
            or (re.search(r"\bcurtid\w*\b", t)
                and re.search(r"\b(toca|tocar|playlist)\b", t)):
        return {"kind": "spotify_liked", "agent": "Agente Voz",
                "label": "Spotify curtidos"}
    if t in ("pausa a musica", "pausar a musica", "pausa o spotify",
             "pausar o spotify", "pausa", "continuar a musica",
             "continua a musica", "play", "proxima musica",
             "musica seguinte", "proxima", "pula a musica",
             "musica anterior", "anterior"):
        return {"kind": "media", "agent": "Agente Voz",
                "label": "música"}
    if re.search(r"\b(status do pc|como esta o pc|como esta o "
                 r"notebook|status do notebook|memoria do pc|"
                 r"espaco no pc)\b", t):
        return {"kind": "pc_status", "agent": "Agente Celular",
                "label": "status do PC"}
    if re.match(r"(abre|abrir|inicia|iniciar) (o |a )?"
                r"(promob|chrome|edge|calculadora|bloco de notas|"
                r"explorador|spotify|whatsapp|excel|word|paint|"
                r"obs|capcut|canva|arquivos|meus arquivos|downloads|"
                r"documentos|area de trabalho)\b", t):
        return {"kind": "open_program", "agent": "Agente Celular",
                "label": "abrir no PC"}
    if re.match(r"(abre|abrir) (o |a )?(arquivo|pasta) ", t):
        return {"kind": "open_file", "agent": "Agente Celular",
                "label": "arquivo do PC"}
    if re.match(r"(calcula|calcular|quanto e|quanto da) "
                r"[\d.,]+\s*(mais|menos|vezes|dividido|x|\+|-|\*|/)", t):
        return {"kind": "calc", "agent": "Agente Cérebro",
                "label": "cálculo"}
    if re.match(r"(pesquisa|pesquisar|busca|buscar|procura|"
                r"procurar) (na web |na internet )?", t):
        return {"kind": "web_search", "agent": "Agente Pesquisa",
                "label": "pesquisa na web"}
    if re.search(r"\btimer\b", t) or re.match(
            r"(me lembra|lembrete) (em|daqui a) \d+", t):
        return {"kind": "timer", "agent": "Agente Tarefas",
                "label": "timer"}
    if re.search(r"\b(minha agenda|agenda de hoje|compromissos|"
                 r"meus emails|meu email)\b", t):
        return {"kind": "agenda", "agent": "Agente Tarefas",
                "label": "agenda"}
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


# ------------------------------------- ferramentas do PC (v31)
# Sistema parecido/igual/melhor, com segurança: abrir programa e
# arquivo só quando ele pede, lista conhecida de programas,
# arquivo executável nunca abre por busca, nada apaga/move.
# Dinheiro, mensagem pra terceiros e conta/permissão continuam
# exigindo confirmação dele (não há ferramenta disso aqui).
_AVISOS = []
_AVISOS_LOCK = threading.Lock()


def _avisar_depois(segundos, texto):
    def _fire():
        with _AVISOS_LOCK:
            _AVISOS.append(texto)
    threading.Timer(segundos, _fire).start()


def drain_avisos():
    with _AVISOS_LOCK:
        out = list(_AVISOS)
        _AVISOS.clear()
        return out


def pc_status_tool():
    import platform
    partes = [f"PC {platform.node() or 'notebook'}"]
    up = int(time.monotonic() - STARTED_AT)
    partes.append(f"servidor ligado há {up // 3600}h{(up % 3600) // 60:02d}")
    try:
        uso = shutil.disk_usage(str(Path.home()))
        partes.append(
            f"disco livre {uso.free / 1e9:.0f} de {uso.total / 1e9:.0f} GB")
    except Exception:
        pass
    try:  # RAM no Windows, sem biblioteca externa
        import ctypes

        class _Mem(ctypes.Structure):
            _fields_ = [("dwLength", ctypes.c_ulong),
                        ("dwMemoryLoad", ctypes.c_ulong),
                        ("ullTotalPhys", ctypes.c_ulonglong),
                        ("ullAvailPhys", ctypes.c_ulonglong),
                        ("ullTotalPageFile", ctypes.c_ulonglong),
                        ("ullAvailPageFile", ctypes.c_ulonglong),
                        ("ullTotalVirtual", ctypes.c_ulonglong),
                        ("ullAvailVirtual", ctypes.c_ulonglong),
                        ("ullAvailExtendedVirtual", ctypes.c_ulonglong)]
        mem = _Mem()
        mem.dwLength = ctypes.sizeof(_Mem)
        if ctypes.windll.kernel32.GlobalMemoryStatusEx(
                ctypes.byref(mem)):
            partes.append(
                f"memória {mem.ullAvailPhys / 1e9:.1f} de "
                f"{mem.ullTotalPhys / 1e9:.0f} GB livres")
    except Exception:
        pass
    snap = agents_snapshot()
    partes.append(f"agentes rodando {snap['running']}")
    return "status do PC: " + "; ".join(partes)


def _fmt_mb(nbytes):
    mb = nbytes / 1e6
    if mb >= 1000:
        return f"{mb / 1000:.1f} GB".replace(".", ",")
    return f"{mb:.0f} MB"


def _rss_bytes(pid=None):
    """RAM real de um processo, sem biblioteca externa."""
    try:
        if sys.platform.startswith("win"):
            import ctypes
            from ctypes import wintypes

            class _Counters(ctypes.Structure):
                _fields_ = [("cb", wintypes.DWORD),
                            ("PageFaultCount", wintypes.DWORD),
                            ("PeakWorkingSetSize", ctypes.c_size_t),
                            ("WorkingSetSize", ctypes.c_size_t),
                            ("QuotaPeakPagedPoolUsage", ctypes.c_size_t),
                            ("QuotaPagedPoolUsage", ctypes.c_size_t),
                            ("QuotaPeakNonPagedPoolUsage",
                             ctypes.c_size_t),
                            ("QuotaNonPagedPoolUsage", ctypes.c_size_t),
                            ("PagefileUsage", ctypes.c_size_t),
                            ("PeakPagefileUsage", ctypes.c_size_t)]
            kernel32 = ctypes.windll.kernel32
            handle = kernel32.OpenProcess(
                0x1000, False, pid or os.getpid())
            if not handle:
                return 0
            try:
                counters = _Counters()
                counters.cb = ctypes.sizeof(_Counters)
                ok = ctypes.windll.psapi.GetProcessMemoryInfo(
                    handle, ctypes.byref(counters), counters.cb)
                return int(counters.WorkingSetSize) if ok else 0
            finally:
                kernel32.CloseHandle(handle)
        status = Path(f"/proc/{pid or os.getpid()}/status").read_text()
        m = re.search(r"VmRSS:\s*(\d+) kB", status)
        return int(m.group(1)) * 1024 if m else 0
    except Exception:
        return 0


def _ouvinte_rss_bytes():
    """RAM do ouvinte nativo (outro python com jarvis_ouvinte)."""
    try:
        if sys.platform.startswith("win"):
            out = subprocess.run(
                ["powershell", "-NoProfile", "-Command",
                 "Get-CimInstance Win32_Process | Where-Object "
                 "{ $_.CommandLine -match 'jarvis_ouvinte' } | "
                 "Select-Object -ExpandProperty ProcessId"],
                capture_output=True, text=True, timeout=10).stdout
            total = 0
            for line in out.splitlines():
                line = line.strip()
                if line.isdigit() and int(line) != os.getpid():
                    total += _rss_bytes(int(line))
            return total
        total = 0
        for proc in Path("/proc").glob("[0-9]*"):
            try:
                if int(proc.name) == os.getpid():
                    continue
                if b"jarvis_ouvinte" in (proc / "cmdline").read_bytes():
                    total += _rss_bytes(int(proc.name))
            except Exception:
                continue
        return total
    except Exception:
        return 0


def _ram_total_livre():
    try:
        if sys.platform.startswith("win"):
            import ctypes

            class _Mem(ctypes.Structure):
                _fields_ = [("dwLength", ctypes.c_ulong),
                            ("dwMemoryLoad", ctypes.c_ulong),
                            ("ullTotalPhys", ctypes.c_ulonglong),
                            ("ullAvailPhys", ctypes.c_ulonglong),
                            ("ullTotalPageFile", ctypes.c_ulonglong),
                            ("ullAvailPageFile", ctypes.c_ulonglong),
                            ("ullTotalVirtual", ctypes.c_ulonglong),
                            ("ullAvailVirtual", ctypes.c_ulonglong),
                            ("ullAvailExtendedVirtual",
                             ctypes.c_ulonglong)]
            mem = _Mem()
            mem.dwLength = ctypes.sizeof(_Mem)
            if ctypes.windll.kernel32.GlobalMemoryStatusEx(
                    ctypes.byref(mem)):
                return int(mem.ullTotalPhys), int(mem.ullAvailPhys)
            return 0, 0
        info = {}
        for line in Path("/proc/meminfo").read_text().splitlines():
            parts = line.split(":")
            if len(parts) == 2:
                info[parts[0]] = int(parts[1].split()[0]) * 1024
        return info.get("MemTotal", 0), info.get("MemAvailable", 0)
    except Exception:
        return 0, 0


def _cpu_percent():
    """Uso de CPU do notebook agora (amostra curta, real)."""
    try:
        if sys.platform.startswith("win"):
            import ctypes
            from ctypes import wintypes

            def _times():
                idle, kernel, user = (wintypes.FILETIME(),
                                      wintypes.FILETIME(),
                                      wintypes.FILETIME())
                ctypes.windll.kernel32.GetSystemTimes(
                    ctypes.byref(idle), ctypes.byref(kernel),
                    ctypes.byref(user))

                def _val(ft):
                    return (ft.dwHighDateTime << 32) | ft.dwLowDateTime
                return _val(idle), _val(kernel) + _val(user)
            idle1, total1 = _times()
            time.sleep(0.3)
            idle2, total2 = _times()
            if total2 <= total1:
                return None
            return round(100 * (1 - (idle2 - idle1) / (total2 - total1)))
        def _stat():
            nums = [int(x) for x in
                    Path("/proc/stat").read_text().splitlines()[0]
                    .split()[1:]]
            return nums[3] + nums[4], sum(nums)
        idle1, total1 = _stat()
        time.sleep(0.3)
        idle2, total2 = _stat()
        if total2 <= total1:
            return None
        return round(100 * (1 - (idle2 - idle1) / (total2 - total1)))
    except Exception:
        return None


def consumo_dados():
    """Números reais do consumo no PC, medidos na hora."""
    servidor = _rss_bytes()
    ouvinte = _ouvinte_rss_bytes()
    total_ram, livre_ram = _ram_total_livre()
    disco_jarvis = 0
    try:
        for caminho in HERE.rglob("*"):
            try:
                if caminho.is_file():
                    disco_jarvis += caminho.stat().st_size
            except OSError:
                continue
    except Exception:
        pass
    try:
        uso = shutil.disk_usage(str(HERE))
        disco_livre, disco_total = uso.free, uso.total
    except Exception:
        disco_livre = disco_total = 0
    return {
        "servidor_ram": servidor, "ouvinte_ram": ouvinte,
        "jarvis_ram": servidor + ouvinte,
        "ram_total": total_ram, "ram_livre": livre_ram,
        "disco_jarvis": disco_jarvis,
        "disco_livre": disco_livre, "disco_total": disco_total,
        "cpu_percent": _cpu_percent(),
        "nucleos": os.cpu_count() or 0,
    }


def consumo_tool():
    d = consumo_dados()
    ouvinte = (f" e o ouvinte {_fmt_mb(d['ouvinte_ram'])}"
               if d["ouvinte_ram"] else "")
    ouv = listener_status()
    mic = ""
    if ouv.get("ouvindo") and ouv.get("mic_pico_db") is not None:
        pico = ouv["mic_pico_db"]
        nivel = ("bem baixo" if pico < -35 else
                 "baixo" if pico < -25 else
                 "bom" if pico < -12 else "forte")
        mic = (f" Microfone do PC chegando em nível {nivel} "
               f"({ouv.get('microfone') or 'padrão'}), ganho "
               f"automático em {ouv.get('mic_ganho') or 1}x — "
               "voz normal, sem gritar.")
    cpu = (f" Processador em {d['cpu_percent']}% agora, "
           f"{d['nucleos']} núcleos."
           if d["cpu_percent"] is not None else "")
    return (
        f"tô usando {_fmt_mb(d['jarvis_ram'])} de memória aqui no "
        f"PC, senhor (servidor {_fmt_mb(d['servidor_ram'])}{ouvinte}), "
        f"e sobra {_fmt_mb(d['ram_livre'])} livre de "
        f"{_fmt_mb(d['ram_total'])} do notebook. De espaço eu ocupo "
        f"{_fmt_mb(d['disco_jarvis'])} e sobra "
        f"{_fmt_mb(d['disco_livre'])} livre no disco.{cpu}{mic}")


def _media_key_windows(vk):
    import ctypes
    ctypes.windll.user32.keybd_event(vk, 0, 0, 0)
    ctypes.windll.user32.keybd_event(vk, 0, 2, 0)  # solta a tecla


def spotify_liked_tool():
    """Músicas Curtidas no Spotify do PC: link oficial + play."""
    aberto = False
    for uri in ("spotify:collection:tracks",
                "https://open.spotify.com/collection/tracks"):
        try:
            _abrir_caminho(uri)
            aberto = True
            break
        except Exception:
            continue
    if not aberto:
        raise ToolFailure("não consegui abrir o Spotify neste PC")
    if sys.platform.startswith("win"):
        def _play():
            time.sleep(2.5)
            try:
                _media_key_windows(0xB3)  # play/pause
            except Exception:
                pass
        threading.Thread(target=_play, daemon=True).start()
    return ("suas músicas curtidas no Spotify do PC; se não começar "
            "sozinho, é um toque no play (login ou toque que o "
            "Spotify pede)")


def media_tool(text):
    t = norm(text)
    if not sys.platform.startswith("win"):
        raise ToolFailure("controle de música é no PC Windows")
    if "proxima" in t or "seguinte" in t or "pula" in t:
        _media_key_windows(0xB0)
        return "próxima música"
    if "anterior" in t:
        _media_key_windows(0xB1)
        return "música anterior"
    _media_key_windows(0xB3)
    return "pausado" if "pausa" in t else "tocando"


_PROGRAMAS = {
    "promob": ["promob"],
    "chrome": ["chrome", "google chrome"],
    "edge": ["edge", "microsoft edge"],
    "calculadora": ["calculadora", "calculator", "calc"],
    "bloco de notas": ["bloco de notas", "notepad"],
    "explorador": ["explorador", "explorador de arquivos", "arquivos"],
    "spotify": ["spotify"],
    "whatsapp": ["whatsapp"],
    "excel": ["excel"],
    "word": ["word"],
    "paint": ["paint"],
    "obs": ["obs", "obs studio"],
    "capcut": ["capcut"],
    "canva": ["canva"],
}


def _abrir_caminho(caminho):
    if sys.platform.startswith("win"):
        os.startfile(str(caminho))  # noqa: S606 - pedido dele
    elif sys.platform == "darwin":
        subprocess.Popen(["open", str(caminho)])
    else:
        subprocess.Popen(["xdg-open", str(caminho)])


def open_program_tool(text):
    t = norm(text)
    alvo = re.sub(r"^(abre|abrir|inicia|iniciar)\s+(o\s+|a\s+)?", "",
                  t).strip()
    if alvo in ("arquivos", "meus arquivos", "downloads",
                "documentos", "area de trabalho"):
        pasta = {"downloads": "Downloads", "documentos": "Documents",
                 "area de trabalho": "Desktop"}.get(alvo, "")
        destino = Path.home() / pasta if pasta else Path.home()
        if destino.exists():
            _abrir_caminho(destino)
            return f"pasta {alvo} aberta no PC"
        raise ToolFailure(f"não achei a pasta {alvo} no PC")
    nome = None
    for canonico, apelidos in _PROGRAMAS.items():
        if alvo == canonico or alvo in apelidos:
            nome = canonico
            break
    if nome is None:
        raise ToolFailure(
            "esse programa não está na minha lista segura do PC; "
            "posso abrir promob, chrome, edge, calculadora, "
            "explorador, spotify, whatsapp, excel, word, paint, "
            "obs, capcut e canva")
    # 1) atalho do Menu Iniciar / Área de Trabalho com esse nome
    bases = [Path.home() / "AppData/Roaming/Microsoft/Windows/"
             "Start Menu/Programs",
             Path.home() / "Desktop",
             Path.home() / "OneDrive/Desktop"]
    for base in bases:
        if not base.exists():
            continue
        for atalho in base.rglob("*.lnk"):
            if nome in norm(atalho.stem):
                _abrir_caminho(atalho)
                return f"{nome} aberto no PC"
    # 2) executável conhecido no PATH
    exe = shutil.which(nome) or shutil.which(
        {"calculadora": "calc", "bloco de notas": "notepad",
         "explorador": "explorer"}.get(nome, nome))
    if exe:
        subprocess.Popen([exe])
        return f"{nome} aberto no PC"
    raise ToolFailure(f"não achei o {nome} instalado neste PC")


def open_file_tool(text):
    t = norm(text)
    alvo = re.sub(r"^(abre|abrir)\s+(o\s+|a\s+)?(arquivo\s+|pasta\s+)?",
                  "", t).strip()
    if len(alvo) < 3:
        raise ToolFailure("diga o nome do arquivo que eu procuro")
    pastas = [Path.home() / p for p in
              ("Desktop", "Documents", "Downloads",
               "OneDrive/Desktop", "OneDrive/Documents")]
    achados = []
    for base in pastas:
        if not base.exists():
            continue
        for caminho in base.rglob("*"):
            if len(achados) >= 8:
                break
            if caminho.is_file() and alvo in norm(caminho.stem):
                if caminho.suffix.lower() in (
                        ".exe", ".bat", ".ps1", ".msi", ".scr",
                        ".vbs", ".js", ".jar"):
                    continue  # executável nunca abre por busca
                achados.append(caminho)
    if not achados:
        raise ToolFailure(
            f"não achei arquivo com {alvo} na área de trabalho, "
            "documentos e downloads")
    if len(achados) > 1:
        nomes = "; ".join(c.name for c in achados[:4])
        return f"achei mais de um: {nomes}; diga o nome completo"
    _abrir_caminho(achados[0])
    return f"arquivo {achados[0].name} aberto no PC"


def calc_tool(text):
    """Conta segura (AST, só números e + - * / % ** parênteses)."""
    import ast
    import operator
    t = norm(text)
    t = re.sub(r"^(calcula|calcular|quanto e|quanto da)\s+", "", t)
    t = (t.replace("vezes", "*").replace("dividido por", "/")
         .replace("mais", "+").replace("menos", "-")
         .replace("x", "*").replace(",", "."))
    expr = re.sub(r"[^0-9.+\-*/%() ]", "", t).strip()
    if not re.search(r"\d\s*[-+*/%]\s*\d", expr):
        raise ToolFailure("não entendi a conta")
    ops = {ast.Add: operator.add, ast.Sub: operator.sub,
           ast.Mult: operator.mul, ast.Div: operator.truediv,
           ast.Mod: operator.mod, ast.Pow: operator.pow,
           ast.USub: operator.neg, ast.UAdd: operator.pos}

    def ev(node):
        if isinstance(node, ast.Expression):
            return ev(node.body)
        if isinstance(node, ast.Constant) and isinstance(
                node.value, (int, float)):
            return node.value
        if isinstance(node, ast.BinOp) and type(node.op) in ops:
            return ops[type(node.op)](ev(node.left), ev(node.right))
        if isinstance(node, ast.UnaryOp) and type(node.op) in ops:
            return ops[type(node.op)](ev(node.operand))
        raise ToolFailure("conta fora do que eu faço com segurança")

    try:
        valor = ev(ast.parse(expr, mode="eval"))
    except ToolFailure:
        raise
    except Exception:
        raise ToolFailure("não consegui fazer essa conta")
    if isinstance(valor, float) and valor.is_integer():
        valor = int(valor)
    return f"conta: {expr} = {fmt_num(valor) if isinstance(valor, float) else valor}"


def web_search_tool(text):
    """Pesquisa na web sem chave (DuckDuckGo lite), 1º resultado."""
    t = re.sub(r"^(pesquisa|pesquisar|busca|buscar|procura|procurar)"
               r"\s+(na web\s+|na internet\s+)?(sobre\s+)?", "",
               norm(text)).strip()
    if len(t) < 3:
        raise ToolFailure("diga o que eu pesquiso")
    url = ("https://lite.duckduckgo.com/lite/?q=" +
           urllib.parse.quote(t))
    req = urllib.request.Request(
        url, headers={"User-Agent": "Mozilla/5.0 jarvis"})
    try:
        with urllib.request.urlopen(req, timeout=12) as r:
            html = r.read().decode("utf-8", "ignore")
    except Exception:
        raise ToolFailure("pesquisa na web falhou agora")
    import html as _html
    trechos = re.findall(
        r'class=[\'"]result-snippet[\'"][^>]*>(.*?)</td>', html, re.S)
    limpos = []
    for trecho in trechos[:2]:
        texto = re.sub(r"<[^>]+>", " ", trecho)
        texto = re.sub(r"\s+", " ", _html.unescape(texto)).strip()
        if texto:
            limpos.append(texto[:220])
    if not limpos:
        raise ToolFailure("não achei resultado pra isso na web")
    return "pesquisa: " + " ".join(limpos)


def timer_tool(text):
    t = norm(text)
    m = re.search(r"(\d+)\s*(segundo|minuto|hora)", t)
    if not m:
        raise ToolFailure("diga o tempo, tipo timer de 5 minutos")
    qtd = int(m.group(1))
    mult = {"segundo": 1, "minuto": 60, "hora": 3600}[m.group(2)]
    if qtd * mult > 12 * 3600:
        raise ToolFailure("timer máximo de 12 horas")
    resto = re.sub(r".*?(timer|lembra|lembrete)\s+(de\s+|em\s+)?"
                   r"\d+\s*(segundos?|minutos?|horas?)\s*(de\s+|pra\s+)?",
                   "", t).strip()
    aviso = (f"Senhor, lembrete: {resto}." if resto
             else "Senhor, o timer acabou.")
    _avisar_depois(qtd * mult, aviso)
    return f"timer de {qtd} {m.group(2)}{'s' if qtd > 1 else ''} ligado"


def agenda_tool():
    """Agenda quando conectada: arquivo agenda.ics ao lado do
    servidor ou JARVIS_ICS_URL. Sem conectar, fala a verdade."""
    fonte = os.environ.get("JARVIS_ICS_URL", "").strip()
    ics = HERE / "agenda.ics"
    texto = ""
    try:
        if fonte:
            req = urllib.request.Request(
                fonte, headers={"User-Agent": "jarvis"})
            with urllib.request.urlopen(req, timeout=12) as r:
                texto = r.read().decode("utf-8", "ignore")
        elif ics.exists():
            texto = ics.read_text(encoding="utf-8", errors="ignore")
    except Exception:
        raise ToolFailure("não consegui ler a agenda conectada")
    if not texto:
        return ("agenda ainda não conectada aqui, senhor; conecte "
                "o Google Calendar com a Gi ou deixe o arquivo "
                "agenda.ics ao lado do servidor que eu leio")
    hoje = datetime.now().strftime("%Y%m%d")
    eventos = []
    for bloco in texto.split("BEGIN:VEVENT")[1:]:
        ini = re.search(r"DTSTART[^:]*:(\d{8})T?(\d{4})?", bloco)
        titulo = re.search(r"SUMMARY[^:]*:(.+)", bloco)
        if ini and ini.group(1) == hoje and titulo:
            hora = ini.group(2) or ""
            quando = (f"{hora[:2]}:{hora[2:]} " if hora else "")
            eventos.append(quando + titulo.group(1).strip())
    if not eventos:
        return "agenda de hoje livre, sem eventos"
    return "agenda de hoje: " + "; ".join(eventos[:5])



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
    if kind == "consumo":
        return consumo_tool()
    if kind == "spotify_liked":
        return spotify_liked_tool()
    if kind == "media":
        return media_tool(text)
    if kind == "pc_status":
        return pc_status_tool()
    if kind == "open_program":
        return open_program_tool(text)
    if kind == "open_file":
        return open_file_tool(text)
    if kind == "calc":
        return calc_tool(text)
    if kind == "web_search":
        return web_search_tool(text)
    if kind == "timer":
        return timer_tool(text)
    if kind == "agenda":
        return agenda_tool()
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
        executor = _EXECUTORES.get(
            servidor_do_agente(sub["agent"]), EXECUTOR)
        entry["_future"] = executor.submit(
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
    catalogo = voice_catalog_command(t)
    if catalogo:
        return {**catalogo, "skills": SKILLS,
                "agents": agents_snapshot()}
    perfil = voice_profile_from_command(t)
    if perfil:
        set_voice_profile(perfil)
        rotulo = VOICE_PROFILES[perfil]["rotulo"]
        return {"reply": f"Pronto, senhor. Agora falo na {rotulo}.",
                "agent": "Agente Voz", "skills": SKILLS,
                "agents": agents_snapshot(), "voz_perfil": perfil}
    # Hora/data/versão: verdade local, sem cérebro inventando.
    if re.search(r"\b(que horas|hora agora|horas sao|que dia|data de hoje)\b", t):
        agora = datetime.now()
        dias = ["segunda-feira", "terça-feira", "quarta-feira",
                "quinta-feira", "sexta-feira", "sábado", "domingo"]
        reply = (f"São {agora.hour} horas e {agora.minute:02d} minutos de "
                 f"{dias[agora.weekday()]}, dia {agora.day}, senhor.")
        return {"reply": reply, "agent": "Agente Voz", "skills": SKILLS,
                "agents": agents_snapshot()}
    if re.search(r"\b(que versao|qual sua versao|versao voce esta)\b", t):
        return {"reply": f"Servidor na versão {VERSION}, senhor.",
                "agent": "Agente Voz", "skills": SKILLS,
                "agents": agents_snapshot()}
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
          or "quais agentes" in t or "agentes trabalhando" in t
          or t in ("agentes", "servidores", "quais servidores")) \
            and not split_composite(text):
        reply = agents_status_reply(which=True)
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
# pt-BR-AntonioNeural, prosody pitch -14% / rate -6%. Só stdlib:
# websocket montado na mão sobre ssl, igual ao cliente Android.
# A chave abaixo é a pública do serviço Read Aloud (a mesma que o
# navegador Edge e o app usam) — NÃO é segredo do Lucas; o segredo
# dele continua sendo só o JARVIS_TOKEN que protege o /voz.
VOICE_NAME = "pt-BR-AntonioNeural"
# v30 voz parecida com a do JARVIS do filme (Lucas: "não precisa
# clonar, só deixe parecida"): Antônio brasileiro mais grave e
# calmo. Candidatas testadas gerando amostra real pelo Edge v2:
# en-GB-Ryan/Thomas leem português com fonética inglesa (frase
# estica ~14%, entendimento cai); pt-PT-Duarte é o mais grave
# (~105 Hz) mas com sotaque de Portugal; Antônio -6%/-14% fica
# ~122 Hz (era ~134 Hz), formal e 100% compreensível.
VOICE_RATE = "-6%"
VOICE_PITCH = "-14%"
# v30 perfis de voz por comando (sem seletor na tela): padrão filme;
# "voz normal" Antônio natural; "voz grave" Duarte bem grave.
# Escolha salva em voz-perfil.txt e vale pro PC e pro celular.
VOICE_PROFILES = {
    "filme": {"nome": "pt-BR-AntonioNeural", "rate": "-6%",
              "pitch": "-14%", "rotulo": "voz do filme (Antônio grave)"},
    "normal": {"nome": "pt-BR-AntonioNeural", "rate": "-2%",
               "pitch": "-2%", "rotulo": "voz normal (Antônio natural)"},
    "grave": {"nome": "pt-PT-DuarteNeural", "rate": "-8%",
              "pitch": "-8%", "rotulo": "voz grave (Duarte)"},
    "francisca": {"nome": "pt-BR-FranciscaNeural", "rate": "-2%",
                  "pitch": "-4%",
                  "rotulo": "voz Francisca (feminina brasileira)"},
    "thalita": {"nome": "pt-BR-ThalitaNeural", "rate": "-2%",
                "pitch": "-2%",
                "rotulo": "voz Thalita (feminina brasileira)"},
    "raquel": {"nome": "pt-PT-RaquelNeural", "rate": "-2%",
               "pitch": "-4%",
               "rotulo": "voz Raquel (feminina de Portugal)"},
}
# v34 catalogo de vozes (Lu: "coloca aquele negocio pra ficar
# mudando a voz dele igual tem como mudar a sua"): ordem numerada
# estavel pra "voz 1".."voz 6", previa sem trocar, "usa essa voz".
VOICE_CATALOG = ["filme", "normal", "grave", "francisca",
                 "thalita", "raquel"]
VOICE_PREVIEW_FILE = HERE / "voz-previa.txt"
VOICE_PROFILE_FILE = HERE / "voz-perfil.txt"


def current_voice_profile():
    try:
        pid = VOICE_PROFILE_FILE.read_text(encoding="utf-8").strip()
    except OSError:
        pid = ""
    return pid if pid in VOICE_PROFILES else "filme"


def set_voice_profile(pid):
    if pid not in VOICE_PROFILES:
        return False
    try:
        VOICE_PROFILE_FILE.write_text(pid, encoding="utf-8")
    except OSError:
        pass
    return True


def voice_profile_from_command(t):
    """t já normalizado. Retorna id do perfil ou None."""
    if "voz" not in t:
        return None
    m = re.search(r"\bvoz (\d)\b", t)
    if m and 1 <= int(m.group(1)) <= len(VOICE_CATALOG):
        return VOICE_CATALOG[int(m.group(1)) - 1]
    if re.search(r"\bvoz (do filme|jarvis|padrao)\b", t) or \
            "volta pra voz do filme" in t:
        return "filme"
    if re.search(r"\bvoz (normal|natural|antonio)\b", t):
        return "normal"
    if re.search(r"\bvoz (grave|grossa|duarte|portugal)\b", t):
        return "grave"
    if "francisca" in t:
        return "francisca"
    if "thalita" in t or "talita" in t:
        return "thalita"
    if "raquel" in t:
        return "raquel"
    return None


def voice_catalog_command(t):
    """v34: catalogo/previa de vozes. Retorna dict de resposta ou None.
    t ja normalizado. Previa NAO troca a voz: devolve voz_preview
    pra quem fala tocar a amostra naquela voz."""
    if re.search(r"\b(quais|mostra|lista|catalogo|opcoes)\b.*\bvoz", t) \
            or t in ("vozes", "catalogo de vozes", "mostra as vozes"):
        itens = "; ".join(
            f"{i + 1} {VOICE_PROFILES[p]['rotulo']}"
            for i, p in enumerate(VOICE_CATALOG))
        return {"reply": (f"Vozes, senhor: {itens}. Fala testa voz "
                          "e o numero pra ouvir, ou voz e o numero "
                          "pra trocar."),
                "agent": "Agente Voz"}
    m = re.search(r"\b(testa|testar|ouvir|previa)\b.*\bvoz\s*(\d)?", t)
    if m and "voz" in t:
        pid = voice_profile_from_command(t)
        if pid:
            try:
                VOICE_PREVIEW_FILE.write_text(pid, encoding="utf-8")
            except OSError:
                pass
            return {"reply": ("Pois nao, senhor. Esta e a "
                              f"{VOICE_PROFILES[pid]['rotulo']}. "
                              "Se quiser ficar com ela, fala: "
                              "usa essa voz."),
                    "agent": "Agente Voz", "voz_preview": pid}
    if re.search(r"\b(usa|fica com|quero) essa voz\b", t):
        try:
            pid = VOICE_PREVIEW_FILE.read_text(
                encoding="utf-8").strip()
        except OSError:
            pid = ""
        if pid in VOICE_PROFILES:
            set_voice_profile(pid)
            return {"reply": (f"Pronto, senhor. Agora falo na "
                              f"{VOICE_PROFILES[pid]['rotulo']}."),
                    "agent": "Agente Voz", "voz_perfil": pid}
        return {"reply": ("Testa uma voz antes, senhor: fala "
                          "testa voz e o numero."),
                "agent": "Agente Voz"}
    return None


VOICE_MAX_CHARS = 600
VOICE_TIMEOUT = 8           # s no total por frase (curto de propósito)
VOICE_CACHE_DIR = HERE / "voz_cache"
VOICE_CACHE_MAX_FILES = 400  # ~6 MB, modesto (Lucas: só o necessário)
VOICE_MEM_MAX = 96          # frases guardadas em memória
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


def edge_tts(text, perfil=None):
    perfil = VOICE_PROFILES.get(perfil or current_voice_profile(),
                                VOICE_PROFILES['filme'])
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
            f"<voice name='{perfil['nome']}'>"
            f"<prosody pitch='{perfil['pitch']}' rate='{perfil['rate']}' "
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


def _voice_key(text, perfil_id):
    pr = VOICE_PROFILES[perfil_id]
    raw = (f"v30jarvis|{perfil_id}|{pr['nome']}|{pr['rate']}|"
           f"{pr['pitch']}|{_voice_normalize(text)}")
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


def voice_mp3(text, perfil_id=None):
    """(mp3, origem) — origem: cache-memoria | cache-disco | edge."""
    if perfil_id not in VOICE_PROFILES:
        perfil_id = current_voice_profile()
    key = _voice_key(text, perfil_id)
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
            audio = edge_tts(text.strip(), perfil_id)
        _voice_mem_put(key, audio)
        _voice_disk_put(key, audio)
        return audio, "edge"


# --------------------------------------- autoatualização do servidor
# Só baixa DESTA URL fixa (repositório do Lucas, mesmo padrão do
# update.json do app). Nenhuma URL vem de pedido externo.
UPDATE_URL = ("https://raw.githubusercontent.com/wxzbuenoo/ARTEFAM"
              "/main/jarvis-android/server/jarvis_server.py")
UPDATE_INTERVAL_S = int(os.environ.get(
    "JARVIS_AUTO_UPDATE_INTERVAL_S", str(15 * 60)))  # v31: 15 min (era 6h)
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
    for marker in ("class Handler", "ThreadingHTTPServer", "/voz", "/painel", "/ask-stream"):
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


OUVINTE_UPDATE_URL = ("https://raw.githubusercontent.com/wxzbuenoo/"
                      "ARTEFAM/main/jarvis-android/server/"
                      "jarvis_ouvinte.py")


def _versao_ouvinte_arquivo():
    try:
        fonte = (HERE / "jarvis_ouvinte.py").read_text(
            encoding="utf-8")
        m = re.search(r'^OUVINTE_VERSION\s*=\s*"(\d+)"', fonte, re.M)
        return int(m.group(1)) if m else 0
    except OSError:
        return 0


def curar_ouvinte(fetch_fn=None, reiniciar_fn=None):
    """v35 (correcao da entrega da v34): o servidor se atualizou
    sozinho pra v34 mas o OUVINTE ficou na v30 — Lu precisava
    gritar e ninguem avisou. Agora o servidor confere o ouvinte
    a cada ciclo: se o arquivo esta atras da versao do servidor,
    baixa o novo da URL fixa, confere, troca e religa o ouvinte.
    Devolve dict com o desfecho (testavel)."""
    atual = _versao_ouvinte_arquivo()
    if atual >= VERSION:
        return {"curado": False, "reason": f"ouvinte ja na v{atual}"}
    try:
        if fetch_fn is not None:
            fonte = fetch_fn()
        else:
            req = urllib.request.Request(
                OUVINTE_UPDATE_URL,
                headers={"User-Agent": "jarvis-servidor"})
            with urllib.request.urlopen(req, timeout=15) as resp:
                if urllib.parse.urlparse(
                        resp.geturl()).hostname != \
                        "raw.githubusercontent.com":
                    return {"curado": False,
                            "reason": "redirecionou pra fora"}
                fonte = resp.read(2_000_001).decode("utf-8")
    except Exception as exc:
        return {"curado": False,
                "reason": f"nao baixou ouvinte ({exc.__class__.__name__})"}
    m = re.search(r'^OUVINTE_VERSION\s*=\s*"(\d+)"', fonte, re.M)
    nova = int(m.group(1)) if m else 0
    if nova <= atual or "def detectar" not in fonte \
            or len(fonte) < 4000:
        return {"curado": False,
                "reason": f"remoto v{nova} nao passa do atual v{atual}"}
    try:
        compile(fonte, "jarvis_ouvinte.py", "exec")
    except SyntaxError as exc:
        return {"curado": False,
                "reason": f"ouvinte novo nao compila ({exc.msg})"}
    alvo = HERE / "jarvis_ouvinte.py"
    try:
        if alvo.exists():
            alvo.with_suffix(".py.bak").write_text(
                alvo.read_text(encoding="utf-8"), encoding="utf-8")
        alvo.write_text(fonte, encoding="utf-8")
    except OSError as exc:
        return {"curado": False, "reason": f"nao gravou ({exc})"}
    print(f"ouvinte curado: v{atual} -> v{nova}; religando.",
          flush=True)
    (reiniciar_fn or _religar_ouvinte)()
    return {"curado": True, "from": atual, "to": nova}


def _religar_ouvinte():
    """Mata o ouvinte velho e sobe o novo escondido (Windows)."""
    if sys.platform.startswith("win"):
        ps = ("Get-CimInstance Win32_Process | Where-Object { "
              "$_.CommandLine -like '*jarvis_ouvinte.py*' } | "
              "ForEach-Object { Stop-Process -Id $_.ProcessId "
              "-Force -ErrorAction SilentlyContinue }")
        subprocess.run(["powershell", "-NoProfile", "-Command", ps],
                       timeout=30, check=False,
                       capture_output=True)
        time.sleep(2)
        vbs = HERE / "iniciar-ouvinte-oculto.vbs"
        if vbs.exists():
            subprocess.Popen(["wscript.exe", str(vbs)],
                             cwd=str(HERE))
            return
    subprocess.Popen([sys.executable, "-u",
                      str(HERE / "jarvis_ouvinte.py")],
                     cwd=str(HERE),
                     stdout=subprocess.DEVNULL,
                     stderr=subprocess.DEVNULL)


def _auto_update_loop():
    time.sleep(UPDATE_START_DELAY_S)
    while True:
        try:
            check_and_update()
        except Exception:
            pass    # autoatualização nunca derruba o servidor
        try:
            resultado = curar_ouvinte()
            if resultado.get("curado"):
                _record_check(
                    f"ouvinte curado v{resultado['from']}->"
                    f"v{resultado['to']}")
        except Exception:
            pass
        time.sleep(UPDATE_INTERVAL_S)


def update_status():
    state = _update_state()
    return {"enabled": auto_update_enabled(),
            "interval_minutes": UPDATE_INTERVAL_S // 60,
            "last_check": state.get("last_check"),
            "last_result": state.get("last_result"),
            "last_update": state.get("last_update")}


# Painel do PC (v29): página embutida neste arquivo pra autoatualização
# trazer ela junto. A página NÃO contém o token: ele é digitado uma vez
# no painel e fica só no localStorage do navegador do notebook.
PANEL_HTML = r'''
<!DOCTYPE html>
<html lang="pt-BR">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>JARVIS — Painel</title>
<style>
  * { margin:0; padding:0; box-sizing:border-box; }
  html,body { width:100%; height:100%; overflow:hidden; background:#020617;
    font-family:"Segoe UI", system-ui, sans-serif; color:#e2e8f0; }
  /* v30: width/height em CSS obrigatórios — sem eles, com a escala
     do Windows (devicePixelRatio > 1), o canvas era exibido maior
     que a tela e o reator ia pra direita/baixo, cortado (foto do
     Lucas no Acer). */
  #ceu { position:fixed; inset:0; width:100vw; height:100vh;
    display:block; }
  .topo { position:fixed; top:22px; left:0; right:0; text-align:center;
    pointer-events:none; }
  .topo h1 { font-size:15px; letter-spacing:.55em; font-weight:600;
    color:#7dd3fc; text-indent:.55em; }
  #relogio { margin-top:6px; font-size:34px; font-weight:300; color:#f1f5f9; }
  #data { font-size:13px; color:#94a3b8; text-transform:capitalize; }
  #estado { position:fixed; left:0; right:0; bottom:92px; text-align:center;
    font-size:14px; letter-spacing:.25em; text-transform:uppercase;
    color:#7dd3fc; pointer-events:none; }
  #legenda { position:fixed; left:8%; right:8%; bottom:52px; text-align:center;
    font-size:19px; color:#f8fafc; text-shadow:0 2px 14px #000;
    pointer-events:none; min-height:26px; }
  #status { position:fixed; left:18px; bottom:16px; font-size:12px;
    color:#64748b; pointer-events:none; }
  #trocarChave { position:fixed; right:18px; bottom:12px; background:none;
    border:1px solid #1e3a5f; color:#64748b; border-radius:8px;
    padding:5px 10px; font-size:12px; cursor:pointer; }
  #trocarChave:hover { color:#bae6fd; border-color:#0369a1; }
  .tela { position:fixed; inset:0; display:flex; align-items:center;
    justify-content:center; background:rgba(2,6,23,.72); z-index:10; }
  .cartao { max-width:520px; width:92%; background:#0b1226;
    border:1px solid #155e86; border-radius:18px; padding:34px 36px;
    text-align:center; box-shadow:0 0 70px rgba(14,165,233,.35); }
  .cartao h2 { font-size:22px; font-weight:600; color:#e0f2fe;
    margin-bottom:12px; }
  .cartao p { font-size:15px; line-height:1.55; color:#cbd5e1;
    margin-bottom:16px; }
  .cartao input { width:100%; padding:13px 14px; font-size:15px;
    border-radius:10px; border:1px solid #155e86; background:#020617;
    color:#f1f5f9; margin-bottom:14px; }
  .botao { display:inline-block; padding:14px 34px; font-size:17px;
    font-weight:600; color:#082f49; background:linear-gradient(180deg,#7dd3fc,#0ea5e9);
    border:none; border-radius:999px; cursor:pointer;
    box-shadow:0 0 34px rgba(14,165,233,.55); }
  .botao:hover { filter:brightness(1.12); }
  #erroChave { color:#fca5a5; font-size:14px; min-height:20px; }
  #digitar { position:fixed; left:50%; transform:translateX(-50%);
    bottom:118px; display:none; gap:8px; z-index:5; }
  #digitar input { width:min(480px,72vw); padding:11px 14px; font-size:15px;
    border-radius:999px; border:1px solid #155e86; background:rgba(2,6,23,.85);
    color:#f1f5f9; }
  #digitar button { padding:11px 20px; border-radius:999px; border:none;
    background:#0ea5e9; color:#082f49; font-weight:600; cursor:pointer; }
  .oculto { display:none !important; }
</style>
</head>
<body>
<canvas id="ceu"></canvas>
<div class="topo">
  <h1>J.A.R.V.I.S.</h1>
  <div id="relogio">--:--</div>
  <div id="data"></div>
</div>
<div id="estado">esperando</div>
<div id="legenda"></div>
<div id="status">servidor…</div>
<button id="trocarChave" title="Apaga a chave guardada neste navegador">trocar chave</button>

<form id="digitar">
  <input id="textoDigitado" placeholder="Digite o comando, senhor" autocomplete="off">
  <button type="submit">Enviar</button>
</form>

<div class="tela" id="telaChave">
  <div class="cartao">
    <h2>Chave do JARVIS</h2>
    <p>Pra este painel falar com o cérebro, cole aqui a chave (token) uma
       vez só. Ela fica guardada <b>só neste navegador, neste notebook</b> —
       não vai pra internet nem aparece nesta página.<br>
       Pra ver a chave: arquivo <b>2-MOSTRAR-DADOS-PARA-CELULAR</b>.
       Não mande foto dela pra ninguém.</p>
    <input id="campoChave" type="password" placeholder="Cole a chave aqui" autocomplete="off">
    <div id="erroChave"></div>
    <button class="botao" id="btnChave">Conectar</button>
  </div>
</div>

<div class="tela oculto" id="telaAtivar">
  <div class="cartao">
    <h2>Ativar o JARVIS neste PC</h2>
    <p>Ao ativar, o Chrome vai pedir permissão pro <b>microfone</b>:
       clique em <b>Permitir</b>. É pra ele ouvir quando você chamar
       “JARVIS”. Ele ignora o resto da conversa e só age depois do nome.</p>
    <button class="botao" id="btnAtivar">Ativar</button>
    <p id="avisoSemVoz" class="oculto" style="margin-top:16px;color:#fbbf24">
       Este navegador não tem reconhecimento de voz. Use o Chrome pra falar
       com ele; aqui dá pra digitar o comando.</p>
  </div>
</div>

<script>
"use strict";
/* ===== lógica da palavra de ativação (testável fora do navegador) ===== */
// [INICIO-LOGICA]
function normalizar(s) {
  return (s || "").toLowerCase().normalize("NFD")
    .replace(/[̀-ͯ]/g, "").replace(/[^a-z0-9 ]/g, " ")
    .replace(/\s+/g, " ").trim();
}
var RE_NOME = /\b(jarvis|djavis|djarvis|jarbis|garvis|jarvins|jarvi)\b/;
// Decide o que fazer com uma frase ouvida.
// acordado=true: ele já ouviu o nome e espera o comando.
// Retorna {tipo:"ignorar"} | {tipo:"acordou"} | {tipo:"comando", comando}
function detectar(texto, acordado) {
  var t = normalizar(texto);
  if (!t) return { tipo: "ignorar" };
  var m = t.match(RE_NOME);
  if (m) {
    var depois = t.slice(m.index + m[0].length).trim()
      .replace(/^(por favor|ai|e|entao)\b\s*/, "").trim();
    if (depois.length >= 2) return { tipo: "comando", comando: depois };
    return { tipo: "acordou" };
  }
  if (acordado) return { tipo: "comando", comando: t };
  return { tipo: "ignorar" };
}
if (typeof module !== "undefined" && module.exports) {
  module.exports = { detectar: detectar, normalizar: normalizar };
}
// [FIM-LOGICA]

/* ===== estado e desenho do reator ===== */
var estado = "esperando"; // esperando|ouvindo|pensando|falando|reconectando
var nivelMic = 0, nivelSuave = 0;
var CORES = { esperando:"#38bdf8", ouvindo:"#22d3ee", pensando:"#fbbf24",
              falando:"#60a5fa", reconectando:"#f59e0b" };
var ROTULOS = { esperando:"diga JARVIS", ouvindo:"ouvindo, senhor",
                pensando:"trabalhando…", falando:"", reconectando:"reconectando a escuta…" };
var canvas = document.getElementById("ceu"), ctx = canvas.getContext("2d");
var particulas = [];
function dimensionar() {
  var dpr = Math.min(2, devicePixelRatio || 1);
  canvas.width = Math.round(innerWidth * dpr);
  canvas.height = Math.round(innerHeight * dpr);
  canvas.style.width = innerWidth + "px";
  canvas.style.height = innerHeight + "px";
  particulas = [];
  for (var i = 0; i < 90; i++) particulas.push({
    x: Math.random(), y: Math.random(), r: Math.random() * 1.8 + .4,
    v: Math.random() * .00022 + .00005 });
}
addEventListener("resize", dimensionar); dimensionar();

function desenhar(agora) {
  var W = canvas.width, H = canvas.height;
  var dpr = Math.min(2, devicePixelRatio || 1);
  // área útil entre o relógio (topo) e estado/legenda (embaixo):
  // o reator centra NELA, nunca cortado nem sobrepondo texto.
  var topo = 118 * dpr, baixo = 138 * dpr;
  var areaH = Math.max(200 * dpr, H - topo - baixo);
  var cx = W / 2, cy = topo + areaH / 2;
  var base = Math.min(W, areaH);
  var cor = CORES[estado] || CORES.esperando;
  nivelSuave += (nivelMic - nivelSuave) * .25;
  var pulso = estado === "falando"
    ? .5 + .5 * Math.sin(agora / 130)
    : estado === "ouvindo" ? Math.min(1, nivelSuave * 1.6)
    : .5 + .5 * Math.sin(agora / 1400);
  var brilho = estado === "esperando" ? .45 + .25 * pulso
             : estado === "reconectando" ? .35 + .3 * (Math.sin(agora / 300) > 0 ? 1 : 0)
             : .75 + .45 * pulso;

  var g = ctx.createRadialGradient(cx, cy, 0, cx, cy, base * .95);
  g.addColorStop(0, "#0c2a4a"); g.addColorStop(.45, "#061a33");
  g.addColorStop(1, "#020617");
  ctx.fillStyle = g; ctx.fillRect(0, 0, W, H);

  ctx.fillStyle = "rgba(125,211,252,.55)";
  particulas.forEach(function (p) {
    p.y -= p.v; if (p.y < 0) p.y = 1;
    ctx.beginPath();
    ctx.arc(p.x * W, p.y * H, p.r * devicePixelRatio, 0, 7); ctx.fill();
  });

  // halo
  var halo = ctx.createRadialGradient(cx, cy, 0, cx, cy, base * .44);
  halo.addColorStop(0, cor + "55"); halo.addColorStop(1, cor + "00");
  ctx.globalAlpha = brilho; ctx.fillStyle = halo;
  ctx.beginPath(); ctx.arc(cx, cy, base * .44, 0, 7); ctx.fill();
  ctx.globalAlpha = 1;

  var R = base * .32;
  function anel(raio, largura, segmentos, velocidade, alfa) {
    ctx.save(); ctx.translate(cx, cy);
    ctx.rotate(agora * velocidade);
    ctx.strokeStyle = cor; ctx.globalAlpha = alfa * brilho;
    ctx.lineWidth = largura * devicePixelRatio;
    ctx.shadowColor = cor; ctx.shadowBlur = 18 * devicePixelRatio * brilho;
    for (var i = 0; i < segmentos; i++) {
      var a0 = (i / segmentos) * Math.PI * 2;
      var a1 = a0 + (Math.PI * 2 / segmentos) * .72;
      ctx.beginPath(); ctx.arc(0, 0, raio, a0, a1); ctx.stroke();
    }
    ctx.restore();
  }
  var giro = estado === "pensando" ? .0016 : .00022;
  anel(R, 10, 10, giro, .95);
  anel(R * .86, 5, 24, -giro * 1.7, .8);
  anel(R * .70, 3, 60, giro * .6, .55);

  // barras reagindo à voz em volta do reator
  if (estado === "ouvindo" || estado === "falando") {
    ctx.save(); ctx.translate(cx, cy);
    ctx.strokeStyle = cor; ctx.lineWidth = 3 * devicePixelRatio;
    ctx.shadowColor = cor; ctx.shadowBlur = 12 * devicePixelRatio;
    for (var i = 0; i < 48; i++) {
      var ang = (i / 48) * Math.PI * 2;
      var onda = estado === "falando"
        ? .35 + .65 * Math.abs(Math.sin(agora / 160 + i * 1.7))
        : Math.min(1, nivelSuave * (0.7 + 0.6 * Math.abs(Math.sin(i * 2.3 + agora / 90))));
      var r1 = R * 1.10, r2 = r1 + base * .055 * onda;
      ctx.globalAlpha = .35 + .65 * onda;
      ctx.beginPath();
      ctx.moveTo(Math.cos(ang) * r1, Math.sin(ang) * r1);
      ctx.lineTo(Math.cos(ang) * r2, Math.sin(ang) * r2);
      ctx.stroke();
    }
    ctx.restore(); ctx.globalAlpha = 1;
  }

  // núcleo + triângulo
  var rn = R * .52 * (1 + .05 * pulso);
  var ng = ctx.createRadialGradient(cx, cy, 0, cx, cy, rn);
  ng.addColorStop(0, "#ffffff"); ng.addColorStop(.35, "#bae6fd");
  ng.addColorStop(.75, cor); ng.addColorStop(1, cor + "22");
  ctx.globalAlpha = Math.min(1, brilho + .15); ctx.fillStyle = ng;
  ctx.shadowColor = cor; ctx.shadowBlur = 60 * devicePixelRatio * brilho;
  ctx.beginPath(); ctx.arc(cx, cy, rn, 0, 7); ctx.fill();
  ctx.shadowBlur = 0; ctx.globalAlpha = .9;
  ctx.strokeStyle = "#e0f2fe"; ctx.lineWidth = 3 * devicePixelRatio;
  ctx.beginPath();
  for (var k = 0; k < 3; k++) {
    var a = -Math.PI / 2 + k * (Math.PI * 2 / 3) + agora * .00012;
    var px = cx + Math.cos(a) * rn * .62, py = cy + Math.sin(a) * rn * .62;
    k === 0 ? ctx.moveTo(px, py) : ctx.lineTo(px, py);
  }
  ctx.closePath(); ctx.stroke(); ctx.globalAlpha = 1;
  requestAnimationFrame(desenhar);
}
requestAnimationFrame(desenhar);

function porEstado(novo) {
  estado = novo;
  document.getElementById("estado").textContent = ROTULOS[novo] || "";
  document.getElementById("estado").style.color = CORES[novo];
}
function legenda(texto) {
  document.getElementById("legenda").textContent = texto || "";
}

/* ===== relógio e status real ===== */
function relogio() {
  var d = new Date();
  document.getElementById("relogio").textContent =
    d.toLocaleTimeString("pt-BR", { hour: "2-digit", minute: "2-digit" });
  document.getElementById("data").textContent =
    d.toLocaleDateString("pt-BR", { weekday: "long", day: "numeric", month: "long" });
}
relogio(); setInterval(relogio, 10000);

var chave = localStorage.getItem("jarvis_chave") || "";
var servidorOk = false;
function conferirServidor() {
  fetch("/health").then(function (r) { return r.json(); }).then(function (h) {
    servidorOk = true;
    document.getElementById("status").textContent =
      "servidor v" + h.version + " online · agentes trabalhando: " +
      h.agents_running +
      ((h.servidores || []).filter(function (s) { return s.rodando > 0; })
        .map(function (s) { return " · " + s.nome; }).join("")) +
      " · voz " + (h.voz || "") +
      " · ouvinte PC: " + (h.ouvinte_pc && h.ouvinte_pc.ouvindo
        ? "ouvindo em segundo plano" : "desligado (arquivo 7)") +
      (h.consumo ? " · RAM do JARVIS " + h.consumo.servidor_ram_mb +
        " MB · livre " + h.consumo.ram_livre_gb + " de " +
        h.consumo.ram_total_gb + " GB" : "");
    if (estado === "reconectando") porEstado("esperando");
  }).catch(function () {
    servidorOk = false;
    document.getElementById("status").textContent = "servidor não respondeu";
    if (estado === "esperando" || estado === "ouvindo") porEstado("reconectando");
  });
}
conferirServidor(); setInterval(conferirServidor, 10000);

/* ===== chave (token): só neste navegador ===== */
function mostrar(id, sim) {
  document.getElementById(id).classList.toggle("oculto", !sim);
}
if (chave) { mostrar("telaChave", false); mostrar("telaAtivar", true); }
document.getElementById("trocarChave").onclick = function () {
  localStorage.removeItem("jarvis_chave"); location.reload();
};
document.getElementById("btnChave").onclick = function () {
  var valor = document.getElementById("campoChave").value.trim();
  var erro = document.getElementById("erroChave");
  if (!valor) { erro.textContent = "Cole a chave primeiro, senhor."; return; }
  erro.textContent = "Conferindo…";
  fetch("/status", { headers: { "Authorization": "Bearer " + valor } })
    .then(function (r) {
      if (!r.ok) throw new Error("chave recusada");
      chave = valor;
      localStorage.setItem("jarvis_chave", valor);
      mostrar("telaChave", false); mostrar("telaAtivar", true);
    })
    .catch(function () {
      erro.textContent = "Essa chave não bateu. Confira no arquivo 2 e tente de novo.";
    });
};

/* ===== conversa: /ask + /voz (Antônio) ===== */
var ocupado = false;
function falar(texto, depois) {
  porEstado("falando"); legenda(texto);
  fetch("/voz", {
    method: "POST",
    headers: { "Authorization": "Bearer " + chave,
               "Content-Type": "application/json" },
    body: JSON.stringify({ text: texto })
  }).then(function (r) {
    if (!r.ok) throw new Error("voz " + r.status);
    return r.blob();
  }).then(function (blob) {
    var audio = new Audio(URL.createObjectURL(blob));
    audio.onended = audio.onerror = function () { depois && depois(); };
    audio.play().catch(function () { depois && depois(); });
  }).catch(function () {
    // reserva honesta: voz do próprio navegador
    try {
      var u = new SpeechSynthesisUtterance(texto);
      u.lang = "pt-BR"; u.rate = .95;
      u.onend = u.onerror = function () { depois && depois(); };
      speechSynthesis.speak(u);
    } catch (e) { depois && depois(); }
  });
}
function executar(comando) {
  if (ocupado || !comando) return;
  ocupado = true; acordado = false;
  pararEscuta(); porEstado("pensando"); legenda("");
  var ctrl = new AbortController();
  var limite = setTimeout(function () { ctrl.abort(); }, 90000);
  fetch("/ask", {
    method: "POST", signal: ctrl.signal,
    headers: { "Authorization": "Bearer " + chave,
               "Content-Type": "application/json" },
    body: JSON.stringify({ text: comando, context: "painel do PC da marcenaria" })
  }).then(function (r) {
    if (r.status === 401) throw new Error("chave");
    return r.json();
  }).then(function (res) {
    clearTimeout(limite);
    var resposta = (res && (res.reply || res.resposta || res.text)) ||
      "Feito, senhor.";
    falar(resposta, function () {
      ocupado = false; porEstado("esperando"); legenda("");
      ligarEscuta();
    });
  }).catch(function (e) {
    clearTimeout(limite);
    var msg = e.message === "chave"
      ? "A chave guardada não bate mais, senhor. Toque em trocar chave."
      : "Não consegui falar com o cérebro agora, senhor.";
    falar(msg, function () {
      ocupado = false; porEstado("esperando"); ligarEscuta();
    });
  });
}
document.getElementById("digitar").onsubmit = function (ev) {
  ev.preventDefault();
  var campo = document.getElementById("textoDigitado");
  var t = campo.value.trim(); campo.value = "";
  if (t) executar(t);
};

/* ===== escuta sentinela (Web Speech API do Chrome) ===== */
var Reconhecedor = window.SpeechRecognition || window.webkitSpeechRecognition;
var rec = null, escutando = false, acordado = false, prazoAcordado = null;
var reinicio = null, falhasSeguidas = 0;

function ligarEscuta() {
  if (!Reconhecedor || escutando || ocupado) return;
  try { rec.start(); } catch (e) { /* já ligando */ }
}
function pararEscuta() {
  if (rec && escutando) { try { rec.stop(); } catch (e) {} }
}
function agendarReligada() {
  if (ocupado) return;
  clearTimeout(reinicio);
  var espera = Math.min(4000, 400 * Math.pow(1.6, falhasSeguidas));
  reinicio = setTimeout(ligarEscuta, espera);
}
function prepararReconhecedor() {
  rec = new Reconhecedor();
  rec.lang = "pt-BR"; rec.continuous = true; rec.interimResults = true;
  rec.maxAlternatives = 3;
  rec.onstart = function () {
    escutando = true; falhasSeguidas = 0;
    if (!ocupado) porEstado(acordado ? "ouvindo" : "esperando");
  };
  rec.onresult = function (ev) {
    for (var i = ev.resultIndex; i < ev.results.length; i++) {
      var resultado = ev.results[i];
      var frase = resultado[0].transcript;
      if (!resultado.isFinal) {
        // só acende a luz; comando só com a frase fechada
        if (!ocupado && detectar(frase, acordado).tipo !== "ignorar")
          porEstado("ouvindo");
        continue;
      }
      if (ocupado) continue;
      var decisao = detectar(frase, acordado);
      // tenta as alternativas se a primeira não acordou
      for (var a = 1; decisao.tipo === "ignorar" && a < resultado.length; a++)
        decisao = detectar(resultado[a].transcript, acordado);
      if (decisao.tipo === "acordou") {
        acordado = true; porEstado("ouvindo"); legenda("");
        clearTimeout(prazoAcordado);
        prazoAcordado = setTimeout(function () {
          acordado = false;
          if (!ocupado) porEstado("esperando");
        }, 15000);
      } else if (decisao.tipo === "comando") {
        clearTimeout(prazoAcordado);
        executar(decisao.comando);
      }
    }
  };
  rec.onerror = function (ev) {
    if (ev.error === "not-allowed" || ev.error === "service-not-allowed") {
      legenda("Microfone bloqueado, senhor. Permita o microfone no cadeado da barra de endereço e recarregue.");
      porEstado("reconectando");
      document.getElementById("digitar").style.display = "flex";
      return;
    }
    falhasSeguidas++;
  };
  rec.onend = function () {
    escutando = false;
    if (!ocupado) { porEstado("reconectando"); agendarReligada(); }
  };
}

/* nível real do microfone pras barras */
function ligarMedidor() {
  if (!navigator.mediaDevices || !navigator.mediaDevices.getUserMedia) return;
  navigator.mediaDevices.getUserMedia({ audio: {
      echoCancellation: true, noiseSuppression: true } })
    .then(function (stream) {
      var ac = new (window.AudioContext || window.webkitAudioContext)();
      var fonte = ac.createMediaStreamSource(stream);
      var analisador = ac.createAnalyser(); analisador.fftSize = 512;
      fonte.connect(analisador);
      var dados = new Uint8Array(analisador.frequencyBinCount);
      (function medir() {
        analisador.getByteTimeDomainData(dados);
        var soma = 0;
        for (var i = 0; i < dados.length; i++) {
          var v = (dados[i] - 128) / 128; soma += v * v;
        }
        nivelMic = Math.min(1, Math.sqrt(soma / dados.length) * 4);
        requestAnimationFrame(medir);
      })();
    })
    .catch(function () { /* sem medidor, a escuta segue */ });
}

document.getElementById("btnAtivar").onclick = function () {
  mostrar("telaAtivar", false);
  if (document.documentElement.requestFullscreen)
    document.documentElement.requestFullscreen().catch(function () {});
  if (!Reconhecedor) {
    document.getElementById("digitar").style.display = "flex";
    legenda("Este navegador não ouve voz, senhor. Use o Chrome ou digite o comando.");
    porEstado("esperando");
    return;
  }
  prepararReconhecedor();
  ligarMedidor();
  ligarEscuta();
  falar("Pois não, senhor. Estou ouvindo.", function () {
    porEstado("esperando"); ligarEscuta();
  });
};
if (!Reconhecedor) mostrar("avisoSemVoz", true);
canvas.onclick = function () {
  if (!document.fullscreenElement && document.documentElement.requestFullscreen)
    document.documentElement.requestFullscreen().catch(function () {});
};
porEstado("esperando");
</script>
</body>
</html>
'''

def _instalacao_status():
    try:
        return (HERE / "instalacao-status.txt").read_text(
            encoding="utf-8").strip()[-200:]
    except OSError:
        return ""


def listener_status():
    """Ouvinte nativo do PC (v30): lê o status que ele grava ao
    lado do servidor. Sem arquivo ou velho = não está ouvindo."""
    try:
        dados = json.loads((HERE / "ouvinte-status.json").read_text(
            encoding="utf-8"))
        fresco = time.time() - float(dados.get("atualizado", 0)) < 120
        return {"ouvindo": bool(dados.get("ouvindo")) and fresco,
                "versao": str(dados.get("versao", "?")),
                "instalacao": _instalacao_status(),
                "erro": dados.get("erro", "") if fresco else "sem sinal",
                "mic_pico_db": dados.get("mic_pico_db"),
                "mic_ruido_db": dados.get("mic_ruido_db"),
                "mic_ganho": dados.get("mic_ganho"),
                "microfone": dados.get("microfone", "")}
    except (OSError, ValueError, TypeError):
        return {"ouvindo": False, "erro": "ouvinte não instalado (arquivo 7)"}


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
        if path in ("/painel", "/painel.html"):
            # Página pública do painel, sem nenhum segredo dentro:
            # o token é digitado nela e fica só no navegador do dono.
            body = PANEL_HTML.encode("utf-8")
            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.send_header("Cache-Control", "no-store")
            self.send_header("X-Content-Type-Options", "nosniff")
            self.end_headers()
            self.wfile.write(body)
            return
        if path == "/health":
            snap = agents_snapshot()
            return self._send(200, {"ok": True, "agent": "jarvis",
                                    "version": VERSION,
                                    "server_version": SERVER_VERSION,
                                    "agents_running": snap["running"],
                                    "agents_queued": snap["queued"],
                                    "local_brain": local_brain_status(),
                                    "voz": VOICE_PROFILES[current_voice_profile()]["rotulo"],
                "voz_perfil": current_voice_profile(),
                                    "ouvinte_pc": listener_status(),
                                    "consumo": {
                                        "servidor_ram_mb": round(
                                            _rss_bytes() / 1e6),
                                        "ram_livre_gb": round(
                                            _ram_total_livre()[1] / 1e9,
                                            1),
                                        "ram_total_gb": round(
                                            _ram_total_livre()[0] / 1e9,
                                            1),
                                    },
                                    "servidores": snap["servidores"],
                                    "auto_update": auto_update_enabled(),
                                    "skills": SKILLS})
        if path == "/status":
            if not self._authorized():
                return self._send(401, {"error": "unauthorized"})
            snap = agents_snapshot()
            return self._send(200, {
                "ok": True, "agent": "jarvis",
                "version": VERSION, "server_version": SERVER_VERSION,
                "voz": VOICE_PROFILES[current_voice_profile()]["rotulo"],
                "voz_perfil": current_voice_profile(), "local_brain": local_brain_status(),
                "agents_running": snap["running"],
                "agents_queued": snap["queued"],
                "uptime_s": int(time.monotonic() - STARTED_AT),
                "servidores": snap["servidores"],
                "auto_update": update_status(),
                "skills": SKILLS})
        if path == "/avisos":
            if not self._authorized():
                return self._send(401, {"error": "unauthorized"})
            return self._send(200, {"avisos": drain_avisos()})
        if path == "/agents":
            if not self._authorized():
                return self._send(401, {"error": "unauthorized"})
            return self._send(200, agents_snapshot())
        if path == "/memory":
            if not self._authorized():
                return self._send(401, {"error": "unauthorized"})
            with LOCK:
                return self._send(200, load_memory())
        if path == "/sync":
            if not self._authorized():
                return self._send(401, {"error": "unauthorized"})
            backup = load_backup()
            return self._send(200, {
                "ok": True, "version": VERSION, "sync": load_sync(),
                "backup": {"exists": bool(backup),
                           "created_at": backup.get("created_at", 0)}})
        return self._send(404, {"error": "not found"})

    def do_POST(self):
        path = self.path.split("?")[0]
        if path not in ("/ask", "/ask-stream", "/cancel-agents", "/voz",
                        "/voz-perfil", "/sync", "/backup", "/restore"):
            return self._send(404, {"error": "not found"})
        if not self._authorized():
            return self._send(401, {"error": "unauthorized"})
        try:
            length = int(self.headers.get("Content-Length", "0"))
            payload = json.loads(self.rfile.read(length).decode() or "{}")
        except Exception:
            return self._send(400, {"error": "bad json"})
        if path == "/sync":
            data, err = sync_push(payload.get("settings"),
                                  int(payload.get("updated_at") or 0),
                                  payload.get("device", ""))
            if data is None:
                return self._send(400, {"error": err})
            return self._send(200, {"ok": True, "sync": data,
                                    "note": err or "sincronizado"})
        if path == "/backup":
            backup = make_backup(reason="pedido por voz")
            return self._send(200, {"ok": True,
                                    "created_at": backup["created_at"]})
        if path == "/restore":
            result, err = restore_backup()
            if result is None:
                return self._send(404, {"error": err})
            return self._send(200, {"ok": True, **result})
        if path == "/voz-perfil":
            pid = str(payload.get("perfil") or "").strip()
            if not set_voice_profile(pid):
                return self._send(400, {"error": "perfil desconhecido"})
            return self._send(200, {"ok": True, "voz_perfil": pid,
                                    "rotulo": VOICE_PROFILES[pid]["rotulo"]})
        if path == "/voz":
            text = str(payload.get("text") or payload.get("texto")
                       or "").strip()
            if not text:
                return self._send(400, {"error": "empty text"})
            if len(text) > VOICE_MAX_CHARS:
                return self._send(400, {
                    "error": f"texto longo demais (máx {VOICE_MAX_CHARS})"})
            try:
                audio, source = voice_mp3(text, str(payload.get("perfil") or "") or None)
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
        if path == "/ask-stream":
            # NDJSON em fluxo: cada linha sai assim que o pedaço
            # fecha, pra voz começar na primeira frase.
            self.send_response(200)
            self.send_header("Content-Type",
                             "application/x-ndjson; charset=utf-8")
            self.send_header("Cache-Control", "no-store")
            self.end_headers()
            try:
                for item in ask_stream(text,
                                       str(payload.get("context", ""))):
                    line = json.dumps(item, ensure_ascii=False) + "\n"
                    self.wfile.write(line.encode("utf-8"))
                    self.wfile.flush()
            except (BrokenPipeError, ConnectionResetError):
                pass
            return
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
