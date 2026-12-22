@echo off
rem Inicia o servidor JARVIS. Nao edite: o token fica em token.txt,
rem gerado neste notebook e nunca enviado para ninguem.
cd /d "%~dp0"
if not exist token.txt exit /b 1
set /p JARVIS_TOKEN=<token.txt
set JARVIS_HOST=127.0.0.1
set JARVIS_PORT=8765
rem Python pelo caminho absoluto guardado pelo instalador. Nunca
rem chamar "python" solto: pode cair no atalho falso da
rem Microsoft Store (WindowsApps), que nao roda nada.
set "PYEXE="
if exist python-caminho.txt set /p PYEXE=<python-caminho.txt
if defined PYEXE echo %PYEXE%| findstr /i /c:"\Microsoft\WindowsApps\" >nul && set "PYEXE="
if defined PYEXE if not exist "%PYEXE%" set "PYEXE="
if not defined PYEXE if exist detectar-python.ps1 for /f "usebackq delims=" %%P in (`powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0detectar-python.ps1"`) do set "PYEXE=%%P"
if not defined PYEXE (
  echo [%date% %time%] Python real nao encontrado. Rode 1-INSTALAR-JARVIS.bat. >> jarvis-log.txt
  exit /b 1
)
powershell -NoProfile -Command "Set-Content -LiteralPath 'python-caminho.txt' -Value $env:PYEXE -Encoding ascii" >nul 2>&1
if exist iniciar-ouvinte-oculto.vbs start "" wscript.exe "%~dp0iniciar-ouvinte-oculto.vbs"
:loop
"%PYEXE%" jarvis_server.py >> jarvis-log.txt 2>&1
echo [%date% %time%] servidor caiu, tentando de novo em 5s >> jarvis-log.txt
rem Se cair, espera 5 segundos e tenta de novo sozinho.
timeout /t 5 /nobreak >nul
goto loop
