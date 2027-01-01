# 啟動會員系統服務：Docker Desktop → MySQL（la-mysql）→ Redis（gm-redis）→ 後端 API（8080 HTTP / 8443 HTTPS）
# 用法：雙擊 APP_01\start-services.bat；開機自動啟動請執行 install-autostart.bat
param([switch]$Quiet) # 開機自動執行時使用：不暫停等待按鍵

$ErrorActionPreference = "Continue"
$root    = Split-Path -Parent $PSScriptRoot
$backend = Join-Path $root "backend"
$exe     = Join-Path $backend "bin\gameserver.exe"
$logDir  = Join-Path $backend "logs"
$dockerDesktop = "C:\Program Files\Docker\Docker\Docker Desktop.exe"

function Write-Step($msg) { Write-Host ("[{0}] {1}" -f (Get-Date -Format "HH:mm:ss"), $msg) }
function Test-Port($port) { [bool](Get-NetTCPConnection -LocalPort $port -State Listen -ErrorAction SilentlyContinue) }
function Wait-Exit { if (-not $Quiet) { Write-Host ""; Read-Host "按 Enter 關閉視窗" | Out-Null } }

# ---------- 1. Docker ----------
docker info *> $null
if ($LASTEXITCODE -ne 0) {
    Write-Step "啟動 Docker Desktop…"
    Start-Process $dockerDesktop
    $ok = $false
    for ($i = 0; $i -lt 60; $i++) {
        Start-Sleep 3
        docker info *> $null
        if ($LASTEXITCODE -eq 0) { $ok = $true; break }
    }
    if (-not $ok) { Write-Step "錯誤：Docker 啟動逾時（3 分鐘），請手動開啟 Docker Desktop 後再執行一次"; Wait-Exit; exit 1 }
}
Write-Step "Docker 正常"

# ---------- 2. MySQL（本機 Docker 容器 la-mysql，與 APP_02 共用）----------
docker start la-mysql *> $null
$ok = $false
for ($i = 0; $i -lt 60; $i++) {
    $h = docker inspect -f "{{.State.Health.Status}}" la-mysql 2>$null
    if ($h -eq "healthy") { $ok = $true; break }
    Start-Sleep 1
}
if (-not $ok) { Write-Step "錯誤：MySQL（la-mysql）無法啟動，狀態：$h"; Wait-Exit; exit 1 }
Write-Step "MySQL 正常"

# ---------- 2b. Redis ----------
docker start gm-redis *> $null
$ok = $false
for ($i = 0; $i -lt 30; $i++) {
    $h = docker inspect -f "{{.State.Health.Status}}" gm-redis 2>$null
    if ($h -eq "healthy") { $ok = $true; break }
    Start-Sleep 1
}
if (-not $ok) { Write-Step "錯誤：Redis（gm-redis）無法啟動，狀態：$h"; Wait-Exit; exit 1 }
Write-Step "Redis 正常"

# ---------- 3. 後端 ----------
if (Test-Port 8080) {
    Write-Step "後端已在執行中（8080 已被使用），略過啟動"
} else {
    # 只有程式碼比執行檔新（或沒有執行檔）時才重新編譯：
    # 新編譯的 exe 會被防毒軟體鎖住掃描一段時間，每次都編譯容易造成「存取被拒」
    $needBuild = -not (Test-Path $exe)
    if (-not $needBuild) {
        $exeTime = (Get-Item $exe).LastWriteTime
        $newer = Get-ChildItem $backend -Recurse -Include *.go, go.mod, go.sum -File |
            Where-Object { $_.FullName -notmatch '\\(bin|logs)\\' -and $_.LastWriteTime -gt $exeTime } | Select-Object -First 1
        $needBuild = [bool]$newer
    }
    if ($needBuild) {
        if (Get-Command go -ErrorAction SilentlyContinue) {
            Write-Step "程式有更新，編譯後端…"
            $env:GOPATH = "$env:USERPROFILE\go"; $env:GOMODCACHE = "$env:USERPROFILE\go\pkg\mod"
            Push-Location $backend
            go build -o $exe ./cmd/server
            $buildOk = $LASTEXITCODE -eq 0
            Pop-Location
            if (-not $buildOk -and -not (Test-Path $exe)) { Write-Step "錯誤：後端編譯失敗"; Wait-Exit; exit 1 }
            if (-not $buildOk) { Write-Step "警告：編譯失敗，改用上次的執行檔" }
        } elseif (-not (Test-Path $exe)) {
            Write-Step "錯誤：找不到 Go，也沒有 $exe"; Wait-Exit; exit 1
        }
    }

    New-Item -ItemType Directory -Force $logDir | Out-Null
    $stamp  = Get-Date -Format "yyyyMMdd-HHmmss"
    $outLog = Join-Path $logDir "server-$stamp.log"
    $errLog = Join-Path $logDir "server-$stamp.err.log"
    # 執行檔可能還在被防毒軟體掃描（存取被拒），每 3 秒重試，最多 10 次
    $proc = $null
    for ($i = 1; $i -le 10; $i++) {
        try {
            $proc = Start-Process -FilePath $exe -ArgumentList "-config", "config.yaml" -WorkingDirectory $backend -WindowStyle Hidden `
                -RedirectStandardOutput $outLog -RedirectStandardError $errLog -PassThru -ErrorAction Stop
            break
        } catch {
            Write-Step "執行檔暫時無法開啟（$($_.Exception.Message)），3 秒後重試 $i/10"
            Start-Sleep 3
        }
    }
    if (-not $proc) { Write-Step "錯誤：無法啟動後端執行檔，可能被防毒軟體封鎖：$exe"; Wait-Exit; exit 1 }
    Start-Sleep 2
    if ($proc.HasExited) {
        Write-Step "錯誤：後端啟動後立即結束（代碼 $($proc.ExitCode)），訊息如下："
        Get-Content $outLog, $errLog -Tail 10 -ErrorAction SilentlyContinue | ForEach-Object { Write-Host "    $_" }
        Wait-Exit; exit 1
    }
    Write-Step "後端啟動中（PID $($proc.Id)，紀錄檔：backend\logs\server-$stamp.log）"

    # 只保留最近 30 次啟動的紀錄檔（每次 2 個檔）
    Get-ChildItem $logDir -Filter "server-*.log" | Sort-Object LastWriteTime -Descending | Select-Object -Skip 60 | Remove-Item -Force -ErrorAction SilentlyContinue
}

# ---------- 4. 健康檢查 ----------
$ok = $false
for ($i = 0; $i -lt 30; $i++) {
    try {
        $r = Invoke-RestMethod -Uri "http://127.0.0.1:8080/healthz" -TimeoutSec 2
        if ($r.code -eq 0) { $ok = $true; break }
    } catch {}
    Start-Sleep 1
}
if ($ok) {
    Write-Step "後端正常：區網 http://192.168.0.17:8080　對外 https://180.176.144.69:8443"
    if (-not (Test-Port 8443)) { Write-Step "警告：8443（對外 HTTPS）沒有在監聽，請檢查 config.yaml 的 tls 設定" }
} else {
    Write-Step "錯誤：後端沒有回應，請查看 backend\logs 最新的紀錄檔"
    Wait-Exit; exit 1
}
Wait-Exit
