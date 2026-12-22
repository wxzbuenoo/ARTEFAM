# Sincroniza o servidor JARVIS do pacote extraido para a pasta
# instalada e garante que o processo rodando e a versao nova.
# Preserva token, memoria e cache: so sobrescreve codigo e scripts.
# Nunca mostra o token. Saida 0 = servidor novo online.
param(
  [string]$PacoteDir = $PSScriptRoot,
  [string]$Destino = (Join-Path $env:USERPROFILE 'JARVIS-Servidor'),
  [switch]$ForcarReinicio
)
$ErrorActionPreference = 'Continue'
$Porta = 8765
$Saude = "http://127.0.0.1:$Porta/health"

function Versao-Arquivo([string]$Caminho) {
  if (-not (Test-Path -LiteralPath $Caminho)) { return 0 }
  $m = Select-String -LiteralPath $Caminho -Pattern '^SERVER_VERSION\s*=\s*"(\d+)"' | Select-Object -First 1
  if ($m) { return [int]$m.Matches[0].Groups[1].Value }
  return 0
}

function Versao-Rodando {
  try {
    $r = Invoke-RestMethod -Uri $Saude -TimeoutSec 3
    if ($null -ne $r.version) { return [int]$r.version }
    if ($null -ne $r.server_version) { return [int]$r.server_version }
    return 0
  } catch { return -1 }
}

function Garantir-Icone {
  # Icone JARVIS na Area de Trabalho/Menu Iniciar, uma vez so.
  # Melhor esforco: nunca derruba a sincronizacao.
  try {
    $atalho = Join-Path ([Environment]::GetFolderPath('Desktop')) 'JARVIS.lnk'
    if (Test-Path -LiteralPath $atalho) { return }
    foreach ($dir in @($PacoteDir, $Destino)) {
      $criar = Join-Path $dir 'criar-atalhos-jarvis.ps1'
      if (Test-Path -LiteralPath $criar) {
        & powershell -NoProfile -ExecutionPolicy Bypass -File $criar -PacoteDir $dir -Destino $Destino | Out-Null
        return
      }
    }
  } catch { }
}

if (-not (Test-Path -LiteralPath (Join-Path $Destino 'token.txt'))) {
  Write-Host "Nao achei a instalacao do JARVIS em $Destino."
  Write-Host 'Rode primeiro o arquivo 1-INSTALAR-JARVIS.bat deste pacote.'
  exit 2
}

$verPacote = Versao-Arquivo (Join-Path $PacoteDir 'jarvis_server.py')
$verInstalada = Versao-Arquivo (Join-Path $Destino 'jarvis_server.py')
$alvo = [Math]::Max($verPacote, $verInstalada)
if ($alvo -le 0) {
  Write-Host 'Nao consegui ler a versao do servidor no pacote nem na instalacao.'
  Write-Host 'Extraia o zip de novo e rode este arquivo de dentro da pasta extraida.'
  exit 2
}

# Pacote mais novo que a instalacao: copia codigo e scripts.
# Token, memoria e cache ficam intactos (nao sao tocados).
# Se a instalacao ja e mais nova (autoatualizacao), nao rebaixa.
if ($verPacote -gt $verInstalada) {
  Write-Host "Atualizando o servidor instalado: versao $verInstalada -> $verPacote..."
  $arquivos = @('jarvis_server.py', 'iniciar-jarvis.bat', 'iniciar-oculto.vbs',
    'detectar-python.ps1', 'sincronizar-servidor.ps1',
    '4-TESTAR-E-LIGAR-JARVIS.bat', '5-ABRIR-PAINEL-JARVIS.bat',
    '6-PAINEL-AO-LIGAR-O-PC.bat', 'jarvis_ouvinte.py',
    'iniciar-ouvinte.bat', 'iniciar-ouvinte-oculto.vbs',
    '7-LIGAR-OUVINTE-PC.bat', '8-COLOCAR-JARVIS-NA-TELA.bat',
    'abrir-jarvis.ps1', 'criar-atalhos-jarvis.ps1',
    'jarvis-icone.ico', 'jarvis-icone.ico.b64')
  foreach ($a in $arquivos) {
    $origem = Join-Path $PacoteDir $a
    if (Test-Path -LiteralPath $origem) {
      Copy-Item -LiteralPath $origem -Destination (Join-Path $Destino $a) -Force
    }
  }
}

$rodando = Versao-Rodando
if (-not $ForcarReinicio -and $rodando -ge $alvo) {
  Write-Host "Servidor JARVIS versao $rodando ja esta online."
  Garantir-Icone
  exit 0
}
if ($rodando -ge 0 -and $rodando -lt $alvo) {
  Write-Host "O servidor rodando ainda e a versao $rodando. Reiniciando na versao $alvo..."
} elseif ($rodando -lt 0) {
  Write-Host "Servidor parado. Ligando a versao $alvo..."
} else {
  Write-Host "Reiniciando o servidor versao $alvo..."
}

# Python real pelo caminho absoluto (nunca o atalho da Microsoft Store).
$py = $null
$caminhoPy = Join-Path $Destino 'python-caminho.txt'
if (Test-Path -LiteralPath $caminhoPy) {
  $candidato = (Get-Content -LiteralPath $caminhoPy -Raw).Trim()
  if ($candidato -and $candidato -notmatch 'Microsoft\\WindowsApps' -and (Test-Path -LiteralPath $candidato)) {
    $py = $candidato
  }
}
if (-not $py) {
  foreach ($dir in @($PacoteDir, $Destino)) {
    $detector = Join-Path $dir 'detectar-python.ps1'
    if (-not $py -and (Test-Path -LiteralPath $detector)) {
      $py = (& powershell -NoProfile -ExecutionPolicy Bypass -File $detector -Instalar | Select-Object -Last 1)
      if ($py) { $py = $py.Trim() }
      if ($py -and -not (Test-Path -LiteralPath $py)) { $py = $null }
    }
  }
}
if (-not $py) {
  Write-Host 'Nao consegui achar nem instalar o Python real neste notebook.'
  Write-Host 'Instale em https://www.python.org/downloads/ marcando "Add python.exe to PATH" e rode de novo.'
  Write-Host 'Pode mandar foto desta tela pra Gi: nao tem token nela.'
  exit 1
}
Set-Content -LiteralPath $caminhoPy -Value $py -Encoding ascii
Write-Host "Python: $py"

# Para o processo antigo (e o loop iniciar-jarvis, pra nao religa-lo).
Get-CimInstance Win32_Process |
  Where-Object { $_.ProcessId -ne $PID -and ($_.CommandLine -like '*jarvis_server.py*' -or $_.CommandLine -like '*JARVIS-Servidor*iniciar-jarvis.bat*') } |
  ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }
Start-Sleep -Seconds 2

$token = (Get-Content -LiteralPath (Join-Path $Destino 'token.txt') -Raw).Trim()
$env:JARVIS_TOKEN = $token
$env:JARVIS_HOST = '127.0.0.1'
$env:JARVIS_PORT = "$Porta"
$log = Join-Path $Destino 'jarvis-log.txt'
$erro = Join-Path $Destino 'jarvis-erro.txt'
Remove-Item -LiteralPath $log, $erro -Force -ErrorAction SilentlyContinue
Start-Process -FilePath $py -ArgumentList 'jarvis_server.py' -WorkingDirectory $Destino `
  -WindowStyle Hidden -RedirectStandardOutput $log -RedirectStandardError $erro

# So considera pronto quando o /health responde a versao alvo.
$limite = (Get-Date).AddSeconds(40)
while ((Get-Date) -lt $limite) {
  Start-Sleep -Seconds 1
  $v = Versao-Rodando
  if ($v -ge $alvo) {
    Write-Host "SERVIDOR ONLINE neste notebook, versao $v."
    # Ouvinte nativo (v30): escuta em segundo plano sem a aba.
    # Se ja estiver rodando, a trava dele faz esta copia sair.
    $ouv = Join-Path $Destino 'iniciar-ouvinte-oculto.vbs'
    if (Test-Path -LiteralPath $ouv) {
      Start-Process wscript.exe -ArgumentList ('"' + $ouv + '"')
    }
    Garantir-Icone
    exit 0
  }
}

Write-Host ''
Write-Host '============================================================'
Write-Host " O SERVIDOR NAO SUBIU na versao $alvo. O erro foi este:"
Write-Host '============================================================'
foreach ($arq in @($erro, $log)) {
  if (Test-Path -LiteralPath $arq) {
    (Get-Content -LiteralPath $arq -Tail 15 -ErrorAction SilentlyContinue) |
      ForEach-Object { $_ -replace [regex]::Escape($token), '[token oculto]' }
  }
}
Write-Host ''
Write-Host 'Manda foto DESTA tela pra Gi. Nao tem token nela.'
exit 1
