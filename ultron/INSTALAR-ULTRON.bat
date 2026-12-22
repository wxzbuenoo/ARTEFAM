@echo off
chcp 65001 >nul
title INSTALAR ULTRON
echo ============================================
echo  ULTRON - instalacao em um passo
echo ============================================
set "SRC=%~dp0."
set "DEST=%USERPROFILE%\ULTRON"
if not exist "%DEST%" mkdir "%DEST%"

rem --- acha o Python
set "PY="
where py >nul 2>nul && set "PY=py -3"
if not defined PY where python >nul 2>nul && set "PY=python"
if not defined PY (
  echo [ERRO] Python nao encontrado. Instala o Python 3 de python.org
  echo marcando "Add python.exe to PATH" e roda este arquivo de novo.
  pause
  exit /b 1
)
echo Python: %PY%

rem --- para o JARVIS/ULTRON antigo (so processos deles)
powershell -NoProfile -Command "Get-CimInstance Win32_Process | Where-Object { $_.CommandLine -match 'jarvis_ouvinte|jarvis_server|ultron\.py' } | ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }"
echo Processos antigos parados.

rem --- copia o ULTRON (um arquivo so)
copy /Y "%SRC%\ultron.py" "%DEST%\ultron.py" >nul
if errorlevel 1 (
  echo [ERRO] Nao consegui copiar ultron.py. Extrai o zip inteiro
  echo e roda este arquivo de dentro da pasta extraida.
  pause
  exit /b 1
)
echo ULTRON copiado para %DEST%

rem --- bibliotecas (visivel, uma vez so)
echo Instalando bibliotecas de escuta (vosk, sounddevice)...
%PY% -m pip install --disable-pip-version-check vosk sounddevice
if errorlevel 1 (
  echo [ERRO] pip falhou. Confere a internet e roda de novo.
  pause
  exit /b 1
)

rem --- atalhos: iniciar com o Windows + painel na area de trabalho
powershell -NoProfile -Command "$py=(Get-Command py -ErrorAction SilentlyContinue).Source; if(-not $py){$py=(Get-Command python).Source}; $w=New-Object -ComObject WScript.Shell; $s=$w.CreateShortcut([Environment]::GetFolderPath('Startup')+'\ULTRON.lnk'); $s.TargetPath=$py; $s.Arguments='\"%DEST%\ultron.py\"'; $s.WorkingDirectory='%DEST%'; $s.WindowStyle=7; $s.Save(); $d=$w.CreateShortcut([Environment]::GetFolderPath('Desktop')+'\ULTRON Painel.url'); $d.TargetPath='http://127.0.0.1:8777/painel'; $d.Save()"
echo Atalhos criados (inicia com o Windows).

rem --- Tailscale: celular alcanca o notebook (se tiver)
where tailscale >nul 2>nul && tailscale serve --bg 8777

rem --- liga agora e abre o painel
start "ULTRON" /min %PY% "%DEST%\ultron.py"
timeout /t 4 >nul
start "" "http://127.0.0.1:8777/painel"
echo.
echo ============================================
echo  ULTRON ligado. Fala em voz normal: "Ultron, que horas sao?"
echo  Painel: http://127.0.0.1:8777/painel
echo  No celular: instala o APK, cola o endereco do Tailscale
echo  e a chave que esta em %DEST%\token.txt
echo  (nao manda foto da chave pra ninguem)
echo ============================================
pause
