param(
    [string]$PrometheusHome = (Join-Path $env:LOCALAPPDATA 'Programs/prometheus-3.13.5.windows-amd64'),
    [string]$ZipkinJar = (Join-Path $env:LOCALAPPDATA 'Programs/zipkin/zipkin-server-3.6.0-exec.jar')
)

$ErrorActionPreference = 'Stop'
$runtime = Join-Path $env:LOCALAPPDATA 'MicroserviceEcommerce/observability'
New-Item -ItemType Directory -Force -Path $runtime | Out-Null
$prometheus = (Resolve-Path -LiteralPath (Join-Path $PrometheusHome 'prometheus.exe')).Path
$zipkin = (Resolve-Path -LiteralPath $ZipkinJar).Path
$java = (Get-Command java.exe).Source
$python = (Get-Command python.exe).Source
$bridge = Join-Path $PSScriptRoot 'nginx_spans.py'
$spanLog = Join-Path $env:LOCALAPPDATA 'MicroserviceEcommerce/nginx/logs/gateway-spans.log'
$config = Join-Path $runtime 'prometheus.yml'
$storage = Join-Path $runtime 'prometheus-data'
& (Join-Path $PrometheusHome 'promtool.exe') check config (Join-Path $PSScriptRoot 'prometheus.yml')
if ($LASTEXITCODE -ne 0) { throw 'Invalid Prometheus configuration.' }

function Test-LocalListener([int]$Port, [string]$ExpectedArgument) {
    $listeners = Get-NetTCPConnection -LocalPort $Port -State Listen -ErrorAction SilentlyContinue
    if (-not $listeners) { return $false }
    foreach ($listener in $listeners) {
        $processInfo = Get-CimInstance Win32_Process -Filter ('ProcessId=' + $listener.OwningProcess)
        if ($listener.LocalAddress -ne '127.0.0.1' -or
                $processInfo.CommandLine -notlike "*$ExpectedArgument*") {
            throw "Port $Port is not owned by the local observability process."
        }
    }
    return $true
}

function Start-Monitor([string]$Executable, [string[]]$Arguments, [string]$Name) {
    $parameters = @{
        FilePath = $Executable
        WorkingDirectory = $runtime
        ArgumentList = $Arguments
        WindowStyle = 'Hidden'
        RedirectStandardOutput = Join-Path $runtime "$Name.stdout.log"
        RedirectStandardError = Join-Path $runtime "$Name.stderr.log"
    }
    Start-Process @parameters
}

if (-not (Test-LocalListener 9411 $zipkin)) {
    Start-Monitor $java @('-jar', ('"' + $zipkin + '"'), '--armeria.ports[0].ip=127.0.0.1',
        '--armeria.ports[0].port=9411', '--armeria.ports[0].protocols[0]=http') 'zipkin'
}
if (-not (Test-LocalListener 9090 $config)) {
    Copy-Item -LiteralPath (Join-Path $PSScriptRoot 'prometheus.yml') -Destination $config -Force
    Start-Monitor $prometheus @('--web.listen-address=127.0.0.1:9090',
        ('--config.file="' + $config + '"'), ('--storage.tsdb.path="' + $storage + '"')) 'prometheus'
}

$existingBridge = Get-CimInstance Win32_Process -Filter "Name='python.exe'" | Where-Object {
    $_.CommandLine -like "*$bridge*"
}
if (-not $existingBridge) {
    Start-Monitor $python @('-u', ('"' + $bridge + '"'), ('"' + $spanLog + '"')) 'nginx-spans'
}
Write-Host 'Prometheus: http://127.0.0.1:9090/targets'
Write-Host 'Zipkin:     http://127.0.0.1:9411/zipkin/'
