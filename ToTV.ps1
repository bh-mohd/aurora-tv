# To TV: drop movies, episodes or whole folders on the desktop icon; they are sent to Aurora on the TV
# (no USB debugging), which saves them on the SSD filed like the rest of the library:
#   episodes  ->  Movies/<Show>/<Show> S01/<file>     (an existing show's folders are reused)
#   films     ->  Movies/<Title (Year)>/<file>
# Subtitles go along (next to the video or in a Subs folder). Files already on the SSD are skipped.
# Pausing, closing or a dropped connection keeps what arrived: sending the file again continues from there.
# The first time, the TV shows a 6-digit code to pair this PC.
param([switch]$DryRun, [Parameter(ValueFromRemainingArguments = $true)][string[]]$Paths)

$ErrorActionPreference = 'Stop'
$VideoExt = 'mkv', 'mp4', 'avi', 'm4v', 'mov', 'ts', 'm2ts', 'webm'
$SubExt = 'srt', 'ass', 'ssa', 'vtt'
[Net.ServicePointManager]::Expect100Continue = $false

# ---------- settings (where the TV is, this PC's pairing key, options) ----------
$cfgDir = Join-Path $env:APPDATA 'ToTV'
$cfgFile = Join-Path $cfgDir 'config.json'
# no address built in: the TV is found on the home network the first time and remembered
$cfg = @{ host = ''; port = 8090; token = ''; recycle = $false }
if (Test-Path $cfgFile) { $j = Get-Content $cfgFile -Raw | ConvertFrom-Json; foreach ($k in 'host', 'port', 'token', 'recycle') { if ($j.$k) { $cfg[$k] = $j.$k } } }
function Save-Config { New-Item -ItemType Directory -Force $cfgDir | Out-Null; ($cfg | ConvertTo-Json) | Set-Content $cfgFile -Encoding UTF8 }

# ---------- names ----------
$Junk = '(?i)(?:^|[ ._\-\[(])(2160p|1080p|720p|480p|4k|uhd|hdr10\+?|hdr|dolby[ ._]?vision|bluray|blu-ray|brrip|bdrip|web-?dl|webrip|web|hdtv|x26[45]|h[ .]?26[45]|hevc|avc|10bit|8bit|aac|ac3|eac3|ddp?[0-9]|atmos|dts|truehd|remux|proper|repack|extended|unrated|yts|yify|rarbg|amzn|atvp|dsnp|hmax)(?=[ ._\-\])]|$).*'
function Clean([string]$s) {
    $s = [regex]::Replace($s, '\[[^\]]*\]|\([^)]*\)|\{[^}]*\}', ' ')
    $s = $s -replace '[._]', ' '
    $s = [regex]::Replace($s, $Junk, '')
    return ($s -replace '\s+', ' ').Trim(' ', '-', [char]0x2013, ':', '(', '[', ',')
}
function Norm([string]$s) { return ($s.ToLower() -replace '[^a-z0-9]', '') }
function TitleYear([string]$raw) {
    $m = [regex]::Matches($raw, '(?<!\d)(19[2-9]\d|20[0-4]\d)(?!\d)') | Where-Object { $_.Index -gt 0 } | Select-Object -Last 1
    if ($m) { return @{ Title = (Clean $raw.Substring(0, $m.Index)); Year = [int]$m.Value } }
    return @{ Title = (Clean $raw); Year = $null }
}
$SeasonDir = '(?i)^(.*?)[ ._-]*(?:S|Season[ ._-]*)(\d{1,2})$'
function ShowFromDir($dir) {
    if (-not $dir) { return '' }
    $m = [regex]::Match($dir.Name, $SeasonDir)
    $n = if ($m.Success) { Clean $m.Groups[1].Value } else { Clean $dir.Name }
    if (-not $n -and $dir.Parent) { $n = Clean $dir.Parent.Name }
    return $n
}
function Parse([IO.FileInfo]$f) {
    $base = [IO.Path]::GetFileNameWithoutExtension($f.Name)
    $se = [regex]::Match($base, '(?i)(?:^|[ ._\-\[(])S(\d{1,2})[ ._-]*E(\d{1,3})')
    if (-not $se.Success) { $se = [regex]::Match($base, '(?i)(?:^|[ ._\-])(\d{1,2})x(\d{2,3})(?=[ ._\-]|$)') }
    if ($se.Success) {
        $show = Clean $base.Substring(0, $se.Index)
        if (-not $show) { $show = ShowFromDir $f.Directory }
        return @{ Kind = 'show'; Show = $show; Season = [int]$se.Groups[1].Value; Episode = [int]$se.Groups[2].Value }
    }
    $sd = [regex]::Match($f.Directory.Name, $SeasonDir)
    $num = [regex]::Match($base, '^(\d{1,2})(\d{2})(?=[ ._\-]|$)')
    if ($sd.Success -and $num.Success) {
        return @{ Kind = 'show'; Show = (ShowFromDir $f.Directory); Season = [int]$sd.Groups[2].Value; Episode = [int]$num.Groups[2].Value }
    }
    $ty = TitleYear $base
    if (-not $ty.Title -or -not $ty.Year) {
        $py = TitleYear $f.Directory.Name
        if (-not $ty.Title) { $ty.Title = $py.Title }
        if (-not $ty.Year) { $ty.Year = $py.Year }
    }
    if (-not $ty.Title) { $ty.Title = $base }
    return @{ Kind = 'movie'; Title = $ty.Title; Year = $ty.Year }
}
function Describe($info) {
    if ($info.Kind -eq 'show') { return ('{0}  ·  S{1:D2} E{2:D2}' -f $info.Show, $info.Season, $info.Episode) }
    if ($info.Year) { return "$($info.Title) ($($info.Year))" }
    return $info.Title
}

# ---------- talking to Aurora ----------
function Api([string]$method, [string]$path, $body = $null, [int]$timeout = 8000) {
    $req = [Net.HttpWebRequest]::Create("http://$($cfg.host):$($cfg.port)$path")
    $req.Method = $method; $req.Timeout = $timeout; $req.KeepAlive = $false
    if ($cfg.token) { $req.Headers.Add('X-Aurora-Token', $cfg.token) }
    if ($null -ne $body) {
        $bytes = [Text.Encoding]::UTF8.GetBytes(($body | ConvertTo-Json -Compress))
        $req.ContentType = 'application/json'; $req.ContentLength = $bytes.Length
        $s = $req.GetRequestStream(); $s.Write($bytes, 0, $bytes.Length); $s.Close()
    } elseif ($method -ne 'GET') { $req.ContentLength = 0 }
    try { $resp = $req.GetResponse() } catch [System.Net.WebException] { $resp = $_.Exception.Response; if (-not $resp) { throw } }
    $code = [int]$resp.StatusCode
    $txt = (New-Object IO.StreamReader($resp.GetResponseStream(), [Text.Encoding]::UTF8)).ReadToEnd(); $resp.Close()
    $json = $null; if ($txt) { $json = $txt | ConvertFrom-Json }
    return @{ Code = $code; Json = $json }
}
function Enc([string]$p) { return [Uri]::EscapeDataString($p) }

# Finds Aurora: the saved address first, then asks the whole home network ("AURORA?" on UDP 8091)
function Find-Tv {
    if ($cfg.host) { try { if ((Api 'GET' '/hello' $null 2500).Json.app -eq 'Aurora') { return $true } } catch { } }
    $udp = New-Object Net.Sockets.UdpClient; $udp.EnableBroadcast = $true; $udp.Client.ReceiveTimeout = 2000
    try {
        $msg = [Text.Encoding]::ASCII.GetBytes('AURORA?')
        [void]$udp.Send($msg, $msg.Length, (New-Object Net.IPEndPoint([Net.IPAddress]::Broadcast, 8091)))
        $ep = New-Object Net.IPEndPoint([Net.IPAddress]::Any, 0)
        [void]$udp.Receive([ref]$ep)
        $cfg.host = $ep.Address.ToString(); Save-Config
        return $true
    } catch { return $false } finally { $udp.Close() }
}
function Remote-List([string]$dir) { $r = Api 'GET' ('/list?dir=' + (Enc $dir)); if ($r.Code -ne 200) { return @() }; return @($r.Json.dirs) }
# size of the finished file (-1 if none), of an unfinished copy (-1 if none), and free space on the SSD
function Remote-Stat([string]$p) {
    $r = Api 'GET' ('/stat?path=' + (Enc $p))
    if ($r.Code -ne 200) { return @{ Size = -1L; Part = -1L; Free = -1L } }
    return @{ Size = [long]$r.Json.size; Part = [long]$r.Json.part; Free = [long]$r.Json.free }
}

# where each file goes (relative to the SSD), following the folders already there
function Plan-Destination($info, [string[]]$existing) {
    if ($info.Kind -eq 'movie') {
        $label = if ($info.Year) { "$($info.Title) ($($info.Year))" } else { $info.Title }
        foreach ($d in $existing) {
            $ty = TitleYear $d
            if ((Norm $ty.Title) -eq (Norm $info.Title) -and ($ty.Year -eq $info.Year -or -not $info.Year)) { return "Movies/$d" }
        }
        return "Movies/$label"
    }
    $n = Norm $info.Show
    $s2 = '{0:D2}' -f $info.Season
    $showDir = $existing | Where-Object { (Norm $_) -eq $n } | Select-Object -First 1
    if ($showDir) {
        foreach ($d in (Remote-List "Movies/$showDir")) { $m = [regex]::Match($d, $SeasonDir); if ($m.Success -and [int]$m.Groups[2].Value -eq $info.Season) { return "Movies/$showDir/$d" } }
        return "Movies/$showDir/$showDir S$s2"
    }
    foreach ($d in $existing) {
        $m = [regex]::Match($d, $SeasonDir)
        if ($m.Success -and (Norm (Clean $m.Groups[1].Value)) -eq $n) {
            $prefix = $m.Groups[1].Value.TrimEnd(' ', '.', '-', '_')
            foreach ($e in $existing) { $m2 = [regex]::Match($e, $SeasonDir); if ($m2.Success -and (Norm (Clean $m2.Groups[1].Value)) -eq $n -and [int]$m2.Groups[2].Value -eq $info.Season) { return "Movies/$e" } }
            return "Movies/$prefix S$s2"
        }
    }
    return "Movies/$($info.Show)/$($info.Show) S$s2"
}

function Is-Video($f) { return $VideoExt -contains $f.Extension.TrimStart('.').ToLower() }
function Is-Sub($f) { return $SubExt -contains $f.Extension.TrimStart('.').ToLower() }

# videos from dropped files and folders (folders are searched inside, samples skipped), in name order
function Collect([string[]]$items) {
    $out = New-Object System.Collections.Generic.List[IO.FileInfo]
    foreach ($p in $items) {
        if (-not $p) { continue }
        if (Test-Path -LiteralPath $p -PathType Container) {
            Get-ChildItem -LiteralPath $p -Recurse -File | Where-Object { (Is-Video $_) -and $_.Name -notmatch '(?i)(^|[ ._\-])sample([ ._\-]|$)' } |
                Sort-Object FullName | ForEach-Object { $out.Add($_) }
        } elseif (Test-Path -LiteralPath $p -PathType Leaf) {
            $f = Get-Item -LiteralPath $p
            if (Is-Video $f) { $out.Add($f) }
        }
    }
    return , $out
}

# subtitles for a video: next to it, or in a Subs / Subtitles folder (also Subs/<episode name>/).
# Each is sent with a name starting like the video's, so Aurora pairs them.
function Subtitles([IO.FileInfo]$f) {
    $base = [IO.Path]::GetFileNameWithoutExtension($f.Name)
    $here = @(Get-ChildItem -LiteralPath $f.DirectoryName -File)
    $single = @($here | Where-Object { (Is-Video $_) -and $_.Name -notmatch '(?i)(^|[ ._\-])sample([ ._\-]|$)' }).Count -eq 1
    $pick = {
        param($files)
        $subs = @($files | Where-Object { Is-Sub $_ })
        $exact = @($subs | Where-Object { $_.BaseName.StartsWith($base, [StringComparison]::OrdinalIgnoreCase) })
        if ($exact.Count) { return $exact }
        if ($single) { return $subs }
        return @()
    }
    $found = @(& $pick $here)
    foreach ($d in (Get-ChildItem -LiteralPath $f.DirectoryName -Directory | Where-Object { $_.Name -match '(?i)^(subs?|subtitles?)$' })) {
        $own = Join-Path $d.FullName $base
        if (Test-Path -LiteralPath $own -PathType Container) { $found += @(Get-ChildItem -LiteralPath $own -File | Where-Object { Is-Sub $_ }) }
        else { $found += @(& $pick (Get-ChildItem -LiteralPath $d.FullName -File)) }
    }
    $names = @{}
    foreach ($s in $found) {
        $name = if ($s.BaseName.StartsWith($base, [StringComparison]::OrdinalIgnoreCase)) { $s.Name } else { "$base.$($s.Name)" }
        if (-not $names.ContainsKey($name)) { $names[$name] = $s }
    }
    return @($names.GetEnumerator() | ForEach-Object { @{ File = $_.Value; Name = $_.Key } })
}

# ---------- dry run ----------
if ($DryRun) {
    $online = (Find-Tv) -and $cfg.token
    $existing = if ($online) { Remote-List 'Movies' } else { @() }
    if (-not $online) { "(not paired yet: showing names without checking the SSD)" }
    foreach ($f in (Collect $Paths)) {
        $i = Parse $f; "{0,-45} -> {1}/{2}" -f (Describe $i), (Plan-Destination $i $existing), $f.Name
        foreach ($s in (Subtitles $f)) { "{0,-45}    + {1}" -f '', $s.Name }
    }
    exit
}

# ---------- sending, in the background so the window stays smooth ----------
# Asks the TV how much of the file it already has and continues from there. A dropped connection is
# retried a few times; pausing or cancelling stops at the next 4 MB piece.
$UploadScript = {
    param($base, $token, $file, $rel, $sync)
    [Net.ServicePointManager]::Expect100Continue = $false
    $enc = [Uri]::EscapeDataString($rel)
    function Call([string]$url) {
        $r = [Net.HttpWebRequest]::Create($url); $r.Timeout = 10000; $r.KeepAlive = $false; $r.Headers.Add('X-Aurora-Token', $token)
        $resp = $r.GetResponse(); $t = (New-Object IO.StreamReader($resp.GetResponseStream())).ReadToEnd(); $resp.Close()
        return ($t | ConvertFrom-Json)
    }
    $fi = New-Object IO.FileInfo $file
    $tries = 0
    try {
        while ($true) {
            if ($sync.stop) { $sync.result = $sync.stop; break }
            $st = Call "$base/stat?path=$enc"
            if ([long]$st.size -eq $fi.Length) { $sync.sent = $fi.Length; $sync.result = 'ok'; break }
            $offset = if ([long]$st.part -gt 0 -and [long]$st.part -lt $fi.Length) { [long]$st.part } else { 0L }
            $sync.sent = $offset
            $req = [Net.HttpWebRequest]::Create("$base/file?path=$enc&offset=$offset")
            $req.Method = 'PUT'; $req.ContentLength = $fi.Length - $offset; $req.AllowWriteStreamBuffering = $false; $req.SendChunked = $false
            # no overall time limit (a big file takes many minutes); it gives up only when nothing moves for 2 minutes
            $req.Timeout = [Threading.Timeout]::Infinite; $req.ReadWriteTimeout = 120000; $req.KeepAlive = $false
            $req.ContentType = 'application/octet-stream'; $req.Headers.Add('X-Aurora-Token', $token)
            $code = 0; $msg = $null; $before = $sync.moved
            try {
                $out = $req.GetRequestStream(); $sync.retrying = $null
                $in = $fi.OpenRead(); [void]$in.Seek($offset, [IO.SeekOrigin]::Begin); $buf = New-Object byte[] (4MB)
                try {
                    while (($n = $in.Read($buf, 0, $buf.Length)) -gt 0) {
                        if ($sync.stop) { $req.Abort(); break }
                        $out.Write($buf, 0, $n); $sync.sent += $n; $sync.moved += $n
                    }
                } finally { $in.Close(); try { $out.Close() } catch { } }
                if ($sync.stop) { $sync.result = $sync.stop; break }
                try { $resp = $req.GetResponse() } catch [Net.WebException] { $resp = $_.Exception.Response; if (-not $resp) { throw } }
                $code = [int]$resp.StatusCode
                $msg = ((New-Object IO.StreamReader($resp.GetResponseStream())).ReadToEnd() | ConvertFrom-Json).error; $resp.Close()
            } catch {
                if ($sync.stop) { $sync.result = $sync.stop; break }
                $msg = $_.Exception.Message
            }
            if ($code -eq 200) { $sync.result = 'ok'; break }
            if ($code -eq 507) { throw $msg }
            if ($sync.moved -gt $before) { $tries = 0 }   # it got further: count tries again from zero
            $tries++; if ($tries -gt 6) { throw $msg }
            $sync.retrying = $msg
            Start-Sleep -Seconds ([math]::Min(10, 2 * $tries))
        }
    } catch { $sync.error = "$_"; $sync.result = 'failed' } finally { $sync.done = $true }
}
function Start-Upload([string]$file, [string]$rel) {
    $sync = [hashtable]::Synchronized(@{ sent = 0L; moved = 0L; done = $false; error = $null; stop = $null; result = $null; retrying = $null })
    $ps = [PowerShell]::Create()
    [void]$ps.AddScript($UploadScript).AddArgument("http://$($cfg.host):$($cfg.port)").AddArgument($cfg.token).AddArgument($file).AddArgument($rel).AddArgument($sync)
    $sync.handle = $ps.BeginInvoke(); $sync.ps = $ps
    return $sync
}
# small files (subtitles) are sent in one go
function Put-Small([string]$file, [string]$rel) {
    $bytes = [IO.File]::ReadAllBytes($file)
    $req = [Net.HttpWebRequest]::Create("http://$($cfg.host):$($cfg.port)/file?path=" + (Enc $rel))
    $req.Method = 'PUT'; $req.ContentLength = $bytes.Length; $req.Timeout = 15000; $req.KeepAlive = $false; $req.Headers.Add('X-Aurora-Token', $cfg.token)
    $s = $req.GetRequestStream(); $s.Write($bytes, 0, $bytes.Length); $s.Close()
    $req.GetResponse().Close()
}

# ---------- the liquid-glass window ----------
Add-Type -AssemblyName PresentationFramework, PresentationCore, WindowsBase, Microsoft.VisualBasic
Add-Type -Namespace ToTV -Name Native -MemberDefinition @'
[DllImport("dwmapi.dll")] public static extern int DwmSetWindowAttribute(IntPtr hwnd, int attr, ref int value, int size);
[DllImport("kernel32.dll")] public static extern uint SetThreadExecutionState(uint flags);
'@

[xml]$xaml = @'
<Window xmlns="http://schemas.microsoft.com/winfx/2006/xaml/presentation" xmlns:x="http://schemas.microsoft.com/winfx/2006/xaml"
        Title="To TV" Width="700" Height="560" MinWidth="560" MinHeight="420" WindowStartupLocation="CenterScreen"
        Background="Transparent" AllowDrop="True" Foreground="White"
        FontFamily="Segoe UI Variable Display, Segoe UI">
  <WindowChrome.WindowChrome>
    <WindowChrome GlassFrameThickness="-1" CaptionHeight="56" ResizeBorderThickness="6" CornerRadius="0" UseAeroCaptionButtons="False"/>
  </WindowChrome.WindowChrome>
  <Window.TaskbarItemInfo><TaskbarItemInfo/></Window.TaskbarItemInfo>
  <Window.Resources>
    <FontFamily x:Key="Icons">Segoe Fluent Icons, Segoe MDL2 Assets</FontFamily>
    <LinearGradientBrush x:Key="Glass" StartPoint="0,0" EndPoint="1,1">
      <GradientStop Color="#2EFFFFFF" Offset="0"/><GradientStop Color="#0DFFFFFF" Offset="0.55"/><GradientStop Color="#1FFFFFFF" Offset="1"/>
    </LinearGradientBrush>
    <LinearGradientBrush x:Key="Rim" StartPoint="0,0" EndPoint="1,1">
      <GradientStop Color="#B3FFFFFF" Offset="0"/><GradientStop Color="#1AFFFFFF" Offset="0.45"/><GradientStop Color="#59FFFFFF" Offset="1"/>
    </LinearGradientBrush>
    <LinearGradientBrush x:Key="Aurora" StartPoint="0,0" EndPoint="1,0">
      <GradientStop Color="#F2FFFFFF" Offset="0"/><GradientStop Color="#CCFFFFFF" Offset="1"/>
    </LinearGradientBrush>
    <LinearGradientBrush x:Key="AuroraPaused" StartPoint="0,0" EndPoint="1,0">
      <GradientStop Color="#59FFFFFF" Offset="0"/><GradientStop Color="#40FFFFFF" Offset="1"/>
    </LinearGradientBrush>
    <Style x:Key="GlassButton" TargetType="Button">
      <Setter Property="Foreground" Value="White"/><Setter Property="FontSize" Value="13"/><Setter Property="FontWeight" Value="SemiBold"/>
      <Setter Property="Cursor" Value="Hand"/><Setter Property="WindowChrome.IsHitTestVisibleInChrome" Value="True"/><Setter Property="Padding" Value="14,7"/>
      <Setter Property="Template"><Setter.Value><ControlTemplate TargetType="Button">
        <Border x:Name="b" CornerRadius="14" Background="{StaticResource Glass}" BorderBrush="{StaticResource Rim}" BorderThickness="1" Padding="{TemplateBinding Padding}">
          <ContentPresenter HorizontalAlignment="Center" VerticalAlignment="Center"/></Border>
        <ControlTemplate.Triggers>
          <Trigger Property="IsMouseOver" Value="True"><Setter TargetName="b" Property="Background" Value="#40FFFFFF"/></Trigger>
          <Trigger Property="IsPressed" Value="True"><Setter TargetName="b" Property="Background" Value="#66FFFFFF"/></Trigger>
          <Trigger Property="IsEnabled" Value="False"><Setter Property="Opacity" Value="0.4"/></Trigger>
        </ControlTemplate.Triggers>
      </ControlTemplate></Setter.Value></Setter>
    </Style>
    <Style x:Key="IconButton" TargetType="Button">
      <Setter Property="Foreground" Value="#CCFFFFFF"/><Setter Property="Cursor" Value="Hand"/><Setter Property="WindowChrome.IsHitTestVisibleInChrome" Value="True"/>
      <Setter Property="Width" Value="30"/><Setter Property="Height" Value="30"/>
      <Setter Property="Template"><Setter.Value><ControlTemplate TargetType="Button">
        <Border x:Name="b" CornerRadius="10" Background="Transparent"><ContentPresenter HorizontalAlignment="Center" VerticalAlignment="Center"/></Border>
        <ControlTemplate.Triggers>
          <Trigger Property="IsMouseOver" Value="True"><Setter TargetName="b" Property="Background" Value="#26FFFFFF"/><Setter Property="Foreground" Value="White"/></Trigger>
          <Trigger Property="IsPressed" Value="True"><Setter TargetName="b" Property="Background" Value="#4DFFFFFF"/></Trigger>
        </ControlTemplate.Triggers>
      </ControlTemplate></Setter.Value></Setter>
    </Style>
    <Style x:Key="GlassCheck" TargetType="CheckBox">
      <Setter Property="Foreground" Value="#C7FFFFFF"/><Setter Property="FontSize" Value="12"/><Setter Property="Cursor" Value="Hand"/>
      <Setter Property="Template"><Setter.Value><ControlTemplate TargetType="CheckBox">
        <StackPanel Orientation="Horizontal" Background="Transparent">
          <Border x:Name="box" Width="18" Height="18" CornerRadius="6" Background="#1AFFFFFF" BorderBrush="#66FFFFFF" BorderThickness="1">
            <TextBlock x:Name="tick" Text="&#xE73E;" FontFamily="{StaticResource Icons}" FontSize="11" Foreground="#FF16161A" HorizontalAlignment="Center" VerticalAlignment="Center" Visibility="Collapsed"/>
          </Border>
          <ContentPresenter Margin="9,0,0,0" VerticalAlignment="Center"/>
        </StackPanel>
        <ControlTemplate.Triggers>
          <Trigger Property="IsChecked" Value="True"><Setter TargetName="tick" Property="Visibility" Value="Visible"/>
            <Setter TargetName="box" Property="Background" Value="{StaticResource Aurora}"/><Setter TargetName="box" Property="BorderBrush" Value="#00FFFFFF"/></Trigger>
          <Trigger Property="IsMouseOver" Value="True"><Setter Property="Foreground" Value="White"/></Trigger>
        </ControlTemplate.Triggers>
      </ControlTemplate></Setter.Value></Setter>
    </Style>
  </Window.Resources>
  <Grid>
    <!-- a light neutral tint over Windows 11's own Mica material -->
    <Border Background="#40000000"/>

    <Grid Margin="26,18,26,20">
      <Grid.RowDefinitions><RowDefinition Height="Auto"/><RowDefinition Height="Auto"/><RowDefinition Height="*"/><RowDefinition Height="Auto"/></Grid.RowDefinitions>

      <Grid Grid.Row="0" MinHeight="58">
        <Grid.ColumnDefinitions><ColumnDefinition Width="*"/><ColumnDefinition Width="Auto"/></Grid.ColumnDefinitions>
        <StackPanel VerticalAlignment="Bottom">
          <TextBlock Text="To TV" FontSize="22" FontWeight="Bold"/>
          <DockPanel Margin="1,1,0,0">
            <Ellipse x:Name="Led" Width="7" Height="7" Fill="#80FFFFFF" VerticalAlignment="Center"/>
            <TextBlock x:Name="Sub" Text="Looking for Aurora on your TV…" FontSize="12" Foreground="#C7FFFFFF" Margin="7,0,12,0" TextTrimming="CharacterEllipsis"/>
          </DockPanel>
        </StackPanel>
        <StackPanel Grid.Column="1" Orientation="Horizontal" VerticalAlignment="Bottom">
          <Button x:Name="AddFilesBtn" AutomationProperties.Name="Add files" Style="{StaticResource GlassButton}" ToolTip="Choose videos to send">
            <StackPanel Orientation="Horizontal"><TextBlock Text="&#xE710;" FontFamily="{StaticResource Icons}" FontSize="12" VerticalAlignment="Center"/><TextBlock Text="Files" Margin="7,0,0,0"/></StackPanel>
          </Button>
          <Button x:Name="AddFolderBtn" AutomationProperties.Name="Add folder" Style="{StaticResource GlassButton}" Margin="8,0,0,0" ToolTip="Send a whole folder (a season, a film with its subtitles)">
            <StackPanel Orientation="Horizontal"><TextBlock Text="&#xE8F4;" FontFamily="{StaticResource Icons}" FontSize="13" VerticalAlignment="Center"/><TextBlock Text="Folder" Margin="7,0,0,0"/></StackPanel>
          </Button>
        </StackPanel>
      </Grid>

      <Border x:Name="PairPanel" Grid.Row="1" Margin="0,16,0,0" CornerRadius="18" Background="{StaticResource Glass}" BorderBrush="{StaticResource Rim}" BorderThickness="1" Padding="18,14" Visibility="Collapsed">
        <Grid>
          <StackPanel VerticalAlignment="Center">
            <TextBlock Text="Pair this PC with your TV" FontSize="15" FontWeight="SemiBold"/>
            <TextBlock Text="Type the 6-digit code shown on the TV" FontSize="12" Foreground="#B3FFFFFF" Margin="0,2,0,0"/>
          </StackPanel>
          <StackPanel Orientation="Horizontal" HorizontalAlignment="Right">
            <Border CornerRadius="12" Background="#26000000" BorderBrush="#4DFFFFFF" BorderThickness="1" Padding="10,2">
              <TextBox x:Name="CodeBox" Width="150" FontSize="24" Background="Transparent" Foreground="White" BorderThickness="0" CaretBrush="White" MaxLength="7" HorizontalContentAlignment="Center"/>
            </Border>
            <Button x:Name="PairBtn" Style="{StaticResource GlassButton}" Content="Pair" Margin="10,0,0,0"/>
          </StackPanel>
        </Grid>
      </Border>

      <Border Grid.Row="2" Margin="0,16,0,14" CornerRadius="20" Background="{StaticResource Glass}" BorderBrush="{StaticResource Rim}" BorderThickness="1">
        <Grid>
          <ScrollViewer VerticalScrollBarVisibility="Auto" Margin="12"><StackPanel x:Name="Rows"/></ScrollViewer>
          <Grid x:Name="DropHint" Margin="18" IsHitTestVisible="False">
            <Rectangle RadiusX="14" RadiusY="14" Stroke="#59FFFFFF" StrokeThickness="1.5" StrokeDashArray="5 4"/>
            <StackPanel VerticalAlignment="Center" HorizontalAlignment="Center">
              <TextBlock Text="&#xE898;" FontFamily="{StaticResource Icons}" FontSize="26" HorizontalAlignment="Center" Foreground="#B3FFFFFF"/>
              <TextBlock Text="Drop movies, episodes or whole folders here" FontSize="16" FontWeight="SemiBold" HorizontalAlignment="Center" Margin="0,10,0,0"/>
              <TextBlock Text="They are filed on the SSD like the rest of your library" FontSize="12" Foreground="#99FFFFFF" HorizontalAlignment="Center" Margin="0,4,0,0"/>
            </StackPanel>
          </Grid>
        </Grid>
      </Border>

      <StackPanel Grid.Row="3">
        <Grid Height="6">
          <Grid.ColumnDefinitions><ColumnDefinition x:Name="DoneCol" Width="0*"/><ColumnDefinition x:Name="LeftCol" Width="1*"/></Grid.ColumnDefinitions>
          <Border Grid.ColumnSpan="2" CornerRadius="3" Background="#26FFFFFF"/>
          <Border x:Name="TotalFill" Grid.Column="0" CornerRadius="3" Background="{StaticResource Aurora}"/>
        </Grid>
        <Grid Margin="0,10,0,0">
          <Grid.ColumnDefinitions><ColumnDefinition Width="*"/><ColumnDefinition Width="Auto"/></Grid.ColumnDefinitions>
          <StackPanel VerticalAlignment="Center">
            <TextBlock x:Name="Status" FontSize="12.5" Foreground="#C7FFFFFF" TextWrapping="Wrap"/>
            <CheckBox x:Name="RecycleBox" Style="{StaticResource GlassCheck}" Margin="0,9,0,0" Content="Move files to the Recycle Bin once they are on the TV"/>
          </StackPanel>
          <StackPanel Grid.Column="1" Orientation="Horizontal" VerticalAlignment="Center" Margin="12,0,0,0">
            <Button x:Name="PauseBtn" AutomationProperties.Name="Pause or resume" Style="{StaticResource GlassButton}" Visibility="Collapsed">
              <StackPanel Orientation="Horizontal"><TextBlock x:Name="PauseIcon" Text="&#xE769;" FontFamily="{StaticResource Icons}" FontSize="12" VerticalAlignment="Center"/><TextBlock x:Name="PauseText" Text="Pause" Margin="7,0,0,0"/></StackPanel>
            </Button>
            <Button x:Name="CancelBtn" AutomationProperties.Name="Cancel all" Style="{StaticResource GlassButton}" Margin="8,0,0,0" Visibility="Collapsed" ToolTip="Stop and remove everything that has not finished">
              <StackPanel Orientation="Horizontal"><TextBlock Text="&#xE711;" FontFamily="{StaticResource Icons}" FontSize="11" VerticalAlignment="Center"/><TextBlock Text="Cancel all" Margin="7,0,0,0"/></StackPanel>
            </Button>
          </StackPanel>
        </Grid>
      </StackPanel>
    </Grid>
  </Grid>
</Window>
'@
$win = [Windows.Markup.XamlReader]::Load((New-Object System.Xml.XmlNodeReader $xaml))
$ui = @{}
foreach ($n in 'Led', 'Sub', 'AddFilesBtn', 'AddFolderBtn', 'PairPanel', 'CodeBox', 'PairBtn', 'Rows', 'DropHint', 'DoneCol', 'LeftCol', 'TotalFill', 'Status', 'RecycleBox', 'PauseBtn', 'PauseIcon', 'PauseText', 'CancelBtn') { $ui[$n] = $win.FindName($n) }
$ico = Join-Path $PSScriptRoot 'ToTV.ico'; if (Test-Path $ico) { $win.Icon = [Windows.Media.Imaging.BitmapFrame]::Create((New-Object Uri $ico)) }
$ui.RecycleBox.IsChecked = [bool]$cfg.recycle

# Windows 11: its own Mica material behind the window, dark mode, rounded corners
$win.Add_SourceInitialized({
    $h = (New-Object System.Windows.Interop.WindowInteropHelper $win).Handle
    [System.Windows.Interop.HwndSource]::FromHwnd($h).CompositionTarget.BackgroundColor = [Windows.Media.Colors]::Transparent
    $v = 1; [void][ToTV.Native]::DwmSetWindowAttribute($h, 20, [ref]$v, 4)
    $v = 2; [void][ToTV.Native]::DwmSetWindowAttribute($h, 38, [ref]$v, 4)   # 2 = Mica, Windows 11's own window material
    $v = 2; [void][ToTV.Native]::DwmSetWindowAttribute($h, 33, [ref]$v, 4)
})

function Brush([string]$hex) { return (New-Object Windows.Media.BrushConverter).ConvertFromString($hex) }
$green = Brush '#FFFFFFFF'; $amber = Brush '#B3FFFFFF'; $red = Brush '#FFFF7878'; $dim = Brush '#99FFFFFF'; $soft = Brush '#C7FFFFFF'; $white = Brush '#FFFFFFFF'
$iconFont = $win.FindResource('Icons')
function Glyph([string]$hex) { return [string][char][Convert]::ToInt32($hex, 16) }
$G = @{ Wait = (Glyph 'E823'); Up = (Glyph 'E898'); Pause = (Glyph 'E769'); Play = (Glyph 'E768'); Ok = (Glyph 'E73E'); Fail = (Glyph 'E783'); X = (Glyph 'E711'); Retry = (Glyph 'E72C') }

function Fmt([long]$b) { if ($b -ge 1GB) { '{0:N1} GB' -f ($b / 1GB) } elseif ($b -ge 1MB) { '{0:N0} MB' -f ($b / 1MB) } else { '{0:N0} KB' -f ($b / 1KB) } }
function FmtTime([double]$s) { if ($s -ge 3600) { '{0}h {1:D2}m' -f [int][math]::Floor($s / 3600), [int][math]::Floor(($s % 3600) / 60) } elseif ($s -ge 60) { '{0:N0} min' -f ($s / 60) } else { '{0:N0} s' -f [math]::Max(1, $s) } }

# one glass card per file: icon, name, where it goes, a thin progress line, percent, and a remove button
function New-Row($job) {
    $card = New-Object Windows.Controls.Border
    $card.CornerRadius = 14; $card.Margin = '0,0,0,8'; $card.Padding = '12,10,8,10'
    $card.Background = Brush '#1AFFFFFF'; $card.BorderBrush = Brush '#33FFFFFF'; $card.BorderThickness = 1
    $g = New-Object Windows.Controls.Grid
    foreach ($w in 'Auto', '*', 'Auto', 'Auto') { $c = New-Object Windows.Controls.ColumnDefinition; $c.Width = (New-Object Windows.GridLengthConverter).ConvertFromString($w); $g.ColumnDefinitions.Add($c) }
    $icon = New-Object Windows.Controls.TextBlock; $icon.FontFamily = $iconFont; $icon.FontSize = 14; $icon.Width = 30; $icon.VerticalAlignment = 'Center'; $icon.Foreground = $dim; $icon.Text = $G.Wait
    $sp = New-Object Windows.Controls.StackPanel; [Windows.Controls.Grid]::SetColumn($sp, 1)
    $t = New-Object Windows.Controls.TextBlock; $t.Text = (Describe $job.Info); $t.FontSize = 14; $t.FontWeight = 'SemiBold'; $t.TextTrimming = 'CharacterEllipsis'; $t.ToolTip = $job.File.FullName
    $d = New-Object Windows.Controls.TextBlock; $d.FontSize = 11.5; $d.Foreground = $dim; $d.TextTrimming = 'CharacterEllipsis'; $d.Margin = '0,1,0,0'
    $bar = New-Object Windows.Controls.Grid; $bar.Height = 3; $bar.Margin = '0,7,0,0'
    $c1 = New-Object Windows.Controls.ColumnDefinition; $c1.Width = New-Object Windows.GridLength(0, 'Star')
    $c2 = New-Object Windows.Controls.ColumnDefinition; $c2.Width = New-Object Windows.GridLength(1, 'Star')
    $bar.ColumnDefinitions.Add($c1); $bar.ColumnDefinitions.Add($c2)
    $track = New-Object Windows.Controls.Border; $track.CornerRadius = 1.5; $track.Background = Brush '#1FFFFFFF'; [Windows.Controls.Grid]::SetColumnSpan($track, 2)
    $fill = New-Object Windows.Controls.Border; $fill.CornerRadius = 1.5; $fill.Background = $win.FindResource('Aurora')
    [void]$bar.Children.Add($track); [void]$bar.Children.Add($fill)
    [void]$sp.Children.Add($t); [void]$sp.Children.Add($d); [void]$sp.Children.Add($bar)
    $pct = New-Object Windows.Controls.TextBlock; $pct.FontSize = 12.5; $pct.FontWeight = 'SemiBold'; $pct.VerticalAlignment = 'Center'; $pct.Margin = '12,0,4,0'; [Windows.Controls.Grid]::SetColumn($pct, 2)
    $x = New-Object Windows.Controls.Button; $x.Style = $win.FindResource('IconButton'); $x.VerticalAlignment = 'Center'; [Windows.Controls.Grid]::SetColumn($x, 3)
    $xt = New-Object Windows.Controls.TextBlock; $xt.Text = $G.X; $xt.FontFamily = $iconFont; $xt.FontSize = 10; $x.Content = $xt
    $x.ToolTip = 'Remove from the list'; $x.Tag = $job; [Windows.Automation.AutomationProperties]::SetName($x, 'Remove')
    $x.Add_Click({ Remove-QueueItem $this.Tag })
    [void]$g.Children.Add($icon); [void]$g.Children.Add($sp); [void]$g.Children.Add($pct); [void]$g.Children.Add($x)
    $card.Child = $g
    [void]$ui.Rows.Children.Add($card)
    return @{ Card = $card; Icon = $icon; Detail = $d; Pct = $pct; C1 = $c1; C2 = $c2; Fill = $fill; X = $x }
}
function Set-Progress($row, [double]$f) {
    $f = [math]::Max(0.0, [math]::Min(1.0, $f))
    $row.C1.Width = New-Object Windows.GridLength($f, 'Star'); $row.C2.Width = New-Object Windows.GridLength((1 - $f), 'Star')
    $row.Pct.Text = if ($f -gt 0 -and $f -lt 1) { '{0:N0}%' -f ($f * 100) } else { '' }
}
function Set-Icon($row, [string]$glyph, $brush) { $row.Icon.Text = $glyph; $row.Icon.Foreground = $brush }

# ---------- the list of files ----------
# each job: File, Info, Row, State (waiting / sending / done / skipped / failed), Dir, Rel, Sent
$jobs = New-Object System.Collections.ArrayList
$state = @{ phase = 'connect'; existing = @(); cur = $null; up = $null; paused = $false; free = -1L
            moved = 0L; samples = (New-Object System.Collections.Queue); closing = $false; rescanned = $false; awake = $false }

function Add-Files([string[]]$items) {
    $have = @{}; foreach ($j in $jobs) { if ($j.State -ne 'done' -and $j.State -ne 'skipped') { $have[$j.File.FullName] = 1 } }
    foreach ($f in (Collect $items)) {
        if ($have.ContainsKey($f.FullName)) { continue }
        $job = @{ File = $f; Info = (Parse $f); State = 'waiting'; Sent = 0L; Dir = $null; Rel = $null }
        $job.Row = New-Row $job
        $job.Row.Detail.Text = "$(Fmt $job.File.Length)  ·  waiting"
        [void]$jobs.Add($job)
    }
    $ui.DropHint.Visibility = if ($jobs.Count) { 'Collapsed' } else { 'Visible' }
    if ($state.phase -eq 'done' -and (Pending)) { $state.phase = 'work'; $state.rescanned = $false; $state.closing = $false }
}
function Pending { return [bool]($jobs | Where-Object { $_.State -eq 'waiting' -or $_.State -eq 'sending' }) }

# remove one file: a file being sent stops, and the unfinished copy on the TV is removed; finished files stay on the TV
function Remove-QueueItem($job) {
    if ($state.cur -eq $job -and $state.up) { $state.up.stop = 'cancelled'; $job.Row.Detail.Text = 'Cancelling…'; $job.Row.X.IsEnabled = $false; return }
    if (($job.State -eq 'waiting' -or $job.State -eq 'failed') -and $job.Rel) { try { [void](Api 'DELETE' ('/file?path=' + (Enc $job.Rel))) } catch { } }
    $ui.Rows.Children.Remove($job.Row.Card); $jobs.Remove($job)
    $ui.DropHint.Visibility = if ($jobs.Count) { 'Collapsed' } else { 'Visible' }
}

function Start-Pairing {
    $state.phase = 'pairing'
    try { [void](Api 'POST' '/pair/start' @{ device = $env:COMPUTERNAME }) } catch { }
    $ui.PairPanel.Visibility = 'Visible'; $ui.CodeBox.Text = ''; [void]$ui.CodeBox.Focus()
    $ui.Sub.Text = 'Found your TV. Pair this PC to send files.'; $ui.Led.Fill = $amber
}
$ui.PairBtn.Add_Click({
    $code = ($ui.CodeBox.Text -replace '\D', '')
    $r = Api 'POST' '/pair/confirm' @{ code = $code }
    if ($r.Code -eq 200 -and $r.Json.token) {
        $cfg.token = $r.Json.token; Save-Config
        $ui.PairPanel.Visibility = 'Collapsed'; $state.phase = 'ready'; $ui.Status.Text = ''
    } else {
        $ui.Status.Text = 'That code did not match. Check the TV and try again (after 5 tries, start again).'; $ui.Status.Foreground = $red
    }
})
$ui.CodeBox.Add_KeyDown({ if ($_.Key -eq 'Return') { $ui.PairBtn.RaiseEvent((New-Object Windows.RoutedEventArgs ([Windows.Controls.Button]::ClickEvent))) } })

function Show-Connected {
    $free = if ($state.free -ge 0) { "   ·   $(Fmt $state.free) free on the SSD" } else { '' }
    $ui.Sub.Text = "Connected to Aurora  ·  $($cfg.host)$free"; $ui.Led.Fill = $green
}

function Start-Next {
    foreach ($job in @($jobs)) {
        if ($job.State -ne 'waiting') { continue }
        if (-not $job.Rel) {
            $job.Dir = Plan-Destination $job.Info $state.existing
            $job.Rel = "$($job.Dir)/$($job.File.Name)"
        }
        $st = Remote-Stat $job.Rel
        if ($st.Free -ge 0) { $state.free = $st.Free; Show-Connected }
        if ($st.Size -eq $job.File.Length) {
            $job.State = 'skipped'; Set-Icon $job.Row $G.Ok $dim; $job.Row.Detail.Text = 'already on the SSD'; Set-Progress $job.Row 1; $job.Row.X.Visibility = 'Collapsed'
            Recycle-Sent $job
            continue
        }
        $need = $job.File.Length - [math]::Max(0L, $st.Part)
        if ($st.Free -ge 0 -and $need -gt $st.Free - 64MB) {
            $job.State = 'failed'; Set-Icon $job.Row $G.Fail $red
            $job.Row.Detail.Text = "Not enough space on the SSD (needs $(Fmt $need), $(Fmt $st.Free) free)"
            continue
        }
        $top = ($job.Dir -replace '^Movies/', '') -split '/' | Select-Object -First 1
        if ($state.existing -notcontains $top) { $state.existing += $top }
        $job.State = 'sending'; Set-Icon $job.Row $G.Up $white; $job.Row.Fill.Background = $win.FindResource('Aurora')
        $state.cur = $job
        $state.up = Start-Upload $job.File.FullName $job.Rel
        return
    }
}

function Recycle-Sent($job, $subs = $null) {
    if (-not $ui.RecycleBox.IsChecked) { return }
    try {
        $files = @($job.File.FullName) + @($subs | Where-Object { $_ } | ForEach-Object { $_.File.FullName })
        foreach ($p in $files) {
            if (Test-Path -LiteralPath $p) { [Microsoft.VisualBasic.FileIO.FileSystem]::DeleteFile($p, 'OnlyErrorDialogs', 'SendToRecycleBin') }
        }
        $job.Row.Detail.Text += '   ·   moved to the Recycle Bin'
    } catch { $job.Row.Detail.Text += '   ·   could not move it to the Recycle Bin' }
}

function Finish-Current {
    $job = $state.cur; $up = $state.up
    $state.moved += $up.moved
    $job.Sent = $up.sent
    switch ($up.result) {
        'ok' {
            $subs = @(Subtitles $job.File); $subFail = 0
            foreach ($s in $subs) { try { Put-Small $s.File.FullName "$($job.Dir)/$($s.Name)" } catch { $subFail++ } }
            $job.State = 'done'; Set-Icon $job.Row $G.Ok $green; Set-Progress $job.Row 1; $job.Row.X.Visibility = 'Collapsed'
            $job.Row.Detail.Text = $job.Dir + $(if ($subs.Count) { "   ·   with $($subs.Count) subtitle" + $(if ($subs.Count -gt 1) { 's' }) }) + $(if ($subFail) { " ($subFail did not send)" })
            Recycle-Sent $job $subs
        }
        'paused' {
            $job.State = 'waiting'; Set-Icon $job.Row $G.Pause $amber; $job.Row.Fill.Background = $win.FindResource('AuroraPaused')
            $job.Row.Detail.Text = "Paused at $(Fmt $job.Sent) of $(Fmt $job.File.Length)"
        }
        'cancelled' {
            try { [void](Api 'DELETE' ('/file?path=' + (Enc $job.Rel))) } catch { }
            $ui.Rows.Children.Remove($job.Row.Card); $jobs.Remove($job)
        }
        default {
            $job.State = 'failed'; Set-Icon $job.Row $G.Fail $red
            $job.Row.Detail.Text = "Didn't finish: $($up.error)   ·   remove it, or drop it again to continue"
        }
    }
    $up.ps.Dispose()
    $state.up = $null; $state.cur = $null
    $ui.DropHint.Visibility = if ($jobs.Count) { 'Collapsed' } else { 'Visible' }
}

function Set-Paused([bool]$p) {
    $state.paused = $p
    if ($p -and $state.up) { $state.up.stop = 'paused' }
    if (-not $p) { foreach ($j in $jobs) { if ($j.State -eq 'waiting' -and $j.Sent -gt 0) { Set-Icon $j.Row $G.Wait $dim; $j.Row.Detail.Text = "Continues from $(Fmt $j.Sent)" } } }
    $ui.PauseIcon.Text = if ($p) { $G.Play } else { $G.Pause }
    $ui.PauseText.Text = if ($p) { 'Resume' } else { 'Pause' }
}
function Keep-Awake([bool]$on) {
    if ($state.awake -eq $on) { return }
    $state.awake = $on
    # while sending, the PC is not allowed to go to sleep (the screen still can)
    [void][ToTV.Native]::SetThreadExecutionState($(if ($on) { [uint32]2147483649 } else { [uint32]2147483648 }))
}

$timer = New-Object Windows.Threading.DispatcherTimer
$timer.Interval = [TimeSpan]::FromMilliseconds(300)
$timer.Add_Tick({
    try {
        switch ($state.phase) {
            'connect' {
                if (-not (Find-Tv)) { $ui.Sub.Text = "Can't find Aurora on your network"; $ui.Led.Fill = $red; $ui.Status.Text = 'Is the TV on and connected to your home network?'; $timer.Stop(); return }
                if (-not $cfg.token -or (Api 'GET' '/list?dir=Movies').Code -eq 401) { Start-Pairing; return }
                $state.phase = 'ready'
            }
            'pairing' { return }
            'ready' {
                $state.existing = Remote-List 'Movies'
                $state.free = (Remote-Stat 'Movies/.').Free
                Show-Connected
                $state.phase = 'work'
            }
            { $_ -eq 'work' -or $_ -eq 'done' } {
                if ($state.up -and $state.up.done) { Finish-Current }
                if (-not $state.up -and -not $state.paused) { Start-Next }

                # totals
                $total = 0L; $processed = 0L
                foreach ($j in $jobs) {
                    $total += $j.File.Length
                    if ($j.State -eq 'done' -or $j.State -eq 'skipped' -or $j.State -eq 'failed') { $processed += $j.File.Length }
                    elseif ($j.State -eq 'waiting') { $processed += $j.Sent }
                }
                if ($state.up) { $processed += $state.up.sent; Set-Progress $state.cur.Row ($state.up.sent / [math]::Max(1L, $state.cur.File.Length)) }
                $f = if ($total -gt 0) { [double]$processed / $total } else { 0.0 }
                $ui.DoneCol.Width = New-Object Windows.GridLength($f, 'Star'); $ui.LeftCol.Width = New-Object Windows.GridLength((1 - $f), 'Star')
                $ui.TotalFill.Background = $win.FindResource($(if ($state.paused) { 'AuroraPaused' } else { 'Aurora' }))
                $pending = Pending
                $failedAny = [bool]($jobs | Where-Object { $_.State -eq 'failed' })
                $ui.PauseBtn.Visibility = if ($pending -or $failedAny) { 'Visible' } else { 'Collapsed' }
                $ui.CancelBtn.Visibility = if ($pending) { 'Visible' } else { 'Collapsed' }
                if (-not $pending -and $failedAny) { $ui.PauseIcon.Text = $G.Retry; $ui.PauseText.Text = 'Retry' }
                elseif ($ui.PauseText.Text -eq 'Retry') { Set-Paused $state.paused }
                $tb = $win.TaskbarItemInfo
                Keep-Awake ([bool]$state.up)

                if ($state.up) {
                    # speed over the last few seconds
                    $moved = $state.moved + $state.up.moved; $now = [DateTime]::UtcNow
                    $state.samples.Enqueue(@($now, $moved))
                    while ($state.samples.Count -gt 2 -and ($now - $state.samples.Peek()[0]).TotalSeconds -gt 6) { [void]$state.samples.Dequeue() }
                    $first = $state.samples.Peek(); $dt = ($now - $first[0]).TotalSeconds
                    $speed = if ($dt -gt 0.8) { ($moved - $first[1]) / $dt } else { 0.0 }
                    $job = $state.cur
                    if ($state.up.stop -eq 'paused') { $job.Row.Detail.Text = 'Pausing…' }
                    elseif ($state.up.stop -ne 'cancelled') {
                        $job.Row.Detail.Text = if ($state.up.retrying) { 'Connection dropped, trying again…' } else { "$($job.Dir)   ·   $(Fmt $state.up.sent) of $(Fmt $job.File.Length)" }
                    }
                    $ui.Status.Foreground = $soft
                    $left = if ($speed -gt 0) { '   ·   about ' + (FmtTime (($total - $processed) / $speed)) + ' left' } else { '' }
                    $ui.Status.Text = '{0} of {1}   ·   {2}/s{3}' -f (Fmt $processed), (Fmt $total), (Fmt ([long]$speed)), $left
                    $tb.ProgressState = if ($state.paused) { 'Paused' } else { 'Normal' }; $tb.ProgressValue = $f
                    $state.phase = 'work'
                } elseif ($state.paused -and $pending) {
                    $state.samples.Clear()
                    $ui.Status.Foreground = $amber; $ui.Status.Text = "Paused   ·   $(Fmt $processed) of $(Fmt $total) sent. What arrived is kept; Resume continues from there."
                    $tb.ProgressState = 'Paused'; $tb.ProgressValue = $f
                } elseif (-not $pending) {
                    $state.samples.Clear()
                    if ($jobs.Count -eq 0) { $ui.Status.Text = ''; $tb.ProgressState = 'None'; return }
                    if ($state.phase -eq 'done') { return }
                    $copied = @($jobs | Where-Object { $_.State -eq 'done' }).Count; $skipped = @($jobs | Where-Object { $_.State -eq 'skipped' }).Count; $failed = @($jobs | Where-Object { $_.State -eq 'failed' }).Count
                    if ($state.paused) { Set-Paused $false }
                    if ($copied -and -not $state.rescanned) { try { [void](Api 'POST' '/rescan') } catch { }; $state.rescanned = $true }
                    $ui.Status.Foreground = if ($failed) { $amber } else { $green }
                    $ui.Status.Text = "Done: $copied sent" + $(if ($skipped) { ", $skipped already there" }) + $(if ($failed) { ", $failed didn't finish" }) + $(if ($copied) { '. Aurora is showing them now.' } else { '.' })
                    $tb.ProgressState = if ($failed) { 'Error' } else { 'None' }
                    $state.phase = 'done'
                    if (-not $failed -and -not $state.closing) {
                        # closes by itself a few seconds later, unless the mouse is on the window or more files arrive
                        $state.closing = $true
                        $t2 = New-Object Windows.Threading.DispatcherTimer; $t2.Interval = [TimeSpan]::FromSeconds(6)
                        $t2.Add_Tick({ if ($state.phase -ne 'done') { $this.Stop() } elseif (-not $win.IsMouseOver) { $win.Close() } }); $t2.Start()
                    }
                }
            }
        }
    } catch {
        $ui.Status.Foreground = $red; $ui.Status.Text = $_.Exception.Message
        Add-Content -LiteralPath (Join-Path $env:TEMP 'ToTV.log') -Value ("{0}  {1}  {2}" -f (Get-Date -Format s), $_.Exception.Message, $_.InvocationInfo.PositionMessage)
    }
})

# ---------- buttons, drag and drop ----------
$win.Add_DragOver({ $_.Effects = if ($_.Data.GetDataPresent([Windows.DataFormats]::FileDrop)) { 'Copy' } else { 'None' }; $_.Handled = $true })
$win.Add_Drop({ Add-Files ($_.Data.GetData([Windows.DataFormats]::FileDrop)) })
$ui.AddFilesBtn.Add_Click({
    $d = New-Object Microsoft.Win32.OpenFileDialog
    $d.Title = 'Choose videos to send to the TV'; $d.Multiselect = $true
    $d.Filter = 'Videos|' + (($VideoExt | ForEach-Object { "*.$_" }) -join ';') + '|All files|*.*'
    if ($d.ShowDialog($win)) { Add-Files $d.FileNames }
})
$ui.AddFolderBtn.Add_Click({
    # the file dialog in "pick a folder" style: open the folder, then press Open
    $d = New-Object Microsoft.Win32.OpenFileDialog
    $d.Title = 'Open the folder to send, then press Open'; $d.ValidateNames = $false; $d.CheckFileExists = $false; $d.CheckPathExists = $true
    $d.FileName = 'Send this folder'
    if ($d.ShowDialog($win)) {
        if (Test-Path -LiteralPath $d.FileName -PathType Leaf) { Add-Files $d.FileNames } else { Add-Files @([IO.Path]::GetDirectoryName($d.FileName)) }
    }
})
$ui.PauseBtn.Add_Click({
    if ($ui.PauseText.Text -eq 'Retry') {
        # files that didn't finish go again, continuing from what the TV already has
        foreach ($j in $jobs) { if ($j.State -eq 'failed') { $j.State = 'waiting'; Set-Icon $j.Row $G.Wait $dim; $j.Row.Detail.Text = 'waiting to continue' } }
        $state.phase = 'work'; $state.closing = $false; $state.rescanned = $false; Set-Paused $false
    } else { Set-Paused (-not $state.paused) }
})
$ui.CancelBtn.Add_Click({
    if ($state.up) { $state.up.stop = 'cancelled'; $state.cur.Row.Detail.Text = 'Cancelling…' }
    foreach ($j in @($jobs)) { if ($j -ne $state.cur -and ($j.State -eq 'waiting' -or $j.State -eq 'failed')) { Remove-QueueItem $j } }
    Set-Paused $false
})
$ui.RecycleBox.Add_Click({ $cfg.recycle = [bool]$ui.RecycleBox.IsChecked; Save-Config })
$win.Add_Closing({
    if ($state.up -and -not $state.up.done) {
        $r = [Windows.MessageBox]::Show("A file is still being sent. Stop for now?`n`nWhat has arrived stays on the TV: sending the same file again continues from there.", 'To TV', 'YesNo', 'Question')
        if ($r -ne 'Yes') { $_.Cancel = $true; return }
        $state.up.stop = 'paused'
        $until = (Get-Date).AddSeconds(3); while (-not $state.up.done -and (Get-Date) -lt $until) { Start-Sleep -Milliseconds 50 }
    }
    Keep-Awake $false
})
$win.Add_ContentRendered({ $win.Activate() | Out-Null })

Add-Files $Paths
$timer.Start()
[void]$win.ShowDialog()
