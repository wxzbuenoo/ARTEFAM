@echo off
title Parar servidor JARVIS
rem Para o servidor agora. Ele volta sozinho no proximo login
rem do Windows (inicio automatico). Para tirar o inicio
rem automatico: Win+R, shell:startup, apagar "JARVIS Servidor".
powershell -NoProfile -Command "Get-CimInstance Win32_Process | Where-Object { $_.ProcessId -ne $PID -and ($_.CommandLine -like '*jarvis_server.py*' -or $_.CommandLine -like '*jarvis_ouvinte.py*' -or $_.CommandLine -like '*JARVIS-Servidor*iniciar-jarvis.bat*' -or $_.CommandLine -like '*JARVIS-Servidor*iniciar-ouvinte.bat*') } | ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }"
echo Servidor e ouvinte JARVIS parados.
pause
