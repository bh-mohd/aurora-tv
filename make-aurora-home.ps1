# Makes Aurora the Home screen (again), with a safety check: if the Home button would not open Aurora,
# Google TV's Home is put straight back.
# Run:  powershell -File .\make-aurora-home.ps1
$adb = Join-Path $env:USERPROFILE 'platform-tools\adb.exe'
# the TV's address (for example 192.168.1.50:5555) is kept in tv-address.txt next to this script, which is not uploaded
$tv  = (Get-Content (Join-Path $PSScriptRoot 'tv-address.txt') -ErrorAction SilentlyContinue | Select-Object -First 1)
if (-not $tv) { throw "Put your TV's address (like 192.168.1.50:5555) in tv-address.txt next to this script." }
& $adb connect $tv | Out-Null

function Get-HomeApp { ((& $adb -s $tv shell cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME) | Select-Object -Last 1).Trim() }

& $adb -s $tv shell pm disable-user --user 0 com.google.android.tungsten.setupwraith
& $adb -s $tv shell pm disable-user --user 0 com.google.android.apps.tv.launcherx
& $adb -s $tv shell cmd package set-home-activity --user 0 app.aurora.launcher/.Home
Start-Sleep -Seconds 2

$homeApp = Get-HomeApp
if ($homeApp -notlike "app.aurora.launcher/*") {
    "Home would open '$homeApp', not Aurora. Putting Google TV's Home back."
    & $adb -s $tv shell pm enable com.google.android.apps.tv.launcherx
    & $adb -s $tv shell cmd package set-home-activity --user 0 com.google.android.apps.tv.launcherx/.home.HomeActivity
    exit 1
}

# remote-button helper: gear -> Settings, YouTube -> YouTube, Netflix -> Prime Video
& $adb -s $tv shell settings put secure enabled_accessibility_services app.aurora.launcher/app.aurora.launcher.KeyService
& $adb -s $tv shell settings put secure accessibility_enabled 1
# Aurora's screensaver (Refract favorites)
& $adb -s $tv shell settings put secure screensaver_components app.aurora.launcher/app.aurora.launcher.AuroraDream
& $adb -s $tv shell settings put secure screensaver_enabled 1
"Home now: $homeApp"
