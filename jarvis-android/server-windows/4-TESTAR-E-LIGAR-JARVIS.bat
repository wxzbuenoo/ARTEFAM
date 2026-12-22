@echo off
setlocal EnableExtensions
title Testar e ligar o servidor JARVIS
rem ============================================================
rem  Se o celular mostrar erro 502, rode este arquivo no
rem  notebook. Ele liga o servidor de novo e mostra na tela
rem  se ficou ONLINE ou qual foi o erro.
rem  Esta tela NAO mostra o token: pode mandar foto dela.
rem ============================================================
set "DEST=%USERPROFILE%\JARVIS-Servidor"

echo.
echo === Testando o servidor JARVIS neste notebook ===
echo.

if not exist "%DEST%\jarvis_server.py" goto sem_instalacao
if not exist "%DEST%\token.txt" goto sem_instalacao

rem Python real pelo caminho absoluto. NAO usar "where python":
rem ele acha o atalho falso da Microsoft Store (WindowsApps).
rem O detectar-python.ps1 rejeita esse atalho, instala o Python
rem via winget se faltar, e devolve o caminho de verdade.
set "PYEXE="
if exist "%DEST%\python-caminho.txt" set /p PYEXE=<"%DEST%\python-caminho.txt"
if defined PYEXE echo %PYEXE%| findstr /i /c:"\Microsoft\WindowsApps\" >nul && set "PYEXE="
if defined PYEXE if not exist "%PYEXE%" set "PYEXE="
if not defined PYEXE if exist "%~dp0detectar-python.ps1" for /f "usebackq delims=" %%P in (`powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0detectar-python.ps1" -Instalar`) do set "PYEXE=%%P"
if not defined PYEXE if exist "%DEST%\detectar-python.ps1" for /f "usebackq delims=" %%P in (`powershell -NoProfile -ExecutionPolicy Bypass -File "%DEST%\detectar-python.ps1" -Instalar`) do set "PYEXE=%%P"
if not defined PYEXE goto sem_python
if not exist "%PYEXE%" goto sem_python
echo Python: %PYEXE%
rem Atualiza a instalacao com os scripts novos e o caminho do
rem Python, para o inicio automatico tambem ficar corrigido.
powershell -NoProfile -Command "Set-Content -LiteralPath (Join-Path $env:DEST 'python-caminho.txt') -Value $env:PYEXE -Encoding ascii"
if exist "%~dp0iniciar-jarvis.bat" copy /y "%~dp0iniciar-jarvis.bat" "%DEST%\iniciar-jarvis.bat" >nul
if exist "%~dp0detectar-python.ps1" copy /y "%~dp0detectar-python.ps1" "%DEST%\detectar-python.ps1" >nul
rem v27: atualiza o cerebro do servidor com o arquivo novo do zip
if exist "%~dp0jarvis_server.py" copy /y "%~dp0jarvis_server.py" "%DEST%\jarvis_server.py" >nul
if exist "%~dp05-ABRIR-PAINEL-JARVIS.bat" copy /y "%~dp05-ABRIR-PAINEL-JARVIS.bat" "%DEST%\5-ABRIR-PAINEL-JARVIS.bat" >nul
if exist "%~dp06-PAINEL-AO-LIGAR-O-PC.bat" copy /y "%~dp06-PAINEL-AO-LIGAR-O-PC.bat" "%DEST%\6-PAINEL-AO-LIGAR-O-PC.bat" >nul

echo Parando qualquer servidor antigo...
powershell -NoProfile -Command "Get-CimInstance Win32_Process | Where-Object { $_.ProcessId -ne $PID -and $_.CommandLine -like '*jarvis_server.py*' } | ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }"
timeout /t 2 /nobreak >nul

echo Ligando o servidor de novo, com registro do erro se cair...
cd /d "%DEST%"
set /p JARVIS_TOKEN=<token.txt
set JARVIS_HOST=127.0.0.1
set JARVIS_PORT=8765
if exist "%DEST%\jarvis-log.txt" del "%DEST%\jarvis-log.txt" >nul 2>&1
if exist "%DEST%\jarvis-erro.txt" del "%DEST%\jarvis-erro.txt" >nul 2>&1
powershell -NoProfile -Command "Start-Process -FilePath $env:PYEXE -ArgumentList 'jarvis_server.py' -WorkingDirectory $env:DEST -WindowStyle Hidden -RedirectStandardOutput (Join-Path $env:DEST 'jarvis-log.txt') -RedirectStandardError (Join-Path $env:DEST 'jarvis-erro.txt')"
timeout /t 5 /nobreak >nul

echo Conferindo se ele respondeu...
powershell -NoProfile -Command "try { Invoke-RestMethod http://127.0.0.1:8765/health -TimeoutSec 5 | Out-Null; exit 0 } catch { exit 1 }"
if errorlevel 1 goto falhou

echo.
echo ============================================================
echo  SERVIDOR ONLINE neste notebook.
echo  Agora testa no celular, com o Tailscale ligado:
echo  https://artefam.tail6ae0d3.ts.net/health
echo  Se abrir, fala: JARVIS, servidor
echo ============================================================
goto fim

:falhou
echo.
echo ============================================================
echo  O SERVIDOR NAO SUBIU. O erro foi este:
echo ============================================================
if exist "%DEST%\jarvis-erro.txt" type "%DEST%\jarvis-erro.txt"
if exist "%DEST%\jarvis-log.txt" type "%DEST%\jarvis-log.txt"
echo.
echo Manda foto DESTA tela pra Gi. Nao tem token nela.
goto fim

:sem_instalacao
echo Nao achei a instalacao em %DEST%.
echo Rode primeiro o arquivo 1-INSTALAR-JARVIS.bat.
goto fim

:sem_python
echo Nao consegui instalar o Python sozinho.
echo Instale em https://www.python.org/downloads/ marcando
echo "Add python.exe to PATH", depois rode este arquivo de novo.
echo Manda foto DESTA tela pra Gi. Nao tem token nela.
goto fim

:fim
echo.
pause
endlocal
