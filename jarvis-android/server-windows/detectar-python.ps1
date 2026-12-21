# Detecta um Python REAL neste notebook e imprime o caminho
# absoluto dele (so o caminho vai para a saida; avisos vao para
# o erro padrao, para o .bat capturar limpo).
#
# Por que isto existe: o Windows traz um atalho falso
# "python.exe" da Microsoft Store em ...\Microsoft\WindowsApps\.
# "where python" acha esse atalho e parece que tem Python, mas
# rodar ele so mostra "Python nao foi encontrado". Entao aqui a
# gente REJEITA qualquer caminho dentro de WindowsApps e so
# aceita um Python que executa de verdade e diz onde mora
# (sys.executable), versao 3.9 ou maior.
#
# Uso:  detectar-python.ps1            -> so procura
#       detectar-python.ps1 -Instalar  -> procura; se nao achar,
#                                         instala via winget e
#                                         procura de novo
param([switch]$Instalar)

$ErrorActionPreference = 'SilentlyContinue'

function Avisar([string]$msg) {
    [Console]::Error.WriteLine($msg)
}

function Testar-Python {
    param([string]$Exe, [string[]]$Prefixo = @())
    if (-not $Exe) { return $null }
    if (-not (Test-Path -LiteralPath $Exe)) { return $null }
    # Atalho falso da Microsoft Store: nunca aceitar.
    if ($Exe -like '*\Microsoft\WindowsApps\*') { return $null }
    $saida = & $Exe @Prefixo -c 'import sys; print(sys.executable); print(sys.version_info[0]); print(sys.version_info[1])' 2>$null
    if ($LASTEXITCODE -ne 0) { return $null }
    $linhas = @($saida | ForEach-Object { "$_".Trim() } | Where-Object { $_ })
    if ($linhas.Count -lt 3) { return $null }
    $real = $linhas[0]
    $maior = 0; $menor = 0
    if (-not [int]::TryParse($linhas[1], [ref]$maior)) { return $null }
    if (-not [int]::TryParse($linhas[2], [ref]$menor)) { return $null }
    if ($maior -lt 3) { return $null }
    if ($maior -eq 3 -and $menor -lt 9) { return $null }
    if (-not (Test-Path -LiteralPath $real)) { return $null }
    if ($real -like '*\Microsoft\WindowsApps\*') { return $null }
    return $real
}

function Procurar-Python {
    # 1) Lancador oficial "py" (C:\Windows\py.exe), pedindo o 3.
    foreach ($cmd in @(Get-Command py.exe -All -ErrorAction SilentlyContinue)) {
        $achado = Testar-Python $cmd.Source @('-3')
        if ($achado) { return $achado }
    }
    # 2) Qualquer python.exe no PATH (o atalho da Store cai fora
    #    no teste, pelo caminho WindowsApps).
    foreach ($cmd in @(Get-Command python.exe -All -ErrorAction SilentlyContinue)) {
        $achado = Testar-Python $cmd.Source
        if ($achado) { return $achado }
    }
    # 3) Registro do Windows (instalacoes oficiais se registram).
    foreach ($base in @('HKCU:\Software\Python\PythonCore',
                        'HKLM:\Software\Python\PythonCore',
                        'HKLM:\Software\WOW6432Node\Python\PythonCore')) {
        foreach ($versao in @(Get-ChildItem $base -ErrorAction SilentlyContinue |
                               Sort-Object PSChildName -Descending)) {
            $inst = Get-ItemProperty (Join-Path $versao.PSPath 'InstallPath') -ErrorAction SilentlyContinue
            foreach ($candidato in @($inst.ExecutablePath,
                                     (Join-Path "$($inst.'(default)')" 'python.exe'))) {
                $achado = Testar-Python $candidato
                if ($achado) { return $achado }
            }
        }
    }
    # 4) Pastas onde o Python costuma morar.
    $pastas = @(
        (Join-Path $env:LOCALAPPDATA 'Programs\Python'),
        $env:ProgramFiles,
        ${env:ProgramFiles(x86)},
        'C:\'
    )
    foreach ($pasta in $pastas) {
        if (-not $pasta) { continue }
        $dirs = @(Get-ChildItem -LiteralPath $pasta -Directory -Filter 'Python3*' -ErrorAction SilentlyContinue |
                  Sort-Object Name -Descending)
        foreach ($dir in $dirs) {
            $achado = Testar-Python (Join-Path $dir.FullName 'python.exe')
            if ($achado) { return $achado }
        }
    }
    return $null
}

$python = Procurar-Python

if (-not $python -and $Instalar) {
    Avisar 'Python de verdade nao encontrado (so o atalho da Microsoft Store, que nao serve).'
    Avisar 'Instalando o Python gratis via winget, aguarde alguns minutos...'
    Avisar 'Se o Windows pedir permissao, clique em Sim.'
    $winget = Get-Command winget.exe -ErrorAction SilentlyContinue
    if ($winget) {
        & $winget.Source install -e --id Python.Python.3.12 --scope user --accept-package-agreements --accept-source-agreements | ForEach-Object { Avisar "$_" }
        # Recarrega o PATH (a instalacao mexeu nele) e procura de novo.
        $env:Path = [Environment]::GetEnvironmentVariable('Path', 'Machine') + ';' +
                    [Environment]::GetEnvironmentVariable('Path', 'User')
        $python = Procurar-Python
    } else {
        Avisar 'winget nao encontrado neste Windows.'
    }
}

if ($python) {
    Write-Output $python
    exit 0
}
exit 1
