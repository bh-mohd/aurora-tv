# Puts a "To TV" icon on the desktop and in the right-click "Send to" menu.
# Run once:  powershell -ExecutionPolicy Bypass -File .\Install-ToTV.ps1
$dir = $PSScriptRoot
Add-Type -AssemblyName System.Drawing

# icon: a glass TV with an arrow, in Aurora's colours
$ico = Join-Path $dir 'ToTV.ico'
$bmp = New-Object System.Drawing.Bitmap 256, 256
$g = [System.Drawing.Graphics]::FromImage($bmp); $g.SmoothingMode = 'AntiAlias'; $g.Clear([System.Drawing.Color]::Transparent)
$rect = New-Object System.Drawing.Rectangle 8, 8, 240, 240
$path = New-Object System.Drawing.Drawing2D.GraphicsPath; $r = 56
$path.AddArc(8, 8, $r, $r, 180, 90); $path.AddArc(248 - $r, 8, $r, $r, 270, 90); $path.AddArc(248 - $r, 248 - $r, $r, $r, 0, 90); $path.AddArc(8, 248 - $r, $r, $r, 90, 90); $path.CloseFigure()
$brush = New-Object System.Drawing.Drawing2D.LinearGradientBrush $rect, ([System.Drawing.Color]::FromArgb(255, 70, 70, 78)), ([System.Drawing.Color]::FromArgb(255, 24, 24, 28)), 45
$g.FillPath($brush, $path)
$pen = New-Object System.Drawing.Pen ([System.Drawing.Color]::White), 14; $pen.LineJoin = 'Round'; $pen.StartCap = 'Round'; $pen.EndCap = 'Round'
$g.DrawRectangle($pen, 52, 70, 152, 100)          # screen
$g.DrawLine($pen, 100, 200, 156, 200)             # stand
$g.DrawLine($pen, 128, 92, 128, 146); $g.DrawLine($pen, 106, 124, 128, 146); $g.DrawLine($pen, 150, 124, 128, 146)   # arrow into the screen
$g.Dispose()
$icon = [System.Drawing.Icon]::FromHandle($bmp.GetHicon())
$fs = [System.IO.File]::Create($ico); $icon.Save($fs); $fs.Close()

$wsh = New-Object -ComObject WScript.Shell
# the shortcut writer can't save into folders with non-English names (an Arabic OneDrive desktop),
# so each shortcut is made in this folder first and then moved into place
foreach ($lnkPath in @((Join-Path ([Environment]::GetFolderPath('Desktop')) 'To TV.lnk'), (Join-Path ([Environment]::GetFolderPath('SendTo')) 'To TV.lnk'))) {
    $tmp = Join-Path $dir 'To TV.tmp.lnk'
    $l = $wsh.CreateShortcut($tmp)
    $l.TargetPath = "$env:WINDIR\System32\wscript.exe"
    $l.Arguments = '"' + (Join-Path $dir 'ToTV.vbs') + '"'
    $l.WorkingDirectory = $dir
    $l.IconLocation = "$ico,0"
    $l.Description = 'Drop movies or episodes here to copy them to the SSD on the TV'
    $l.Save()
    Move-Item -LiteralPath $tmp -Destination $lnkPath -Force
    "Created $lnkPath"
}
