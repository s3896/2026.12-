param(
    [ValidateSet('Start', 'Stop')]
    [string]$Action = 'Start',
    [string]$NginxHome = (Join-Path $env:LOCALAPPDATA 'Programs/nginx-1.31.10')
)

$ErrorActionPreference = 'Stop'
$project = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '../..')).Path
$runtime = Join-Path $env:LOCALAPPDATA 'MicroserviceEcommerce/nginx'
$exe = (Resolve-Path -LiteralPath (Join-Path $NginxHome 'nginx.exe') -ErrorAction SilentlyContinue).Path
if (-not $exe) {
    throw 'Extract the official nginx/Windows ZIP and pass its directory with -NginxHome.'
}
$prefix = $runtime.Replace('\', '/') + '/'
$configArgs = @('-p', $prefix, '-c', 'conf/nginx.conf')
$pidFile = Join-Path $runtime 'logs/nginx.pid'

# Only signal the master started with this project's prefix.
$master = $null
if (Test-Path -LiteralPath $pidFile) {
    $masterId = [IO.File]::ReadAllText($pidFile).Trim()
    if ($masterId -match '^\d+$') {
        $candidate = Get-CimInstance Win32_Process -Filter "ProcessId=$masterId"
        if ($candidate.ExecutablePath -eq $exe -and $candidate.CommandLine -like "*$prefix*") {
            $master = $candidate
        }
    }
}
if ($Action -eq 'Stop') {
    if ($master) {
        & $exe @configArgs -s quit
        if ($LASTEXITCODE -ne 0) { throw 'nginx could not stop.' }
        Write-Host 'nginx is shutting down. Port: 8088.'
    } else {
        Write-Host 'Project nginx is not running.'
    }
    return
}

if (-not $master -and (Get-NetTCPConnection -LocalPort 8088 -State Listen -ErrorAction SilentlyContinue)) {
    throw 'Port 8088 is already occupied. Stop that process before starting this gateway.'
}

# Build outside nginx and publish only the built frontend and project documentation.
$frontend = Join-Path $project 'frontend'
Push-Location $frontend
try {
    if (-not (Test-Path -LiteralPath (Join-Path $frontend 'node_modules/vite/package.json'))) {
        & npm.cmd ci
        if ($LASTEXITCODE -ne 0) { throw 'npm ci failed.' }
    }
    & npm.cmd run build
    if ($LASTEXITCODE -ne 0) { throw 'Frontend build failed.' }
} finally {
    Pop-Location
}
$conf = Join-Path $runtime 'conf'
$web = Join-Path $runtime 'web'
$docs = Join-Path $web 'docs'
New-Item -ItemType Directory -Force -Path $conf, $docs, (Join-Path $runtime 'logs'), (Join-Path $runtime 'temp') | Out-Null
Copy-Item -LiteralPath (Join-Path $NginxHome 'conf/mime.types') -Destination $conf -Force
Copy-Item -LiteralPath (Join-Path $PSScriptRoot 'nginx.conf') -Destination $conf -Force
Copy-Item -LiteralPath (Join-Path $frontend 'dist/assets') -Destination $web -Recurse -Force
Get-ChildItem -LiteralPath (Join-Path $project 'docs') -File | Where-Object {
    $_.Extension -in '.pdf', '.md', '.yaml', '.docx'
} | ForEach-Object { Copy-Item -LiteralPath $_.FullName -Destination $docs -Force }
Copy-Item -LiteralPath (Join-Path $frontend 'dist/index.html') -Destination $web -Force

& $exe @configArgs -t
if ($LASTEXITCODE -ne 0) { throw 'nginx configuration check failed.' }
if ($master) {
    & $exe @configArgs -s reload
    if ($LASTEXITCODE -ne 0) { throw 'nginx could not reload.' }
} else {
    $launch = @('-p', ('"' + $prefix + '"'), '-c', 'conf/nginx.conf')
    Start-Process -FilePath $exe -WorkingDirectory $runtime -ArgumentList $launch -WindowStyle Hidden
}
Write-Host 'Project entry: http://127.0.0.1:8088'
