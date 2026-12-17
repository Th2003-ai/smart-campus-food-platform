$ErrorActionPreference = 'Stop'
$dir = Split-Path -Parent $MyInvocation.MyCommand.Path
$tar = Join-Path $dir 'campus-images.tar'

$images = @(
  'smart-campus-food-platform-main-backend1:latest',
  'smart-campus-food-platform-main-backend2:latest',
  'smart-campus-food-platform-main-nginx:latest',
  'smart-campus-food-platform-main-elasticsearch:latest',
  'mysql:8.0',
  'redis:5-alpine',
  'rabbitmq:3.12-management-alpine',
  'apache/kafka:3.8.0'
)

foreach ($image in $images) {
    docker image inspect $image *> $null
    if ($LASTEXITCODE -ne 0) {
        throw "镜像不存在，请先在项目根目录执行 docker compose up -d --build：$image"
    }
}

Write-Host '开始导出镜像，约 6GB，请等待...'
docker save -o $tar @images
Write-Host "导出完成：$tar"
Get-Item $tar | Select-Object FullName, @{Name='SizeGB'; Expression={[math]::Round($_.Length / 1GB, 2)}}
