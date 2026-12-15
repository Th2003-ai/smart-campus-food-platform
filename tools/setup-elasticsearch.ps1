<#
.SYNOPSIS
  一键安装并启动 Elasticsearch（Windows），供校园外卖项目全文检索使用。

.DESCRIPTION
  - 下载 ES 8.11.1（约 390MB，已存在则跳过）
  - 解压到指定目录
  - 写入单节点/关闭安全认证的配置与 512MB 堆内存
  - 后台启动并等待 9200 端口就绪

.EXAMPLE
  powershell -ExecutionPolicy Bypass -File tools\setup-elasticsearch.ps1
  powershell -ExecutionPolicy Bypass -File tools\setup-elasticsearch.ps1 -Root "D:\SE"
#>
param(
    [string]$Root = "D:\SE",
    [string]$Version = "8.11.1",
    [int]$HeapMb = 512
)

$ErrorActionPreference = "Stop"
$zip = Join-Path $Root "elasticsearch-$Version.zip"
$dir = Join-Path $Root "elasticsearch-$Version"
$url = "https://artifacts.elastic.co/downloads/elasticsearch/elasticsearch-$Version-windows-x86_64.zip"
$expectedSha256 = "FA2C78045074B55C1B5442F1DF18D544C6002AA67881A44D3017E06A90F53966"

Write-Host "==> 1/5 检查目录"
New-Item -ItemType Directory -Force -Path $Root | Out-Null

Write-Host "==> 2/5 下载 ES $Version"
if (-not (Test-Path $zip)) {
    & curl.exe -L --retry 3 --retry-delay 5 -o $zip $url
    if ($LASTEXITCODE -ne 0) { throw "下载失败，请检查网络或手动下载：$url" }
}
$actual = (Get-FileHash $zip -Algorithm SHA256).Hash
if ($actual -ne $expectedSha256) {
    Write-Warning "SHA256 不匹配（可能是重新打包的版本）：$actual"
}

Write-Host "==> 3/5 解压"
if (-not (Test-Path (Join-Path $dir "bin\elasticsearch.bat"))) {
    if (Test-Path $dir) { Remove-Item $dir -Recurse -Force }
    & tar.exe -xf $zip -C $Root
    if ($LASTEXITCODE -ne 0) { throw "解压失败" }
}

Write-Host "==> 4/5 写配置"
$yml = Join-Path $dir "config\elasticsearch.yml"
if (-not (Select-String -Path $yml -Pattern "campus demo settings" -Quiet)) {
    $settings = @(
        "",
        "# ---- campus demo settings ----",
        "cluster.name: campus-es",
        "node.name: campus-node-1",
        "network.host: 127.0.0.1",
        "http.port: 9200",
        "discovery.type: single-node",
        "xpack.security.enabled: false",
        "xpack.security.enrollment.enabled: false"
    ) -join "`r`n"
    Add-Content -Path $yml -Value $settings -Encoding UTF8
}
$heapDir = Join-Path $dir "config\jvm.options.d"
New-Item -ItemType Directory -Force -Path $heapDir | Out-Null
Set-Content -Path (Join-Path $heapDir "heap.options") -Value "-Xms${HeapMb}m`r`n-Xmx${HeapMb}m" -Encoding ASCII

Write-Host "==> 5/5 启动并等待 9200"
if (-not (Get-NetTCPConnection -LocalPort 9200 -State Listen -ErrorAction SilentlyContinue)) {
    Start-Process -FilePath "cmd.exe" `
        -ArgumentList '/c', "`"$dir\bin\elasticsearch.bat`" > `"$Root\es.log`" 2>&1" `
        -WindowStyle Hidden
    $deadline = (Get-Date).AddSeconds(180)
    while ((Get-Date) -lt $deadline) {
        if (Get-NetTCPConnection -LocalPort 9200 -State Listen -ErrorAction SilentlyContinue) { break }
        Start-Sleep -Seconds 3
    }
}
if (-not (Get-NetTCPConnection -LocalPort 9200 -State Listen -ErrorAction SilentlyContinue)) {
    Write-Host "启动失败，查看日志：$Root\es.log" -ForegroundColor Red
    Get-Content (Join-Path $Root "es.log") -Tail 30 -ErrorAction SilentlyContinue
    exit 1
}
$info = Invoke-RestMethod "http://127.0.0.1:9200" -TimeoutSec 10
$health = Invoke-RestMethod "http://127.0.0.1:9200/_cluster/health" -TimeoutSec 10
Write-Host "ES 已启动：version=$($info.version.number) cluster=$($info.cluster_name) health=$($health.status)" -ForegroundColor Green
