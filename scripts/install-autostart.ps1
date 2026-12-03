# 設定「登入 Windows 時自動啟動服務」（工作排程器，目前使用者，不需系統管理員）
# 移除：install-autostart.bat -Remove
param([switch]$Remove)

$name = "GameMember Services"
if ($Remove) {
    Unregister-ScheduledTask -TaskName $name -Confirm:$false -ErrorAction SilentlyContinue
    Write-Host "已移除開機自動啟動"
} else {
    $script = Join-Path $PSScriptRoot "start-services.ps1"
    $action = New-ScheduledTaskAction -Execute "powershell.exe" `
        -Argument "-NoProfile -ExecutionPolicy Bypass -WindowStyle Minimized -File `"$script`" -Quiet"
    $trigger = New-ScheduledTaskTrigger -AtLogOn -User $env:USERNAME
    $trigger.Delay = "PT30S" # 登入後 30 秒再啟動，等網路就緒
    $settings = New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries `
        -ExecutionTimeLimit (New-TimeSpan -Minutes 10) -StartWhenAvailable
    Register-ScheduledTask -TaskName $name -Action $action -Trigger $trigger -Settings $settings `
        -Description "啟動 Docker、Redis 與會員系統後端 API" -Force | Out-Null
    Write-Host "已設定：登入 Windows 後約 30 秒自動啟動服務（工作排程器：$name）"
}
Write-Host ""
Read-Host "按 Enter 關閉視窗" | Out-Null
