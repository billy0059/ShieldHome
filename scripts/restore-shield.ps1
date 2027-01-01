param(
    [Parameter(Mandatory=$true)][string]$ShieldIp
)

$ErrorActionPreference = "Stop"
$Target = "${ShieldIp}:5555"
$WatsonPkg = "com.google.android.tvlauncher"

adb connect $Target
adb -s $Target wait-for-device
adb -s $Target shell pm enable --user 0 $WatsonPkg
adb -s $Target shell cmd package set-home-activity "$WatsonPkg/.MainActivity"
adb -s $Target shell input keyevent KEYCODE_HOME

Write-Host "✓ 已還原原廠 Watson Launcher！"
