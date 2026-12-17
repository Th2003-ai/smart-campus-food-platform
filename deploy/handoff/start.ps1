$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
$dir = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location $dir

function Fail($message) {
    Write-Host ""
    Write-Host "ERROR: $message" -ForegroundColor Red
    exit 1
}

# 1. Check Docker CLI
if (-not (Get-Command docker -ErrorAction SilentlyContinue)) {
    Fail "Docker is not installed. Please install Docker Desktop first."
}

# 2. Start Docker Desktop if the engine is not running
$dockerOk = $false
try {
    docker info *> $null
    if ($LASTEXITCODE -eq 0) { $dockerOk = $true }
} catch { }

if (-not $dockerOk) {
    $desktop = "C:\Program Files\Docker\Docker\Docker Desktop.exe"
    if (Test-Path $desktop) {
        Write-Host "Docker engine is not running. Starting Docker Desktop..."
        Start-Process -FilePath $desktop
    } else {
        Fail "Docker Desktop was not found. Please install and start Docker first."
    }

    $deadline = (Get-Date).AddSeconds(180)
    while ((Get-Date) -lt $deadline) {
        try {
            docker info *> $null
            if ($LASTEXITCODE -eq 0) { $dockerOk = $true; break }
        } catch { }
        Start-Sleep -Seconds 5
    }
    if (-not $dockerOk) {
        Fail "Docker engine did not become ready. Open Docker Desktop and wait for 'Engine running', then retry."
    }
}

# 3. Load images if they are not present
$requiredImages = @(
    'smart-campus-food-platform-main-backend1:latest',
    'smart-campus-food-platform-main-backend2:latest',
    'smart-campus-food-platform-main-nginx:latest',
    'smart-campus-food-platform-main-elasticsearch:latest'
)
$needLoad = $false
foreach ($img in $requiredImages) {
    docker image inspect $img *> $null
    if ($LASTEXITCODE -ne 0) { $needLoad = $true; break }
}
if ($needLoad) {
    $tar = Join-Path $dir 'campus-images.tar'
    if (-not (Test-Path $tar)) {
        Fail "campus-images.tar not found. Copy the full handoff folder, including the image tar."
    }
    Write-Host "Loading Docker images, this may take several minutes..."
    docker load -i $tar
    if ($LASTEXITCODE -ne 0) { Fail "docker load failed." }
}

# 4. Choose a host port: reuse the current project port, otherwise 8088, otherwise 18088+
$port = 8088
$existing = (& docker compose port nginx 80 2>$null)
if ($LASTEXITCODE -eq 0 -and $existing -match ':(\d+)\s*$') {
    $port = [int]$Matches[1]
} else {
    $occupied = Get-NetTCPConnection -LocalPort $port -State Listen -ErrorAction SilentlyContinue
    if ($occupied) {
        $chosen = $false
        foreach ($candidate in 18088..18098) {
            if (-not (Get-NetTCPConnection -LocalPort $candidate -State Listen -ErrorAction SilentlyContinue)) {
                $port = $candidate
                $chosen = $true
                break
            }
        }
        if (-not $chosen) { Fail "No free host port found (8088, 18088-18098)." }
    }
}
$env:HTTP_PORT = "$port"

$rabbitPort = 15672
$existingRabbit = (& docker compose port rabbitmq 15672 2>$null)
if ($LASTEXITCODE -eq 0 -and $existingRabbit -match ':(\d+)\s*$') {
    $rabbitPort = [int]$Matches[1]
} elseif (Get-NetTCPConnection -LocalPort $rabbitPort -State Listen -ErrorAction SilentlyContinue) {
    foreach ($candidate in 15673..15683) {
        if (-not (Get-NetTCPConnection -LocalPort $candidate -State Listen -ErrorAction SilentlyContinue)) {
            $rabbitPort = $candidate
            break
        }
    }
}
$env:RABBITMQ_UI_PORT = "$rabbitPort"

# 5. Start all services (no build required)
Write-Host "Starting services..."
docker compose up -d
if ($LASTEXITCODE -ne 0) { Fail "docker compose up failed." }

# 6. Wait for the web entry point
$url = "http://localhost:$port"
$ready = $false
$deadline = (Get-Date).AddSeconds(180)
while ((Get-Date) -lt $deadline) {
    try {
        $resp = Invoke-WebRequest -Uri $url -UseBasicParsing -TimeoutSec 5
        if ($resp.StatusCode -eq 200) { $ready = $true; break }
    } catch { }
    Start-Sleep -Seconds 3
}

Write-Host ""
Write-Host "Web:       $url"
Write-Host "RabbitMQ:  http://localhost:$rabbitPort  (campus / Campus@2026)"
Write-Host "Admin:     admin / Adm@Campus#2026"
Write-Host "Student:   20210001 / Stu@Campus2026"
Write-Host ""
if ($ready) {
    Write-Host "Services are ready. Opening browser..."
    Start-Process $url
    exit 0
} else {
    Write-Host "Services are still starting. Please open the web URL after 30 seconds: $url" -ForegroundColor Yellow
    exit 0
}
