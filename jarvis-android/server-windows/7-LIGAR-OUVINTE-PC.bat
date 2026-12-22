@echo off
setlocal EnableExtensions
title Ouvinte JARVIS neste PC
rem ============================================================
rem  Escuta de verdade em segundo plano no Windows (v30):
rem  sem depender da aba do painel aberta ou focada.
rem  Baixa uma vez o modelo de voz offline (~31 MB) e as
rem  bibliotecas, liga o inicio automatico e ja comeca a ouvir.
rem  Depois e so falar: JARVIS, que horas sao
rem  Pode mandar foto desta tela pra Gi: nao tem token nela.
rem ============================================================
set "SRC=%~dp0"
set "DEST=%USERPROFILE%\JARVIS-Servidor"

echo.
echo === 1/4 Atualizando o servidor e copiando o ouvinte ===
powershell -NoProfile -ExecutionPolicy Bypass -File "%SRC%sincronizar-servidor.ps1" -PacoteDir "%SRC%." -Destino "%DEST%"
if errorlevel 1 (
  echo.
  echo O servidor nao ficou pronto. Veja o diagnostico acima e
  echo rode o arquivo 1-INSTALAR-JARVIS.bat se for a primeira vez.
  pause
  exit /b 1
)
for %%F in (jarvis_ouvinte.py iniciar-ouvinte.bat iniciar-ouvinte-oculto.vbs 7-LIGAR-OUVINTE-PC.bat 8-COLOCAR-JARVIS-NA-TELA.bat abrir-jarvis.ps1 criar-atalhos-jarvis.ps1 jarvis-icone.ico jarvis-icone.ico.b64) do copy /y "%SRC%%%F" "%DEST%\%%F" >nul

echo.
echo === 2/4 Python de verdade ===
set "PYEXE="
if exist "%DEST%\python-caminho.txt" set /p PYEXE=<"%DEST%\python-caminho.txt"
if defined PYEXE if not exist "%PYEXE%" set "PYEXE="
if not defined PYEXE for /f "usebackq delims=" %%P in (`powershell -NoProfile -ExecutionPolicy Bypass -File "%SRC%detectar-python.ps1" -Instalar`) do set "PYEXE=%%P"
if not defined PYEXE (
  echo Nao achei o Python real. Rode o arquivo 1 e tente de novo.
  pause
  exit /b 1
)
echo Python OK: %PYEXE%

echo.
echo === 3/4 Baixando o ouvido offline (uma vez so, ~31 MB) ===
"%PYEXE%" "%DEST%\jarvis_ouvinte.py" --instalar
if errorlevel 1 (
  echo.
  echo Falhou baixar/instalar o ouvinte. Confira a internet e
  echo rode este arquivo de novo. Foto desta tela pode mandar.
  pause
  exit /b 1
)

echo.
echo === 4/4 Ligando agora e no inicio do Windows ===
powershell -NoProfile -Command "$s=(New-Object -ComObject WScript.Shell).CreateShortcut((Join-Path ([Environment]::GetFolderPath('Startup')) 'JARVIS Ouvinte.lnk')); $s.TargetPath=(Join-Path $env:DEST 'iniciar-ouvinte-oculto.vbs'); $s.WorkingDirectory=$env:DEST; $s.Save()"
rem Icone JARVIS na Area de Trabalho e no Menu Iniciar (app no PC).
powershell -NoProfile -ExecutionPolicy Bypass -File "%SRC%criar-atalhos-jarvis.ps1" -PacoteDir "%SRC%." -Destino "%DEST%"
start "" wscript.exe "%DEST%\iniciar-ouvinte-oculto.vbs"
timeout /t 6 /nobreak >nul
powershell -NoProfile -Command "try { $s=Get-Content (Join-Path $env:DEST 'ouvinte-status.json') -Raw | ConvertFrom-Json; if ($s.ouvindo) { Write-Host 'OUVINTE LIGADO: ele ja esta ouvindo em segundo plano.' } else { Write-Host ('Ouvinte ainda nao ligou: ' + $s.erro) } } catch { Write-Host 'Ouvinte ligando... espere 1 minuto e fale: JARVIS, que horas sao' }"
echo.
echo Pronto: pode fechar o painel. Fale "JARVIS, que horas sao"
echo de qualquer lugar do comodo. Se nao responder, confira o
echo microfone: Configuracoes do Windows ^> Privacidade ^> Microfone
echo (permitir que aplicativos da area de trabalho acessem).
pause
endlocal
