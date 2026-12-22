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
# v36: o .bat passava -PacoteDir "%~dp0" e o %~dp0 termina em
# barra; barra+aspa vira aspa escapada e o PowerShell recebia o
# caminho com uma aspa grudada no fim ("Caracteres invalidos no
# caminho", versao lida como v0). Limpa qualquer caminho vindo de
# argumento/arquivo/env: espacos, aspas nas pontas, CR/LF/controle.
function Limpar-Caminho([string]$Caminho) {
  if ($null -eq $Caminho) { return $Caminho }
  $c = $Caminho -replace '[\x00-\x1F\x7F]', ''
  $c = $c.Trim()
  $c = $c.Trim('"').Trim()
  $c = $c.TrimEnd('\', '"').Trim()
  if ($c -match '^[A-Za-z]:$') { $c = $c + '\' }
  return $c
}
$PacoteDir = Limpar-Caminho $PacoteDir
$Destino = Limpar-Caminho $Destino
$Porta = 8765
$Saude = "http://127.0.0.1:$Porta/health"

function Versao-Arquivo([string]$Caminho, [string]$Padrao) {
  $Caminho = Limpar-Caminho $Caminho
  if (-not $Caminho) { return -1 }
  try { $existe = Test-Path -LiteralPath $Caminho } catch { return -1 }
  if (-not $existe) { return -1 }
  $m = Select-String -LiteralPath $Caminho -Pattern $Padrao |
    Select-Object -First 1
  if ($m) { return [int]$m.Matches[0].Groups[1].Value }
  return -1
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


# ---- Diagnostico legivel + reparo do Tailscale Serve ----
# Causa provavel do "empty reply" no endereco tailnet com o
# servidor rodando: o Serve parado/apontando pra porta errada, ou
# servidor preso segurando a porta sem responder. Aqui a gente
# mede os dois lados (local x tailnet), religa o Serve de forma
# segura e grava tudo em diagnostico-jarvis.txt (SEM token).
$script:DiagLinhas = @()
function Diag([string]$Linha) {
  $script:DiagLinhas += $Linha
  Write-Host $Linha
}
function Health-Detalhe([string]$Url) {
  try {
    $r = Invoke-WebRequest -Uri $Url -TimeoutSec 5 -UseBasicParsing
    return "OK HTTP $($r.StatusCode): $($r.Content)"
  } catch {
    $msg = $_.Exception.Message
    if ($_.Exception.Response) {
      return "FALHOU HTTP $([int]$_.Exception.Response.StatusCode): $msg"
    }
    return "FALHOU: $msg"
  }
}
function Achar-Tailscale {
  $cmd = Get-Command tailscale -ErrorAction SilentlyContinue
  if ($cmd) { return $cmd.Source }
  foreach ($c in @("$env:ProgramFiles\Tailscale\tailscale.exe",
                   "${env:ProgramFiles(x86)}\Tailscale\tailscale.exe")) {
    if (Test-Path -LiteralPath $c) { return $c }
  }
  return $null
}
function Nome-Tailnet([string]$Ts) {
  try {
    $j = (& $Ts status --json 2>$null | Out-String) | ConvertFrom-Json
    if ($j.Self.DNSName) { return $j.Self.DNSName.TrimEnd('.') }
  } catch { }
  return $null
}
function Reparar-Serve {
  # So mexe no Serve se o servidor local ja responde: religar o
  # proxy pra porta certa e idempotente e nao derruba nada.
  $ts = Achar-Tailscale
  if (-not $ts) {
    Diag 'Tailscale: nao encontrado neste PC (instale e entre na mesma conta do celular).'
    return $false
  }
  Diag "Tailscale: $ts"
  $nome = Nome-Tailnet $ts
  if ($nome) { Diag "Endereco tailnet deste PC: https://$nome/health" }
  $antes = (& $ts serve status 2>&1 | Out-String).Trim()
  Diag "Serve antes: $(if ($antes) { $antes } else { '(vazio: Serve parado)' })"
  & $ts serve --bg --https=443 "http://127.0.0.1:$Porta" 2>&1 |
    ForEach-Object { Diag "Serve religar: $_" }
  Start-Sleep -Seconds 2
  $depois = (& $ts serve status 2>&1 | Out-String).Trim()
  Diag "Serve depois: $(if ($depois) { $depois } else { '(vazio)' })"
  if (-not $nome) {
    Diag 'TAILNET: nao consegui ler o nome deste PC no Tailscale. Confira se ele esta ligado e logado.'
    return $false
  }
  $teste = Health-Detalhe "https://$nome/health"
  Diag "Health tailnet (https://$nome/health): $teste"
  if ($teste -like 'OK*') { return $true }
  # Segunda tentativa: zera a config do Serve e reaplica limpa.
  Diag 'Tailnet ainda nao respondeu. Zerando o Serve e reaplicando...'
  & $ts serve reset 2>&1 | ForEach-Object { Diag "Serve reset: $_" }
  & $ts serve --bg --https=443 "http://127.0.0.1:$Porta" 2>&1 |
    ForEach-Object { Diag "Serve reaplicar: $_" }
  Start-Sleep -Seconds 3
  $teste2 = Health-Detalhe "https://$nome/health"
  Diag "Health tailnet apos reset: $teste2"
  return ($teste2 -like 'OK*')
}
function Salvar-Diagnostico([string]$Resumo) {
  $linhas = @()
  $linhas += "=== DIAGNOSTICO JARVIS $(Get-Date -Format 'yyyy-MM-dd HH:mm:ss') ==="
  $linhas += "Resumo: $Resumo"
  $linhas += "Pasta instalada: $Destino"
  $linhas += "Versao do servidor no arquivo: $(Versao-Servidor (Join-Path $Destino 'jarvis_server.py'))"
  $linhas += "Versao do ouvinte no arquivo: $(Versao-Ouvinte (Join-Path $Destino 'jarvis_ouvinte.py'))"
  $instArq = Join-Path $Destino 'instalacao-status.txt'
  if (Test-Path -LiteralPath $instArq) {
    $linhas += "Instalacao: $(Get-Content -LiteralPath $instArq -Tail 1 -ErrorAction SilentlyContinue)"
  }
  $linhas += "Health local ($Saude): $(Health-Detalhe $Saude)"
  try {
    $conns = Get-NetTCPConnection -LocalPort $Porta -State Listen -ErrorAction Stop
    foreach ($c in $conns) {
      $proc = Get-Process -Id $c.OwningProcess -ErrorAction SilentlyContinue
      $linhas += "Porta $Porta escutando: $($c.LocalAddress) pid $($c.OwningProcess) processo $($proc.ProcessName)"
    }
  } catch { $linhas += "Porta ${Porta}: ninguem escutando ($($_.Exception.Message))" }
  Get-CimInstance Win32_Process -ErrorAction SilentlyContinue |
    Where-Object { $_.CommandLine -and ($_.CommandLine -like '*jarvis_server.py*' -or $_.CommandLine -like '*jarvis_ouvinte.py*') } |
    ForEach-Object { $linhas += "Processo JARVIS pid $($_.ProcessId): $($_.Name)" }
  $ts = Achar-Tailscale
  if ($ts) {
    $linhas += "Tailscale status:"
    $linhas += ((& $ts status 2>&1 | Out-String).Trim() -split "`r?`n")
    $linhas += "Tailscale serve status:"
    $linhas += ((& $ts serve status 2>&1 | Out-String).Trim() -split "`r?`n")
  } else { $linhas += 'Tailscale: nao encontrado.' }
  $linhas += $script:DiagLinhas
  foreach ($arq in @('jarvis-log.txt','jarvis-erro.txt','ouvinte-log.txt')) {
    $caminho = Join-Path $Destino $arq
    $linhas += "--- ultimas linhas de $arq ---"
    if (Test-Path -LiteralPath $caminho) {
      $cauda = Get-Content -LiteralPath $caminho -Tail 15 -ErrorAction SilentlyContinue
      if ($cauda) { $linhas += $cauda } else { $linhas += '(vazio)' }
    } else { $linhas += '(nao existe)' }
  }
  $texto = ($linhas -join "`r`n")
  try {
    $tok = (Get-Content -LiteralPath (Join-Path $Destino 'token.txt') -Raw -ErrorAction Stop).Trim()
    if ($tok) { $texto = $texto.Replace($tok, '[token oculto]') }
  } catch { }
  $dest = Join-Path $Destino 'diagnostico-jarvis.txt'
  try {
    Set-Content -LiteralPath $dest -Value $texto -Encoding UTF8
    Write-Host "Diagnostico salvo em: $dest (sem token, pode mandar pra Gi)"
  } catch { Write-Host "Nao consegui salvar o diagnostico: $($_.Exception.Message)" }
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

function Conferir-Ouvinte([int]$AlvoOuvinte) {
  # v35: veredito do OUVINTE (era o buraco: servidor novo,
  # ouvinte velho v30, ninguem avisava e Lu tinha que gritar).
  # Espera o status fresco na versao alvo e mostra mic + pico.
  $statusArq = Join-Path $Destino 'ouvinte-status.json'
  $instArq = Join-Path $Destino 'instalacao-status.txt'
  $limite = (Get-Date).AddSeconds(60)
  $ultimaEtapa = ''
  while ((Get-Date) -lt $limite) {
    if (Test-Path -LiteralPath $instArq) {
      $etapa = (Get-Content -LiteralPath $instArq -Tail 1 `
        -ErrorAction SilentlyContinue)
      if ($etapa -and $etapa -ne $ultimaEtapa) {
        $ultimaEtapa = $etapa
        Write-Host "Instalacao: $etapa"
      }
    }
    try {
      $st = Get-Content -LiteralPath $statusArq -Raw `
        -ErrorAction Stop | ConvertFrom-Json
      $idade = [DateTimeOffset]::UtcNow.ToUnixTimeSeconds() `
        - [int64]$st.atualizado
      if ([int]$st.versao -ge $AlvoOuvinte -and $idade -lt 120 `
          -and $st.ouvindo) {
        Diag "OUVINTE versao $($st.versao) ouvindo pelo microfone: $($st.microfone)"
        Diag "Nivel do microfone: pico $($st.mic_pico_db) dB, ruido $($st.mic_ruido_db) dB, ganho x$($st.mic_ganho). Fale em voz normal, sem gritar."
        return $true
      }
    } catch { }
    Start-Sleep -Seconds 2
  }
  Write-Host ''
  Write-Host '============================================================'
  Write-Host " O OUVINTE NAO SUBIU NA VERSAO $AlvoOuvinte."
  Write-Host ' Sem ele novo, o JARVIS so ouve gritando. Confira:'
  Write-Host ' 1) microfone ligado e permitido no Windows'
  Write-Host '    (Configuracoes > Privacidade > Microfone);'
  Write-Host ' 2) rode este arquivo de novo da pasta do zip MAIS NOVO.'
  Write-Host ' Manda foto DESTA tela pra Gi. Nao tem token nela.'
  Write-Host '============================================================'
  return $false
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
  Salvar-Diagnostico 'instalacao nao encontrada'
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
  $ouvOk = Conferir-Ouvinte $alvo
  if (Reparar-Serve) {
    Diag 'RESULTADO: servidor local OK e tailnet OK. Painel e celular devem abrir.'
    Salvar-Diagnostico 'local e tailnet OK'
    if (-not $ouvOk) { exit 4 }
    exit 0
  }
  Diag 'RESULTADO: servidor LOCAL ok, mas a TAILNET nao respondeu.'
  Diag 'O painel neste PC abre; o celular ainda nao alcanca. Confira o Tailscale ligado/logado nos dois.'
  Salvar-Diagnostico 'local OK, tailnet falhou'
  exit 3
}

# ---- Copia de verdade: para, copia tudo, confere hash ----
# Servidor/ouvinte so copiam se o pacote nao for mais velho que o
# instalado (autoatualizacao pode ter adiantado a instalacao);
# scripts e atalhos copiam sempre.
$ouvPacote = Versao-Ouvinte (Join-Path $PacoteDir 'jarvis_ouvinte.py')
$ouvInstalado = Versao-Ouvinte (Join-Path $Destino 'jarvis_ouvinte.py')
$alvoOuvinte = [Math]::Max($ouvPacote, $ouvInstalado)
$txtVerPacote = if ($verPacote -lt 0) { 'nao lida' } else { "v$verPacote" }
$txtOuvPacote = if ($ouvPacote -lt 0) { 'nao lida' } else { "v$ouvPacote" }
$txtVerInst = if ($verInstalada -lt 0) { 'nao lida' } else { "v$verInstalada" }
$txtOuvInst = if ($ouvInstalado -lt 0) { 'nao lida' } else { "v$ouvInstalado" }
Write-Host "Pacote: servidor $txtVerPacote, ouvinte $txtOuvPacote. Instalado: servidor $txtVerInst, ouvinte $txtOuvInst."
if (-not $mesmaPasta -and ($verPacote -lt 0 -or $ouvPacote -lt 0)) {
  Write-Host ''
  Write-Host '============================================================'
  Write-Host ' NAO CONSEGUI LER A VERSAO deste pacote (arquivo faltando'
  Write-Host ' ou pasta extraida incompleta). Nao e pacote velho: e'
  Write-Host ' pacote ilegivel. Extraia o zip de novo, inteiro, e rode'
  Write-Host ' o arquivo 4 de DENTRO da pasta nova.'
  Write-Host ' Nada foi parado nem mexido. Pode fotografar esta tela.'
  Write-Host '============================================================'
  Salvar-Diagnostico 'versao do pacote nao lida'
  exit 4
}
if (-not $mesmaPasta -and $alvoOuvinte -lt $alvo) {
  Write-Host ''
  Write-Host '============================================================'
  Write-Host " ESTE PACOTE E VELHO: ouvinte v$ouvPacote, mas o JARVIS"
  Write-Host " ja esta na v$alvo. Rodar daqui deixaria o ouvinte velho"
  Write-Host ' e voce teria que gritar pra ele ouvir.'
  Write-Host ' Baixe o zip MAIS NOVO que a Gi mandou, extraia e rode'
  Write-Host ' o arquivo 4 de DENTRO da pasta nova.'
  Write-Host ' Nada foi parado nem mexido. Pode fotografar esta tela.'
  Write-Host '============================================================'
  Salvar-Diagnostico 'pacote velho recusado'
  exit 4
}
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
    Salvar-Diagnostico 'falha ao copiar arquivos'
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
  $candidato = Limpar-Caminho (Get-Content -LiteralPath $caminhoPy -Raw)
  if ($candidato -and $candidato -notmatch 'Microsoft\\WindowsApps' -and (Test-Path -LiteralPath $candidato)) {
    $py = $candidato
  }
}
if (-not $py) {
  foreach ($dir in @($PacoteDir, $Destino)) {
    $detector = Join-Path $dir 'detectar-python.ps1'
    if (-not $py -and (Test-Path -LiteralPath $detector)) {
      $py = Limpar-Caminho (& powershell -NoProfile -ExecutionPolicy Bypass -File $detector -Instalar | Select-Object -Last 1)
      if ($py) { $py = $py.Trim() }
      if ($py -and -not (Test-Path -LiteralPath $py)) { $py = $null }
    }
  }
}
if (-not $py) {
  Write-Host 'Nao consegui achar nem instalar o Python real neste notebook.'
  Write-Host 'Instale em https://www.python.org/downloads/ marcando "Add python.exe to PATH" e rode de novo.'
  Write-Host 'Pode mandar foto desta tela pra Gi: nao tem token nela.'
  Salvar-Diagnostico 'python real nao encontrado'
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
$cab = "`r`n=== ligando servidor $(Get-Date -Format 'yyyy-MM-dd HH:mm:ss') ===`r`n"
Add-Content -LiteralPath $log -Value $cab -Encoding UTF8 -ErrorAction SilentlyContinue
Add-Content -LiteralPath $erro -Value $cab -Encoding UTF8 -ErrorAction SilentlyContinue
# -u = log sem buffer: se cair, o motivo fica gravado na hora.
# Via cmd com >> pra ANEXAR no log (RedirectStandardOutput apagava
# a evidencia a cada religamento e o log ficava vazio).
$cmdLine = '""' + $py + '" -u jarvis_server.py >> "' + $log + '" 2>> "' + $erro + '""'
Start-Process -FilePath 'cmd.exe' -ArgumentList '/c', $cmdLine -WorkingDirectory $Destino -WindowStyle Hidden

# So considera pronto quando o /health responde a versao alvo.
$limite = (Get-Date).AddSeconds(40)
while ((Get-Date) -lt $limite) {
  Start-Sleep -Seconds 1
  $v = Versao-Rodando
  if ($v -ge $alvo) {
    Write-Host "SERVIDOR ONLINE neste notebook, versao $v."
    Ligar-OuvinteEAtalhos
    Write-Host 'Ouvinte em segundo plano ligado e atalhos conferidos.'
    $ouvOk = Conferir-Ouvinte $alvo
    if (Reparar-Serve) {
      Diag 'RESULTADO: servidor local OK e tailnet OK. Painel e celular devem abrir.'
      Salvar-Diagnostico 'local e tailnet OK'
      if (-not $ouvOk) { exit 4 }
      exit 0
    }
    Diag 'RESULTADO: servidor LOCAL ok, mas a TAILNET nao respondeu.'
    Diag 'O painel neste PC abre; o celular ainda nao alcanca. Confira o Tailscale ligado/logado nos dois e rode o arquivo 4 de novo.'
    Salvar-Diagnostico 'local OK, tailnet falhou'
    exit 3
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
Salvar-Diagnostico 'servidor nao subiu'
exit 1
