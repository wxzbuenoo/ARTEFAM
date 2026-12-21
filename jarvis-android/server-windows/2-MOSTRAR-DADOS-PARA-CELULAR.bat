@echo off
setlocal EnableExtensions
title Dados para conectar o celular
rem Mostra endereco + token SO na tela deste notebook.
rem Nao mande print disto para ninguem, nem para a Gi.
set "DEST=%USERPROFILE%\JARVIS-Servidor"
set "TS="
where tailscale >nul 2>&1 && set "TS=tailscale"
if not defined TS if exist "%ProgramFiles%\Tailscale\tailscale.exe" set "TS=%ProgramFiles%\Tailscale\tailscale.exe"

echo Ligando/conferindo o endereco HTTPS privado...
if defined TS "%TS%" serve --bg --https=443 http://127.0.0.1:8765
echo.
echo === ENDERECO DO SERVIDOR (copie o https://...ts.net) ===
if defined TS "%TS%" serve status
if not defined TS echo Tailscale nao instalado: https://tailscale.com/download
echo.
echo === TOKEN (copie so para o app, nao compartilhe) ===
if exist "%DEST%\token.txt" type "%DEST%\token.txt"
if not exist "%DEST%\token.txt" echo Token nao existe ainda: rode 1-INSTALAR-JARVIS.bat
echo.
echo.
echo No celular: Tailscale ligado, mesma conta do notebook.
echo No app JARVIS: toque longo no nucleo, cole endereco e
echo token, Salvar. Depois fale: JARVIS, servidor
echo Se o Tailscale mostrar um link para ativar HTTPS/MagicDNS,
echo abra o link e ative, depois rode este arquivo de novo.
pause
endlocal
