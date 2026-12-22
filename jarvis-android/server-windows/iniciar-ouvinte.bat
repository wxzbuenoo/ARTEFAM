@echo off
rem Ouvinte nativo do JARVIS no PC: escuta "JARVIS" em segundo plano,
rem sem depender da aba do painel. Nao edite: token em token.txt.
cd /d "%~dp0"
if not exist token.txt exit /b 1
set /p JARVIS_TOKEN=<token.txt
set JARVIS_PORT=8765
set "PYEXE="
if exist python-caminho.txt set /p PYEXE=<python-caminho.txt
if defined PYEXE echo %PYEXE%| findstr /i /c:"\Microsoft\WindowsApps\" >nul && set "PYEXE="
if defined PYEXE if not exist "%PYEXE%" set "PYEXE="
if not defined PYEXE if exist detectar-python.ps1 for /f "usebackq delims=" %%P in (`powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0detectar-python.ps1"`) do set "PYEXE=%%P"
if not defined PYEXE (
  echo [%date% %time%] Python real nao encontrado. Rode 7-LIGAR-OUVINTE-PC.bat. >> ouvinte-log.txt
  exit /b 1
)
:loop
"%PYEXE%" jarvis_ouvinte.py >> ouvinte-log.txt 2>&1
echo [%date% %time%] ouvinte caiu, tentando de novo em 5s >> ouvinte-log.txt
timeout /t 5 /nobreak >nul
goto loop
