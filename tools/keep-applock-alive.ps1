# Starts the App Lock keep-alive on the connected phone (USB debugging on). It wakes Aether Files within about
# 20 seconds if it has been force-stopped, and runs until the phone restarts; run this again after a restart.
# Usage: .\tools\keep-applock-alive.ps1            start      .\tools\keep-applock-alive.ps1 -Stop   stop
param([switch]$Stop)
$remote = "/data/local/tmp/applock-keepalive.sh"
if ($Stop) {
    adb shell "kill `$(cat /data/local/tmp/applock-keepalive.pid) 2>/dev/null; rm -f /data/local/tmp/applock-keepalive.pid"
    return
}
adb push "$PSScriptRoot\applock-keepalive.sh" $remote | Out-Null
adb shell "chmod 755 $remote; nohup setsid sh $remote >/dev/null 2>&1 &"
Start-Sleep 1
adb shell "kill -0 `$(cat /data/local/tmp/applock-keepalive.pid) && echo 'keep-alive running'"