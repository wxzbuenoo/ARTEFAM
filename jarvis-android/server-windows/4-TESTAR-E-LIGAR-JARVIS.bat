@echo off
setlocal EnableExtensions
title Testar e ligar o servidor JARVIS
rem ============================================================
rem  Se o celular mostrar erro 502, rode este arquivo no
rem  notebook. Ele sincroniza o servidor deste pacote para a
rem  instalacao (preservando token, memoria e cache), reinicia
rem  e so diz ONLINE quando a versao nova responde.
rem  Esta tela NAO mostra o token: pode mandar foto dela.
rem ============================================================
set "DEST=%USERPROFILE%\JARVIS-Servidor"

echo.
echo === Testando o servidor JARVIS neste notebook ===
echo.

set "SYNC=%~dp0sincronizar-servidor.ps1"
if not exist "%SYNC%" set "SYNC=%DEST%\sincronizar-servidor.ps1"
if not exist "%SYNC%" (
  echo Nao achei o sincronizar-servidor.ps1.
  echo Extraia o zip mais novo e rode este arquivo de dentro
  echo da pasta extraida. Pode mandar foto desta tela pra Gi.
  pause
  exit /b 1
)
powershell -NoProfile -ExecutionPolicy Bypass -File "%SYNC%" -PacoteDir "%~dp0." -Destino "%DEST%" -ForcarReinicio
set "RC=%ERRORLEVEL%"
if "%RC%"=="3" (
  echo.
  echo ============================================================
  echo  SERVIDOR LOCAL OK, MAS A TAILNET NAO RESPONDEU.
  echo  O painel neste PC abre pelo icone JARVIS.
  echo  Pro celular alcancar: Tailscale LIGADO e logado na
  echo  mesma conta no PC e no celular. Depois rode este
  echo  arquivo de novo.
  echo  Diagnostico salvo em: %DEST%\diagnostico-jarvis.txt
  echo  Esta janela NAO fecha sozinha. Pode fotografar.
  echo ============================================================
  pause
  exit /b 3
)
if not "%RC%"=="0" (
  echo.
  echo Diagnostico salvo em: %DEST%\diagnostico-jarvis.txt
  echo Esta janela NAO fecha sozinha. Pode fotografar pra Gi.
  pause
  exit /b 1
)

echo.
echo ============================================================
echo  Agora testa no celular, com o Tailscale ligado:
echo  https://artefam.tail6ae0d3.ts.net/health
echo  Se abrir, fala: JARVIS, servidor
echo  Pra abrir o painel neste PC: 5-ABRIR-PAINEL-JARVIS.bat
echo  Diagnostico salvo em: %DEST%\diagnostico-jarvis.txt
echo  Esta janela NAO fecha sozinha.
echo ============================================================
echo.
pause
endlocal
