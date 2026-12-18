# Turns back on every app in my-debloat.txt (or pass -Package to restore just one).
# Usage:  powershell -File .\restore.ps1
#         powershell -File .\restore.ps1 -Package com.google.android.katniss
# The TV's address comes from -TvHost or from tv-address.txt next to this script (not uploaded).
param([string]$Package, [string]$TvHost = (Get-Content (Join-Path $PSScriptRoot 'tv-address.txt') -ErrorAction SilentlyContinue | Select-Object -First 1))
if (-not $TvHost) { throw "Give -TvHost 192.168.1.50:5555 or put the address in tv-address.txt." }
$adb = Join-Path $env:USERPROFILE 'platform-tools\adb.exe'
& $adb connect $TvHost | Out-Null
if ($Package) { $pkgs = @($Package) } else {
    $pkgs = Get-Content (Join-Path $PSScriptRoot 'my-debloat.txt') | ForEach-Object { ($_ -replace '#.*$', '').Trim() } | Where-Object { $_ } | ForEach-Object { ($_ -split '\s+')[0] }
}
foreach ($p in $pkgs) { & $adb -s $TvHost shell pm enable $p }
'Still disabled now:'; & $adb -s $TvHost shell pm list packages -d --user 0
