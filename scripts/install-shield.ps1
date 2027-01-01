param(
    [Parameter(Mandatory=$true)][string]$ShieldIp,
    [string]$ApkPath = ""
)

$ErrorActionPreference = "Stop"
if ([string]::IsNullOrWhiteSpace($ApkPath)) {
    $Bundled = Join-Path $PSScriptRoot "..\ShieldHome-v1.0.0.apk"
    if (Test-Path $Bundled) {
        $ApkPath = $Bundled
    } else {
        $ApkPath = Join-Path $PSScriptRoot "..\app\build\outputs\apk\release\app-release.apk"
    }
}
$Target = "${ShieldIp}:5555"
$Pkg = "tw.shield.home"
$HomeComponent = "$Pkg/.MainActivity"
$WatsonPkg = "com.google.android.tvlauncher"

if (!(Test-Path $ApkPath)) {
    Write-Error "找不到 APK: $ApkPath"
    exit 1
}

Write-Host "==> 1. 連線到 NVIDIA Shield TV Pro ($Target)..."
adb connect $Target
adb -s $Target wait-for-device

Write-Host "==> 2. 安裝 Shield Home APK..."
adb -s $Target install -r $ApkPath

Write-Host "==> 3. 設定預設主畫面並停用原廠 Watson Launcher..."
adb -s $Target shell cmd package set-home-activity $HomeComponent
adb -s $Target shell pm disable-user --user 0 $WatsonPkg
adb -s $Target shell am start -a android.intent.action.MAIN -c android.intent.category.HOME $HomeComponent

Write-Host ""
Write-Host "✓ 完成！如需還原原廠首頁，執行：.\scripts\restore-shield.ps1 -ShieldIp $ShieldIp"
