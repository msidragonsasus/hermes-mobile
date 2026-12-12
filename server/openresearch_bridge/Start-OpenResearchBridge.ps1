param(
    [int]$ListenPort = 4799,
    [string]$UpstreamPorts = "4792,4791"
)

$ErrorActionPreference = "Stop"
$scriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$bridgeScript = Join-Path $scriptDir "bridge.py"

$python = Get-Command python -ErrorAction SilentlyContinue
if (-not $python) {
    $python = Get-Command py -ErrorAction SilentlyContinue
}
if (-not $python) {
    throw "Python 3 was not found in PATH."
}

Write-Host "Starting OpenResearch local bridge on http://127.0.0.1:$ListenPort (upstream candidates: $UpstreamPorts)"
& $python.Source $bridgeScript --listen-host 127.0.0.1 --listen-port $ListenPort --upstream-ports $UpstreamPorts
