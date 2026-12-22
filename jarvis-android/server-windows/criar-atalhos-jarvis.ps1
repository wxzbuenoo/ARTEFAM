# Coloca o JARVIS como aplicativo neste PC:
# icone do reator + atalho "JARVIS" na Area de Trabalho e no
# Menu Iniciar, abrindo o painel em janela de app.
# Tenta fixar na barra de tarefas; o Windows 11 costuma bloquear
# fixacao por script, entao se nao der, avisa o passo de 2 cliques.
# Seguro rodar de novo: so recria os atalhos. Sem token em tela.
param(
  [string]$PacoteDir = $PSScriptRoot,
  [string]$Destino = (Join-Path $env:USERPROFILE 'JARVIS-Servidor')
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

if (-not (Test-Path -LiteralPath $Destino)) {
  New-Item -ItemType Directory -Path $Destino -Force | Out-Null
}

# Copia o que o atalho precisa pra pasta instalada (o atalho nao
# pode apontar pra pasta extraida do zip, que pode sumir).
foreach ($a in @('abrir-jarvis.ps1', 'criar-atalhos-jarvis.ps1',
                 '8-COLOCAR-JARVIS-NA-TELA.bat', 'jarvis-icone.ico',
                 'jarvis-icone.ico.b64')) {
  $origem = Join-Path $PacoteDir $a
  $alvo = Join-Path $Destino $a
  if ((Test-Path -LiteralPath $origem) -and ($origem -ne $alvo)) {
    Copy-Item -LiteralPath $origem -Destination $alvo -Force
  }
}
# Sem o .ico junto (veio do GitHub, que so guarda texto):
# decodifica o .b64 aqui mesmo.
$ico = Join-Path $Destino 'jarvis-icone.ico'
if (-not (Test-Path -LiteralPath $ico)) {
  $b64 = Join-Path $Destino 'jarvis-icone.ico.b64'
  if (Test-Path -LiteralPath $b64) {
    $texto = (Get-Content -LiteralPath $b64 -Raw) -replace '\s', ''
    [IO.File]::WriteAllBytes($ico, [Convert]::FromBase64String($texto))
  }
}

$powershellExe = Join-Path $env:SystemRoot 'System32\WindowsPowerShell\v1.0\powershell.exe'
$abrir = Join-Path $Destino 'abrir-jarvis.ps1'
$argumentos = "-NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File `"$abrir`""

function Criar-Atalho([string]$Caminho) {
  $pasta = Split-Path -Parent $Caminho
  if (-not (Test-Path -LiteralPath $pasta)) {
    New-Item -ItemType Directory -Path $pasta -Force | Out-Null
  }
  $s = (New-Object -ComObject WScript.Shell).CreateShortcut($Caminho)
  $s.TargetPath = $powershellExe
  $s.Arguments = $argumentos
  $s.WorkingDirectory = $Destino
  $s.Description = 'JARVIS - painel, voz e escuta neste PC'
  if (Test-Path -LiteralPath $ico) { $s.IconLocation = "$ico,0" }
  $s.Save()
  return $Caminho
}

$areaTrabalho = [Environment]::GetFolderPath('Desktop')
$menuIniciar = Join-Path ([Environment]::GetFolderPath('Programs')) 'JARVIS.lnk'
$atalhoDesktop = Criar-Atalho (Join-Path $areaTrabalho 'JARVIS.lnk')
Criar-Atalho $menuIniciar | Out-Null
Write-Host 'Icone JARVIS criado na Area de Trabalho e no Menu Iniciar.'

# Barra de tarefas: tenta o verbo do Explorer (funciona em parte
# dos Windows 10). Windows 11 bloqueia fixacao por script de
# proposito; nesse caso so avisa, sem gambiarra no registro.
$fixado = Join-Path $env:APPDATA 'Microsoft\Internet Explorer\Quick Launch\User Pinned\TaskBar\JARVIS.lnk'
if (-not (Test-Path -LiteralPath $fixado)) {
  try {
    $shell = New-Object -ComObject Shell.Application
    $pasta = $shell.Namespace($areaTrabalho)
    $item = $pasta.ParseName('JARVIS.lnk')
    if ($item) {
      foreach ($verbo in $item.Verbs()) {
        if ($verbo.Name -match 'taskbar|barra de tarefas') {
          $verbo.DoIt()
          break
        }
      }
    }
    Start-Sleep -Seconds 2
  } catch { }
}
if (Test-Path -LiteralPath $fixado) {
  # Garante icone/alvo certos tambem no fixado.
  Criar-Atalho $fixado | Out-Null
  Write-Host 'JARVIS fixado na barra de tarefas tambem.'
} else {
  Write-Host 'Pra fixar na barra de tarefas: botao direito no icone JARVIS'
  Write-Host 'da Area de Trabalho > Mostrar mais opcoes > Fixar na barra'
  Write-Host 'de tarefas. (O Windows nao deixa script fazer isso sozinho.)'
}
exit 0
