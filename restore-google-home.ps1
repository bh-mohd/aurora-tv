# Puts Google TV's own Home screen back. Aurora stays installed as a normal app you can open from the app list.
# Run:  powershell -File .\restore-google-home.ps1
$adb = Join-Path $env:USERPROFILE 'platform-tools\adb.exe'
# the TV's address (for example 192.168.1.50:5555) is kept in tv-address.txt next to this script, which is not uploaded
$tv  = (Get-Content (Join-Path $PSScriptRoot 'tv-address.txt') -ErrorAction SilentlyContinue | Select-Object -First 1)
if (-not $tv) { throw "Put your TV's address (like 192.168.1.50:5555) in tv-address.txt next to this script." }
& $adb connect $tv | Out-Null

& $adb -s $tv shell pm enable com.google.android.tungsten.setupwraith
& $adb -s $tv shell pm enable com.google.android.apps.tv.launcherx
& $adb -s $tv shell cmd package set-home-activity --user 0 com.google.android.apps.tv.launcherx/.home.HomeActivity

# turn off Aurora's remote-button helper (it was the only accessibility service)
& $adb -s $tv shell settings delete secure enabled_accessibility_services
& $adb -s $tv shell settings put secure accessibility_enabled 0

# Google's photo screensaver back
& $adb -s $tv shell settings put secure screensaver_components com.google.android.apps.tv.dreamx/.service.Backdrop

"Home now: " + ((& $adb -s $tv shell cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME) | Select-Object -Last 1)
"Note: the Wi-Fi network the setup wizard saved was removed; add it again in Settings > Network if you need Wi-Fi."
