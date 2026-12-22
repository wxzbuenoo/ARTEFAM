@echo off
setlocal EnableExtensions
title Instalar servidor JARVIS
rem ============================================================
rem  Servidor JARVIS no notebook da marcenaria (Windows)
rem  - Instala Python e Tailscale se faltarem (gratis, via winget)
rem  - Copia o servidor para %USERPROFILE%\JARVIS-Servidor
rem  - Gera o token AQUI neste notebook (nunca sai daqui)
rem  - Tela apaga, notebook NAO suspende (na tomada)
rem  - Inicia sozinho quando o Windows entra na sua conta
rem  - Celular acessa pelo Tailscale (HTTPS privado, sem abrir
rem    porta na internet)
rem ============================================================
set "SRC=%~dp0"
set "DEST=%USERPROFILE%\JARVIS-Servidor"

echo.
echo === 1/6 Conferindo o Python ===
rem NAO usar "where python": ele acha o atalho falso da Microsoft
rem Store (WindowsApps) e parece que tem Python, mas nao tem.
rem O detectar-python.ps1 so aceita Python real que executa,
rem instala via winget se faltar, e devolve o caminho absoluto.
set "PYEXE="
for /f "usebackq delims=" %%P in (`powershell -NoProfile -ExecutionPolicy Bypass -File "%SRC%detectar-python.ps1" -Instalar`) do set "PYEXE=%%P"
if not defined PYEXE goto sem_python
if not exist "%PYEXE%" goto sem_python
echo Python OK: %PYEXE%
goto python_pronto
:sem_python
echo.
echo Nao consegui instalar o Python sozinho.
echo Instale em https://www.python.org/downloads/ marcando
echo "Add python.exe to PATH" e rode este arquivo de novo.
pause
exit /b 1
:python_pronto

echo.
echo === 2/6 Copiando o servidor e gerando o token ===
if not exist "%DEST%" mkdir "%DEST%"
copy /y "%SRC%jarvis_server.py" "%DEST%\jarvis_server.py" >nul
copy /y "%SRC%iniciar-jarvis.bat" "%DEST%\iniciar-jarvis.bat" >nul
copy /y "%SRC%iniciar-oculto.vbs" "%DEST%\iniciar-oculto.vbs" >nul
copy /y "%SRC%detectar-python.ps1" "%DEST%\detectar-python.ps1" >nul
copy /y "%SRC%sincronizar-servidor.ps1" "%DEST%\sincronizar-servidor.ps1" >nul
copy /y "%SRC%4-TESTAR-E-LIGAR-JARVIS.bat" "%DEST%\4-TESTAR-E-LIGAR-JARVIS.bat" >nul
copy /y "%SRC%5-ABRIR-PAINEL-JARVIS.bat" "%DEST%\5-ABRIR-PAINEL-JARVIS.bat" >nul
copy /y "%SRC%6-PAINEL-AO-LIGAR-O-PC.bat" "%DEST%\6-PAINEL-AO-LIGAR-O-PC.bat" >nul
copy /y "%SRC%jarvis_ouvinte.py" "%DEST%\jarvis_ouvinte.py" >nul
copy /y "%SRC%iniciar-ouvinte.bat" "%DEST%\iniciar-ouvinte.bat" >nul
copy /y "%SRC%iniciar-ouvinte-oculto.vbs" "%DEST%\iniciar-ouvinte-oculto.vbs" >nul
copy /y "%SRC%7-LIGAR-OUVINTE-PC.bat" "%DEST%\7-LIGAR-OUVINTE-PC.bat" >nul
copy /y "%SRC%8-COLOCAR-JARVIS-NA-TELA.bat" "%DEST%\8-COLOCAR-JARVIS-NA-TELA.bat" >nul
copy /y "%SRC%abrir-jarvis.ps1" "%DEST%\abrir-jarvis.ps1" >nul
copy /y "%SRC%criar-atalhos-jarvis.ps1" "%DEST%\criar-atalhos-jarvis.ps1" >nul
copy /y "%SRC%jarvis-icone.ico" "%DEST%\jarvis-icone.ico" >nul
copy /y "%SRC%jarvis-icone.ico.b64" "%DEST%\jarvis-icone.ico.b64" >nul
rem Guarda o caminho absoluto do Python real: o inicio automatico
rem usa ele direto, sem depender de PATH nem do atalho da Store.
powershell -NoProfile -Command "Set-Content -LiteralPath (Join-Path $env:DEST 'python-caminho.txt') -Value $env:PYEXE -Encoding ascii"
if not exist "%DEST%\token.txt" (
  powershell -NoProfile -Command "$b=New-Object byte[] 32; [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($b); $t=([Convert]::ToBase64String($b) -replace '[+/=]','').Substring(0,40); [IO.File]::WriteAllText((Join-Path $env:DEST 'token.txt'),$t)"
)
if not exist "%DEST%\token.txt" (
  echo Falhou ao gerar o token. Rode de novo.
  pause
  exit /b 1
)
echo Servidor em %DEST% e token gerado so neste notebook.

echo.
echo === 3/6 Energia: tela apaga, notebook nao dorme ===
rem Na tomada: tela apaga em 2 min, nunca suspende nem hiberna,
rem fechar a tampa tambem nao suspende.
powercfg /change monitor-timeout-ac 2
powercfg /change standby-timeout-ac 0
powercfg /change hibernate-timeout-ac 0
powercfg /SETACVALUEINDEX SCHEME_CURRENT SUB_BUTTONS LIDACTION 0
powercfg /SETACTIVE SCHEME_CURRENT
echo Pronto. Deixe o notebook NA TOMADA e com a saida de ar livre.

echo.
echo === 4/6 Inicio automatico com o Windows ===
powershell -NoProfile -Command "$s=(New-Object -ComObject WScript.Shell).CreateShortcut((Join-Path ([Environment]::GetFolderPath('Startup')) 'JARVIS Servidor.lnk')); $s.TargetPath=(Join-Path $env:DEST 'iniciar-oculto.vbs'); $s.WorkingDirectory=$env:DEST; $s.Save()"
powershell -NoProfile -Command "$s=(New-Object -ComObject WScript.Shell).CreateShortcut((Join-Path ([Environment]::GetFolderPath('Startup')) 'JARVIS Ouvinte.lnk')); $s.TargetPath=(Join-Path $env:DEST 'iniciar-ouvinte-oculto.vbs'); $s.WorkingDirectory=$env:DEST; $s.Save()"
echo Ele liga sozinho quando voce entra no Windows.
rem Icone JARVIS na Area de Trabalho e no Menu Iniciar (app no PC).
powershell -NoProfile -ExecutionPolicy Bypass -File "%SRC%criar-atalhos-jarvis.ps1" -PacoteDir "%SRC%." -Destino "%DEST%"

echo.
echo === 5/6 Tailscale (acesso seguro do celular) ===
set "TS="
where tailscale >nul 2>&1 && set "TS=tailscale"
if not defined TS if exist "%ProgramFiles%\Tailscale\tailscale.exe" set "TS=%ProgramFiles%\Tailscale\tailscale.exe"
if not defined TS (
  echo Tailscale nao encontrado. Instalando gratis, aguarde...
  winget install -e --id Tailscale.Tailscale --accept-package-agreements --accept-source-agreements
  if exist "%ProgramFiles%\Tailscale\tailscale.exe" set "TS=%ProgramFiles%\Tailscale\tailscale.exe"
)
if defined TS (
  echo Tentando ligar o endereco HTTPS privado...
  "%TS%" serve --bg --https=443 http://127.0.0.1:8765
  if errorlevel 1 (
    echo.
    echo Ainda falta entrar na sua conta no Tailscale deste notebook
    echo e no celular, com a MESMA conta. Depois rode o arquivo
    echo 2-MOSTRAR-DADOS-PARA-CELULAR.bat
  )
) else (
  echo Instale o Tailscale em https://tailscale.com/download
  echo e entre com a mesma conta no notebook e no celular.
)

echo.
echo === 6/6 Ligando o servidor agora ===
rem Para qualquer servidor antigo antes: sem isso, trocar o token
rem nao valia na hora, porque o processo velho seguia rodando com
rem a chave antiga na memoria e segurando a porta 8765.
powershell -NoProfile -Command "Get-CimInstance Win32_Process | Where-Object { $_.ProcessId -ne $PID -and ($_.CommandLine -like '*jarvis_server.py*' -or $_.CommandLine -like '*JARVIS-Servidor*iniciar-jarvis.bat*') } | ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }"
timeout /t 2 /nobreak >nul
"%PYEXE%" "%DEST%\jarvis_ouvinte.py" --instalar
if errorlevel 1 echo Ouvinte nao instalou agora (internet?). Rode o arquivo 7 depois.
start "" wscript.exe "%DEST%\iniciar-oculto.vbs"
start "" wscript.exe "%DEST%\iniciar-ouvinte-oculto.vbs"
timeout /t 4 /nobreak >nul
powershell -NoProfile -Command "try { (Invoke-RestMethod http://127.0.0.1:8765/health -TimeoutSec 5) | Out-Null; Write-Host 'Servidor JARVIS ONLINE neste notebook.' } catch { Write-Host 'Servidor nao respondeu ainda. Ultimas linhas do registro:'; Get-Content (Join-Path $env:DEST 'jarvis-log.txt') -Tail 10 -ErrorAction SilentlyContinue; Write-Host 'Rode o arquivo 4-TESTAR-E-LIGAR-JARVIS.bat e mande foto da tela pra Gi (sem token nela).' }"

echo.
echo ============================================================
echo  FALTA SO VOCE:
echo  1. Abrir o Tailscale no notebook e no celular, mesma conta,
echo     e deixar ligado no celular.
echo  2. Rodar 2-MOSTRAR-DADOS-PARA-CELULAR.bat e copiar o
echo     endereco https e o token para o app JARVIS
echo     (toque longo no nucleo, colar, Salvar).
echo  3. Falar: JARVIS, servidor
echo  Nao mande print do token para ninguem, nem para a Gi.
echo ============================================================
pause
endlocal
