# Abre o JARVIS como aplicativo neste PC (atalho da Area de
# Trabalho / Menu Iniciar / barra de tarefas aponta pra ca).
# 1. Garante servidor + ouvinte ligados (sincronizar-servidor).
# 2. Abre o painel em janela de app (Chrome/Edge --app: sem
#    barra de endereco, janela grande maximizada).
# Sem token em tela nenhuma.
$ErrorActionPreference = 'Continue'
$Destino = Join-Path $env:USERPROFILE 'JARVIS-Servidor'
$Url = 'http://127.0.0.1:8765/painel'

function Avisar([string]$Texto) {
  try {
    $w = New-Object -ComObject WScript.Shell
    $w.Popup($Texto, 0, 'JARVIS', 48) | Out-Null
  } catch { Write-Host $Texto }
}

$sync = Join-Path $Destino 'sincronizar-servidor.ps1'
if (-not (Test-Path -LiteralPath $sync)) {
  Avisar 'O JARVIS ainda nao esta instalado neste PC. Extraia o zip do servidor e rode o arquivo 1-INSTALAR-JARVIS.bat uma vez.'
  exit 1
}
& powershell -NoProfile -ExecutionPolicy Bypass -File $sync -PacoteDir $Destino -Destino $Destino | Out-Null
if ($LASTEXITCODE -ne 0) {
  Avisar 'O servidor do JARVIS nao ligou. Rode o arquivo 4-TESTAR-E-LIGAR-JARVIS.bat na pasta JARVIS-Servidor e mande foto da tela pra Gi (sem token nela).'
  exit 1
}
# Ouvinte em segundo plano (se ja estiver rodando, a trava dele
# faz esta copia sair sozinha).
$ouv = Join-Path $Destino 'iniciar-ouvinte-oculto.vbs'
if (Test-Path -LiteralPath $ouv) {
  Start-Process wscript.exe -ArgumentList ('"' + $ouv + '"')
}

$navegadores = @(
  (Join-Path $env:ProgramFiles 'Google\Chrome\Application\chrome.exe'),
  (Join-Path ${env:ProgramFiles(x86)} 'Google\Chrome\Application\chrome.exe'),
  (Join-Path $env:LocalAppData 'Google\Chrome\Application\chrome.exe'),
  (Join-Path ${env:ProgramFiles(x86)} 'Microsoft\Edge\Application\msedge.exe'),
  (Join-Path $env:ProgramFiles 'Microsoft\Edge\Application\msedge.exe')
)
foreach ($nav in $navegadores) {
  if ($nav -and (Test-Path -LiteralPath $nav)) {
    # --app = janela propria de aplicativo, sem barra de endereco.
    # Perfil padrao do navegador: a chave do painel ja colada vale.
    Start-Process -FilePath $nav -ArgumentList @("--app=$Url", '--start-maximized')
    exit 0
  }
}
Start-Process $Url
