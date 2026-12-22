@echo off
setlocal EnableExtensions
title Painel JARVIS ao ligar o PC (opcional)
rem ============================================================
rem  OPCIONAL: abre o painel sozinho quando voce entra no
rem  Windows. Rode de novo pra desligar. Nada e forcado.
rem ============================================================
set "ATALHO=%APPDATA%\Microsoft\Windows\Start Menu\Programs\Startup\Painel-JARVIS.bat"
if exist "%ATALHO%" (
  del "%ATALHO%"
  echo Painel automatico DESLIGADO. Ele nao abre mais sozinho.
  pause
  goto fim
)
set "ALVO=%~dp05-ABRIR-PAINEL-JARVIS.bat"
if not exist "%ALVO%" set "ALVO=%USERPROFILE%\JARVIS-Servidor\5-ABRIR-PAINEL-JARVIS.bat"
if not exist "%ALVO%" (
  echo Nao achei o arquivo 5-ABRIR-PAINEL-JARVIS.bat.
  echo Extraia o zip de novo e rode este arquivo de la.
  pause
  goto fim
)
> "%ATALHO%" echo @echo off
>> "%ATALHO%" echo timeout /t 20 /nobreak ^>nul
>> "%ATALHO%" echo call "%ALVO%"
echo Painel automatico LIGADO: ele abre sozinho uns 20 segundos
echo depois que voce entrar no Windows. Rode este arquivo de
echo novo se quiser desligar.
pause
:fim
endlocal
