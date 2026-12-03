# 停止後端 API（Redis 與 Docker 保持執行；要一起停止請加 -All）
param([switch]$All)

$procs = Get-Process gameserver -ErrorAction SilentlyContinue
if ($procs) {
    $procs | Stop-Process -Force
    Write-Host "已停止後端（gameserver.exe）"
} else {
    Write-Host "後端沒有在執行"
}
$left = Get-NetTCPConnection -LocalPort 8080 -State Listen -ErrorAction SilentlyContinue
if ($left) {
    Write-Host ("注意：8080 仍被其他程式使用（PID {0}），可能是用 go run 啟動的後端" -f ($left.OwningProcess -join ","))
}
if ($All) {
    docker stop gm-redis *> $null
    Write-Host "已停止 Redis（gm-redis）"
}
Write-Host ""
Read-Host "按 Enter 關閉視窗" | Out-Null
