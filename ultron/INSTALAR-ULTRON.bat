@echo off
chcp 65001 >nul
title INSTALAR ULTRON
echo ============================================
echo  ULTRON - instalacao em um passo
echo ============================================
set "SRC=%~dp0."
set "DEST=%USERPROFILE%\ULTRON"
if not exist "%DEST%" mkdir "%DEST%"

rem --- acha o Python
set "PY="
where py >nul 2>nul && set "PY=py -3"
if not defined PY where python >nul 2>nul && set "PY=python"
if not defined PY (
  echo [ERRO] Python nao encontrado. Instala o Python 3 de python.org
  echo marcando "Add python.exe to PATH" e roda este arquivo de novo.
  pause
  exit /b 1
)
echo Python: %PY%

rem --- para o JARVIS/ULTRON antigo (so processos deles)
powershell -NoProfile -Command "Get-CimInstance Win32_Process | Where-Object { $_.CommandLine -match 'jarvis_ouvinte|jarvis_server|ultron\.py|vigia\.py' } | ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }"
echo Processos antigos parados.

rem --- copia o ULTRON (um arquivo so)
copy /Y "%SRC%\ultron.py" "%DEST%\ultron.py" >nul
copy /Y "%SRC%\vigia.py" "%DEST%\vigia.py" >nul
if errorlevel 1 (
  echo [ERRO] Nao consegui copiar ultron.py. Extrai o zip inteiro
  echo e roda este arquivo de dentro da pasta extraida.
  pause
  exit /b 1
)
echo ULTRON copiado para %DEST%

rem --- bibliotecas (visivel, uma vez so)
echo Instalando bibliotecas de escuta (vosk, sounddevice)...
%PY% -m pip install --disable-pip-version-check vosk sounddevice
if errorlevel 1 (
  echo [ERRO] pip falhou. Confere a internet e roda de novo.
  pause
  exit /b 1
)

rem --- atalhos: iniciar com o Windows + painel na area de trabalho
powershell -NoProfile -Command "$py=(Get-Command py -ErrorAction SilentlyContinue).Source; if(-not $py){$py=(Get-Command python).Source}; $pyw=Join-Path (Split-Path $py) 'pythonw.exe'; if(-not (Test-Path $pyw)){$pyw=$py}; $w=New-Object -ComObject WScript.Shell; $s=$w.CreateShortcut([Environment]::GetFolderPath('Startup')+'\ULTRON.lnk'); $s.TargetPath=$pyw; $s.Arguments='\"%DEST%\vigia.py\"'; $s.WorkingDirectory='%DEST%'; $s.WindowStyle=7; $s.Save(); $d=$w.CreateShortcut([Environment]::GetFolderPath('Desktop')+'\ULTRON.lnk'); $d.TargetPath=$pyw; $d.Arguments='\"%DEST%\vigia.py\" --painel'; $d.WorkingDirectory='%DEST%'; $d.Save(); try{ $a=New-ScheduledTaskAction -Execute $pyw -Argument '\"%DEST%\vigia.py\"' -WorkingDirectory '%DEST%'; $g=New-ScheduledTaskTrigger -AtLogOn; $c=New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -StartWhenAvailable -RestartCount 999 -RestartInterval (New-TimeSpan -Minutes 1) -MultipleInstances IgnoreNew -ExecutionTimeLimit (New-TimeSpan -Hours 0); Register-ScheduledTask -TaskName 'ULTRON' -Action $a -Trigger $g -Settings $c -Force | Out-Null }catch{}"
echo Atalhos criados: sobe sozinho no login, vigia religa se cair.

rem --- Tailscale: celular alcanca o notebook (se tiver)
where tailscale >nul 2>nul && tailscale serve --bg 8777

rem --- liga agora e abre o painel
echo Ligando o ULTRON e esperando ele responder...
%PY% "%DEST%\vigia.py" --painel
if errorlevel 1 echo [AVISO] Painel nao respondeu ainda; o vigia segue tentando sozinho.
echo.
echo ============================================
echo  ULTRON ligado. Fala em voz normal: "Ultron, que horas sao?"
echo  Painel: http://127.0.0.1:8777/painel
echo  No celular: instala o APK, cola o endereco do Tailscale
echo  e a chave que esta em %DEST%\token.txt
echo  (nao manda foto da chave pra ninguem)
echo ============================================
pause
