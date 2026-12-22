#!/usr/bin/env python3
"""
ULTRON v3 — recriado do zero a pedido do Lu (2026-12-22).

Simples de proposito, depois de dois dias de cabeca quente:
UM arquivo so no notebook faz tudo — ouve em segundo plano,
pensa na nuvem, fala na voz do filme e serve o painel.
Sem servidor+ouvinte separados, sem modelo pesado de 500 MB,
sem versao desencontrada: um numero de versao, um arquivo.

Como ouve: modelo leve offline em portugues (Vosk small, ~31 MB,
baixado uma vez). "Ultron" nao existe no vocabulario dele; ele
transcreve "outro" — medido com audio real, ate em volume baixo.
O detector acorda com "outro" no comeco + comando, ou sozinho,
e ignora "outro dia", "outro lado" e conversa comum.
Depois de acordar, conversa continua por 45 s sem repetir o nome,
igual uma ligacao. So age depois de ouvir o nome.

Cerebro: comandos locais na hora (hora, versao, notas, conta);
pergunta livre vai pra cascata gratuita sem chave (OVH rodando
modelos, Grex, Kilo, TokenZero, Pollinations, LLM7) com cooldown
por provedor e cache: um limite nao derruba o cerebro.
Voz: Edge neural Antonio grave (filme), catalogo por voz.
Seguranca: mensagem/ligacao/dinheiro so prepara e pede o sim dele;
nada de resposta pronta em prova; token local protege /ask e /voz.
"""
import array
import base64
import hashlib
import json
import math
import os
import queue
import re
import secrets
import socket
import ssl
import subprocess
import sys
import threading
import time
import unicodedata
import http.client
import urllib.parse
import urllib.request
import uuid
import zipfile
from datetime import datetime, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

VERSION = "3"
HERE = Path(__file__).resolve().parent
PORT = int(os.environ.get("ULTRON_PORT", "8777"))
MODELO_DIR = HERE / "modelo-voz"
MODELO_NOME = "vosk-model-small-pt-0.3"
MODELO_URL = f"https://alphacephei.com/vosk/models/{MODELO_NOME}.zip"
LOG_FILE = HERE / "ultron-log.txt"
STATUS_FILE = HERE / "ultron-status.json"
MEM_FILE = HERE / "ultron-memoria.json"
TOKEN_FILE = HERE / "token.txt"
UPDATE_URL = ("https://raw.githubusercontent.com/wxzbuenoo/ARTEFAM"
              "/main/ultron/ultron.py")
JANELA_CONVERSA = 45


def log(msg):
    linha = f"[{time.strftime('%d/%m %H:%M:%S')}] {msg}"
    print(linha, flush=True)
    try:
        if LOG_FILE.exists() and LOG_FILE.stat().st_size > 300_000:
            LOG_FILE.replace(HERE / "ultron-log.1.txt")
        with LOG_FILE.open("a", encoding="utf-8") as fh:
            fh.write(linha + "\n")
    except OSError:
        pass


def token():
    try:
        t = TOKEN_FILE.read_text(encoding="utf-8").strip()
        if t:
            return t
    except OSError:
        pass
    t = secrets.token_urlsafe(24)
    try:
        TOKEN_FILE.write_text(t, encoding="utf-8")
    except OSError:
        pass
    return t


# ------------------------------------------------------------ estado
ESTADO = {"estado": "esperando", "desde": int(time.time()),
          "microfone": "", "pico_db": -90.0, "pico_atual_db": -90.0,
          "pico_janela_db": -90.0, "ruido_db": -90.0, "ganho": 1.0,
          "ultimo_texto": "", "ultima_resposta": "", "fim_fala": 0.0,
          "erro": ""}
TENTATIVAS = []


def registrar(texto, decisao):
    TENTATIVAS.append({"hora": time.strftime("%H:%M:%S"),
                       "texto": texto[:120], "decisao": decisao,
                       "pico_db": round(ESTADO["pico_janela_db"], 1),
                       "ganho": round(ESTADO["ganho"], 1)})
    del TENTATIVAS[:-12]
    gravar_status()


def gravar_status():
    try:
        STATUS_FILE.write_text(json.dumps({
            "versao": VERSION, "estado": ESTADO["estado"],
            "atualizado": int(time.time()),
            "microfone": ESTADO["microfone"],
            "mic_pico_db": round(ESTADO["pico_db"], 1),
            "mic_ganho": round(ESTADO["ganho"], 2),
            "ultimo_texto": ESTADO["ultimo_texto"],
            "tentativas": list(TENTATIVAS), "erro": ESTADO["erro"],
        }), encoding="utf-8")
    except OSError:
        pass


def por_estado(estado):
    if ESTADO["estado"] != estado:
        ESTADO["estado"] = estado
        ESTADO["desde"] = int(time.time())
    gravar_status()


def normalizar(s):
    s = unicodedata.normalize("NFD", (s or "").lower())
    s = "".join(c for c in s if unicodedata.category(c) != "Mn")
    return re.sub(r"\s+", " ", re.sub(r"[^a-z0-9 ]", " ", s)).strip()


# ------------------------------------------------------------ memoria
_lock = threading.Lock()


def memoria():
    try:
        d = json.loads(MEM_FILE.read_text(encoding="utf-8"))
        if isinstance(d, dict):
            d.setdefault("fatos", [])
            d.setdefault("historico", [])
            d.setdefault("notas", [])
            d.setdefault("cache", {})
            return d
    except (OSError, ValueError):
        pass
    return {"fatos": [], "historico": [], "notas": [], "cache": {}}


def salvar_memoria(d):
    try:
        MEM_FILE.write_text(json.dumps(d, ensure_ascii=False),
                            encoding="utf-8")
    except OSError:
        pass


# ------------------------------------------------------------ detector
# "Ultron" -> "outro" no modelo pequeno (medido). Variantes fortes
# acordam; "outro" so acorda sozinho ou com comando de verdade,
# nunca em "outro dia/lado/ano..." (conversa comum).
RE_FORTE = re.compile(
    r"^(ultron|utron|ultrons|o trono|ultra|outrom|ultram|ultrao)"
    r"\b\s*(.*)$")
# Variantes fracas medidas no notebook ("o mundo", "o tron"): so
# acordam com comando plausivel depois, nunca sozinhas.
RE_FRACO = re.compile(r"^(o mundo|o tron|outron)\b\s*(.*)$")
RE_OUTRO = re.compile(r"^outro\b\s*(.*)$")
OUTRO_COMUM = ("dia", "lado", "ano", "mes", "lugar", "jeito", "nome",
               "numero", "telefone", "cliente", "movel", "quarto",
               "ponto", "canto", "bairro", "carro", "filme", "jogo")
COMANDO_INICIO = (
    "que horas", "qual", "quanto", "quantos", "quando", "onde",
    "quem", "como", "liga", "desliga", "abre", "fecha", "toca",
    "para", "pausa", "me lembra", "lembra", "anota", "cria",
    "mostra", "pesquisa", "calcula", "resumo", "orcamento",
    "revisao", "versao", "servidor", "status", "comandos", "voz",
    "quais", "testa", "usa", "manda", "prepara", "verifica",
    "conta", "explica", "traduz", "soma", "tira", "multiplica",
    "divide", "raiz", "me fala", "fala", "diz", "conta uma",
    "ta funcionando", "esta funcionando", "como esta", "quem e",
    "o que e", "me conta", "boa noite", "bom dia", "boa tarde")


def _comando_plausivel(resto):
    return any(resto == c or resto.startswith(c + " ")
               for c in COMANDO_INICIO)


def detectar(texto, acordado=False):
    """('ignorar'|'acordou'|'comando', comando)."""
    t = normalizar(texto)
    if not t:
        return ("ignorar", "")
    m = RE_FORTE.match(t)
    if m:
        resto = m.group(2).strip()
        return ("comando", resto) if len(resto) >= 2 else ("acordou", "")
    m = RE_FRACO.match(t)
    if m:
        resto = m.group(2).strip()
        if resto and _comando_plausivel(resto):
            return ("comando", resto)
        return ("ignorar", "")
    m = RE_OUTRO.match(t)
    if m:
        resto = m.group(1).strip()
        if not resto:
            return ("acordou", "")
        if resto.split()[0] in OUTRO_COMUM:
            return ("ignorar", "")
        if _comando_plausivel(resto):
            return ("comando", resto)
        return ("ignorar", "")
    if acordado:
        return ("comando", t)
    return ("ignorar", "")


# ------------------------------------------------------------ cerebro
SISTEMA = (
    "Voce e o ULTRON, assistente pessoal do Lu, da Artefam Moveis "
    "Planejados (marcenaria em Varzea Paulista/Jundiai). Chama ele "
    "de 'senhor'. Respostas CURTAS e diretas, 1-2 frases, em "
    "portugues brasileiro, sem enrolacao e sem repetir a pergunta. "
    "Nunca inventa fato, preco ou horario. Mensagem, ligacao e "
    "dinheiro: so prepara e pede a autorizacao dele, nunca envia "
    "nem paga sozinho. Financeiro: explica e simula, nunca "
    "recomenda comprar/vender nem preve mercado. Prova/teste da "
    "escola: nao da resposta pronta durante a prova; oferece "
    "ajudar a estudar antes, passo a passo.")


def _encurtar(texto, limite=320):
    t = re.sub(r"\s+", " ", (texto or "")).strip()
    if len(t) <= limite:
        return t
    corte = t[:limite]
    for sep in (". ", "! ", "? "):
        i = corte.rfind(sep)
        if i > 60:
            return corte[:i + 1]
    return corte.rsplit(" ", 1)[0] + "."


def _post_json(url, body, timeout=25):
    req = urllib.request.Request(
        url, data=json.dumps(body).encode(),
        headers={"Content-Type": "application/json",
                 "User-Agent": "ultron"})
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return json.loads(r.read().decode("utf-8", "replace"))


# Cascata gratuita sem chave/conta (Lu 22/12: "troca para outro
# que nao tem limite"). Nenhum provedor gratuito e infinito; a
# soma deles e: OVH 2 req/min POR MODELO (rodando 8 modelos =
# ~16/min no IP do notebook), Grex auto:free, Kilo 200/h por IP,
# TokenZero 10/h, Pollinations e LLM7 de reserva. Cooldown por
# provedor no 429/erro e cache de respostas: na pratica, sem
# limite pro uso por voz. Testado 22/12: Grex respondeu pt-BR
# curto (instavel, por isso retry+cascata); OVH/Kilo/LLM7 estavam
# no limite no IP compartilhado da VM, mas o notebook tem IP
# proprio.
_CEREBRO_COOLDOWN = {}
_CEREBRO_ULTIMO = {"provedor": "", "quando": 0}
_OVH_MODELOS = ("Meta-Llama-3_3-70B-Instruct", "gpt-oss-20b",
                "gpt-oss-120b", "Qwen3.5-9B",
                "Mistral-Small-3.2-24B-Instruct-2506",
                "Olala-v1.0-mini-7A1B")
_ovh_idx = [0]


def _extrair_texto(d):
    try:
        c = d["choices"][0]["message"]["content"]
    except Exception:
        return None
    if isinstance(c, list):
        c = " ".join(x.get("text", "") for x in c
                     if isinstance(x, dict))
    if isinstance(c, str) and c.strip():
        # tira raciocinio vazado de modelo thinking
        c = re.sub(r"<think>.*?</think>", "", c, flags=re.S)
        return _encurtar(c)
    return None


def _tentar(nome, url, body, headers=None, timeout=22, retry=0):
    if _CEREBRO_COOLDOWN.get(nome, 0) > time.time():
        return None
    for tentativa in range(retry + 1):
        try:
            req = urllib.request.Request(
                url, data=json.dumps(body).encode(),
                headers={"Content-Type": "application/json",
                         "User-Agent": "ultron", **(headers or {})})
            try:
                with urllib.request.urlopen(req,
                                            timeout=timeout) as r:
                    bruto = r.read()
            except http.client.IncompleteRead as inc:
                bruto = inc.partial or b""
            texto = _extrair_texto(
                json.loads(bruto.decode("utf-8", "replace")))
            if texto and re.search(
                    r"nao (e possivel|posso|tenho informac)",
                    normalizar(texto)):
                raise RuntimeError("recusa vazia do modelo")
            if texto:
                _CEREBRO_ULTIMO.update(provedor=nome,
                                       quando=int(time.time()))
                log(f"cerebro: {nome} respondeu.")
                return texto
            raise RuntimeError("resposta vazia")
        except Exception as exc:
            codigo = getattr(exc, "code", None)
            espera = 300 if codigo == 429 else 45
            _CEREBRO_COOLDOWN[nome] = time.time() + espera
            log(f"cerebro {nome} falhou ({exc}); cooldown {espera}s.")
            if tentativa < retry:
                time.sleep(1.5)
                _CEREBRO_COOLDOWN.pop(nome, None)
    return None


def cerebro_nuvem(pergunta, mem):
    chave = normalizar(pergunta)
    cache = mem.get("cache") or {}
    if chave in cache and time.time() - cache[chave][0] < 86400:
        _CEREBRO_ULTIMO.update(provedor="cache",
                               quando=int(time.time()))
        return cache[chave][1]
    fatos = "; ".join(mem["fatos"][-10:])
    sistema = SISTEMA + (f" Fatos guardados: {fatos}." if fatos else "")
    msgs = [{"role": "system", "content": sistema}]
    for papel, conteudo in mem["historico"][-6:]:
        msgs.append({"role": papel, "content": conteudo})
    msgs.append({"role": "user", "content": pergunta})
    rotas = []
    # 1) OVH: roda os modelos pra multiplicar o limite por modelo
    for i in range(len(_OVH_MODELOS)):
        modelo = _OVH_MODELOS[(_ovh_idx[0] + i) % len(_OVH_MODELOS)]
        rotas.append((f"OVH {modelo}",
                      "https://oai.endpoints.kepler.ai.cloud.ovh.net"
                      "/v1/chat/completions",
                      {"model": modelo, "messages": msgs,
                       "max_tokens": 180, "temperature": 0.4},
                      None, 22, 0))
    _ovh_idx[0] = (_ovh_idx[0] + 1) % len(_OVH_MODELOS)
    # 2) Grex auto:free (instavel: 1 retry)
    rotas.append(("Grex", "https://www.grexlabs.in/api/v1/chat/"
                  "completions",
                  {"model": "auto:free", "messages": msgs,
                   "max_tokens": 180, "temperature": 0.4},
                  None, 25, 1))
    # 3) Kilo gratuito
    for modelo in ("kilo-auto/free",
                   "nvidia/nemotron-3-nano-omni-30b-a3b-reasoning:free",
                   "liquid/lfm-3-1.7b:free"):
        rotas.append((f"Kilo {modelo}",
                      "https://ai-gateway.kilo.ai/api/v1/chat/"
                      "completions",
                      {"model": modelo, "messages": msgs,
                       "max_tokens": 180}, None, 20, 0))
    # 4) TokenZero sandbox, 5) Pollinations, 6) LLM7
    rotas.append(("TokenZero",
                  "https://tokenzero.sh/sandbox/v1/chat/completions",
                  {"model": "openrouter/free", "messages": msgs,
                   "max_tokens": 180}, None, 25, 0))
    rotas.append(("Pollinations",
                  "https://text.pollinations.ai/openai",
                  {"model": "openai-fast", "messages": msgs},
                  None, 25, 0))
    rotas.append(("LLM7", "https://api.llm7.io/v1/chat/completions",
                  {"model": "default", "messages": msgs},
                  {"Authorization": "Bearer unused"}, 20, 0))
    for nome, url, body, headers, timeout, retry in rotas:
        texto = _tentar(nome, url, body, headers, timeout, retry)
        if texto:
            with _lock:
                m2 = memoria()
                m2.setdefault("cache", {})[chave] = [int(time.time()),
                                                    texto]
                # cache enxuto: ultimas 200 perguntas
                if len(m2["cache"]) > 200:
                    for k in list(m2["cache"])[:-200]:
                        del m2["cache"][k]
                salvar_memoria(m2)
            return texto
    return None


def _conta(t):
    """Calculadora segura: so numeros e + - * / ( )."""
    expr = t
    for a, b in (("mais", "+"), ("menos", "-"), ("vezes", "*"),
                 ("dividido por", "/"), ("dividido", "/"),
                 ("por cento de", "/100*"), (",", ".")):
        expr = expr.replace(a, b)
    expr = re.sub(r"[^0-9+\-*/(). ]", "", expr).strip()
    if not re.fullmatch(r"[0-9+\-*/(). ]+", expr or "") or \
            not any(c.isdigit() for c in expr):
        return None
    try:
        valor = eval(expr, {"__builtins__": {}}, {})  # so aritmetica
    except Exception:
        return None
    if isinstance(valor, float) and valor.is_integer():
        valor = int(valor)
    return valor


def responder(comando):
    """Comando (ja sem o nome) -> dict {reply, voz_preview?}."""
    t = normalizar(comando)
    mem = memoria()
    # catalogo de vozes (mantido do que ja funcionava)
    cat = voice_catalog_command(t)
    if cat:
        return cat
    pid = voice_profile_from_command(t)
    if pid and "voz" in t:
        set_voice_profile(pid)
        return {"reply": f"Pronto, senhor. Agora falo na "
                         f"{VOICE_PROFILES[pid]['rotulo']}."}
    if t in ("que horas sao", "que horas", "horas", "hora"):
        return {"reply": "Sao " + datetime.now().strftime("%H:%M")
                + ", senhor."}
    if "que dia" in t or t == "data":
        return {"reply": datetime.now().strftime(
            "Hoje e %d/%m/%Y, senhor.")}
    if t in ("versao", "qual versao", "qual e a versao", "servidor",
             "status", "revisao", "revisao completa"):
        return {"reply": f"Ultron versao {VERSION}, senhor. "
                         f"Microfone {ESTADO['microfone'] or '?'}, "
                         f"pico {ESTADO['pico_db']:.0f} dB, "
                         f"estado {ESTADO['estado']}."}
    if t in ("comandos", "o que voce faz", "ajuda"):
        return {"reply": "Fala Ultron e o pedido, senhor: horas, "
                         "conta, anota, lembra, quais vozes voce tem, "
                         "ou qualquer pergunta. Depois de responder, "
                         "pode emendar sem repetir meu nome."}
    m = re.match(r"^(?:lembra que|guarda que|anota que)\s+(.+)$", t)
    if m:
        with _lock:
            mem["fatos"].append(m.group(1))
            salvar_memoria(mem)
        return {"reply": "Guardado, senhor."}
    m = re.match(r"^(?:anota|nota)\s+(.+)$", t)
    if m:
        with _lock:
            mem["notas"].append(m.group(1))
            salvar_memoria(mem)
        return {"reply": "Anotado, senhor."}
    if t in ("notas", "minhas notas", "mostra as notas"):
        return {"reply": ("Notas, senhor: " + "; ".join(mem["notas"][-5:])
                          if mem["notas"] else "Nenhuma nota, senhor.")}
    if re.search(r"\b(prova|teste|exame)\b", t) and \
            re.search(r"\b(resposta|responde|quanto|qual|calcula)\b", t):
        return {"reply": "Durante a prova eu nao passo resposta, "
                         "senhor. Antes dela, estudo com voce passo "
                         "a passo."}
    if re.search(r"\b(manda|envia|responde|liga|paga|pix|transfere)\b",
                 t) and re.search(
                     r"\b(mensagem|whatsapp|cliente|mae|pix|dinheiro|"
                     r"conta|boleto)\b", t):
        return {"reply": "Preparo pra voce, senhor, mas enviar, ligar "
                         "ou pagar so com o seu sim na hora. Me passa "
                         "o texto ou o nome exato."}
    if any(t.startswith(p) for p in ("calcula", "quanto e", "quanto da",
                                     "soma", "conta")) or \
            re.search(r"\d\s*(mais|menos|vezes|dividido)\s*\d", t):
        valor = _conta(t)
        if valor is not None:
            return {"reply": f"Da {valor}, senhor."}
    faq = {
        "quem e voce": "Sou o Ultron, senhor, seu assistente aqui "
                       "na Artefam. Fico ouvindo em segundo plano.",
        "ta funcionando": "Estou, senhor. Ouvindo e pronto.",
        "esta funcionando": "Estou, senhor. Ouvindo e pronto.",
        "como esta": "Funcionando, senhor. Pode mandar.",
        "capital do brasil": "Brasilia, senhor.",
        "qual a capital do brasil": "Brasilia, senhor.",
        "o que e mdf": "MDF e chapa de fibra de madeira prensada, "
                       "senhor, base dos moveis planejados.",
        "obrigado": "As ordens, senhor.",
        "valeu": "As ordens, senhor.",
        "bom dia": "Bom dia, senhor.",
        "boa tarde": "Boa tarde, senhor.",
        "boa noite": "Boa noite, senhor.",
        "conta uma piada": "Por que o marceneiro nao briga, senhor? "
                           "Porque ele sempre acha um jeito de "
                           "encaixar.",
    }
    if t in faq:
        return {"reply": faq[t]}
    resposta = cerebro_nuvem(comando, mem)
    if not resposta:
        return {"reply": "Todos os cerebros gratuitos falharam agora, "
                         "senhor. Tenta de novo em instantes; hora, "
                         "conta e notas funcionam sem ele."}
    with _lock:
        mem = memoria()
        mem["historico"] = (mem["historico"] +
                            [["user", comando],
                             ["assistant", resposta]])[-12:]
        salvar_memoria(mem)
    return {"reply": resposta}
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
    if re.search(r"\bvoz (do filme|ultron|padrao)\b", t) or \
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


# ------------------------------------------------------------ boca
def falar(texto, perfil=None):
    ESTADO["ultima_resposta"] = texto
    por_estado("falando")
    try:
        mp3, _origem = voice_mp3(texto, perfil)
    except Exception as exc:
        log(f"voz neural falhou ({exc}); voz do Windows.")
        if sys.platform.startswith("win"):
            ps = ("Add-Type -AssemblyName System.Speech; "
                  "$v = New-Object "
                  "System.Speech.Synthesis.SpeechSynthesizer; "
                  "$v.Speak([Console]::In.ReadToEnd())")
            subprocess.run(["powershell", "-NoProfile", "-Command", ps],
                           input=texto, text=True, timeout=60,
                           check=False)
        ESTADO["fim_fala"] = time.time()
        return
    arquivo = HERE / "ultron-fala.mp3"
    arquivo.write_bytes(mp3)
    if sys.platform.startswith("win"):
        import ctypes
        winmm = ctypes.windll.winmm
        alias = "ultronfala"
        winmm.mciSendStringW(
            f'open "{arquivo}" type mpegvideo alias {alias}',
            None, 0, None)
        try:
            winmm.mciSendStringW(f"play {alias} wait", None, 0, None)
        finally:
            winmm.mciSendStringW(f"close {alias}", None, 0, None)
    else:
        subprocess.run(["ffplay", "-nodisp", "-autoexit", "-loglevel",
                        "quiet", str(arquivo)], check=False)
    ESTADO["fim_fala"] = time.time()


# ------------------------------------------------------------ ouvido
class Ganho:
    """Voz normal de longe sem gritar: sobe fala quieta ate o nivel
    que o modelo entende, segura grito com limitador macio."""
    ALVO_RMS = 3200.0
    MAX = 32.0

    def __init__(self):
        self.ganho = 8.0
        self.ruido = 60.0
        self._pi = 0.0
        self._po = 0.0

    def processar(self, bloco):
        a = array.array("h")
        a.frombytes(bloco[:len(bloco) - len(bloco) % 2])
        if not a:
            return bloco
        f = array.array("h", bytes(2 * len(a)))
        for i, x in enumerate(a):
            y = 0.965 * (self._po + x - self._pi)
            self._pi, self._po = float(x), y
            f[i] = max(-32768, min(32767, int(y)))
        rms = math.sqrt(sum(v * v for v in f) / len(f))
        pico = max(abs(v) for v in f) or 1
        if rms < self.ruido * 1.6:
            self.ruido = 0.97 * self.ruido + 0.03 * max(rms, 1.0)
        pico_db = 20 * math.log10(pico / 32768)
        ESTADO["pico_atual_db"] = pico_db
        ESTADO["pico_db"] = max(ESTADO["pico_db"] - 0.02, pico_db)
        ESTADO["pico_janela_db"] = max(ESTADO["pico_janela_db"], pico_db)
        ESTADO["ruido_db"] = 20 * math.log10(max(self.ruido, 1) / 32768)
        if rms > max(self.ruido * 1.8, 55.0):
            desejado = max(0.25, min(self.MAX, self.ALVO_RMS / rms))
            passo = 0.6 if desejado > self.ganho else 0.12
            self.ganho += (desejado - self.ganho) * passo
        ESTADO["ganho"] = self.ganho
        saida = array.array("h", bytes(2 * len(f)))
        for i, v in enumerate(f):
            x = v * self.ganho
            if x > 24000:
                x = 24000 + (x - 24000) * 0.18
            elif x < -24000:
                x = -24000 + (x + 24000) * 0.18
            saida[i] = max(-32768, min(32767, int(x)))
        return saida.tobytes()


def modelo_pronto():
    d = MODELO_DIR / MODELO_NOME
    return (d / "final.mdl").exists() and (d / "mfcc.conf").exists()


def garantir_modelo():
    if modelo_pronto():
        return
    MODELO_DIR.mkdir(exist_ok=True)
    destino = MODELO_DIR / f"{MODELO_NOME}.zip"
    for tentativa in (1, 2, 3):
        try:
            log(f"baixando modelo de voz offline (~31 MB, "
                f"tentativa {tentativa}/3)...")
            req = urllib.request.Request(
                MODELO_URL, headers={"User-Agent": "ultron"})
            baixado = 0
            with urllib.request.urlopen(req, timeout=60) as r, \
                    destino.open("wb") as fh:
                while True:
                    bloco = r.read(1 << 20)
                    if not bloco:
                        break
                    fh.write(bloco)
                    baixado += len(bloco)
            with zipfile.ZipFile(destino) as zf:
                for nome in zf.namelist():
                    alvo = (MODELO_DIR / nome).resolve()
                    if not str(alvo).startswith(
                            str(MODELO_DIR.resolve())):
                        raise RuntimeError("zip com caminho estranho")
                zf.extractall(MODELO_DIR)
            destino.unlink(missing_ok=True)
            if modelo_pronto():
                log("modelo de voz pronto.")
                return
            raise RuntimeError("modelo incompleto")
        except Exception as exc:
            log(f"baixar modelo falhou ({exc}).")
            destino.unlink(missing_ok=True)
            time.sleep(5)
    raise RuntimeError("nao baixou o modelo de voz; confira a internet")


def _medir_mic(sd, indice, segundos=1.2):
    try:
        with sd.RawInputStream(samplerate=16000, blocksize=1600,
                               dtype="int16", channels=1,
                               device=indice) as stream:
            pico = 0
            for _ in range(int(segundos * 10)):
                bloco, _ov = stream.read(1600)
                a = array.array("h")
                a.frombytes(bytes(bloco))
                if a:
                    pico = max(pico, max(abs(v) for v in a))
            return 20 * math.log10(max(pico, 1) / 32768)
    except Exception as exc:
        log(f"microfone {indice} nao abriu: {exc}")
        return -90.0


def escolher_mic(sd):
    try:
        dispositivos = sd.query_devices()
        padrao = sd.default.device[0]
    except Exception:
        return None, "padrao do Windows"
    candidatos = []
    for i, d in enumerate(dispositivos):
        if d.get("max_input_channels", 0) < 1:
            continue
        nome = (d.get("name") or "").lower()
        if any(x in nome for x in ("stereo mix", "mixagem", "virtual",
                                   "cable", "voicemeeter")):
            continue
        pontos = 3 if any(x in nome for x in
                          ("microphone", "microfone", "mic",
                           "headset", "fone")) else 0
        if i == padrao:
            pontos += 2
        candidatos.append((pontos, i, d.get("name") or str(i)))
    if not candidatos:
        return None, "padrao do Windows"
    candidatos.sort(reverse=True)
    melhor = None
    for _p, i, nome in candidatos[:6]:
        pico = _medir_mic(sd, i)
        log(f"microfone testado: {nome} pico {pico:.0f} dB")
        if melhor is None or pico > melhor[0]:
            melhor = (pico, i, nome)
    if melhor and melhor[0] > -70:
        return melhor[1], melhor[2]
    log("ATENCAO: nenhum microfone com sinal. Confira Privacidade "
        "> Microfone no Windows. Retesto sozinho.")
    return candidatos[0][1], candidatos[0][2]


class Ouvido:
    def __init__(self):
        self.fila = queue.Queue(maxsize=600)
        self.acordado_ate = 0.0

    def descartar_eco(self):
        limite = ESTADO["fim_fala"] + 0.35
        guardar = []
        while not self.fila.empty():
            item = self.fila.get_nowait()
            if item[0] > limite:
                guardar.append(item)
        for item in guardar:
            self.fila.put_nowait(item)

    def processar(self, texto):
        ESTADO["ultimo_texto"] = texto
        acordado = time.time() < self.acordado_ate
        tipo, comando = detectar(texto, acordado)
        t_norm = normalizar(texto)
        resp = normalizar(ESTADO["ultima_resposta"])
        if resp and t_norm and (t_norm in resp or
                                resp.startswith(t_norm)) and \
                time.time() - ESTADO["fim_fala"] < 10:
            registrar(texto, "ignorado (eco)")
            return
        registrar(texto, tipo + (f": {comando}" if comando else ""))
        log(f"ouvi: {texto!r} -> {tipo}"
            + (f" comando={comando!r}" if comando else ""))
        if tipo == "ignorar":
            return
        if tipo == "acordou":
            falar("Pois nao, senhor.")
            self.descartar_eco()
            self.acordado_ate = time.time() + JANELA_CONVERSA
            por_estado("ouvindo")
            return
        if len(comando.strip()) < 3 or comando.strip() in (
                "senhor", "entendido", "ta", "sim", "nao"):
            falar("Nao ouvi direito, senhor. Repete pra mim?")
            self.descartar_eco()
            self.acordado_ate = time.time() + JANELA_CONVERSA
            por_estado("ouvindo")
            return
        por_estado("pensando")
        t0 = time.time()
        try:
            r = responder(comando)
            falar(r["reply"], r.get("voz_preview"))
            log(f"respondi em {time.time() - t0:.1f}s: {r['reply']!r}")
        except Exception as exc:
            log(f"nao consegui responder ({exc}).")
            ESTADO["erro"] = str(exc)
        self.descartar_eco()
        # janela conta DEPOIS da resposta: conversa continua
        self.acordado_ate = time.time() + JANELA_CONVERSA
        por_estado("ouvindo")

    def ouvir(self):
        import sounddevice as sd
        from vosk import KaldiRecognizer, Model, SetLogLevel
        SetLogLevel(-1)
        modelo = Model(str(MODELO_DIR / MODELO_NOME))
        gramatica = json.dumps(
            ["outro", "o trono", "ultra", "utron", "[unk]"],
            ensure_ascii=False)
        rec = KaldiRecognizer(modelo, 16000)
        rec_wake = KaldiRecognizer(modelo, 16000, gramatica)
        ganho = Ganho()
        dispositivo, nome = escolher_mic(sd)
        ESTADO["microfone"] = nome
        log(f"ouvindo em segundo plano pelo microfone: {nome}. "
            "So ajo depois de ouvir ULTRON, em voz normal.")
        por_estado("esperando")

        def callback(indata, frames, tempo, estado_audio):
            try:
                self.fila.put_nowait((time.time(), bytes(indata)))
            except queue.Full:
                pass

        ultimo_status = time.time()
        ultimo_log = time.time()
        ultimo_sinal = time.time()
        parcial_atual = ""
        parcial_desde = time.time()
        with sd.RawInputStream(samplerate=16000, blocksize=1600,
                               dtype="int16", channels=1,
                               device=dispositivo, callback=callback):
            while True:
                try:
                    _quando, bloco = self.fila.get(timeout=30)
                except queue.Empty:
                    gravar_status()
                    continue
                bloco = ganho.processar(bloco)
                agora = time.time()
                if ESTADO["pico_atual_db"] > -52:
                    ultimo_sinal = agora
                if agora - ultimo_status > 2:
                    ultimo_status = agora
                    if ESTADO["estado"] == "ouvindo" and \
                            agora >= self.acordado_ate:
                        ESTADO["estado"] = "esperando"
                    gravar_status()
                if agora - ultimo_log > 60:
                    ultimo_log = agora
                    log(f"nivel mic ({ESTADO['microfone']}): pico "
                        f"{ESTADO['pico_janela_db']:.0f} dB ganho "
                        f"x{ESTADO['ganho']:.1f} estado "
                        f"{ESTADO['estado']}")
                    ESTADO["pico_janela_db"] = -90.0
                if agora - ultimo_sinal > 90:
                    log("90 s sem sinal; retestando microfones.")
                    ESTADO["erro"] = "microfone sem sinal; retestando"
                    gravar_status()
                    return
                # nome em paralelo (gramatica restrita, sensivel)
                if rec_wake.AcceptWaveform(bloco):
                    tw = json.loads(rec_wake.Result()).get("text", "")
                else:
                    tw = json.loads(
                        rec_wake.PartialResult()).get("partial", "")
                tw = normalizar(tw)
                if tw and agora >= self.acordado_ate and \
                        ESTADO["pico_janela_db"] > -48 and \
                        tw.split()[0] in ("outro", "ultra", "utron") or \
                        (tw.startswith("o trono") and
                         agora >= self.acordado_ate):
                    self.acordado_ate = agora + JANELA_CONVERSA
                    registrar(tw, "acordou (nome)")
                    log(f"ouvi o nome ({tw}); esperando o comando.")
                    por_estado("ouvindo")
                if not rec.AcceptWaveform(bloco):
                    try:
                        parcial = json.loads(
                            rec.PartialResult()).get("partial", "")
                    except Exception:
                        parcial = ""
                    if parcial != parcial_atual:
                        parcial_atual = parcial
                        parcial_desde = agora
                    if parcial and agora >= self.acordado_ate:
                        tipo_p, _ = detectar(parcial, False)
                        if tipo_p in ("acordou", "comando"):
                            self.acordado_ate = agora + JANELA_CONVERSA
                            registrar(parcial, "acordou (parcial)")
                            por_estado("ouvindo")
                    # fim de frase rapido: parcial parado = terminou
                    if parcial_atual and agora < self.acordado_ate and \
                            agora - parcial_desde > 1.2 and \
                            ESTADO["pico_atual_db"] < -45:
                        texto = json.loads(
                            rec.FinalResult()).get("text", "").strip()
                        parcial_atual = ""
                        if texto:
                            self.processar(texto)
                            rec = KaldiRecognizer(modelo, 16000)
                            rec_wake = KaldiRecognizer(
                                modelo, 16000, gramatica)
                    continue
                texto = json.loads(rec.Result()).get("text", "").strip()
                parcial_atual = ""
                if texto:
                    self.processar(texto)
                    rec = KaldiRecognizer(modelo, 16000)
                    rec_wake = KaldiRecognizer(modelo, 16000, gramatica)


# ------------------------------------------------------------ painel
PAINEL = """<!DOCTYPE html><html lang="pt-BR"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>ULTRON</title><style>
body{margin:0;background:#000;color:#cfefff;font-family:system-ui;
overflow:hidden}canvas{position:fixed;inset:0}
#estado{position:fixed;left:0;right:0;bottom:64px;text-align:center;
font-size:20px;letter-spacing:.2em;text-transform:uppercase}
#relogio{position:fixed;top:28px;left:0;right:0;text-align:center;
font-size:34px;font-weight:200}
#legenda{position:fixed;left:0;right:0;bottom:28px;text-align:center;
opacity:.65;font-size:14px}</style></head><body>
<canvas id="ceu"></canvas><div id="relogio"></div>
<div id="estado">diga ULTRON</div><div id="legenda"></div>
<script>
var estado="esperando",nivel=0,nivelSuave=0;
var CORES={esperando:"#38bdf8",ouvindo:"#22d3ee",pensando:"#fbbf24",
falando:"#f87171"};
var ROTULOS={esperando:"diga ULTRON",ouvindo:"ouvindo, senhor",
pensando:"trabalhando",falando:""};
var cv=document.getElementById("ceu"),ctx=cv.getContext("2d");
function dim(){cv.width=innerWidth;cv.height=innerHeight}
addEventListener("resize",dim);dim();
function desenhar(t){
  var W=cv.width,H=cv.height,cx=W/2,cy=H/2,R=Math.min(W,H)*.21;
  nivelSuave+=(nivel-nivelSuave)*.25;
  var pulso=estado==="falando"?.55+.45*Math.abs(Math.sin(t/130))
    :estado==="ouvindo"?Math.min(1,.3+nivelSuave*1.4)
    :estado==="pensando"?.5+.3*Math.sin(t/220)
    :.45+.25*Math.sin(t/900);
  var cor=CORES[estado]||CORES.esperando;
  ctx.clearRect(0,0,W,H);
  var g=ctx.createRadialGradient(cx,cy,0,cx,cy,R*2.6);
  g.addColorStop(0,cor);g.addColorStop(.25,"rgba(20,60,90,.55)");
  g.addColorStop(1,"rgba(0,0,0,0)");ctx.fillStyle=g;
  ctx.beginPath();ctx.arc(cx,cy,R*2.6,0,7);ctx.fill();
  ctx.strokeStyle=cor;ctx.globalAlpha=.9;
  for(var i=0;i<3;i++){ctx.lineWidth=2+i;
    ctx.beginPath();ctx.arc(cx,cy,R*(1+i*.22),
      t/(900+i*500)+i,t/(900+i*500)+i+4.2);ctx.stroke()}
  ctx.globalAlpha=1;ctx.fillStyle="#fff";
  ctx.beginPath();ctx.arc(cx,cy,R*.34*(0.8+pulso*.45),0,7);ctx.fill();
  ctx.fillStyle=cor;
  ctx.beginPath();ctx.arc(cx,cy,R*.5*(0.8+pulso*.4),0,7);
  ctx.globalAlpha=.55;ctx.fill();ctx.globalAlpha=1;
  requestAnimationFrame(desenhar)}
requestAnimationFrame(desenhar);
function relogio(){var d=new Date();
  document.getElementById("relogio").textContent=
  d.toLocaleTimeString("pt-BR",{hour:"2-digit",minute:"2-digit"})}
relogio();setInterval(relogio,10000);
function conferir(){fetch("/health").then(function(r){return r.json()})
  .then(function(h){estado=h.estado||"esperando";
    nivel=Math.max(0,Math.min(1,((h.mic_pico_db||-90)+55)/45));
    var e=document.getElementById("estado");
    e.textContent=ROTULOS[estado]||"";e.style.color=CORES[estado];
    document.getElementById("legenda").textContent=
      h.ultimo_texto?("ouvi: "+h.ultimo_texto):""})
  .catch(function(){estado="esperando"})}
conferir();setInterval(conferir,700);
</script></body></html>"""


def health():
    return {"ok": True, "agent": "ultron", "version": int(VERSION),
            "versao": VERSION, "estado": ESTADO["estado"],
            "microfone": ESTADO["microfone"],
            "mic_pico_db": round(ESTADO["pico_db"], 1),
            "mic_ganho": round(ESTADO["ganho"], 2),
            "ultimo_texto": ESTADO["ultimo_texto"],
            "cerebro": dict(_CEREBRO_ULTIMO),
            "tentativas": list(TENTATIVAS), "erro": ESTADO["erro"]}


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *a):
        pass

    def _send(self, code, obj):
        body = json.dumps(obj, ensure_ascii=False).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def _auth(self):
        return secrets.compare_digest(
            self.headers.get("Authorization", ""), "Bearer " + token())

    def do_GET(self):
        path = self.path.split("?")[0]
        if path in ("/painel", "/panel", "/"):
            body = PAINEL.encode()
            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.send_header("Cache-Control", "no-store")
            self.end_headers()
            self.wfile.write(body)
        elif path == "/health":
            self._send(200, health())
        else:
            self._send(404, {"error": "not found"})

    def do_POST(self):
        path = self.path.split("?")[0]
        if path not in ("/ask", "/voz"):
            return self._send(404, {"error": "not found"})
        if not self._auth():
            return self._send(401, {"error": "unauthorized"})
        try:
            n = int(self.headers.get("Content-Length", 0))
            dados = json.loads(self.rfile.read(n).decode() or "{}")
        except Exception:
            return self._send(400, {"error": "json invalido"})
        if path == "/ask":
            texto = (dados.get("text") or "").strip()
            tipo, comando = detectar(texto, acordado=True)
            r = responder(comando or texto)
            ESTADO["ultimo_texto"] = texto
            registrar(texto, "celular: " + (comando or texto))
            return self._send(200, r)
        try:
            mp3, origem = voice_mp3((dados.get("text") or "")[:600],
                                    dados.get("perfil") or None)
        except Exception as exc:
            return self._send(502, {"error": str(exc)})
        self.send_response(200)
        self.send_header("Content-Type", "audio/mpeg")
        self.send_header("Content-Length", str(len(mp3)))
        self.send_header("X-Ultron-Voz", origem)
        self.end_headers()
        self.wfile.write(mp3)


# ------------------------------------------------- autostart v3
# O autoupdate so troca este arquivo; entao o vigia vai embutido
# aqui e se instala sozinho na primeira subida da v3: atalho no
# Startup (login), tarefa agendada com reinicio em falha e
# atalho ULTRON na area de trabalho (abre o painel ja pronto).
VIGIA_FONTE = '#!/usr/bin/env python3\n"""Vigia do ULTRON v3: sobe sozinho e se recupera.\n\n- Roda escondido (pythonw) desde o login do Windows.\n- Se o ultron.py cair ou o /health parar de responder, religa.\n- Instancia unica: um segundo vigia sai na hora (trava de arquivo).\n- Com --painel: garante o servidor no ar, espera o /health\n  responder e so entao abre o painel no navegador (nunca da\n  ERR_CONNECTION_REFUSED por abrir cedo demais).\n"""\nimport json\nimport os\nimport subprocess\nimport sys\nimport time\nimport urllib.request\nimport webbrowser\nfrom pathlib import Path\n\nHERE = Path(__file__).resolve().parent\nPORT = int(os.environ.get("ULTRON_PORT", "8777"))\nHEALTH = f"http://127.0.0.1:{PORT}/health"\nPAINEL = f"http://127.0.0.1:{PORT}/painel"\nLOG = HERE / "vigia-log.txt"\n\n\ndef log(msg):\n    try:\n        with LOG.open("a", encoding="utf-8") as f:\n            f.write(f"[{time.strftime(\'%d/%m %H:%M:%S\')}] {msg}\\n")\n    except OSError:\n        pass\n\n\ndef saude():\n    try:\n        with urllib.request.urlopen(HEALTH, timeout=3) as r:\n            d = json.loads(r.read().decode())\n        return d if d.get("agent") == "ultron" else None\n    except Exception:\n        return None\n\n\ndef pythonw():\n    exe = Path(sys.executable)\n    w = exe.with_name("pythonw.exe")\n    return str(w) if w.exists() else str(exe)\n\n\ndef ligar():\n    flags = 0\n    if os.name == "nt":\n        flags = subprocess.CREATE_NO_WINDOW | subprocess.DETACHED_PROCESS\n    subprocess.Popen([pythonw(), str(HERE / "ultron.py")],\n                     cwd=str(HERE), creationflags=flags,\n                     stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)\n    log("ultron.py ligado pelo vigia.")\n\n\ndef esperar_saude(segundos=90):\n    fim = time.time() + segundos\n    while time.time() < fim:\n        if saude():\n            return True\n        time.sleep(1)\n    return False\n\n\ndef trava_unica():\n    """True se este e o unico vigia; segura a trava aberta."""\n    f = (HERE / "vigia.lock").open("a+")\n    try:\n        if os.name == "nt":\n            import msvcrt\n            msvcrt.locking(f.fileno(), msvcrt.LK_NBLCK, 1)\n        else:\n            import fcntl\n            fcntl.flock(f, fcntl.LOCK_EX | fcntl.LOCK_NB)\n    except OSError:\n        return None\n    return f\n\n\ndef main():\n    if "--painel" in sys.argv:\n        if not saude():\n            ligar()\n        if esperar_saude(90):\n            webbrowser.open(PAINEL)\n            return 0\n        log("painel: servidor nao respondeu em 90s.")\n        return 1\n    trava = trava_unica()\n    if trava is None:\n        log("ja tem um vigia rodando; saindo.")\n        return 0\n    falhas = 0\n    while True:\n        if saude():\n            falhas = 0\n            time.sleep(10)\n            continue\n        falhas += 1\n        log(f"sem resposta no /health (falha {falhas}); religando.")\n        ligar()\n        # da tempo de subir (modelo/escuta) antes de julgar de novo\n        if esperar_saude(60):\n            falhas = 0\n        time.sleep(min(60, 5 * falhas))\n\n\nif __name__ == "__main__":\n    sys.exit(main())\n'


def instalar_autostart():
    if os.name != "nt":
        return
    marcador = HERE / f".autostart-v{VERSION}"
    try:
        (HERE / "vigia.py").write_text(VIGIA_FONTE, encoding="utf-8")
        if marcador.exists():
            return
        exe = Path(sys.executable)
        pyw = exe.with_name("pythonw.exe")
        pyw = str(pyw) if pyw.exists() else str(exe)
        ps = HERE / "instalar-autostart.ps1"
        ps.write_text(
            "$w = New-Object -ComObject WScript.Shell\n"
            f"$pyw = '{pyw}'\n"
            f"$vigia = '{HERE / 'vigia.py'}'\n"
            "$s = $w.CreateShortcut([Environment]::GetFolderPath('Startup') + '\\ULTRON.lnk')\n"
            "$s.TargetPath = $pyw; $s.Arguments = '\"' + $vigia + '\"'; "
            f"$s.WorkingDirectory = '{HERE}'; $s.WindowStyle = 7; $s.Save()\n"
            "$d = $w.CreateShortcut([Environment]::GetFolderPath('Desktop') + '\\ULTRON.lnk')\n"
            "$d.TargetPath = $pyw; $d.Arguments = '\"' + $vigia + '\" --painel'; "
            f"$d.WorkingDirectory = '{HERE}'; $d.Save()\n"
            "try {\n"
            "  $acao = New-ScheduledTaskAction -Execute $pyw -Argument ('\"' + $vigia + '\"') "
            f"-WorkingDirectory '{HERE}'\n"
            "  $gatilho = New-ScheduledTaskTrigger -AtLogOn\n"
            "  $conf = New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries "
            "-DontStopIfGoingOnBatteries -StartWhenAvailable "
            "-RestartCount 999 -RestartInterval (New-TimeSpan -Minutes 1) "
            "-MultipleInstances IgnoreNew -ExecutionTimeLimit (New-TimeSpan -Hours 0)\n"
            "  Register-ScheduledTask -TaskName 'ULTRON' -Action $acao "
            "-Trigger $gatilho -Settings $conf -Force | Out-Null\n"
            "} catch { }\n", encoding="utf-8")
        subprocess.run(["powershell", "-NoProfile", "-ExecutionPolicy",
                        "Bypass", "-File", str(ps)],
                       timeout=60, capture_output=True)
        marcador.write_text(VERSION, encoding="utf-8")
        log("autostart v3 instalado (Startup + tarefa + atalho).")
    except Exception as exc:
        log(f"autostart nao instalou ({exc}); sigo ouvindo.")
    # garante o vigia de pe (ele sai sozinho se ja houver um)
    try:
        exe = Path(sys.executable)
        pyw = exe.with_name("pythonw.exe")
        subprocess.Popen([str(pyw) if pyw.exists() else str(exe),
                          str(HERE / "vigia.py")], cwd=str(HERE),
                         creationflags=subprocess.CREATE_NO_WINDOW |
                         subprocess.DETACHED_PROCESS,
                         stdout=subprocess.DEVNULL,
                         stderr=subprocess.DEVNULL)
    except Exception:
        pass


# ------------------------------------------------------------ update
def auto_update():
    if os.environ.get("ULTRON_NO_AUTO_UPDATE") == "1":
        return
    time.sleep(10)
    while True:
        try:
            req = urllib.request.Request(
                UPDATE_URL, headers={"User-Agent": "ultron"})
            with urllib.request.urlopen(req, timeout=30) as r:
                if r.geturl().split("/")[2] != "raw.githubusercontent.com":
                    raise RuntimeError("url estranha")
                fonte = r.read().decode("utf-8")
            m = re.search(r'^VERSION\s*=\s*"(\d+)"', fonte, re.M)
            if m and int(m.group(1)) > int(VERSION) and \
                    "class Ouvido" in fonte and len(fonte) > 8000:
                compile(fonte, "ultron.py", "exec")
                alvo = Path(__file__).resolve()
                alvo.with_suffix(".py.bak").write_text(
                    alvo.read_text(encoding="utf-8"), encoding="utf-8")
                alvo.write_text(fonte, encoding="utf-8")
                log(f"atualizado pra versao {m.group(1)}; reiniciando.")
                os.execv(sys.executable, [sys.executable, str(alvo)])
            else:
                log(f"autoupdate: ja na versao {VERSION}.")
        except Exception as exc:
            log(f"autoupdate falhou ({exc}); sigo ouvindo.")
        time.sleep(2 * 60)


def teste():
    casos = [
        ("outro que horas são", False, "comando"),
        ("outro", False, "acordou"),
        ("ultron qual é a versão", False, "comando"),
        ("outro me lembra de comprar parafuso", False, "comando"),
        ("outro dia a gente entrega o móvel", False, "ignorar"),
        ("outro lado da rua tem uma loja", False, "ignorar"),
        ("a gente vai entregar o guarda roupa amanhã", False, "ignorar"),
        ("que horas são", True, "comando"),
        ("outro quais vozes você tem", False, "comando"),
        ("o mundo que horas são", False, "comando"),
        ("o mundo gira muito rápido hoje", False, "ignorar"),
        ("o tron qual é a versão", False, "comando"),
    ]
    falhas = 0
    for texto, acordado, esperado in casos:
        tipo, _ = detectar(texto, acordado)
        ok = tipo == esperado
        falhas += 0 if ok else 1
        print(("OK " if ok else "FALHOU "), texto, "->", tipo)
    assert responder("que horas sao")["reply"].startswith("Sao ")
    assert "versao 3" in responder("versao")["reply"]
    assert responder("calcula 12 mais 30")["reply"] == "Da 42, senhor."
    assert "prova" in responder("resposta da prova quanto e 2 mais 2")["reply"]
    print(f"detector: {len(casos) - falhas}/{len(casos)}; "
          "comandos locais OK")
    return 1 if falhas else 0


def main():
    if "--teste" in sys.argv:
        return teste()
    token()
    instalar_autostart()
    garantir_modelo()
    try:
        servidor = ThreadingHTTPServer(("127.0.0.1", PORT), Handler)
    except OSError:
        log("ja tem um ULTRON rodando (porta ocupada); saindo.")
        return 0
    threading.Thread(target=servidor.serve_forever, daemon=True).start()
    threading.Thread(target=auto_update, daemon=True).start()
    log(f"ULTRON v{VERSION} no ar: painel http://127.0.0.1:{PORT}/painel")
    ouvido = Ouvido()
    espera = 2
    while True:
        try:
            ouvido.ouvir()
        except KeyboardInterrupt:
            return 0
        except Exception as exc:
            log(f"escuta caiu ({exc}); tento de novo em {espera}s.")
            ESTADO["erro"] = str(exc)
            por_estado("esperando")
            time.sleep(espera)
            espera = min(60, espera * 2)
        else:
            espera = 2


if __name__ == "__main__":
    sys.exit(main())
