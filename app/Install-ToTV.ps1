# Puts "To TV" (with its own icon) in this folder, on the desktop and in the right-click "Send to" menu.
# Windows always shows script files with a script icon, so the scripts live in "app" and you open the shortcut.
# Run once:  powershell -ExecutionPolicy Bypass -File .\app\Install-ToTV.ps1
$dir = $PSScriptRoot
Add-Type -AssemblyName System.Drawing

# icon: a white TV with an arrow on a dark tile, drawn sharply at each size Windows uses
$ico = Join-Path $dir 'icon.ico'
function Draw([int]$size) {
    $bmp = New-Object System.Drawing.Bitmap $size, $size, ([System.Drawing.Imaging.PixelFormat]::Format32bppArgb)
    $g = [System.Drawing.Graphics]::FromImage($bmp); $g.SmoothingMode = 'AntiAlias'; $g.PixelOffsetMode = 'HighQuality'; $g.Clear([System.Drawing.Color]::Transparent)
    $g.ScaleTransform($size / 256, $size / 256)
    $path = New-Object System.Drawing.Drawing2D.GraphicsPath; $r = 112
    $path.AddArc(8, 8, $r, $r, 180, 90); $path.AddArc(248 - $r, 8, $r, $r, 270, 90); $path.AddArc(248 - $r, 248 - $r, $r, $r, 0, 90); $path.AddArc(8, 248 - $r, $r, $r, 90, 90); $path.CloseFigure()
    $brush = New-Object System.Drawing.Drawing2D.LinearGradientBrush (New-Object System.Drawing.Rectangle 0, 0, 256, 256), ([System.Drawing.Color]::FromArgb(255, 78, 78, 86)), ([System.Drawing.Color]::FromArgb(255, 26, 26, 30)), 45
    $g.FillPath($brush, $path)
    $w = if ($size -le 24) { 22 } elseif ($size -le 48) { 18 } else { 14 }   # thicker lines when small, so it stays readable
    $pen = New-Object System.Drawing.Pen ([System.Drawing.Color]::White), $w; $pen.LineJoin = 'Round'; $pen.StartCap = 'Round'; $pen.EndCap = 'Round'
    $g.DrawRectangle($pen, 52, 62, 152, 108)          # screen
    $g.DrawLine($pen, 100, 204, 156, 204)             # stand
    $g.DrawLine($pen, 128, 88, 128, 142); $g.DrawLine($pen, 106, 120, 128, 142); $g.DrawLine($pen, 150, 120, 128, 142)   # arrow into the screen
    $g.Dispose()
    $ms = New-Object IO.MemoryStream; $bmp.Save($ms, [System.Drawing.Imaging.ImageFormat]::Png); $bmp.Dispose()
    return , $ms.ToArray()
}
$sizes = 16, 20, 24, 32, 40, 48, 64, 128, 256
$images = foreach ($z in $sizes) { , (Draw $z) }
$bytes = New-Object IO.MemoryStream; $out = New-Object IO.BinaryWriter $bytes
$out.Write([uint16]0); $out.Write([uint16]1); $out.Write([uint16]$sizes.Count)
$at = 6 + 16 * $sizes.Count
for ($n = 0; $n -lt $sizes.Count; $n++) {
    $b = [byte]($sizes[$n] % 256)   # 0 means 256
    $out.Write($b); $out.Write($b); $out.Write([byte]0); $out.Write([byte]0); $out.Write([uint16]1); $out.Write([uint16]32)
    $out.Write([uint32]$images[$n].Length); $out.Write([uint32]$at); $at += $images[$n].Length
}
foreach ($img in $images) { $out.Write([byte[]]$img) }
$out.Flush()
# an open To TV window keeps the icon in use: then the one that is there stays
try { [IO.File]::WriteAllBytes($ico, $bytes.ToArray()) } catch { if (-not (Test-Path $ico)) { throw } }
$out.Close()

$wsh = New-Object -ComObject WScript.Shell
# the shortcut writer can't save into folders with non-English names (an Arabic OneDrive desktop),
# so each shortcut is made in this folder first and then moved into place
# conhost --headless starts PowerShell without a console window flashing (VBScript, used before, is being removed from Windows)
$places = @((Join-Path (Split-Path $dir) 'To TV.lnk'), (Join-Path ([Environment]::GetFolderPath('Desktop')) 'To TV.lnk'), (Join-Path ([Environment]::GetFolderPath('SendTo')) 'To TV.lnk'))
$menu = Join-Path ([Environment]::GetFolderPath('Programs')) 'To TV.lnk'; if (Test-Path -LiteralPath $menu) { $places += $menu }   # updated only if you have one
foreach ($lnkPath in $places) {
    $tmp = Join-Path $dir 'To TV.tmp.lnk'
    $l = $wsh.CreateShortcut($tmp)
    $l.TargetPath = "$env:WINDIR\System32\conhost.exe"
    $l.Arguments = '--headless powershell.exe -NoProfile -ExecutionPolicy Bypass -STA -File "' + (Join-Path $dir 'ToTV.ps1') + '"'
    $l.WorkingDirectory = $dir
    $l.IconLocation = "$ico,0"
    $l.Description = 'Drop movies or episodes here to copy them to the SSD on the TV'
    $l.Save()
    Move-Item -LiteralPath $tmp -Destination $lnkPath -Force
    "Created $lnkPath"
}
