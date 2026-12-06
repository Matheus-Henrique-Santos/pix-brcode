<#
.SYNOPSIS
    Sobe o pix-brcode localmente no Windows (PowerShell + Docker Desktop com WSL2).
.EXAMPLE
    .\dev.ps1                # sobe
    .\dev.ps1 -Acao Status
    .\dev.ps1 -Acao Reset -Sim
#>
[CmdletBinding()]
param(
    [ValidateSet('Up', 'Down', 'Reset', 'Logs', 'Status')]
    [string]$Acao = 'Up',
    [switch]$Sim
)

$ErrorActionPreference = 'Stop'
Set-Location -Path $PSScriptRoot

function Stop-ComErro([string]$Mensagem) {
    Write-Host "ERRO: $Mensagem" -ForegroundColor Red
    exit 1
}

function Test-Docker {
    if (-not (Get-Command docker -ErrorAction SilentlyContinue)) {
        Stop-ComErro 'Docker não encontrado. Instale o Docker Desktop com o backend WSL2.'
    }
    docker info *> $null
    if ($LASTEXITCODE -ne 0) { Stop-ComErro 'O Docker não está rodando. Abra o Docker Desktop e tente de novo.' }
    docker compose version *> $null
    if ($LASTEXITCODE -ne 0) { Stop-ComErro "Docker Compose v2 não encontrado (comando 'docker compose')." }
}

function Read-DevEnv {
    if (-not (Test-Path .env)) {
        Copy-Item .env.example .env
        Write-Host 'Criado .env a partir do .env.example'
    }
    $valores = @{ APP_PORT = '8070' }
    foreach ($linha in Get-Content .env) {
        if ($linha -match '^APP_PORT=(\d+)\s*$') { $valores.APP_PORT = $Matches[1] }
    }
    return $valores
}

function Test-PortaOcupada([int]$Porta) {
    $cliente = New-Object System.Net.Sockets.TcpClient
    try {
        $tentativa = $cliente.BeginConnect('127.0.0.1', $Porta, $null, $null)
        return ($tentativa.AsyncWaitHandle.WaitOne(300) -and $cliente.Connected)
    } finally {
        $cliente.Close()
    }
}

function Test-Portas($Valores) {
    $rodando = docker compose ps -q --status running api 2>$null
    if ($rodando) { return }
    foreach ($porta in @($Valores.APP_PORT)) {
        if (Test-PortaOcupada ([int]$porta)) {
            $dono = docker ps --filter "publish=$porta" --format '{{.Names}}' | Select-Object -First 1
            $complemento = if ($dono) { " pelo container $dono" } else { '' }
            Stop-ComErro "porta $porta em uso$complemento. Pare o outro processo ou mude a porta no .env."
        }
    }
}

function Start-Stack {
    Test-Docker
    $valores = Read-DevEnv
    Test-Portas $valores
    Write-Host 'Subindo a stack (o primeiro build baixa as dependências do Clojure; pode levar alguns minutos)...'
    docker compose up -d --build --wait
    if ($LASTEXITCODE -ne 0) { Stop-ComErro 'a stack não ficou saudável. Veja: .\dev.ps1 -Acao Logs' }
    Write-Host ''
    Write-Host 'pix-brcode no ar (API pública, sem login):' -ForegroundColor Green
    Write-Host "  Saúde:   http://localhost:$($valores.APP_PORT)/health"
    Write-Host "  OpenAPI: http://localhost:$($valores.APP_PORT)/openapi.json"
    Write-Host "  Exemplo: Invoke-RestMethod -Method Post http://localhost:$($valores.APP_PORT)/v1/brcode -ContentType 'application/json' -Body '{`"type`":`"static`",`"key`":`"fulano@exemplo.com`",`"name`":`"Fulano`",`"city`":`"Recife`",`"amountCents`":1050}'"
}

switch ($Acao) {
    'Up' { Start-Stack }
    'Down' { Test-Docker; docker compose down }
    'Reset' {
        Test-Docker
        if (-not $Sim) {
            $resposta = Read-Host 'Isto remove o container e a imagem local. Continuar? [s/N]'
            if ($resposta -notmatch '^[sS]$') { Write-Host 'Cancelado.'; exit 0 }
        }
        docker compose down -v --rmi local
        Start-Stack
    }
    'Logs' { Test-Docker; docker compose logs -f --tail=200 }
    'Status' {
        Test-Docker
        $valores = Read-DevEnv
        docker compose ps
        try {
            Invoke-WebRequest -UseBasicParsing -TimeoutSec 3 "http://localhost:$($valores.APP_PORT)/health" | Out-Null
            Write-Host "Saúde: OK (http://localhost:$($valores.APP_PORT)/health)"
        } catch {
            Write-Host 'Saúde: fora do ar'
        }
    }
}
