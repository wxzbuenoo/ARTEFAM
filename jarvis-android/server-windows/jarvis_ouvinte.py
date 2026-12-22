#!/usr/bin/env python3
"""
Ouvinte nativo do JARVIS no PC (v30) — escuta em segundo plano.

Por que ele existe: no painel do navegador, a escuta depende da aba
aberta/focada, da permissão de microfone do Chrome e da chave colada;
em segundo plano o Chrome pausa/encerra o reconhecimento e o Lucas
chamava e ninguém respondia. Este ouvinte roda junto do servidor, sem
janela, inicia com o Windows e se recupera sozinho.

Como ouve: modelo leve OFFLINE em português (Vosk small-pt, ~31 MB,
baixado uma vez do site oficial alphacephei.com). Nada do ambiente sai
do notebook: só depois de ouvir "JARVIS" o comando vai pro servidor
local (127.0.0.1) e a resposta volta falada na voz do filme (/voz).

Detalhe medido com áudio real: "jarvis" não existe no vocabulário do
modelo pequeno; ele transcreve "já aviso", "já viço", "já vice",
"já viste", "já vi isso" ou até só "já". O detector abaixo foi
calibrado com essas transcrições e rejeita conversa comum
("já vi esse filme", "já aviso o cliente") pra não falar sem chamar.

Uso:
  python jarvis_ouvinte.py             # ouve pra sempre (vigia próprio)
  python jarvis_ouvinte.py --instalar  # baixa dependências + modelo
  python jarvis_ouvinte.py --teste     # testa o detector (sem microfone)
"""
import array
import json
import math
import os
import queue
import re
import subprocess
import sys
import threading
import time
import unicodedata
import urllib.request
import zipfile
from pathlib import Path

OUVINTE_VERSION = "36"
HERE = Path(__file__).resolve().parent
MODELO_DIR = HERE / "modelo-voz"
MODELO_NOME = "vosk-model-small-pt-0.3"
MODELO_URL = f"https://alphacephei.com/vosk/models/{MODELO_NOME}.zip"
STATUS_FILE = HERE / "ouvinte-status.json"
INSTALACAO_FILE = HERE / "instalacao-status.txt"
LOG_FILE = HERE / "ouvinte-log.txt"
LOCK_FILE = HERE / "ouvinte.lock"
PORT = int(os.environ.get("JARVIS_PORT", "8765"))
BASE = f"http://127.0.0.1:{PORT}"
UPDATE_URL = ("https://raw.githubusercontent.com/wxzbuenoo/ARTEFAM"
              "/main/jarvis-android/server/jarvis_ouvinte.py")


def instalacao(etapa):
    """v35: instalacao VISIVEL. Lu reclamou 'nao aparece onde
    esta instalando' — cada etapa vai pro log, pro arquivo
    instalacao-status.txt (arquivo 4 mostra) e pro status."""
    log(f"instalacao: {etapa}")
    try:
        INSTALACAO_FILE.write_text(
            f"[{time.strftime('%d/%m %H:%M:%S')}] {etapa}\n",
            encoding="utf-8")
    except OSError:
        pass


def log(msg):
    linha = f"[{time.strftime('%d/%m %H:%M:%S')}] {msg}"
    print(linha, flush=True)
    try:
        if LOG_FILE.exists() and LOG_FILE.stat().st_size > 300_000:
            LOG_FILE.replace(HERE / "ouvinte-log.1.txt")
        with LOG_FILE.open("a", encoding="utf-8") as fh:
            fh.write(linha + "\n")
    except OSError:
        pass


# v32: nível real captado (pra revisão completa dizer se o mic
# tá baixo/ruidoso) e qual microfone foi escolhido.
NIVEL = {"pico_db": -90.0, "ruido_db": -90.0, "ganho": 1.0,
         "microfone": "", "ultimo_texto": "", "ultimo_wake": "",
         "frames": 0, "pico_janela_db": -90.0}


def status(ouvindo, erro=""):
    try:
        STATUS_FILE.write_text(json.dumps({
            "ouvindo": bool(ouvindo), "erro": erro,
            "versao": OUVINTE_VERSION, "atualizado": int(time.time()),
            "mic_pico_db": round(NIVEL["pico_db"], 1),
            "mic_ruido_db": round(NIVEL["ruido_db"], 1),
            "mic_ganho": round(NIVEL["ganho"], 2),
            "microfone": NIVEL["microfone"],
            "ultimo_texto": NIVEL["ultimo_texto"],
            "ultimo_wake": NIVEL["ultimo_wake"],
            "frames": NIVEL["frames"],
        }), encoding="utf-8")
    except OSError:
        pass


# ------------------------------------------------- ganho automático
class GanhoAutomatico:
    """v32: voz normal de longe sem gritar.

    O Vosk pequeno foi treinado em volume normal; fala baixa de
    longe chegava fraca e ele só entendia gritando. Aqui cada
    bloco é medido: estima o ruído de fundo, sobe a fala quieta
    até o nível alvo, segura a fala forte com limitador macio e
    corta o ronco grave (passa-altas simples). Ganho muda devagar
    pra não bombear o ruído entre as palavras.
    """

    ALVO_RMS = 2600.0        # nível de fala que o modelo entende bem
    GANHO_MAX = 24.0         # ~+28 dB pra voz bem longe
    GANHO_MIN = 0.25

    def __init__(self):
        self.ganho = 4.0
        self.ruido_rms = 60.0
        self._hp_prev_in = 0.0
        self._hp_prev_out = 0.0

    def processar(self, bloco):
        amostras = array.array("h")
        amostras.frombytes(bloco[:len(bloco) - len(bloco) % 2])
        if not amostras:
            return bloco
        # Passa-altas de 1 polo (~90 Hz a 16 kHz): tira ronco da
        # marcenaria/ventilador sem comer a voz.
        filtradas = array.array("h", bytes(2 * len(amostras)))
        for i, x in enumerate(amostras):
            y = 0.965 * (self._hp_prev_out + x - self._hp_prev_in)
            self._hp_prev_in = float(x)
            self._hp_prev_out = y
            filtradas[i] = max(-32768, min(32767, int(y)))
        rms = math.sqrt(sum(v * v for v in filtradas) / len(filtradas))
        pico = max(abs(v) for v in filtradas) or 1
        # Ruído de fundo: acompanha os blocos quietos devagar.
        if rms < self.ruido_rms * 1.6:
            self.ruido_rms = 0.97 * self.ruido_rms + 0.03 * max(rms, 1.0)
        NIVEL["ruido_db"] = 20 * math.log10(max(self.ruido_rms, 1) / 32768)
        pico_db = 20 * math.log10(pico / 32768)
        NIVEL["pico_db"] = max(NIVEL["pico_db"] - 0.02, pico_db)
        NIVEL["pico_janela_db"] = max(NIVEL["pico_janela_db"], pico_db)
        NIVEL["frames"] += 1
        # Só ajusta ganho quando há fala acima do ruído.
        if rms > max(self.ruido_rms * 2.2, 90.0):
            desejado = self.ALVO_RMS / rms
            desejado = max(self.GANHO_MIN,
                           min(self.GANHO_MAX, desejado))
            # Sobe rápido (não perde o começo), desce devagar.
            passo = 0.45 if desejado > self.ganho else 0.12
            self.ganho += (desejado - self.ganho) * passo
        NIVEL["ganho"] = self.ganho
        saida = array.array("h", bytes(2 * len(filtradas)))
        for i, v in enumerate(filtradas):
            x = v * self.ganho
            # Limitador macio: gritar não estoura nem distorce.
            if x > 24000:
                x = 24000 + (x - 24000) * 0.18
            elif x < -24000:
                x = -24000 + (x + 24000) * 0.18
            saida[i] = max(-32768, min(32767, int(x)))
        return saida.tobytes()


# ------------------------------------------------- detector da palavra
def normalizar(s):
    s = unicodedata.normalize("NFD", (s or "").lower())
    s = "".join(c for c in s if unicodedata.category(c) != "Mn")
    return re.sub(r"\s+", " ", re.sub(r"[^a-z0-9 ]", " ", s)).strip()


# Começos de comando de verdade (pra variantes ambíguas do nome).
COMANDO_INICIO = (
    "que horas", "qual", "quanto", "quantos", "quando", "onde", "quem",
    "como", "liga", "desliga", "abre", "fecha", "toca", "para de",
    "me lembra", "lembra", "anota", "cria", "mostra", "pesquisa",
    "calcula", "resumo", "orcamento", "revisao", "versao", "servidor",
    "comandos", "agentes", "status", "baixa", "atualiza", "manda",
    "prepara", "verifica", "conta", "explica", "traduz", "soma",
)
# Variantes fortes: quase nunca são conversa comum no começo da frase.
RE_FORTE = re.compile(
    r"^(jarvis|djavis|djarvis|garvis|jarbis|jarvins|ja vico|ja vice|"
    r"ja viste|jarvi|jervis|jarves|jarviz|jarviss|ja vis|jar vis|"
    r"dja vis|ja vici|javir|jarvim)\b\s*(.*)$")
# Variantes ambíguas: só acordam com comando de verdade depois, ou
# sozinhas na frase ("Jarvis." transcrito "já aviso").
RE_AMBIGUA = re.compile(r"^(ja aviso|ja vi isso|ja vi)\b\s*(.*)$")
# "Jarvis, liga a lanterna" às vezes vira só "já liga lanterna".
RE_JA_VERBO = re.compile(
    r"^ja (liga|desliga|abre|fecha|toca|anota|mostra|calcula|"
    r"pesquisa|verifica|atualiza)\b\s*(.*)$")


def _comando_plausivel(resto):
    return any(resto == c or resto.startswith(c + " ")
               for c in COMANDO_INICIO)


def detectar(texto, acordado=False):
    """('ignorar'|'acordou'|'comando', comando). Só frase fechada."""
    t = normalizar(texto)
    if not t:
        return ("ignorar", "")
    m = RE_FORTE.match(t)
    if m:
        resto = m.group(2).strip()
        return ("comando", resto) if len(resto) >= 2 else ("acordou", "")
    m = RE_AMBIGUA.match(t)
    if m:
        resto = m.group(2).strip()
        if not resto:
            return ("acordou", "")
        if _comando_plausivel(resto):
            return ("comando", resto)
        return ("ignorar", "")   # "já vi esse filme", "já aviso o cliente"
    # "Jarvis, qual é..." às vezes vira só "já qual é..."
    if t.startswith("ja ") and _comando_plausivel(t[3:]):
        return ("comando", t[3:])
    m = RE_JA_VERBO.match(t)
    if m and m.group(2).strip():
        return ("comando", f"{m.group(1)} {m.group(2).strip()}")
    if acordado:
        return ("comando", t)
    return ("ignorar", "")


# ------------------------------------------------------- instalação
def modelo_pronto():
    d = MODELO_DIR / MODELO_NOME
    return (d / "final.mdl").exists() and (d / "mfcc.conf").exists()


def baixar_modelo():
    """v31: com progresso no log, timeout e retomada (3 tentativas).
    Antes travava em silêncio e ninguém sabia em que etapa estava."""
    if modelo_pronto():
        return True
    MODELO_DIR.mkdir(exist_ok=True)
    destino = MODELO_DIR / f"{MODELO_NOME}.zip"
    ultimo_erro = None
    for tentativa in (1, 2, 3):
        try:
            status(False, f"baixando modelo de voz (tentativa {tentativa}/3)")
            log(f"etapa 2/2: baixando o modelo de voz offline "
                f"(~31 MB, tentativa {tentativa}/3)...")
            req = urllib.request.Request(
                MODELO_URL, headers={"User-Agent": "jarvis-ouvinte"})
            baixado = 0
            proximo_aviso = 5 << 20
            with urllib.request.urlopen(req, timeout=60) as r, \
                    destino.open("wb") as fh:
                while True:
                    bloco = r.read(1 << 20)
                    if not bloco:
                        break
                    fh.write(bloco)
                    baixado += len(bloco)
                    if baixado >= proximo_aviso:
                        log(f"modelo: {baixado // (1 << 20)} MB baixados...")
                        proximo_aviso += 5 << 20
            log(f"modelo baixado ({baixado // (1 << 20)} MB), "
                "descompactando...")
            with zipfile.ZipFile(destino) as zf:
                for nome in zf.namelist():  # nada fora da pasta do modelo
                    alvo = (MODELO_DIR / nome).resolve()
                    if not str(alvo).startswith(
                            str(MODELO_DIR.resolve())):
                        raise RuntimeError(
                            "zip do modelo com caminho estranho")
                zf.extractall(MODELO_DIR)
            destino.unlink(missing_ok=True)
            if not modelo_pronto():
                raise RuntimeError("modelo baixado mas incompleto")
            log("modelo de voz pronto (offline, nada sai do notebook).")
            return True
        except Exception as exc:
            ultimo_erro = exc
            log(f"baixar o modelo falhou ({exc}); "
                + ("tentando de novo em 5s..." if tentativa < 3
                   else "desisti por agora, tento na próxima vez."))
            destino.unlink(missing_ok=True)
            if tentativa < 3:
                time.sleep(5)
    raise RuntimeError(f"não baixou o modelo de voz: {ultimo_erro}")


def instalar():
    """Dependências + modelo. Roda uma vez (arquivo 7 / instalador).
    v31: pip com timeout de 5 min, saída no log e 2 tentativas —
    antes o pip --quiet travava pra sempre sem deixar rastro."""
    faltando = []
    for modulo in ("vosk", "sounddevice"):
        try:
            __import__(modulo)
        except Exception:
            faltando.append(modulo)
    if faltando:
        ultimo_erro = None
        for tentativa in (1, 2):
            try:
                status(False, "instalando bibliotecas do ouvinte "
                              f"(tentativa {tentativa}/2)")
                log(f"etapa 1/2: instalando {', '.join(faltando)} "
                    f"(uma vez só, tentativa {tentativa}/2, "
                    "limite de 5 minutos)...")
                proc = subprocess.run(
                    [sys.executable, "-m", "pip", "install",
                     "--disable-pip-version-check",
                     "--timeout", "30", "--retries", "2"] + faltando,
                    capture_output=True, text=True, timeout=300)
                for linha in (proc.stdout or "").splitlines()[-6:]:
                    log(f"pip: {linha.strip()}")
                if proc.returncode != 0:
                    for linha in (proc.stderr or "").splitlines()[-6:]:
                        log(f"pip erro: {linha.strip()}")
                    raise RuntimeError(
                        f"pip saiu com código {proc.returncode}")
                break
            except subprocess.TimeoutExpired:
                ultimo_erro = "pip passou de 5 minutos e foi parado"
                log(f"{ultimo_erro}; "
                    + ("tentando de novo..." if tentativa < 2
                       else "confira a internet e rode o arquivo 7."))
            except Exception as exc:
                ultimo_erro = str(exc)
                log(f"instalar bibliotecas falhou ({exc}); "
                    + ("tentando de novo em 5s..." if tentativa < 2
                       else "confira a internet e rode o arquivo 7."))
                if tentativa < 2:
                    time.sleep(5)
        else:
            status(False, f"ouvinte não instalou: {ultimo_erro}")
            raise RuntimeError(
                f"não instalou as bibliotecas: {ultimo_erro}")
        log("bibliotecas do ouvinte instaladas.")
    baixar_modelo()
    log("ouvinte instalado: dependências e modelo prontos.")
    return True


# ------------------------------------------------- conversa com o cérebro
def _token():
    t = os.environ.get("JARVIS_TOKEN", "").strip()
    if t:
        return t
    try:
        return (HERE / "token.txt").read_text(encoding="utf-8").strip()
    except OSError:
        return ""


def _post(caminho, dados, timeout=90):
    req = urllib.request.Request(
        BASE + caminho, data=json.dumps(dados).encode(),
        headers={"Authorization": f"Bearer {_token()}",
                 "Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return r.read()


def perguntar(comando):
    bruto = _post("/ask", {"text": comando,
                           "context": "ouvinte nativo do PC da marcenaria"})
    res = json.loads(bruto.decode("utf-8", "replace"))
    return ((res.get("reply") or res.get("resposta")
             or res.get("text") or "Feito, senhor."),
            res.get("voz_preview") or None)


def falar(texto, perfil=None):
    """Toca a resposta na caixa de som, na voz nova (POST /voz).
    v34: se a voz neural falhar, cai pra voz do Windows (SAPI) e
    registra — nunca fica mudo sem deixar rastro."""
    try:
        mp3 = _post("/voz", {"text": texto, "perfil": perfil or ""},
                    timeout=30)
    except Exception as exc:
        log(f"voz neural falhou ({exc}); falando com a voz do Windows.")
        if sys.platform.startswith("win"):
            ps = ("Add-Type -AssemblyName System.Speech; "
                  "$v = New-Object System.Speech.Synthesis.SpeechSynthesizer; "
                  "$v.Speak([Console]::In.ReadToEnd())")
            subprocess.run(["powershell", "-NoProfile", "-Command", ps],
                           input=texto, text=True, timeout=60,
                           check=False)
        return
    arquivo = HERE / "ouvinte-fala.mp3"
    arquivo.write_bytes(mp3)
    if sys.platform.startswith("win"):
        import ctypes
        winmm = ctypes.windll.winmm
        alias = "jarvisfala"
        winmm.mciSendStringW(f'open "{arquivo}" type mpegvideo alias {alias}',
                             None, 0, None)
        try:
            winmm.mciSendStringW(f"play {alias} wait", None, 0, None)
        finally:
            winmm.mciSendStringW(f"close {alias}", None, 0, None)
    else:   # teste fora do Windows
        subprocess.run(["ffplay", "-nodisp", "-autoexit", "-loglevel",
                        "quiet", str(arquivo)], check=False)


def _avisos_loop():
    """v31: timers/lembretes do servidor falados no PC."""
    while True:
        time.sleep(10)
        try:
            req = urllib.request.Request(
                BASE + "/avisos",
                headers={"Authorization": f"Bearer {_token()}"})
            with urllib.request.urlopen(req, timeout=8) as r:
                dados = json.loads(r.read().decode("utf-8", "replace"))
            for aviso in dados.get("avisos", []):
                log(f"aviso falado: {aviso}")
                falar(aviso)
        except Exception:
            pass  # servidor fora do ar: tenta no próximo ciclo


# ------------------------------------------------------- autoatualização
def _nao_compila(fonte):
    try:
        compile(fonte, "jarvis_ouvinte.py", "exec")
        return False
    except SyntaxError:
        return True


def _aplicar_atualizacao(fonte, versao):
    alvo = Path(__file__).resolve()
    alvo.with_suffix(".py.bak").write_text(
        alvo.read_text(encoding="utf-8"), encoding="utf-8")
    alvo.write_text(fonte, encoding="utf-8")
    log(f"ouvinte atualizado pra versao {versao}; reiniciando.")
    os.execv(sys.executable, [sys.executable, str(alvo)])


def _auto_atualizar():
    """Mesmo canal do servidor: URL fixa do repositório do Lucas."""
    if os.environ.get("JARVIS_NO_AUTO_UPDATE") == "1":
        return
    time.sleep(20)  # v34: checa logo (antes dormia 15 min e o
    # notebook ficou preso no ouvinte v30 sem ganho/selecao de mic)
    while True:
        try:
            req = urllib.request.Request(
                UPDATE_URL, headers={"User-Agent": "jarvis-ouvinte"})
            with urllib.request.urlopen(req, timeout=30) as r:
                if r.geturl().split("/")[2] != "raw.githubusercontent.com":
                    continue
                fonte = r.read().decode("utf-8")
            m = re.search(r'^OUVINTE_VERSION\s*=\s*"(\d+)"', fonte, re.M)
            if not m or int(m.group(1)) <= int(OUVINTE_VERSION):
                log(f"autoatualizacao: ouvinte ja esta na versao "
                    f"{OUVINTE_VERSION} (remoto "
                    f"{m.group(1) if m else '?'}).")
            elif "def detectar" not in fonte or len(fonte) < 4000 \
                    or _nao_compila(fonte):
                log("autoatualizacao: codigo novo recusado "
                    "(incompleto ou nao compila); sigo ouvindo.")
            else:
                _aplicar_atualizacao(fonte, m.group(1))
        except Exception as exc:    # nunca derruba a escuta
            log(f"autoatualizacao do ouvinte falhou ({exc}); "
                "sigo ouvindo.")
        time.sleep(5 * 60)



# --------------------------------------- v34: ouvido forte (Whisper)
# Lu autorizou 1-2 GB de RAM (2026-12-22): o Vosk pequeno continua
# de sentinela offline (leve, sempre ouvindo), mas o COMANDO e
# transcrito pelo Whisper small int8 (~0,5-1 GB), que entende voz
# normal de longe muito melhor. Instala/baixa em segundo plano DEPOIS
# que a escuta ja comecou; se falhar, o comando do Vosk vale igual
# (nunca fica surdo esperando download).
WHISPER = {"modelo": None, "pronto": False, "erro": ""}


def _whisper_preparar():
    parar = threading.Event()

    def vigiar_download():
        # Progresso visivel: tamanho da pasta do modelo a cada 15s.
        ultimo = -1
        while not parar.wait(15):
            try:
                total = sum(f.stat().st_size for f in
                            (HERE / "modelo-whisper").rglob("*")
                            if f.is_file())
            except OSError:
                total = 0
            mb = total // (1 << 20)
            if mb != ultimo and mb > 0:
                ultimo = mb
                instalacao(f"baixando ouvido forte: {mb} MB "
                           "de ~500 MB...")
    try:
        try:
            import faster_whisper  # noqa: F401
            instalacao("biblioteca do ouvido forte ja instalada.")
        except Exception:
            instalacao("instalando biblioteca do ouvido forte "
                       "(faster-whisper); a escuta continua no "
                       "modelo leve...")
            proc = subprocess.Popen(
                [sys.executable, "-m", "pip", "install",
                 "--disable-pip-version-check", "--timeout", "60",
                 "--retries", "2", "faster-whisper"],
                stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                text=True)
            try:
                for linha in proc.stdout:
                    linha = linha.strip()
                    if linha and ("Downloading" in linha
                                  or "Installing" in linha
                                  or "Successfully" in linha):
                        instalacao(f"pip: {linha[:110]}")
                proc.wait(timeout=600)
            except subprocess.TimeoutExpired:
                proc.kill()
                raise RuntimeError("pip faster-whisper passou "
                                   "de 10 minutos")
            if proc.returncode != 0:
                raise RuntimeError(
                    f"pip faster-whisper codigo {proc.returncode}")
            instalacao("biblioteca do ouvido forte instalada.")
        from faster_whisper import WhisperModel
        instalacao("baixando/carregando ouvido forte Whisper "
                   "small (~500 MB uma vez, RAM autorizada)...")
        threading.Thread(target=vigiar_download, daemon=True).start()
        try:
            WHISPER["modelo"] = WhisperModel(
                "small", device="cpu", compute_type="int8",
                cpu_threads=2,
                download_root=str(HERE / "modelo-whisper"))
        finally:
            parar.set()
        WHISPER["pronto"] = True
        instalacao("ouvido forte PRONTO: comando transcrito "
                   "pelo Whisper.")
    except Exception as exc:
        parar.set()
        WHISPER["erro"] = str(exc)
        instalacao(f"ouvido forte nao subiu ({exc}); sigo com "
                   "o modelo leve (nunca surdo).")


def _whisper_transcrever(audio_bytes):
    """audio int16 16 kHz mono -> texto, ou '' se nao der."""
    if not WHISPER["pronto"] or len(audio_bytes) < 16000:
        return ""
    try:
        import numpy as np
        amostras = np.frombuffer(audio_bytes, dtype=np.int16)
        audio = amostras.astype(np.float32) / 32768.0
        segmentos, _info = WHISPER["modelo"].transcribe(
            audio, language="pt", beam_size=1, vad_filter=True,
            initial_prompt="Jarvis, senhor, Artefam, marcenaria, "
                           "servidor, orcamento, Spotify.")
        return " ".join(seg.text for seg in segmentos).strip()
    except Exception as exc:
        log(f"ouvido forte falhou na transcricao ({exc}).")
        return ""


def _comando_do_whisper(texto):
    """Tira o nome do comeco e devolve o comando, ou ''."""
    t = normalizar(texto)
    for prefixo in ("jarvis", "ja aviso", "ja vice", "ja vico",
                    "djavis", "garvis"):
        if t == prefixo:
            return ""
        if t.startswith(prefixo + " "):
            return t[len(prefixo) + 1:].strip()
    return t

# ------------------------------------------------------------- escuta
def _instancia_unica():
    try:
        if LOCK_FILE.exists():
            pid = int(LOCK_FILE.read_text().strip() or 0)
            if pid and pid != os.getpid():
                if sys.platform.startswith("win"):
                    import ctypes
                    h = ctypes.windll.kernel32.OpenProcess(0x1000, False, pid)
                    if h:
                        ctypes.windll.kernel32.CloseHandle(h)
                        return False
                else:
                    os.kill(pid, 0)
                    return False
    except (ValueError, OSError):
        pass
    LOCK_FILE.write_text(str(os.getpid()), encoding="utf-8")
    return True


def _candidatos_microfone(sd):
    try:
        dispositivos = sd.query_devices()
        padrao = sd.default.device[0]
    except Exception:
        return [], None
    candidatos = []
    for i, d in enumerate(dispositivos):
        if d.get("max_input_channels", 0) < 1:
            continue
        nome = (d.get("name") or "").lower()
        if any(x in nome for x in ("stereo mix", "mixagem", "virtual",
                                   "cable", "voicemeeter")):
            continue
        pontos = 0
        if any(x in nome for x in ("microphone", "microfone", "mic",
                                   "headset", "fone")):
            pontos += 3
        if i == padrao:
            pontos += 2
        candidatos.append((pontos, i, d.get("name") or str(i),
                           d.get("default_samplerate") or 16000))
    candidatos.sort(reverse=True)
    return candidatos, padrao


def _medir_microfone(sd, indice, segundos=1.2):
    """RMS/picos reais de um dispositivo. -90 dB = silencio total
    (mic errado, mudo ou sem permissao) — era o buraco do v30:
    'ouvindo' sem nenhum sinal e nenhum log dizendo isso."""
    try:
        with sd.RawInputStream(samplerate=16000, blocksize=1600,
                               dtype="int16", channels=1,
                               device=indice) as stream:
            pico = 0
            soma = 0.0
            total = 0
            for _ in range(int(segundos * 10)):
                bloco, _overflow = stream.read(1600)
                amostras = array.array("h")
                amostras.frombytes(bytes(bloco))
                if amostras:
                    pico = max(pico, max(abs(v) for v in amostras))
                    soma += sum(v * v for v in amostras)
                    total += len(amostras)
            rms = math.sqrt(soma / total) if total else 0.0
            return (20 * math.log10(max(pico, 1) / 32768),
                    20 * math.log10(max(rms, 1) / 32768))
    except Exception as exc:
        log(f"microfone {indice} nao abriu: {exc}")
        return (-90.0, -90.0)


def _escolher_microfone(sd):
    """v34: TESTA cada microfone e escolhe o que tem sinal de
    verdade, registrando todos os niveis no log. Antes escolhia
    pelo nome e podia ficar ouvindo um dispositivo mudo pra sempre."""
    candidatos, _padrao = _candidatos_microfone(sd)
    if not candidatos:
        return None, "padrao do Windows"
    melhor = None
    for _pontos, i, nome, _sr in candidatos[:6]:
        pico_db, rms_db = _medir_microfone(sd, i)
        log(f"microfone testado: {nome} pico {pico_db:.0f} dB "
            f"media {rms_db:.0f} dB")
        if melhor is None or pico_db > melhor[0]:
            melhor = (pico_db, i, nome)
    if melhor and melhor[0] > -70:
        return melhor[1], melhor[2]
    log("ATENCAO: nenhum microfone com sinal. Confira o microfone "
        "nas configuracoes do Windows (Privacidade > Microfone) e "
        "se nao esta mudo. Sigo ouvindo e retesto sozinho.")
    return candidatos[0][1], candidatos[0][2]


def ouvir():
    import sounddevice as sd
    from vosk import KaldiRecognizer, Model, SetLogLevel
    SetLogLevel(-1)
    modelo = Model(str(MODELO_DIR / MODELO_NOME))
    fila = queue.Queue(maxsize=400)

    def callback(indata, frames, tempo, estado_audio):
        try:
            fila.put_nowait(bytes(indata))
        except queue.Full:
            pass

    rec = KaldiRecognizer(modelo, 16000)
    # v32: segundo reconhecedor SÓ de wake word, gramática
    # restrita. Medido com áudio real: o modelo pequeno engole o
    # nome na transcrição livre ("Jarvis, que horas são" vira só
    # "que horas são"), mas com gramática ele ouve "vice/viço"
    # até a -30 dB. Ele só ABRE a janela; quem decide o comando
    # é o reconhecedor completo (conversa comum continua fora).
    gramatica_wake = json.dumps(
        ["já aviso", "já vice", "já viço", "já viste", "já vi isso",
         "vice", "viço", "aviso", "[unk]"], ensure_ascii=False)
    rec_wake = KaldiRecognizer(modelo, 16000, gramatica_wake)
    acordado_ate = 0.0
    ganho = GanhoAutomatico()
    threading.Thread(target=_whisper_preparar, daemon=True).start()
    audio_recente = []          # ~30 s pra transcricao forte
    audio_recente_bytes = 0
    dispositivo, nome_mic = _escolher_microfone(sd)
    NIVEL["microfone"] = nome_mic
    log(f"ouvindo em segundo plano pelo microfone: {nome_mic}. "
        "Só ajo depois de ouvir JARVIS, em voz normal.")
    status(True)
    ultimo_status = time.time()
    ultimo_log_nivel = time.time()
    inicio_silencio = time.time()
    with sd.RawInputStream(samplerate=16000, blocksize=1600,
                           dtype="int16", channels=1,
                           device=dispositivo, callback=callback):
        while True:
            try:
                bloco = fila.get(timeout=30)
            except queue.Empty:
                status(True)        # sinal de vida pro diagnóstico
                continue
            # v32: ganho automático antes do modelo — voz normal
            # de longe sobe pro nível que ele entende, sem gritar.
            bloco = ganho.processar(bloco)
            audio_recente.append(bloco)
            audio_recente_bytes += len(bloco)
            while audio_recente_bytes > 16000 * 2 * 30:
                audio_recente_bytes -= len(audio_recente.pop(0))
            if NIVEL["pico_janela_db"] > -55:
                inicio_silencio = time.time()
            if time.time() - ultimo_status > 10:
                ultimo_status = time.time()
                status(True)        # nível do mic pro diagnóstico
            if time.time() - ultimo_log_nivel > 60:
                ultimo_log_nivel = time.time()
                log(f"nivel do mic ({NIVEL['microfone']}): pico "
                    f"{NIVEL['pico_janela_db']:.0f} dB, ruido "
                    f"{NIVEL['ruido_db']:.0f} dB, ganho "
                    f"x{NIVEL['ganho']:.1f}, ouvido forte: "
                    f"{'pronto' if WHISPER['pronto'] else 'nao'}")
                NIVEL["pico_janela_db"] = -90.0
            if time.time() - inicio_silencio > 90:
                # 90 s sem nenhum sinal: mic errado/mudo. Sai do
                # stream e o vigia retesta todos os microfones.
                log("90 s sem sinal de microfone; retestando os "
                    "dispositivos pra achar um com sinal.")
                status(True, "microfone sem sinal; retestando")
                return
            # Wake word em paralelo (gramática restrita).
            if rec_wake.AcceptWaveform(bloco):
                texto_wake = json.loads(
                    rec_wake.Result()).get("text", "").strip()
            else:
                texto_wake = json.loads(
                    rec_wake.PartialResult()).get("partial", "").strip()
            if texto_wake and time.time() >= acordado_ate and \
                    normalizar(texto_wake) in (
                        "vice", "vico", "ja vice", "ja vico",
                        "ja aviso", "ja viste", "ja vi isso", "aviso"):
                acordado_ate = time.time() + 20
                NIVEL["ultimo_wake"] = texto_wake
                log(f"ouvi o nome ({texto_wake}); esperando o comando.")
                status(True)
            if not rec.AcceptWaveform(bloco):
                # v32: parcial com o nome já acorda a janela — de
                # longe o resultado final às vezes vem mastigado.
                try:
                    parcial = json.loads(
                        rec.PartialResult()).get("partial", "")
                except Exception:
                    parcial = ""
                if parcial and time.time() >= acordado_ate:
                    tipo_p, _ = detectar(parcial, acordado=False)
                    if tipo_p in ("acordou", "comando"):
                        acordado_ate = time.time() + 20
                        NIVEL["ultimo_wake"] = parcial
                        log("ouvi o nome (parcial); esperando o comando.")
                        status(True)
                continue
            texto = json.loads(rec.Result()).get("text", "").strip()
            if not texto:
                continue
            NIVEL["ultimo_texto"] = texto
            acordado = time.time() < acordado_ate
            tipo, comando = detectar(texto, acordado)
            log(f"ouvi: {texto!r} -> {tipo}"
                + (f" comando={comando!r}" if comando else ""))
            status(True)
            if tipo == "ignorar":
                continue
            if tipo == "acordou":
                acordado_ate = time.time() + 20
                NIVEL["ultimo_wake"] = texto
                # v34: responde ao chamado ("Jarvis." -> "Pois nao,
                # senhor.") pra ele saber que ouviu, igual ao filme.
                try:
                    falar("Pois não, senhor.")
                except Exception as exc:
                    log(f"nao consegui responder ao chamado ({exc}).")
                while not fila.empty():
                    fila.get_nowait()
                continue
            # comando de verdade: cérebro local -> voz na caixa de som
            # v32 conversa contínua: depois de responder, janela de
            # 15s pra emendar sem repetir o nome gritando.
            acordado_ate = time.time() + 15
            log(f"comando ouvido: {comando!r}")
            t_comando = time.time()
            # v35 caminho rapido: comando curto/conhecido nao espera
            # o Whisper (era a demora pra responder no i3). Comando
            # livre usa o ouvido forte com audio curto (8 s).
            simples = comando.split()[0] in (
                "servidor", "versao", "status", "agentes", "comandos",
                "voz", "quais", "testa", "usa", "para", "pausa",
                "proxima", "anterior") or comando in (
                "que horas sao", "que horas", "horas")
            t_forte = 0.0
            if not simples:
                forte = _comando_do_whisper(_whisper_transcrever(
                    b"".join(audio_recente[-80:])))
                t_forte = time.time() - t_comando
                if forte and len(forte) >= 3:
                    log(f"ouvido forte entendeu: {forte!r}")
                    comando = forte
            try:
                t1 = time.time()
                resposta, voz_preview = perguntar(comando)
                t_cerebro = time.time() - t1
                t1 = time.time()
                falar(resposta, voz_preview)
                log(f"tempos: ouvido forte {t_forte:.1f}s, cerebro "
                    f"{t_cerebro:.1f}s, voz {time.time() - t1:.1f}s, "
                    f"total {time.time() - t_comando:.1f}s")
            except Exception as exc:
                log(f"não consegui responder ({exc}).")
                status(True, f"última resposta falhou: {exc}")
            # descarta o eco da própria voz que entrou na fila
            time.sleep(0.6)
            while not fila.empty():
                fila.get_nowait()
            rec = KaldiRecognizer(modelo, 16000)
            rec_wake = KaldiRecognizer(modelo, 16000, gramatica_wake)
            status(True)


def main():
    if "--teste" in sys.argv:
        casos = [
            ("já aviso que horas são", False, "comando"),
            ("já viço qual é o resumo de hoje", False, "comando"),
            ("já vice", False, "acordou"),
            ("já liga lanterna", False, "comando"),
            ("já vi isso me lembra de comprar parafuso amanhã",
             False, "comando"),
            ("já vi esse filme ontem é muito bom", False, "ignorar"),
            ("já aviso o cliente que o móvel ficou pronto",
             False, "ignorar"),
            ("a gente vai entregar o guarda roupa amanhã cedo",
             False, "ignorar"),
            ("o jogo começa e sete horas da noite", False, "ignorar"),
            ("que horas são", True, "comando"),
        ]
        falhas = 0
        for texto, acordado, esperado in casos:
            tipo, _ = detectar(texto, acordado)
            ok = tipo == esperado
            falhas += 0 if ok else 1
            print(("OK " if ok else "FALHOU "), texto, "->", tipo)
        print(f"detector: {len(casos) - falhas}/{len(casos)}")
        return 1 if falhas else 0
    if "--instalar" in sys.argv:
        instalar()
        return 0
    if not _instancia_unica():
        log("já tem um ouvinte rodando; este sai pra não duplicar.")
        return 0
    threading.Thread(target=_auto_atualizar, daemon=True).start()
    threading.Thread(target=_avisos_loop, daemon=True).start()
    espera = 2
    while True:                     # vigia: caiu, volta sozinho
        try:
            instalar()              # rápido se já estiver tudo pronto
            ouvir()
        except KeyboardInterrupt:
            return 0
        except Exception as exc:
            log(f"escuta caiu ({exc}); tento de novo em {espera}s. "
                "Se repetir, confira o microfone nas configurações "
                "do Windows (Privacidade > Microfone).")
            status(False, str(exc))
            time.sleep(espera)
            espera = min(60, espera * 2)
        else:
            espera = 2


if __name__ == "__main__":
    sys.exit(main())
