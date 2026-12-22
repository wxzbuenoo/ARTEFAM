@echo off
setlocal EnableExtensions
title Painel JARVIS neste PC
rem ============================================================
rem  Abre o painel do JARVIS em tela cheia no Chrome.
rem  Antes de abrir, sincroniza o servidor deste pacote para a
rem  instalacao e garante que ele esta rodando na versao nova
rem  (sem isso o painel dava "not found" no servidor antigo).
rem  Na primeira vez: cole a chave (arquivo 2) e clique Permitir
rem  no microfone. Depois e so falar: JARVIS, que horas sao
rem  Pra sair da tela cheia: tecla Esc. Pra fechar: Alt+F4.
rem ============================================================
set "URL=http://127.0.0.1:8765/painel"
set "DEST=%USERPROFILE%\JARVIS-Servidor"

set "SYNC=%~dp0sincronizar-servidor.ps1"
if not exist "%SYNC%" set "SYNC=%DEST%\sincronizar-servidor.ps1"
if not exist "%SYNC%" (
  echo Nao achei o sincronizar-servidor.ps1.
  echo Extraia o zip mais novo e rode este arquivo de dentro
  echo da pasta extraida. Pode mandar foto desta tela pra Gi.
  pause
  exit /b 1
)
powershell -NoProfile -ExecutionPolicy Bypass -File "%SYNC%" -PacoteDir "%~dp0." -Destino "%DEST%"
set "RC=%ERRORLEVEL%"
if "%RC%"=="3" echo Servidor local OK, tailnet nao: abrindo o painel neste PC mesmo assim.
if not "%RC%"=="0" if not "%RC%"=="3" (
  echo.
  echo O painel NAO foi aberto porque o servidor nao ficou pronto.
  echo Segue o diagnostico acima. Pode mandar foto pra Gi:
  echo nao tem token nesta tela.
  pause
  exit /b 1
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
echo.
echo Painel aberto. Esta janela NAO fecha sozinha: aperte uma tecla pra fechar.
pause
endlocal
