# Sincroniza o JARVIS do pacote extraido para a pasta instalada
# e garante servidor + ouvinte rodando na versao nova.
# Preserva token, memoria e cache: so sobrescreve codigo/scripts.
# Nunca mostra o token. Saida 0 = tudo online na versao alvo.
#
# v31 (correcao do "nao atualizou"): PARA os processos antes de
# copiar (arquivo em uso nao copia e o erro era engolido em
# silencio), copia SEMPRE, confere o hash de cada arquivo depois
# da copia e FALHA ALTO em portugues se algo nao copiar.
# Qualquer arquivo do pacote (4/5/7/8/icone) chama este sync,
# entao qualquer um atualiza servidor, ouvinte e atalhos.
param(
  [string]$PacoteDir = $PSScriptRoot,
  [string]$Destino = (Join-Path $env:USERPROFILE 'JARVIS-Servidor'),
  [switch]$ForcarReinicio
)
$ErrorActionPreference = 'Continue'
$Porta = 8765
$Saude = "http://127.0.0.1:$Porta/health"

function Versao-Arquivo([string]$Caminho, [string]$Padrao) {
  if (-not (Test-Path -LiteralPath $Caminho)) { return 0 }
  $m = Select-String -LiteralPath $Caminho -Pattern $Padrao |
    Select-Object -First 1
  if ($m) { return [int]$m.Matches[0].Groups[1].Value }
  return 0
}
function Versao-Servidor([string]$Caminho) {
  Versao-Arquivo $Caminho '^SERVER_VERSION\s*=\s*"(\d+)"'
}
function Versao-Ouvinte([string]$Caminho) {
  Versao-Arquivo $Caminho '^OUVINTE_VERSION\s*=\s*"(\d+)"'
}

function Versao-Rodando {
  try {
    $r = Invoke-RestMethod -Uri $Saude -TimeoutSec 3
    if ($null -ne $r.version) { return [int]$r.version }
    if ($null -ne $r.server_version) { return [int]$r.server_version }
    return 0
  } catch { return -1 }
}

function Parar-Jarvis {
  # Para servidor, ouvinte e os loops .bat que religariam os dois.
  # Sem isso o Windows nao deixa sobrescrever o .py em uso.
  Get-CimInstance Win32_Process |
    Where-Object {
      $_.ProcessId -ne $PID -and $_.CommandLine -and (
        $_.CommandLine -like '*jarvis_server.py*' -or
        $_.CommandLine -like '*jarvis_ouvinte.py*' -or
        $_.CommandLine -like '*JARVIS-Servidor*iniciar-jarvis.bat*' -or
        $_.CommandLine -like '*JARVIS-Servidor*iniciar-ouvinte.bat*')
    } |
    ForEach-Object {
      Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue
    }
  Start-Sleep -Seconds 2
}

function Ligar-OuvinteEAtalhos {
  $ouv = Join-Path $Destino 'iniciar-ouvinte-oculto.vbs'
  if (Test-Path -LiteralPath $ouv) {
    Start-Process wscript.exe -ArgumentList ('"' + $ouv + '"')
  }
  # Atalhos JARVIS (Area de Trabalho + Menu Iniciar): recria
  # sempre, pra apontarem pro codigo novo. Melhor esforco.
  try {
    $criar = Join-Path $Destino 'criar-atalhos-jarvis.ps1'
    if (Test-Path -LiteralPath $criar) {
      & powershell -NoProfile -ExecutionPolicy Bypass -File $criar `
        -PacoteDir $Destino -Destino $Destino | Out-Null
    }
  } catch { }
}

if (-not (Test-Path -LiteralPath (Join-Path $Destino 'token.txt'))) {
  Write-Host "Nao achei a instalacao do JARVIS em $Destino."
  Write-Host 'Rode primeiro o arquivo 1-INSTALAR-JARVIS.bat deste pacote.'
  exit 2
}

$verPacote = Versao-Servidor (Join-Path $PacoteDir 'jarvis_server.py')
$verInstalada = Versao-Servidor (Join-Path $Destino 'jarvis_server.py')
$alvo = [Math]::Max($verPacote, $verInstalada)
if ($alvo -le 0) {
  Write-Host 'Nao consegui ler a versao do servidor no pacote nem na instalacao.'
  Write-Host 'Extraia o zip de novo e rode este arquivo de dentro da pasta extraida.'
  exit 2
}
$mesmaPasta = ([IO.Path]::GetFullPath($PacoteDir).TrimEnd('\') -eq
               [IO.Path]::GetFullPath($Destino).TrimEnd('\'))
$rodando = Versao-Rodando

# Atalho do icone / pasta instalada: ja esta tudo na versao alvo
# e rodando -> so garante ouvinte + atalhos, sem reiniciar a toa.
if ($mesmaPasta -and -not $ForcarReinicio -and $rodando -ge $alvo) {
  Write-Host "Servidor JARVIS versao $rodando ja esta online."
  Ligar-OuvinteEAtalhos
  exit 0
}

# ---- Copia de verdade: para, copia tudo, confere hash ----
# Servidor/ouvinte so copiam se o pacote nao for mais velho que o
# instalado (autoatualizacao pode ter adiantado a instalacao);
# scripts e atalhos copiam sempre.
$ouvPacote = Versao-Ouvinte (Join-Path $PacoteDir 'jarvis_ouvinte.py')
$ouvInstalado = Versao-Ouvinte (Join-Path $Destino 'jarvis_ouvinte.py')
$arquivos = @('iniciar-jarvis.bat', 'iniciar-oculto.vbs',
  'detectar-python.ps1', 'sincronizar-servidor.ps1',
  '4-TESTAR-E-LIGAR-JARVIS.bat', '5-ABRIR-PAINEL-JARVIS.bat',
  '6-PAINEL-AO-LIGAR-O-PC.bat',
  'iniciar-ouvinte.bat', 'iniciar-ouvinte-oculto.vbs',
  '7-LIGAR-OUVINTE-PC.bat', '8-COLOCAR-JARVIS-NA-TELA.bat',
  'abrir-jarvis.ps1', 'criar-atalhos-jarvis.ps1',
  'jarvis-icone.ico', 'jarvis-icone.ico.b64')
if ($verPacote -ge $verInstalada) { $arquivos += 'jarvis_server.py' }
if ($ouvPacote -ge $ouvInstalado) { $arquivos += 'jarvis_ouvinte.py' }

if (-not $mesmaPasta) {
  Write-Host "Atualizando o JARVIS instalado para a versao $alvo..."
  Write-Host 'Parando servidor e ouvinte pra copiar sem erro...'
  Parar-Jarvis
  $falhas = @()
  foreach ($a in $arquivos) {
    $origem = Join-Path $PacoteDir $a
    $destinoArq = Join-Path $Destino $a
    if (-not (Test-Path -LiteralPath $origem)) { continue }
    try {
      Copy-Item -LiteralPath $origem -Destination $destinoArq `
        -Force -ErrorAction Stop
    } catch {
      $falhas += "$a (nao copiou: $($_.Exception.Message))"
      continue
    }
    $h1 = (Get-FileHash -LiteralPath $origem -Algorithm SHA256).Hash
    $h2 = (Get-FileHash -LiteralPath $destinoArq -Algorithm SHA256).Hash
    if ($h1 -ne $h2) { $falhas += "$a (copia diferente do pacote)" }
  }
  if ($falhas.Count -gt 0) {
    Write-Host ''
    Write-Host '============================================================'
    Write-Host ' NAO CONSEGUI ATUALIZAR estes arquivos:'
    $falhas | ForEach-Object { Write-Host "  - $_" }
    Write-Host ' Feche o painel do JARVIS, espere 10 segundos e rode'
    Write-Host ' este arquivo de novo. Se repetir, manda foto DESTA'
    Write-Host ' tela pra Gi. Nao tem token nela.'
    Write-Host '============================================================'
    exit 1
  }
  $verDepois = Versao-Servidor (Join-Path $Destino 'jarvis_server.py')
  if ($verDepois -lt $alvo) {
    Write-Host "O servidor instalado ficou na versao $verDepois, alvo era $alvo."
    Write-Host 'Manda foto DESTA tela pra Gi. Nao tem token nela.'
    exit 1
  }
  Write-Host "Arquivos copiados e conferidos (servidor versao $verDepois)."
} else {
  Parar-Jarvis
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
    Ligar-OuvinteEAtalhos
    Write-Host 'Ouvinte em segundo plano ligado e atalhos conferidos.'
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
