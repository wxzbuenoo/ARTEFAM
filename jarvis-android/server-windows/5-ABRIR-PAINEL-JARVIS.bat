@echo off
setlocal EnableExtensions
title Painel JARVIS neste PC
rem ============================================================
rem  Abre o painel do JARVIS em tela cheia no Chrome.
rem  Na primeira vez: cole a chave (arquivo 2) e clique Permitir
rem  no microfone. Depois e so falar: JARVIS, que horas sao
rem  Pra sair da tela cheia: tecla Esc. Pra fechar: Alt+F4.
rem ============================================================
set "URL=http://127.0.0.1:8765/painel"

rem O servidor precisa estar de pe; se nao estiver, religa.
powershell -NoProfile -Command "try { Invoke-RestMethod http://127.0.0.1:8765/health -TimeoutSec 3 | Out-Null; exit 0 } catch { exit 1 }"
if errorlevel 1 (
  echo Servidor parado. Ligando ele primeiro...
  if exist "%~dp04-TESTAR-E-LIGAR-JARVIS.bat" call "%~dp04-TESTAR-E-LIGAR-JARVIS.bat"
  if exist "%USERPROFILE%\JARVIS-Servidor\4-TESTAR-E-LIGAR-JARVIS.bat" call "%USERPROFILE%\JARVIS-Servidor\4-TESTAR-E-LIGAR-JARVIS.bat"
)

set "CHROME="
if exist "%ProgramFiles%\Google\Chrome\Application\chrome.exe" set "CHROME=%ProgramFiles%\Google\Chrome\Application\chrome.exe"
if exist "%ProgramFiles(x86)%\Google\Chrome\Application\chrome.exe" set "CHROME=%ProgramFiles(x86)%\Google\Chrome\Application\chrome.exe"
if exist "%LocalAppData%\Google\Chrome\Application\chrome.exe" set "CHROME=%LocalAppData%\Google\Chrome\Application\chrome.exe"

if defined CHROME (
  start "" "%CHROME%" --app=%URL% --start-fullscreen
  goto fim
)
rem Sem Chrome: Edge tambem ouve voz; navegador padrao e o ultimo recurso.
if exist "%ProgramFiles(x86)%\Microsoft\Edge\Application\msedge.exe" (
  start "" "%ProgramFiles(x86)%\Microsoft\Edge\Application\msedge.exe" --app=%URL% --start-fullscreen
  goto fim
)
echo Nao achei o Chrome. Abrindo no navegador padrao...
echo Pra falar com ele, instale o Chrome: ele e quem ouve a voz.
start "" %URL%
:fim
endlocal
