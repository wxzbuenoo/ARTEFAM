@echo off
setlocal EnableExtensions EnableDelayedExpansion
title Colocar o JARVIS na tela deste PC
rem ============================================================
rem  Coloca o JARVIS como aplicativo neste PC, uma vez so:
rem  icone do reator na Area de Trabalho e no Menu Iniciar.
rem  Clicar abre o painel em janela de app (sem barra de
rem  endereco), ja ligando servidor + ouvinte se precisarem.
rem  Pode mandar foto desta tela pra Gi: nao tem token nela.
rem ============================================================
set "SRC=%~dp0"
set "DEST=%USERPROFILE%\JARVIS-Servidor"

echo.
echo === 1/3 Conferindo o servidor instalado ===
if exist "%SRC%sincronizar-servidor.ps1" (
  powershell -NoProfile -ExecutionPolicy Bypass -File "%SRC%sincronizar-servidor.ps1" -PacoteDir "%SRC%." -Destino "%DEST%"
  set "RC=!ERRORLEVEL!"
  if "!RC!"=="3" echo Servidor local OK, tailnet nao: criando o icone mesmo assim.
  if not "!RC!"=="0" if not "!RC!"=="3" (
    echo.
    echo O servidor nao ficou pronto. Se for a primeira vez neste
    echo PC, rode o arquivo 1-INSTALAR-JARVIS.bat e depois este.
    pause
    exit /b 1
  )
) else if not exist "%DEST%\token.txt" (
  echo Nao achei a instalacao do JARVIS neste PC.
  echo Extraia o zip mais novo e rode o arquivo 1 primeiro.
  pause
  exit /b 1
)

echo.
echo === 2/3 Criando o icone JARVIS ===
set "CRIAR=%SRC%criar-atalhos-jarvis.ps1"
if not exist "%CRIAR%" set "CRIAR=%DEST%\criar-atalhos-jarvis.ps1"
powershell -NoProfile -ExecutionPolicy Bypass -File "%CRIAR%" -PacoteDir "%SRC%." -Destino "%DEST%"
if errorlevel 1 (
  echo Falhou criar os atalhos. Manda foto desta tela pra Gi.
  pause
  exit /b 1
)

echo.
echo === 3/3 Abrindo o JARVIS pra voce ver ===
powershell -NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File "%DEST%\abrir-jarvis.ps1"
echo.
echo Pronto: o icone JARVIS esta na Area de Trabalho e no Menu
echo Iniciar. Clicar nele abre o painel como aplicativo.
echo Diagnostico em: %DEST%\diagnostico-jarvis.txt
echo Esta janela NAO fecha sozinha.
pause
endlocal
