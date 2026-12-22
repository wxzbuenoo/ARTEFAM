#!/usr/bin/env python3
"""Vigia do ULTRON v3: sobe sozinho e se recupera.

- Roda escondido (pythonw) desde o login do Windows.
- Se o ultron.py cair ou o /health parar de responder, religa.
- Instancia unica: um segundo vigia sai na hora (trava de arquivo).
- Com --painel: garante o servidor no ar, espera o /health
  responder e so entao abre o painel no navegador (nunca da
  ERR_CONNECTION_REFUSED por abrir cedo demais).
"""
import json
import os
import subprocess
import sys
import time
import urllib.request
import webbrowser
from pathlib import Path

HERE = Path(__file__).resolve().parent
PORT = int(os.environ.get("ULTRON_PORT", "8777"))
HEALTH = f"http://127.0.0.1:{PORT}/health"
PAINEL = f"http://127.0.0.1:{PORT}/painel"
LOG = HERE / "vigia-log.txt"


def log(msg):
    try:
        with LOG.open("a", encoding="utf-8") as f:
            f.write(f"[{time.strftime('%d/%m %H:%M:%S')}] {msg}\n")
    except OSError:
        pass


def saude():
    try:
        with urllib.request.urlopen(HEALTH, timeout=3) as r:
            d = json.loads(r.read().decode())
        return d if d.get("agent") == "ultron" else None
    except Exception:
        return None


def pythonw():
    exe = Path(sys.executable)
    w = exe.with_name("pythonw.exe")
    return str(w) if w.exists() else str(exe)


def ligar():
    flags = 0
    if os.name == "nt":
        flags = subprocess.CREATE_NO_WINDOW | subprocess.DETACHED_PROCESS
    subprocess.Popen([pythonw(), str(HERE / "ultron.py")],
                     cwd=str(HERE), creationflags=flags,
                     stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    log("ultron.py ligado pelo vigia.")


def esperar_saude(segundos=90):
    fim = time.time() + segundos
    while time.time() < fim:
        if saude():
            return True
        time.sleep(1)
    return False


def trava_unica():
    """True se este e o unico vigia; segura a trava aberta."""
    f = (HERE / "vigia.lock").open("a+")
    try:
        if os.name == "nt":
            import msvcrt
            msvcrt.locking(f.fileno(), msvcrt.LK_NBLCK, 1)
        else:
            import fcntl
            fcntl.flock(f, fcntl.LOCK_EX | fcntl.LOCK_NB)
    except OSError:
        return None
    return f


def main():
    if "--painel" in sys.argv:
        if not saude():
            ligar()
        if esperar_saude(90):
            webbrowser.open(PAINEL)
            return 0
        log("painel: servidor nao respondeu em 90s.")
        return 1
    trava = trava_unica()
    if trava is None:
        log("ja tem um vigia rodando; saindo.")
        return 0
    falhas = 0
    while True:
        if saude():
            falhas = 0
            time.sleep(10)
            continue
        falhas += 1
        log(f"sem resposta no /health (falha {falhas}); religando.")
        ligar()
        # da tempo de subir (modelo/escuta) antes de julgar de novo
        if esperar_saude(60):
            falhas = 0
        time.sleep(min(60, 5 * falhas))


if __name__ == "__main__":
    sys.exit(main())
