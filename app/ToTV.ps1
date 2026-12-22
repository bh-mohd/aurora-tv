# To TV: drop movies, episodes or whole folders on the desktop icon; they are sent to Aurora on the TV
# (no USB debugging), which saves them on the SSD filed like the rest of the library:
#   episodes  ->  Movies/<Show>/<Show> S01/<file>     (an existing show's folders are reused)
#   films     ->  Movies/<Title (Year)>/<file>
# Subtitles go along (next to the video or in a Subs folder). Files already on the SSD are skipped, but subtitles
# that are new still go there; a subtitle dropped on its own goes to its video on the SSD.
# Pausing, closing or a dropped connection keeps what arrived: sending the file again continues from there.
# The window stays open afterwards; dropping more on the desktop icon adds to the same window.
# The "SSD files" tab shows what is on the SSD, with rename and delete (inside Movies only).
# The first time, the TV shows a 6-digit code to pair this PC.
param([switch]$DryRun, [Parameter(ValueFromRemainingArguments = $true)][string[]]$Paths)

$ErrorActionPreference = 'Stop'
$VideoExt = 'mkv', 'mp4', 'avi', 'm4v', 'mov', 'ts', 'm2ts', 'webm', 'mpg', 'mpeg', 'flv'
$SubExt = 'srt', 'ass', 'ssa', 'vtt'
[Net.ServicePointManager]::Expect100Continue = $false

# ---------- settings (where the TV is, this PC's pairing key, options) ----------
$cfgDir = if ($env:TOTV_HOME) { $env:TOTV_HOME } else { Join-Path $env:APPDATA 'ToTV' }   # TOTV_HOME: separate settings, for testing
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
function Norm([string]$s) { return ($s.ToLower() -replace '[^\p{L}\p{N}]', '') }
function TitleYear([string]$raw) {
    $m = [regex]::Matches($raw, '(?<!\d)(19[2-9]\d|20[0-4]\d)(?!\d)') | Where-Object { $_.Index -gt 0 } | Select-Object -Last 1
    if ($m) { return @{ Title = (Clean $raw.Substring(0, $m.Index)); Year = [int]$m.Value } }
    return @{ Title = (Clean $raw); Year = $null }
}
# Episode names. Aurora (Library.kt, object Names) has the same rules and explains them: change both together,
# or a show is sent as one thing and shown as another.
$Rx = @{
    SE      = '(?i)(?:^|[ ._\-\[(])S([0-9]{1,2})[ ._-]*E(?:P[ ._-]*)?([0-9]{1,4})'
    XE      = '(?i)(?:^|[ ._\-])([0-9]{1,2})x([0-9]{2,3})(?=[ ._\-]|$)'
    Words   = '(?i)(?:^|[ ._\-\[(])(?:Season|الموسم)[ ._-]*([0-9]{1,2})[ ._,\-]*(?:Episode|Ep|الحلقة)[ ._-]*([0-9]{1,4})(?![0-9])'
    Special = '(?i)(?:[\[(]|[ ._]-[ ._]*)(OAD|OVA|OAV|SP|Specials?|NCOP|NCED|PV|CM|Menu)[ ._-]*([0-9]{0,2})(?:v[0-9])?(?=[\])]|[ ._]*[\[(]|$)[\])]?'
    Boxed   = '(?i)[\[【]([0-9]{2,4})(?:-[0-9]{2,4})?(?:v[0-9])?(?:[ ._-]?(?:END|FIN))?[\]】]'
    EpWord  = '(?i)(?:^|[ ._\-\[(])(?:(?:Episode|Ep|الحلقة|حلقة)[ ._-]*([0-9]{1,4})|E([0-9]{2,4}))(?:v[0-9])?(?![0-9A-Za-z])'
    Dash    = '(?i)[ ._][\-–][ ._]*([0-9]{2,4})(?:v[0-9])?(?:[ ._-]?(?:END|FIN))?(?=[ ._\-\[(【]|$)'
    NumEp   = '^([0-9]{1,2})([0-9]{2})(?=[ ._\-]|$)'
    Starts  = '^([0-9]{1,4})(?:v[0-9])?(?=[ ._\-\[(]|$)'
    Ends    = '^(.*[^0-9 ]) +([0-9]{2,3})$'
    Season  = '(?i)^(?:(.*?)[ \-]+)?(?:S|Season[ \-]*|الموسم[ \-]*)([0-9]{1,2})(?=[ \-]|$)'
    Nth     = '(?i)^(?:(.*?)[ \-]+)?([0-9]{1,2})(?:st|nd|rd|th)[ \-]+Season(?=[ \-]|$)'
    BoxedS  = '(?i)[\[(]((?:S|Season[ ._-]*)[0-9]{1,2})[\])]'
    SpShow  = '(?i)^(.*?)[ \-]+(OVA|OAD|OAV|Specials?)$'
    Year    = '(?<![0-9])(19[2-9][0-9]|20[0-4][0-9])(?![0-9])'
}
$NotEpisodes = 264, 265, 480, 576, 720, 1080, 1440, 2160
# "Haikyuu!! 2nd Season" or "Show.S02.1080p" -> the show's name and the season; nothing when no season is named
function SeasonOf([string]$raw) {
    $s = Clean ([regex]::Replace($raw, $Rx.BoxedS, ' $1 '))
    $m = [regex]::Match($s, $Rx.Season)
    if (-not $m.Success) { $m = [regex]::Match($s, $Rx.Nth) }
    if ($m.Success) { return @{ Show = (Clean $m.Groups[1].Value); Season = [int]$m.Groups[2].Value } }
}
function ShowFromDir($dir) {
    if (-not $dir) { return '' }
    $m = SeasonOf $dir.Name
    $n = if ($m) { $m.Show } else { Clean $dir.Name }
    if (-not $n -and $dir.Parent) { $n = Clean $dir.Parent.Name }
    return $n
}
function Number($m) { if ($m.Groups[1].Success) { return [int]$m.Groups[1].Value }; return [int]$m.Groups[2].Value }
function Is-Year([int]$n) { return $n -ge 1920 -and $n -le 2049 }
# what stands before the episode number: the show, and its season when the name or the folder gives one
function Before([string]$before, $dir) {
    $name = Clean $before
    if (-not $name) { $b = [regex]::Matches($before, '\[([^\]]*)\]'); if ($b.Count -gt 1) { $name = Clean $b[$b.Count - 1].Groups[1].Value } }   # [Group][Show][01]
    $own = SeasonOf $before; if (-not $own) { $own = SeasonOf $name }
    $show = if ($own) { $own.Show } else { $name }
    if (-not $show) { $show = ShowFromDir $dir }
    $season = if ($own) { $own.Season } else { $d = SeasonOf $dir.Name; if ($d) { $d.Season } else { $null } }
    return @{ Show = $show; Season = $season }
}
function Ep([string]$show, [int]$season, [int]$episode) { return @{ Kind = 'show'; Show = $show; Season = $season; Episode = $episode } }
function Parse([IO.FileInfo]$f) {
    $base = [IO.Path]::GetFileNameWithoutExtension($f.Name)
    foreach ($k in 'SE', 'XE', 'Words') {
        $se = [regex]::Match($base, $Rx[$k])
        if (-not $se.Success) { continue }
        # a film called "10x10": nothing before it, and a year after it or a folder with the same name
        if ($k -eq 'XE' -and $se.Index -eq 0 -and -not (SeasonOf $f.Directory.Name) -and ([regex]::IsMatch($base.Substring($se.Length), $Rx.Year) -or
            (Norm (TitleYear $f.Directory.Name).Title) -eq (Norm (Clean $base)))) { continue }
        $show = Clean $base.Substring(0, $se.Index)
        if (-not $show) { $show = ShowFromDir $f.Directory }
        if ($show) { return Ep $show ([int]$se.Groups[1].Value) ([int]$se.Groups[2].Value) }
        break
    }
    $sd = SeasonOf $f.Directory.Name
    $sp = [regex]::Match($base, $Rx.Special)
    if ($sp.Success) {
        $b = Before $base.Substring(0, $sp.Index) $f.Directory
        if ($b.Show) { return Ep $b.Show 0 $(if ($sp.Groups[2].Value) { [int]$sp.Groups[2].Value } else { 0 }) }
    }
    # the number alone, written the way anime is: in brackets, after "Ep" or after a dash
    $hit = [regex]::Matches($base, $Rx.Boxed) | Where-Object { $NotEpisodes -notcontains (Number $_) -and -not (Is-Year (Number $_)) } | Select-Object -First 1
    if (-not $hit) { $hit = [regex]::Match($base, $Rx.EpWord); if (-not $hit.Success) { $hit = $null } }
    if (-not $hit) { $hit = [regex]::Matches($base, $Rx.Dash) | Where-Object { -not (Is-Year (Number $_)) } | Select-Object -First 1 }
    if ($hit -and ($sd -or -not [regex]::IsMatch($base.Substring($hit.Index + $hit.Length), $Rx.Year))) {   # a year after the number: a film
        $b = Before $base.Substring(0, $hit.Index) $f.Directory
        $o = [regex]::Match($b.Show, $Rx.SpShow)
        if ($o.Success) { return Ep $o.Groups[1].Value 0 (Number $hit) }
        if ($b.Show) { return Ep $b.Show $(if ($null -ne $b.Season) { $b.Season } else { 1 }) (Number $hit) }
    }
    # only a number, in a folder that names the season: "Everybody Loves Raymond S01/101 - Pilot"
    $show = ShowFromDir $f.Directory
    $num = [regex]::Match($base, $Rx.Starts)
    $end = [regex]::Match((Clean $base), $Rx.Ends)
    if ($sd) {
        $ne = [regex]::Match($base, $Rx.NumEp)
        if ($ne.Success -and [int]$ne.Groups[1].Value -eq $sd.Season) { return Ep $show $sd.Season ([int]$ne.Groups[2].Value) }
        if ($num.Success) { return Ep $show $sd.Season (Number $num) }
        if ($end.Success) { return Ep $show $sd.Season ([int]$end.Groups[2].Value) }
    } elseif (($num.Success -or $end.Success) -and -not [regex]::IsMatch($base, $Rx.Year)) {
        # only a number, and most files beside it are numbered too, from 1 (or 101) up
        $folder = @(Get-ChildItem -LiteralPath $f.DirectoryName -File -ErrorAction SilentlyContinue | Where-Object { Is-Video $_ } | ForEach-Object { $_.BaseName })
        if ($num.Success -and $show) {
            $all = @($folder | ForEach-Object { $m = [regex]::Match($_, $Rx.Starts); if ($m.Success) { Number $m } })
            if ($all.Count -gt 1 -and $all.Count * 2 -ge $folder.Count) {
                $n = Number $num
                if ($all -contains 1) { return Ep $show 1 $n }
                if ($all -contains 101 -and $n -gt 100) { return Ep $show ([math]::Floor($n / 100)) ($n % 100) }
            }
        }
        if ($end.Success) {
            $name = Norm $end.Groups[1].Value
            $all = @($folder | ForEach-Object { $m = [regex]::Match((Clean $_), $Rx.Ends); if ($m.Success -and (Norm $m.Groups[1].Value) -eq $name) { [int]$m.Groups[2].Value } })
            if ($all.Count -gt 1 -and $all -contains 1) { return Ep $end.Groups[1].Value.Trim(' ', '-') 1 ([int]$end.Groups[2].Value) }
        }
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
    if ($info.Kind -eq 'show' -and $info.Season -eq 0) { return "$($info.Show)  ·  Special$(if ($info.Episode) { " $($info.Episode)" })" }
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

# Finds Aurora: the saved address first, then asks the whole home network ("AURORA?" on UDP 8091). Gives its address.
$FindScript = {
    param([string]$tv, [int]$port)
    if ($tv) {
        try {
            $r = [Net.HttpWebRequest]::Create("http://${tv}:$port/hello"); $r.Timeout = 3000; $r.KeepAlive = $false
            $resp = $r.GetResponse(); $t = (New-Object IO.StreamReader($resp.GetResponseStream())).ReadToEnd(); $resp.Close()
            if (($t | ConvertFrom-Json).app -eq 'Aurora') { return $tv }
        } catch { }
    }
    if ($tv -like '127.*') { return '' }   # testing on this PC only
    $udp = New-Object Net.Sockets.UdpClient; $udp.EnableBroadcast = $true; $udp.Client.ReceiveTimeout = 2000
    try {
        $msg = [Text.Encoding]::ASCII.GetBytes('AURORA?')
        [void]$udp.Send($msg, $msg.Length, (New-Object Net.IPEndPoint([Net.IPAddress]::Broadcast, 8091)))
        $ep = New-Object Net.IPEndPoint([Net.IPAddress]::Any, 0)
        [void]$udp.Receive([ref]$ep)
        return $ep.Address.ToString()
    } catch { return '' } finally { $udp.Close() }
}
function Use-Tv([string]$tv) { if ($tv -and $tv -ne $cfg.host) { $cfg.host = $tv; Save-Config }; return [bool]$tv }
function Find-Tv { return (Use-Tv (& $FindScript $cfg.host $cfg.port)) }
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
    # folders like "Haikyuu!! 2nd Season" or "Everybody Loves Raymond S01" right inside Movies
    $seasons = @(foreach ($d in $existing) { $m = SeasonOf $d; if ($m -and (Norm $m.Show) -eq $n) { @{ Dir = $d; Season = $m.Season; Show = $m.Show } } })
    foreach ($e in $seasons) { if ($e.Season -eq $info.Season) { return "Movies/$($e.Dir)" } }
    $showDir = $existing | Where-Object { (Norm $_) -eq $n } | Select-Object -First 1
    if ($showDir) {
        foreach ($d in (Remote-List "Movies/$showDir")) { $m = SeasonOf $d; if ($m -and $m.Season -eq $info.Season) { return "Movies/$showDir/$d" } }
        # season 1 lying loose in the show's folder: the rest of it goes there too
        if ($info.Season -le 1) {
            $r = Api 'GET' ('/files?dir=' + (Enc "Movies/$showDir"))
            if ($r.Code -eq 200 -and @($r.Json.items | Where-Object { -not $_.dir -and $VideoExt -contains ([IO.Path]::GetExtension($_.name).TrimStart('.').ToLower()) }).Count) { return "Movies/$showDir" }
        }
        return "Movies/$showDir/$($info.Show) S$s2"
    }
    if ($seasons.Count) { return "Movies/$($seasons[0].Show) S$s2" }
    return "Movies/$($info.Show)/$($info.Show) S$s2"
}

function Is-Video($f) { return $VideoExt -contains $f.Extension.TrimStart('.').ToLower() }
# "Show 1.en" goes with "Show 1", but "Show 10" does not
function Belongs([string]$sub, [string]$video) {
    return $sub.StartsWith($video, [StringComparison]::OrdinalIgnoreCase) -and ($sub.Length -eq $video.Length -or -not [char]::IsLetterOrDigit($sub[$video.Length]))
}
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
        $exact = @($subs | Where-Object { Belongs $_.BaseName $base })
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
        $name = if (Belongs $s.BaseName $base) { $s.Name } else { "$base.$($s.Name)" }
        if (-not $names.ContainsKey($name)) { $names[$name] = $s }
    }
    return @($names.GetEnumerator() | ForEach-Object { @{ File = $_.Value; Name = $_.Key } })
}

# what else was dropped: subtitles that go with none of the dropped videos, and files that can't be sent
function Collect-Rest([string[]]$items, $videos) {
    $subs = New-Object System.Collections.Generic.List[IO.FileInfo]; $other = New-Object System.Collections.Generic.List[IO.FileInfo]
    foreach ($p in $items) {
        if (-not $p) { continue }
        if (Test-Path -LiteralPath $p -PathType Container) {
            $files = @(Get-ChildItem -LiteralPath $p -Recurse -File)
            if (-not @($files | Where-Object { Is-Video $_ }).Count) { $files | Where-Object { Is-Sub $_ } | Sort-Object FullName | ForEach-Object { $subs.Add($_) } }
        } elseif (Test-Path -LiteralPath $p -PathType Leaf) {
            $f = Get-Item -LiteralPath $p
            if (Is-Sub $f) {
                $with = @($videos | Where-Object { $_.DirectoryName -eq $f.DirectoryName } | Where-Object { @(Subtitles $_ | ForEach-Object { $_.File.FullName }) -contains $f.FullName })
                if (-not $with.Count) { $subs.Add($f) }
            } elseif (-not (Is-Video $f)) { $other.Add($f) }
        }
    }
    return @{ Subs = $subs; Other = $other }
}
# a subtitle's name without its language: "Show S01E01.ar.srt" -> "Show S01E01"
function SubBase([IO.FileInfo]$f) { return [regex]::Replace($f.BaseName, '(?i)(?:[ ._\-]+[\[(]?(?:ar|ara|arabic|en|eng|english|forced|sdh|cc)[\])]?)+$', '') }
function Parse-Sub([IO.FileInfo]$f) { return Parse (New-Object IO.FileInfo (Join-Path $f.DirectoryName ((SubBase $f) + $f.Extension))) }
# the video on the SSD that a subtitle belongs to: its folder and name, or nothing
function Find-Video([IO.FileInfo]$sub, $info, [string[]]$existing) {
    $dir = Plan-Destination $info $existing
    $r = Api 'GET' ('/files?dir=' + (Enc $dir))
    if ($r.Code -ne 200) { return }
    $videos = @($r.Json.items | Where-Object { -not $_.dir -and $VideoExt -contains ([IO.Path]::GetExtension($_.name).TrimStart('.').ToLower()) } | ForEach-Object { $_.name })
    $base = SubBase $sub
    foreach ($v in $videos) { if ([IO.Path]::GetFileNameWithoutExtension($v) -eq $base) { return @{ Dir = $dir; Name = $v } } }
    foreach ($v in $videos) {
        $i = Parse (New-Object IO.FileInfo ('C:\_ssd\' + $dir.Replace('/', '\') + '\' + $v))
        if ($i.Kind -ne $info.Kind) { continue }
        if ($i.Kind -eq 'show' -and $i.Season -eq $info.Season -and $i.Episode -eq $info.Episode) { return @{ Dir = $dir; Name = $v } }
        if ($i.Kind -eq 'movie' -and (Norm $i.Title) -eq (Norm $info.Title)) { return @{ Dir = $dir; Name = $v } }
    }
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

# ---------- one window: a second start hands its files to the one already open ----------
$inbox = Join-Path $cfgDir 'inbox'
New-Item -ItemType Directory -Force $inbox | Out-Null
$only = New-Object Threading.Mutex($false, $(if ($env:TOTV_HOME) { 'Local\ToTV-test' } else { 'Local\ToTV' }))
$isFirst = try { $only.WaitOne(0) } catch [Threading.AbandonedMutexException] { $true }
if (-not $isFirst) {
    $id = [guid]::NewGuid().ToString('N')
    [IO.File]::WriteAllLines((Join-Path $inbox "$id.tmp"), [string[]]@($Paths | Where-Object { $_ }))
    Rename-Item -LiteralPath (Join-Path $inbox "$id.tmp") "$id.txt"
    exit
}
Get-ChildItem -LiteralPath $inbox -File | Where-Object { $_.LastWriteTime -lt (Get-Date).AddSeconds(-30) } | Remove-Item -Force -ErrorAction SilentlyContinue

# ---------- sending, in the background so the window stays smooth ----------
# Asks the TV how much of the file it already has and continues from there, if that part really is of this file.
# A dropped connection is retried a few times and then waits for the TV ('offline'); an error the TV reports ends it
# after a few tries. Pausing or cancelling stops at the next 4 MB piece.
$UploadScript = {
    param($base, $token, $file, $rel, $sync)
    [Net.ServicePointManager]::Expect100Continue = $false
    $enc = [Uri]::EscapeDataString($rel)
    function Call([string]$url) {
        $r = [Net.HttpWebRequest]::Create($url); $r.Timeout = 10000; $r.KeepAlive = $false; $r.Headers.Add('X-Aurora-Token', $token)
        $resp = $r.GetResponse(); $t = (New-Object IO.StreamReader($resp.GetResponseStream())).ReadToEnd(); $resp.Close()
        return ($t | ConvertFrom-Json)
    }
    # the last 64 KB on the TV must be the same bytes as in this file
    function Same-File($st, $fi) {
        if (-not $st.tail) { return $false }
        $n = [int][math]::Min([long]$st.part, 65536L); $b = New-Object byte[] $n
        $in = $fi.OpenRead(); $sha = [Security.Cryptography.SHA256]::Create()
        try {
            [void]$in.Seek([long]$st.part - $n, [IO.SeekOrigin]::Begin); $got = 0
            while ($got -lt $n) { $k = $in.Read($b, $got, $n - $got); if ($k -le 0) { return $false }; $got += $k }
            return ([BitConverter]::ToString($sha.ComputeHash($b)) -replace '-', '') -eq $st.tail
        } finally { $in.Close(); $sha.Dispose() }
    }
    $fi = New-Object IO.FileInfo $file
    $tries = 0; $errors = 0; $busy = 0
    try {
        while ($true) {
            if ($sync.stop) { $sync.result = $sync.stop; break }
            $code = 0; $msg = $null; $before = $sync.moved
            try {
                $st = Call "$base/stat?path=$enc"
                if ([long]$st.size -eq $fi.Length) { $sync.sent = $fi.Length; $sync.result = 'ok'; break }
                $offset = if ([long]$st.part -gt 0 -and [long]$st.part -lt $fi.Length -and (Same-File $st $fi)) { [long]$st.part } else { 0L }
                $sync.sent = $offset; if ($null -eq $sync.first) { $sync.first = $offset }
                $req = [Net.HttpWebRequest]::Create("$base/file?path=$enc&offset=$offset")
                $req.Method = 'PUT'; $req.ContentLength = $fi.Length - $offset; $req.AllowWriteStreamBuffering = $false; $req.SendChunked = $false
                # no overall time limit (a big file takes many minutes); it gives up only when nothing moves for 2 minutes
                $req.Timeout = [Threading.Timeout]::Infinite; $req.ReadWriteTimeout = 120000; $req.KeepAlive = $false
                $req.ContentType = 'application/octet-stream'; $req.Headers.Add('X-Aurora-Token', $token)
                $out = $req.GetRequestStream(); $sync.retrying = $null
                $in = $fi.OpenRead(); [void]$in.Seek($offset, [IO.SeekOrigin]::Begin); $buf = New-Object byte[] (4MB)
                try {
                    while (($n = $in.Read($buf, 0, $buf.Length)) -gt 0) {
                        if ($sync.stop) { $req.Abort(); break }
                        $out.Write($buf, 0, $n); $sync.sent += $n; $sync.moved += $n
                    }
                } finally { $in.Close(); try { $out.Close() } catch { } }
                if ($sync.stop) { $sync.result = $sync.stop; break }
                $resp = $req.GetResponse(); $code = [int]$resp.StatusCode; $resp.Close()
            } catch {
                if ($sync.stop) { $sync.result = $sync.stop; break }
                $msg = $_.Exception.Message
                $e = $_.Exception; while ($e -and $e -isnot [Net.WebException]) { $e = $e.InnerException }
                if ($e -and $e.Response) {   # the TV answered, with an error
                    $code = [int]$e.Response.StatusCode
                    try { $msg = ((New-Object IO.StreamReader($e.Response.GetResponseStream())).ReadToEnd() | ConvertFrom-Json).error } catch { }
                    $e.Response.Close()
                }
            }
            if ($code -eq 200) { $sync.result = 'ok'; break }
            if ($code -eq 507) { throw $msg }
            if (-not (Test-Path -LiteralPath $file)) { throw 'the file is no longer on this PC' }
            if ($code -eq 409) {   # the TV has not noticed yet that the last connection ended
                if (++$busy -gt 20) { throw "the TV says: $msg" }; $wait = 8; $sync.retrying = 'The TV is still busy with this file, trying again…'
            } elseif ($code -ne 0 -and $msg -ne 'upload incomplete') {
                if (++$errors -gt 3) { throw "the TV says: $msg" }; $wait = 3; $sync.retrying = "The TV says: $msg. Trying again…"
            } else {
                if ($sync.moved -gt $before) { $tries = 0 }   # it got further: count tries again from zero
                if (++$tries -gt 3) { $sync.error = "$msg"; $sync.result = 'offline'; break }
                $wait = 2 * $tries; $sync.retrying = 'Connection dropped, trying again…'
            }
            for ($i = 0; $i -lt $wait * 5 -and -not $sync.stop; $i++) { Start-Sleep -Milliseconds 200 }
        }
    } catch { $sync.error = "$_"; $sync.result = 'failed' } finally { $sync.done = $true }
}
function Start-Upload([string]$file, [string]$rel) {
    $sync = [hashtable]::Synchronized(@{ sent = 0L; moved = 0L; done = $false; error = $null; stop = $null; result = $null; retrying = $null; first = $null })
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
    try { $req.GetResponse().Close() } catch [Net.WebException] { if ($_.Exception.Response) { throw 'the TV could not save it' }; throw }
}

# ---------- the liquid-glass window ----------
Add-Type -AssemblyName PresentationFramework, PresentationCore, WindowsBase, Microsoft.VisualBasic
Add-Type -Namespace ToTV -Name Native -MemberDefinition @'
[DllImport("dwmapi.dll")] public static extern int DwmSetWindowAttribute(IntPtr hwnd, int attr, ref int value, int size);
[DllImport("kernel32.dll")] public static extern uint SetThreadExecutionState(uint flags);
[DllImport("shell32.dll", CharSet = CharSet.Unicode)] public static extern int SetCurrentProcessExplicitAppUserModelID(string id);
'@
# its own app for the taskbar, so it shows To TV's icon and not PowerShell's
[void][ToTV.Native]::SetCurrentProcessExplicitAppUserModelID('ToTV.App')

[xml]$xaml = @'
<Window xmlns="http://schemas.microsoft.com/winfx/2006/xaml/presentation" xmlns:x="http://schemas.microsoft.com/winfx/2006/xaml"
        Title="To TV" Width="700" Height="560" MinWidth="560" MinHeight="420" WindowStartupLocation="CenterScreen"
        Background="Transparent" AllowDrop="True" Foreground="White"
        FontFamily="Segoe UI Variable Display, Segoe UI">
  <WindowChrome.WindowChrome>
    <WindowChrome GlassFrameThickness="-1" CaptionHeight="56" ResizeBorderThickness="6" CornerRadius="0" UseAeroCaptionButtons="True"/>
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
    <Style x:Key="Tab" TargetType="RadioButton">
      <Setter Property="Foreground" Value="#C7FFFFFF"/><Setter Property="FontSize" Value="13"/><Setter Property="FontWeight" Value="SemiBold"/><Setter Property="Cursor" Value="Hand"/>
      <Setter Property="Template"><Setter.Value><ControlTemplate TargetType="RadioButton">
        <Border x:Name="b" CornerRadius="11" Background="Transparent" Padding="14,5"><ContentPresenter HorizontalAlignment="Center" VerticalAlignment="Center"/></Border>
        <ControlTemplate.Triggers>
          <Trigger Property="IsMouseOver" Value="True"><Setter Property="Foreground" Value="White"/></Trigger>
          <Trigger Property="IsChecked" Value="True"><Setter TargetName="b" Property="Background" Value="#F2FFFFFF"/><Setter Property="Foreground" Value="#FF16161A"/></Trigger>
        </ControlTemplate.Triggers>
      </ControlTemplate></Setter.Value></Setter>
    </Style>
    <Style x:Key="FileItem" TargetType="ListBoxItem">
      <Setter Property="Foreground" Value="White"/><Setter Property="FocusVisualStyle" Value="{x:Null}"/>
      <Setter Property="Template"><Setter.Value><ControlTemplate TargetType="ListBoxItem">
        <Border x:Name="b" CornerRadius="10" Background="Transparent" Padding="10,7" Margin="0,0,6,2"><ContentPresenter/></Border>
        <ControlTemplate.Triggers>
          <Trigger Property="IsMouseOver" Value="True"><Setter TargetName="b" Property="Background" Value="#14FFFFFF"/></Trigger>
          <Trigger Property="IsSelected" Value="True"><Setter TargetName="b" Property="Background" Value="#33FFFFFF"/></Trigger>
        </ControlTemplate.Triggers>
      </ControlTemplate></Setter.Value></Setter>
    </Style>
    <Style TargetType="ScrollBar">
      <Setter Property="Width" Value="8"/><Setter Property="MinWidth" Value="8"/>
      <Setter Property="Template"><Setter.Value><ControlTemplate TargetType="ScrollBar">
        <Grid Background="Transparent"><Track x:Name="PART_Track" IsDirectionReversed="True"><Track.Thumb><Thumb><Thumb.Template>
          <ControlTemplate TargetType="Thumb"><Border CornerRadius="3" Margin="1" Background="#4DFFFFFF"/></ControlTemplate>
        </Thumb.Template></Thumb></Track.Thumb></Track></Grid>
      </ControlTemplate></Setter.Value></Setter>
    </Style>
  </Window.Resources>
  <Grid>
    <!-- a light neutral tint over Windows 11's own Mica material -->
    <Border Background="#40000000"/>

    <Grid Margin="26,18,26,20">
      <Grid.RowDefinitions><RowDefinition Height="Auto"/><RowDefinition Height="Auto"/><RowDefinition Height="Auto"/><RowDefinition Height="*"/><RowDefinition Height="Auto"/></Grid.RowDefinitions>

      <StackPanel Grid.Row="0">
        <TextBlock Text="To TV" FontSize="22" FontWeight="Bold"/>
        <DockPanel Margin="1,1,0,0">
          <Ellipse x:Name="Led" Width="7" Height="7" Fill="#80FFFFFF" VerticalAlignment="Center"/>
          <TextBlock x:Name="Sub" Text="Looking for Aurora on your TV…" FontSize="12" Foreground="#C7FFFFFF" Margin="7,0,12,0" TextTrimming="CharacterEllipsis"/>
        </DockPanel>
      </StackPanel>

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
            <Button x:Name="NewCodeBtn" Style="{StaticResource GlassButton}" Content="New code" Margin="8,0,0,0"/>
          </StackPanel>
        </Grid>
      </Border>

      <Grid Grid.Row="2" Margin="0,14,0,0">
        <Border HorizontalAlignment="Left" VerticalAlignment="Center" CornerRadius="14" Background="{StaticResource Glass}" BorderBrush="{StaticResource Rim}" BorderThickness="1" Padding="3">
          <StackPanel Orientation="Horizontal">
            <RadioButton x:Name="SendTab" Style="{StaticResource Tab}" Content="Send" IsChecked="True"/>
            <RadioButton x:Name="SsdTab" Style="{StaticResource Tab}" Content="SSD files"/>
          </StackPanel>
        </Border>
        <StackPanel x:Name="SendTools" Orientation="Horizontal" HorizontalAlignment="Right">
          <Button x:Name="AddFilesBtn" AutomationProperties.Name="Add files" Style="{StaticResource GlassButton}" ToolTip="Choose videos to send">
            <StackPanel Orientation="Horizontal"><TextBlock Text="&#xE710;" FontFamily="{StaticResource Icons}" FontSize="12" VerticalAlignment="Center"/><TextBlock Text="Files" Margin="7,0,0,0"/></StackPanel>
          </Button>
          <Button x:Name="AddFolderBtn" AutomationProperties.Name="Add folder" Style="{StaticResource GlassButton}" Margin="8,0,0,0" ToolTip="Send a whole folder (a season, a film with its subtitles)">
            <StackPanel Orientation="Horizontal"><TextBlock Text="&#xE8F4;" FontFamily="{StaticResource Icons}" FontSize="13" VerticalAlignment="Center"/><TextBlock Text="Folder" Margin="7,0,0,0"/></StackPanel>
          </Button>
        </StackPanel>
        <StackPanel x:Name="SsdTools" Orientation="Horizontal" HorizontalAlignment="Right" Visibility="Collapsed">
          <Button x:Name="RenameBtn" AutomationProperties.Name="Rename" Style="{StaticResource GlassButton}" IsEnabled="False" ToolTip="Rename (F2)">
            <StackPanel Orientation="Horizontal"><TextBlock Text="&#xE8AC;" FontFamily="{StaticResource Icons}" FontSize="13" VerticalAlignment="Center"/><TextBlock Text="Rename" Margin="7,0,0,0"/></StackPanel>
          </Button>
          <Button x:Name="DeleteBtn" AutomationProperties.Name="Delete" Style="{StaticResource GlassButton}" IsEnabled="False" Margin="8,0,0,0" ToolTip="Delete from the SSD (Del)">
            <StackPanel Orientation="Horizontal"><TextBlock Text="&#xE74D;" FontFamily="{StaticResource Icons}" FontSize="13" VerticalAlignment="Center"/><TextBlock Text="Delete" Margin="7,0,0,0"/></StackPanel>
          </Button>
          <Button x:Name="RefreshBtn" AutomationProperties.Name="Refresh" Style="{StaticResource GlassButton}" Margin="8,0,0,0" Padding="11,7" ToolTip="Refresh (F5)">
            <TextBlock Text="&#xE72C;" FontFamily="{StaticResource Icons}" FontSize="13"/>
          </Button>
        </StackPanel>
      </Grid>

      <Border x:Name="SsdView" Grid.Row="3" Margin="0,12,0,14" CornerRadius="20" Background="{StaticResource Glass}" BorderBrush="{StaticResource Rim}" BorderThickness="1" Visibility="Collapsed">
        <Grid Margin="12,10,8,10">
          <Grid.RowDefinitions><RowDefinition Height="Auto"/><RowDefinition Height="*"/><RowDefinition Height="Auto"/></Grid.RowDefinitions>
          <DockPanel Margin="0,0,0,6">
            <Button x:Name="UpBtn" AutomationProperties.Name="Up one folder" Style="{StaticResource IconButton}" ToolTip="Up one folder (Backspace)"><TextBlock Text="&#xE74A;" FontFamily="{StaticResource Icons}" FontSize="13"/></Button>
            <WrapPanel x:Name="Crumbs" VerticalAlignment="Center" Margin="4,0,0,0"/>
          </DockPanel>
          <ListBox x:Name="Files" Grid.Row="1" AutomationProperties.Name="Files on the SSD" Background="Transparent" BorderThickness="0" SelectionMode="Extended" ItemContainerStyle="{StaticResource FileItem}" ScrollViewer.HorizontalScrollBarVisibility="Disabled"/>
          <TextBlock x:Name="FilesEmpty" Grid.Row="1" FontSize="13" Foreground="#99FFFFFF" HorizontalAlignment="Center" VerticalAlignment="Center" TextAlignment="Center" TextWrapping="Wrap" MaxWidth="420" IsHitTestVisible="False"/>
          <TextBlock x:Name="SsdNote" Grid.Row="2" FontSize="12" Foreground="#99FFFFFF" Margin="10,6,0,0" TextWrapping="Wrap"/>
        </Grid>
      </Border>

      <Border x:Name="SendView" Grid.Row="3" Margin="0,12,0,14" CornerRadius="20" Background="{StaticResource Glass}" BorderBrush="{StaticResource Rim}" BorderThickness="1">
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

      <StackPanel x:Name="Bottom" Grid.Row="4">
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
            <Button x:Name="CancelBtn" AutomationProperties.Name="Cancel all" Style="{StaticResource GlassButton}" Margin="8,0,0,0" Visibility="Collapsed">
              <StackPanel Orientation="Horizontal"><TextBlock Text="&#xE711;" FontFamily="{StaticResource Icons}" FontSize="11" VerticalAlignment="Center"/><TextBlock x:Name="CancelText" Text="Cancel all" Margin="7,0,0,0"/></StackPanel>
            </Button>
          </StackPanel>
        </Grid>
      </StackPanel>
    </Grid>

    <!-- questions: rename, delete -->
    <Border x:Name="Ask" Background="#99000000" Visibility="Collapsed">
      <Border Width="440" HorizontalAlignment="Center" VerticalAlignment="Center" CornerRadius="18" Background="#FF26262B" BorderBrush="#33FFFFFF" BorderThickness="1" Padding="22,20">
        <StackPanel>
          <TextBlock x:Name="AskTitle" FontSize="16" FontWeight="SemiBold" TextWrapping="Wrap"/>
          <TextBlock x:Name="AskText" FontSize="12.5" Foreground="#C7FFFFFF" TextWrapping="Wrap" Margin="0,6,0,0"/>
          <Border x:Name="AskInput" CornerRadius="10" Background="#26000000" BorderBrush="#4DFFFFFF" BorderThickness="1" Padding="10,7" Margin="0,12,0,0">
            <DockPanel>
              <TextBlock x:Name="AskExt" DockPanel.Dock="Right" FontSize="14" Foreground="#80FFFFFF" VerticalAlignment="Center"/>
              <TextBox x:Name="AskBox" AutomationProperties.Name="New name" FontSize="14" Background="Transparent" Foreground="White" BorderThickness="0" CaretBrush="White" MaxLength="180"/>
            </DockPanel>
          </Border>
          <StackPanel Orientation="Horizontal" HorizontalAlignment="Right" Margin="0,18,0,0">
            <Button x:Name="AskNo" AutomationProperties.Name="Keep" Style="{StaticResource GlassButton}" Content="Cancel"/>
            <Button x:Name="AskYes" AutomationProperties.Name="Confirm" Style="{StaticResource GlassButton}" Margin="8,0,0,0"/>
          </StackPanel>
        </StackPanel>
      </Border>
    </Border>
  </Grid>
</Window>
'@
$win = [Windows.Markup.XamlReader]::Load((New-Object System.Xml.XmlNodeReader $xaml))
$ui = @{}
foreach ($n in 'Led', 'Sub', 'SendTab', 'SsdTab', 'SendTools', 'SsdTools', 'SendView', 'SsdView', 'RenameBtn', 'DeleteBtn', 'RefreshBtn', 'UpBtn', 'Crumbs', 'Files', 'FilesEmpty', 'SsdNote', 'Bottom', 'CancelText',
    'Ask', 'AskTitle', 'AskText', 'AskInput', 'AskExt', 'AskBox', 'AskNo', 'AskYes', 'AddFilesBtn', 'AddFolderBtn', 'PairPanel', 'CodeBox', 'PairBtn', 'NewCodeBtn', 'Rows', 'DropHint', 'DoneCol', 'LeftCol', 'TotalFill', 'Status', 'RecycleBox', 'PauseBtn', 'PauseIcon', 'PauseText', 'CancelBtn') { $ui[$n] = $win.FindName($n) }
$ico = Join-Path $PSScriptRoot 'icon.ico'; if (Test-Path $ico) { $win.Icon = [Windows.Media.Imaging.BitmapFrame]::Create((New-Object Uri $ico)) }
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
    $icon = New-Object Windows.Controls.TextBlock; $icon.FontFamily = $iconFont; $icon.FontSize = 14; $icon.Width = 30; $icon.VerticalAlignment = 'Center'; $icon.Foreground = $dim; $icon.Text = Glyph 'E823'
    $sp = New-Object Windows.Controls.StackPanel; [Windows.Controls.Grid]::SetColumn($sp, 1)
    $t = New-Object Windows.Controls.TextBlock; $t.Text = (Describe $job.Info) + $(if ($job.Sub) { '  ·  subtitle' }); $t.FontSize = 14; $t.FontWeight = 'SemiBold'; $t.TextTrimming = 'CharacterEllipsis'; $t.ToolTip = $job.File.FullName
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
    $xt = New-Object Windows.Controls.TextBlock; $xt.Text = Glyph 'E711'; $xt.FontFamily = $iconFont; $xt.FontSize = 10; $x.Content = $xt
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
# each job: File, Info, Row, State (waiting / sending / done / skipped / failed / ignored), Sub (a subtitle on its own), Dir, Rel, Sent, Old (finished in an earlier round)
$jobs = New-Object System.Collections.ArrayList
$state = @{ phase = 'connect'; existing = @(); cur = $null; up = $null; paused = $false; free = -1L
            moved = 0L; samples = (New-Object System.Collections.Queue); rescanned = $false; awake = $false; finding = $false; nextFind = [DateTime]::MinValue; refresh = $false }

function Add-Job([IO.FileInfo]$f, $info, [bool]$sub) {
    $job = @{ File = $f; Info = $info; Sub = $sub; State = 'waiting'; Sent = 0L; Dir = $null; Rel = $null; Reached = -1L; Stuck = 0 }
    $job.Row = New-Row $job
    $job.Row.Detail.Text = "$(Fmt $f.Length)  ·  waiting"
    [void]$jobs.Add($job)
    return $job
}
# a file that didn't finish goes again, continuing from what the TV already has
function Retry-Job($j) { $j.State = 'waiting'; $j.Old = $false; $j.Stuck = 0; Set-Icon $j.Row $G.Wait $dim; $j.Row.Detail.Text = 'waiting to continue' }
function Add-Files([string[]]$items) {
    # a new round: files finished before stay in the list but no longer count in the totals
    if ($state.phase -eq 'done' -and -not (Pending)) { foreach ($j in $jobs) { $j.Old = $true } }
    $have = @{}; foreach ($j in $jobs) { if ($j.State -in 'waiting', 'sending', 'failed') { $have[$j.File.FullName] = $j } }
    $videos = Collect $items; $rest = Collect-Rest $items $videos
    foreach ($f in @($videos) + @($rest.Subs)) {
        $old = $have[$f.FullName]
        if ($old) { if ($old.State -eq 'failed') { Retry-Job $old }; continue }
        $sub = [bool](Is-Sub $f)
        [void](Add-Job $f $(if ($sub) { Parse-Sub $f } else { Parse $f }) $sub)
    }
    foreach ($f in $rest.Other) {
        $job = Add-Job $f @{ Kind = 'movie'; Title = $f.Name; Year = $null } $false
        $job.State = 'ignored'; $job.Old = $true; Set-Icon $job.Row $G.Fail $dim; $job.Row.Detail.Text = "not sent: Aurora can't play this kind of file"
    }
    $ui.DropHint.Visibility = if ($jobs.Count) { 'Collapsed' } else { 'Visible' }
    if ($state.phase -eq 'done' -and (Pending)) { $state.phase = 'work'; $state.rescanned = $false }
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
    $asked = $true; try { [void](Api 'POST' '/pair/start' @{ device = $env:COMPUTERNAME }) } catch { $asked = $false }
    $ui.Status.Foreground = $red; $ui.Status.Text = if ($asked) { '' } else { 'The TV is not answering. Is it on? Then press New code.' }
    $ui.PairPanel.Visibility = 'Visible'; $ui.CodeBox.Text = ''; [void]$ui.CodeBox.Focus()
    $ui.Sub.Text = 'Found your TV. Pair this PC to send files.'; $ui.Led.Fill = $amber
}
$ui.PairBtn.Add_Click({
    $code = ($ui.CodeBox.Text -replace '\D', '')
    try { $r = Api 'POST' '/pair/confirm' @{ code = $code } } catch { $ui.Status.Text = 'The TV is not answering. Is it on? Then press New code.'; $ui.Status.Foreground = $red; return }
    if ($r.Code -eq 200 -and $r.Json.token) {
        $cfg.token = $r.Json.token; Save-Config
        $ui.PairPanel.Visibility = 'Collapsed'; $state.phase = 'ready'; $ui.Status.Text = ''
    } else {
        $ui.Status.Text = 'That code did not match. Check the TV and try again. A code works for 2 minutes and 5 tries; New code shows another one.'; $ui.Status.Foreground = $red
    }
})
$ui.NewCodeBtn.Add_Click({ Start-Pairing })
$ui.CodeBox.Add_KeyDown({ if ($_.Key -eq 'Return') { $ui.PairBtn.RaiseEvent((New-Object Windows.RoutedEventArgs ([Windows.Controls.Button]::ClickEvent))) } })

function Show-Connected {
    $free = if ($state.free -ge 0) { "   ·   $(Fmt $state.free) free on the SSD" } else { '' }
    $ui.Sub.Text = "Connected to Aurora  ·  $($cfg.host)$free"; $ui.Led.Fill = $green
}

# sends the subtitles of a video that the SSD doesn't have yet; gives the ones that are there now, and how many are new or failed
function Send-Subtitles($job) {
    $r = @{ There = @(); New = 0; Failed = 0 }
    foreach ($s in @(Subtitles $job.File)) {
        try {
            $rel = "$($job.Dir)/$($s.Name)"
            if ((Remote-Stat $rel).Size -ne $s.File.Length) { Put-Small $s.File.FullName $rel; $r.New++ }
            $r.There += $s
        } catch { $r.Failed++ }
    }
    return $r
}
function Say-Subtitles($r) {
    return $(if ($r.New) { "   ·   with $($r.New) subtitle$(if ($r.New -gt 1) { 's' })" }) +
        $(if ($r.Failed) { "   ·   $($r.Failed) subtitle$(if ($r.Failed -gt 1) { 's' }) did not send, drop the video again to retry" })
}
# a subtitle dropped on its own: next to its video on the SSD, with a name that Aurora pairs with it
function Send-LooseSubtitle($job) {
    $v = Find-Video $job.File $job.Info $state.existing
    if (-not $v) { $job.State = 'failed'; Set-Icon $job.Row $G.Fail $red; $job.Row.Detail.Text = 'No video on the SSD goes with this subtitle'; return }
    $base = [IO.Path]::GetFileNameWithoutExtension($v.Name)
    $name = if (Belongs $job.File.BaseName $base) { $job.File.Name } else { "$base.$($job.File.Name)" }
    try { Put-Small $job.File.FullName "$($v.Dir)/$name" } catch [Net.WebException] { throw } catch {
        $job.State = 'failed'; Set-Icon $job.Row $G.Fail $red; $job.Row.Detail.Text = "Didn't finish: $($_.Exception.Message)"; return
    }
    $job.State = 'done'; Set-Icon $job.Row $G.Ok $green; Set-Progress $job.Row 1; $job.Row.Detail.Text = "added to $($v.Name)"
    Recycle-Sent $job
}

function Start-Next {
    if (-not (Pending)) { return }
    if ($state.refresh) { $state.existing = @(Remote-List 'Movies'); $state.refresh = $false }   # folders were renamed or deleted
    $clock = [Diagnostics.Stopwatch]::StartNew()
    foreach ($job in @($jobs)) {
        if ($job.State -ne 'waiting') { continue }
        if ($clock.ElapsedMilliseconds -gt 250) { return }   # many files that are there already: let the window breathe
        if ($job.Sub) { Send-LooseSubtitle $job; continue }
        if (-not $job.Rel) {
            $job.Dir = Plan-Destination $job.Info $state.existing
            $job.Rel = "$($job.Dir)/$($job.File.Name)"
        }
        $st = Remote-Stat $job.Rel
        if ($st.Free -ge 0) { $state.free = $st.Free; Show-Connected }
        if ($st.Size -eq $job.File.Length) {
            $job.State = 'skipped'; Set-Icon $job.Row $G.Ok $dim; $subs = Send-Subtitles $job
            $job.Row.Detail.Text = 'already on the SSD' + (Say-Subtitles $subs); Set-Progress $job.Row 1
            Recycle-Sent $job $subs.There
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
            $subs = Send-Subtitles $job
            $job.State = 'done'; Set-Icon $job.Row $G.Ok $green; Set-Progress $job.Row 1
            $job.Row.Detail.Text = $job.Dir + (Say-Subtitles $subs)
            Recycle-Sent $job $subs.There
        }
        'paused' {
            $job.State = 'waiting'; Set-Icon $job.Row $G.Pause $amber; $job.Row.Fill.Background = $win.FindResource('AuroraPaused')
            $job.Row.Detail.Text = "Paused at $(Fmt $job.Sent) of $(Fmt $job.File.Length)"
        }
        'cancelled' {
            try { [void](Api 'DELETE' ('/file?path=' + (Enc $job.Rel))) } catch { }
            $ui.Rows.Children.Remove($job.Row.Card); $jobs.Remove($job)
        }
        { $_ -eq 'offline' -and $job.Stuck -lt 3 } {
            # the TV went away: the file waits, and goes on by itself when the TV is back (not for ever, if it never gets further)
            if ([long]$up.first -gt $job.Reached) { $job.Reached = [long]$up.first; $job.Stuck = 0 } else { $job.Stuck++ }
            $job.State = 'waiting'; Set-Icon $job.Row $G.Wait $dim
            $job.Row.Detail.Text = 'The TV is not answering. This continues by itself when it is back'
            Go-Offline
            break
        }
        default {
            $job.State = 'failed'; Set-Icon $job.Row $G.Fail $red
            $job.Row.Detail.Text = "Didn't finish: $($up.error)   ·   press Retry, or drop it again, to continue"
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

# ---------- background calls: run off the window's thread, then hand the answer to a small piece of code ----------
$pool = [RunspaceFactory]::CreateRunspacePool(1, 3); $pool.Open()
$calls = New-Object System.Collections.ArrayList
$CallScript = {
    param($base, $token, [string]$method, [string]$path, [string]$json)
    $ans = @{ Code = 0; Json = $null; Error = '' }
    try {
        $r = [Net.HttpWebRequest]::Create("$base$path"); $r.Method = $method; $r.KeepAlive = $false; $r.Headers.Add('X-Aurora-Token', $token)
        $r.Timeout = if ($method -eq 'GET') { 15000 } else { 180000 }   # deleting a big folder can take a while
        if ($method -ne 'GET') {
            $b = [Text.Encoding]::UTF8.GetBytes($json); $r.ContentType = 'application/json'; $r.ContentLength = $b.Length
            $o = $r.GetRequestStream(); $o.Write($b, 0, $b.Length); $o.Close()
        }
        try { $resp = $r.GetResponse() } catch [Net.WebException] { $resp = $_.Exception.Response; if (-not $resp) { throw } }
        $ans.Code = [int]$resp.StatusCode
        $ans.Json = (New-Object IO.StreamReader($resp.GetResponseStream(), [Text.Encoding]::UTF8)).ReadToEnd() | ConvertFrom-Json; $resp.Close()
    } catch { $ans.Error = $_.Exception.Message }
    return $ans
}
function Start-Work($script, [object[]]$arguments, $then, $ctx) {
    $ps = [PowerShell]::Create(); $ps.RunspacePool = $pool; [void]$ps.AddScript($script)
    foreach ($a in $arguments) { [void]$ps.AddArgument($a) }
    [void]$calls.Add(@{ PS = $ps; H = $ps.BeginInvoke(); Then = $then; Ctx = $ctx })
}
function Ask-Tv([string]$method, [string]$path, $body, $then, $ctx) {
    $json = if ($null -ne $body) { $body | ConvertTo-Json -Compress } else { '' }
    Start-Work $CallScript @("http://$($cfg.host):$($cfg.port)", $cfg.token, $method, $path, $json) $then $ctx
}
$callTimer = New-Object Windows.Threading.DispatcherTimer
$callTimer.Interval = [TimeSpan]::FromMilliseconds(60)
$callTimer.Add_Tick({
    foreach ($c in @($calls)) {
        if (-not $c.H.IsCompleted) { continue }
        $calls.Remove($c)
        try { $res = $c.PS.EndInvoke($c.H); $c.PS.Dispose(); & $c.Then ($res | Select-Object -Last 1) $c.Ctx }
        catch { Add-Content -LiteralPath (Join-Path $env:TEMP 'ToTV.log') -Value ("{0}  {1}  {2}" -f (Get-Date -Format s), $_.Exception.Message, $_.InvocationInfo.PositionMessage) }
    }
})

# ---------- connection: the window can stay open for days, so the TV may come and go ----------
function Go-Offline {
    $state.phase = 'connect'; $state.nextFind = [DateTime]::UtcNow.AddSeconds(5)
    Keep-Awake $false   # waiting for the TV must not keep the PC from sleeping
    $ui.Sub.Text = "Can't find Aurora on your network, still looking…"; $ui.Led.Fill = $red
    $ui.Status.Foreground = $soft
    $ui.Status.Text = if (Pending) { 'Files are sent as soon as the TV is on and connected.' } else { 'Is the TV on and connected to your home network?' }
}
function Start-Find {
    if ($state.finding) { return }
    $state.finding = $true
    Start-Work $FindScript @($cfg.host, $cfg.port) {
        param($tv, $ctx)
        $state.finding = $false
        $state.nextFind = [DateTime]::UtcNow.AddSeconds($(if ($tv) { 20 } else { 5 }))
        if (-not (Use-Tv "$tv")) { if ($state.phase -ne 'pairing' -and -not $state.up) { Go-Offline }; return }
        if ($state.phase -ne 'connect') { return }
        if (-not $cfg.token -or (Api 'GET' '/list?dir=Movies').Code -eq 401) { Start-Pairing } else { $state.phase = 'ready' }
    } $null
}

# files dropped on the desktop icon while this window is open
function Read-Inbox {
    foreach ($f in [IO.Directory]::GetFiles($inbox, '*.txt')) {
        $dropped = @([IO.File]::ReadAllLines($f)); [IO.File]::Delete($f)
        if ($win.WindowState -eq 'Minimized') { $win.WindowState = 'Normal' }
        $win.Topmost = $true; [void]$win.Activate(); $win.Topmost = $false
        if ($dropped.Count) { $ui.SendTab.IsChecked = $true; Add-Files $dropped }
    }
}

# ---------- questions inside the window (rename, delete) ----------
$askState = @{ Then = $null; Ctx = $null }
function Show-Ask([string]$title, [string]$text, [string]$yes, $then, $ctx, [string]$name = '', [string]$ext = '') {
    $askState.Then = $then; $askState.Ctx = $ctx
    $ui.AskTitle.Text = $title; $ui.AskText.Text = $text; $ui.AskYes.Content = $yes
    $ui.AskText.Visibility = if ($text) { 'Visible' } else { 'Collapsed' }
    $ui.AskInput.Visibility = if ($name) { 'Visible' } else { 'Collapsed' }
    $ui.Ask.Visibility = 'Visible'; $win.UpdateLayout()
    # for a delete, Cancel has the focus, so pressing Enter by habit deletes nothing
    if ($name) { $ui.AskBox.Text = $name; $ui.AskExt.Text = $ext; [void]$ui.AskBox.Focus(); $ui.AskBox.SelectAll() } else { [void]$ui.AskNo.Focus() }
}
function Close-Ask([bool]$yes) {
    if ($ui.Ask.Visibility -ne 'Visible') { return }
    $ui.Ask.Visibility = 'Collapsed'; [void]$ui.Files.Focus()
    if ($yes) { & $askState.Then $askState.Ctx }
}
$ui.AskYes.Add_Click({ Close-Ask $true })
$ui.AskNo.Add_Click({ Close-Ask $false })
$ui.Ask.Add_PreviewKeyDown({
    if ($_.Key -eq 'Escape') { $_.Handled = $true; Close-Ask $false }
    elseif ($_.Key -eq 'Return' -and $ui.AskBox.IsKeyboardFocused) { $_.Handled = $true; Close-Ask $true }
})

# ---------- the SSD's files ----------
$ssd = @{ dir = 'Movies'; items = @(); editable = $false; turn = 0 }
function Join-Rel([string]$dir, [string]$name) { if ($dir) { return "$dir/$name" } else { return $name } }
function Note([string]$text, $brush = $dim) { $ui.SsdNote.Text = $text; $ui.SsdNote.Foreground = $brush }
function ExtOf([string]$name) { return [IO.Path]::GetExtension($name).TrimStart('.').ToLower() }

function Open-Folder([string]$dir, [string]$select = '', [string]$note = '') {
    $ssd.turn++   # only the latest request may fill the list
    if ($ui.Files.Items.Count) { Note 'Opening…' } else { $ui.FilesEmpty.Text = 'Opening…' }
    Ask-Tv 'GET' ('/files?dir=' + (Enc $dir)) $null {
        param($r, $ctx)
        if ($ctx.Turn -ne $ssd.turn) { return }
        if ($r.Code -eq 200) {
            $ssd.dir = $ctx.Dir; $ssd.items = @($r.Json.items); $ssd.editable = [bool]$r.Json.editable
            $state.free = [long]$r.Json.free; Show-Connected
            Show-Folder $ctx.Select
            if ($ctx.Note) { Note $ctx.Note }
        } elseif ($r.Code -eq 401) { Start-Pairing }
        elseif ($r.Code -eq 404 -and $r.Json.error -eq 'unknown') { Show-Nothing 'Aurora on the TV needs its update before it can show files.' }
        elseif ($r.Code -eq 404 -and $ctx.Dir -ne 'Movies') { Open-Folder 'Movies' '' 'That folder is no longer there.' }
        elseif ($r.Code) { Show-Nothing $r.Json.error }
        else { Show-Nothing 'The TV is not answering. Is it on?' }
    } @{ Dir = $dir; Select = $select; Note = $note; Turn = $ssd.turn }
}
function Show-Nothing([string]$text) {
    $ui.Files.Items.Clear(); $ssd.items = @(); $ui.FilesEmpty.Text = $text; Note ''; Update-SsdButtons
}
function New-FileItem($it) {
    $ext = ExtOf $it.name
    $grid = New-Object Windows.Controls.Grid
    foreach ($w in 'Auto', '*', 'Auto') { $c = New-Object Windows.Controls.ColumnDefinition; $c.Width = (New-Object Windows.GridLengthConverter).ConvertFromString($w); $grid.ColumnDefinitions.Add($c) }
    $icon = New-Object Windows.Controls.TextBlock; $icon.FontFamily = $iconFont; $icon.FontSize = 16; $icon.Width = 30; $icon.VerticalAlignment = 'Center'
    $icon.Foreground = if ($it.dir) { $white } else { $dim }
    $icon.Text = Glyph $(if ($it.dir) { 'E8B7' } elseif ($VideoExt -contains $ext) { 'E8B2' } elseif ($SubExt -contains $ext) { 'ED1E' } else { 'E8A5' })
    $sp = New-Object Windows.Controls.StackPanel; [Windows.Controls.Grid]::SetColumn($sp, 1)
    $t = New-Object Windows.Controls.TextBlock; $t.Text = $it.name; $t.FontSize = 13.5; $t.TextTrimming = 'CharacterEllipsis'; $t.ToolTip = $it.name
    $d = New-Object Windows.Controls.TextBlock; $d.FontSize = 11.5; $d.Foreground = $dim; $d.Margin = '0,1,0,0'
    $d.Text = if ($it.dir) {
        if ($it.files -lt 0) { 'folder' } elseif ($it.files -eq 0) { 'empty folder' } else { "$($it.files) file$(if ($it.files -ne 1) { 's' })   ·   $(Fmt $it.size)" }
    } else { "$(Fmt $it.size)   ·   $([DateTimeOffset]::FromUnixTimeMilliseconds([long]$it.at).LocalDateTime.ToString('d MMM yyyy'))" }
    [void]$sp.Children.Add($t); [void]$sp.Children.Add($d)
    [void]$grid.Children.Add($icon); [void]$grid.Children.Add($sp)
    if ($it.dir) {
        $go = New-Object Windows.Controls.TextBlock; $go.Text = Glyph 'E76C'; $go.FontFamily = $iconFont; $go.FontSize = 11; $go.Foreground = $dim; $go.VerticalAlignment = 'Center'; $go.Margin = '12,0,2,0'
        [Windows.Controls.Grid]::SetColumn($go, 2); [void]$grid.Children.Add($go)
    }
    $li = New-Object Windows.Controls.ListBoxItem; $li.Content = $grid; $li.Tag = $it
    [Windows.Controls.TextSearch]::SetText($li, $it.name); [Windows.Automation.AutomationProperties]::SetName($li, $it.name)
    return $li
}
function Show-Folder([string]$select) {
    $ui.Files.Items.Clear(); $ui.FilesEmpty.Text = if ($ssd.items.Count) { '' } else { 'This folder is empty' }
    # folders first, numbers in counting order (Episode 2 before Episode 10)
    $sorted = $ssd.items | Sort-Object @{ e = { -not $_.dir } }, @{ e = { [regex]::Replace($_.name, '\d+', { $args[0].Value.PadLeft(10, '0') }) } }
    foreach ($it in $sorted) {
        $li = New-FileItem $it; [void]$ui.Files.Items.Add($li)
        if ($select -and $it.name -eq $select) { $li.IsSelected = $true; $ui.Files.ScrollIntoView($li) }
    }
    if (-not $select -and $ui.Files.Items.Count) { $ui.Files.ScrollIntoView($ui.Files.Items[0]) }
    # where we are: SSD > Movies > Dark, each part a link
    $ui.Crumbs.Children.Clear()
    $parts = @(@{ Name = 'SSD'; Dir = '' }); $at = ''
    foreach ($x in ($ssd.dir -split '/' | Where-Object { $_ })) { $at = Join-Rel $at $x; $parts += @{ Name = $x; Dir = $at } }
    for ($i = 0; $i -lt $parts.Count; $i++) {
        $b = New-Object Windows.Controls.Button; $b.Style = $win.FindResource('IconButton'); $b.Width = [double]::NaN; $b.Height = 26; $b.Tag = $parts[$i].Dir
        $bt = New-Object Windows.Controls.TextBlock; $bt.Text = $parts[$i].Name; $bt.FontSize = 13; $bt.Margin = '7,0,7,1'; $bt.MaxWidth = 260; $bt.TextTrimming = 'CharacterEllipsis'
        if ($i -eq $parts.Count - 1) { $bt.FontWeight = 'SemiBold'; $b.Foreground = $white }
        $b.Content = $bt; [Windows.Automation.AutomationProperties]::SetName($b, "Go to $($parts[$i].Name)")
        $b.Add_Click({ Open-Folder $this.Tag }); [void]$ui.Crumbs.Children.Add($b)
        if ($i -lt $parts.Count - 1) {
            $sep = New-Object Windows.Controls.TextBlock; $sep.Text = Glyph 'E76C'; $sep.FontFamily = $iconFont; $sep.FontSize = 8; $sep.Foreground = $dim; $sep.VerticalAlignment = 'Center'; [void]$ui.Crumbs.Children.Add($sep)
        }
    }
    $ui.UpBtn.IsEnabled = [bool]$ssd.dir; $ui.UpBtn.Opacity = if ($ssd.dir) { 1 } else { 0.35 }
    Note $(if ($ssd.editable) { '' } else { 'Only things inside Movies can be renamed or deleted from here.' })
    Update-SsdButtons
    if ($ui.SsdTab.IsChecked -and $ui.Ask.Visibility -ne 'Visible') { [void]$ui.Files.Focus() }
}
function Selected { return @($ui.Files.SelectedItems | ForEach-Object { $_.Tag }) }
function Update-SsdButtons {
    $n = $ui.Files.SelectedItems.Count
    $ui.RenameBtn.IsEnabled = $ssd.editable -and $n -eq 1; $ui.DeleteBtn.IsEnabled = $ssd.editable -and $n -gt 0
}
function Go-Up {
    if (-not $ssd.dir) { return }
    $cut = $ssd.dir.LastIndexOf('/'); $name = $ssd.dir.Substring($cut + 1)
    Open-Folder $(if ($cut -ge 0) { $ssd.dir.Substring(0, $cut) } else { '' }) $name
}
function Open-Selected { $it = @(Selected); if ($it.Count -eq 1 -and $it[0].dir) { Open-Folder (Join-Rel $ssd.dir $it[0].name) } }

# subtitle files that belong to a video ("Dark S01E01.ar.srt" to "Dark S01E01.mkv")
function Its-Subtitles($it) {
    if ($it.dir -or $VideoExt -notcontains (ExtOf $it.name)) { return @() }
    $base = [IO.Path]::GetFileNameWithoutExtension($it.name)
    return @($ssd.items | Where-Object {
        -not $_.dir -and $SubExt -contains (ExtOf $_.name) -and $_.name.Length -gt $base.Length -and
        $_.name.StartsWith($base, [StringComparison]::OrdinalIgnoreCase) -and '._- '.Contains([string]$_.name[$base.Length]) })
}
# does the changes one after another, then shows the folder again
function Next-Change($plan) {
    if ($plan.Steps.Count -eq 0 -or $plan.Problem) {
        # files still waiting get their place worked out again, as folders may have changed
        $state.refresh = $true; foreach ($j in $jobs) { if ($j.State -eq 'waiting' -and -not $j.Sent) { $j.Rel = $null } }
        Open-Folder $plan.Dir $plan.Select $(if ($plan.Problem) { $plan.Problem } else { $plan.Done })
        return
    }
    $step = $plan.Steps[0]; $plan.Steps.RemoveAt(0)
    Ask-Tv 'POST' $step.Call $step.Body {
        param($r, $plan)
        if ($r.Code -ne 200) { $plan.Problem = if ($r.Code) { "$($r.Json.error)." } else { 'The TV is not answering. Is it on?' } }
        Next-Change $plan
    } $plan
}
function Ask-Delete {
    if (-not $ui.DeleteBtn.IsEnabled) { return }
    $picked = @(Selected); $all = New-Object System.Collections.ArrayList
    foreach ($it in $picked) { foreach ($x in @($it) + @(Its-Subtitles $it)) { if ($x -and -not $all.Contains($x)) { [void]$all.Add($x) } } }
    $files = 0; $bytes = 0L; $known = $true
    foreach ($x in $all) { if (-not $x.dir) { $files++; $bytes += [long]$x.size } elseif ($x.files -lt 0) { $known = $false } else { $files += $x.files; $bytes += [long]$x.size } }
    $what = if ($picked.Count -eq 1) { "`"$($picked[0].name)`"" } else { "$($picked.Count) items" }
    $text = $(if ($known) { "$files file$(if ($files -ne 1) { 's' }), $(Fmt $bytes)$(if ($all.Count -gt $picked.Count) { ', including matching subtitles' }). " }) + 'This deletes from the SSD for good: there is no Recycle Bin on the TV.'
    Show-Ask "Delete ${what}?" $text 'Delete' {
        param($ctx)
        Note 'Deleting…'
        $steps = New-Object System.Collections.ArrayList
        foreach ($x in $ctx.All) { [void]$steps.Add(@{ Call = '/delete'; Body = @{ path = (Join-Rel $ctx.Dir $x.name) } }) }
        Next-Change @{ Steps = $steps; Dir = $ctx.Dir; Select = ''; Done = "Deleted $($ctx.What)."; Problem = '' }
    } @{ All = $all; Dir = $ssd.dir; What = $what }
}
function Ask-Rename {
    if (-not $ui.RenameBtn.IsEnabled) { return }
    $it = @(Selected)[0]; $subs = @(Its-Subtitles $it)
    $ext = if ($it.dir) { '' } else { [IO.Path]::GetExtension($it.name) }
    $base = $it.name.Substring(0, $it.name.Length - $ext.Length)
    Show-Ask 'Rename' $(if ($subs.Count) { 'Its subtitles are renamed with it.' }) 'Rename' {
        param($ctx)
        $new = $ui.AskBox.Text.Trim()
        if (-not $new -or $new -ceq $ctx.Base) { return }
        if ($new -match '[\\/:*?"<>|]') { Note 'A name can''t contain \ / : * ? " < > |' $red; return }
        Note 'Renaming…'
        $steps = New-Object System.Collections.ArrayList
        [void]$steps.Add(@{ Call = '/rename'; Body = @{ path = (Join-Rel $ctx.Dir $ctx.Item.name); name = "$new$($ctx.Ext)" } })
        foreach ($x in $ctx.Subs) { [void]$steps.Add(@{ Call = '/rename'; Body = @{ path = (Join-Rel $ctx.Dir $x.name); name = ($new + $x.name.Substring($ctx.Base.Length)) } }) }
        Next-Change @{ Steps = $steps; Dir = $ctx.Dir; Select = "$new$($ctx.Ext)"; Done = 'Renamed.'; Problem = '' }
    } @{ Item = $it; Dir = $ssd.dir; Base = $base; Ext = $ext; Subs = $subs } $base $ext
}
$ui.Files.Add_SelectionChanged({ Update-SsdButtons })
$ui.Files.Add_MouseDoubleClick({ if ([Windows.Controls.ItemsControl]::ContainerFromElement($ui.Files, $_.OriginalSource)) { Open-Selected } })
$ui.Files.Add_PreviewKeyDown({
    $key = $_; $key.Handled = $true
    switch ("$($key.Key)") { 'Return' { Open-Selected } 'Back' { Go-Up } 'Delete' { Ask-Delete } 'F2' { Ask-Rename } 'F5' { Open-Folder $ssd.dir } default { $key.Handled = $false } }
})
$ui.UpBtn.Add_Click({ Go-Up })
$ui.RefreshBtn.Add_Click({ Open-Folder $ssd.dir })
$ui.RenameBtn.Add_Click({ Ask-Rename })
$ui.DeleteBtn.Add_Click({ Ask-Delete })

function Show-Tab {
    $onSsd = [bool]$ui.SsdTab.IsChecked
    foreach ($n in 'SsdView', 'SsdTools') { $ui[$n].Visibility = if ($onSsd) { 'Visible' } else { 'Collapsed' } }
    foreach ($n in 'SendView', 'SendTools') { $ui[$n].Visibility = if ($onSsd) { 'Collapsed' } else { 'Visible' } }
    if (-not $onSsd) { $ui.Bottom.Visibility = 'Visible' }
    elseif ($state.phase -eq 'work' -or $state.phase -eq 'done') { Open-Folder $ssd.dir }
    else { Show-Nothing 'Connecting to the TV…' }
}
$ui.SsdTab.Add_Checked({ Show-Tab })
$ui.SendTab.Add_Checked({ Show-Tab })

$timer = New-Object Windows.Threading.DispatcherTimer
$timer.Interval = [TimeSpan]::FromMilliseconds(300)
$timer.Add_Tick({
    try {
        Read-Inbox
        switch ($state.phase) {
            'connect' { if ([DateTime]::UtcNow -ge $state.nextFind) { Start-Find }; return }
            'pairing' { return }
            'ready' {
                $state.existing = @(Remote-List 'Movies')
                $state.free = (Remote-Stat 'Movies/.').Free
                Show-Connected
                $ui.Status.Text = ''
                $state.phase = 'work'
                if ($ui.SsdTab.IsChecked) { Open-Folder $ssd.dir }
            }
            { $_ -eq 'work' -or $_ -eq 'done' } {
                if ($state.up -and $state.up.done) { Finish-Current; if ($state.phase -eq 'connect') { return } }
                if (-not $state.up -and -not $state.paused) { Start-Next }

                # totals
                $total = 0L; $processed = 0L
                foreach ($j in $jobs) {
                    if ($j.Old) { continue }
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
                $ui.CancelBtn.Visibility = if ($jobs.Count) { 'Visible' } else { 'Collapsed' }
                $ui.CancelText.Text = if ($pending) { 'Cancel all' } else { 'Clear list' }
                $ui.Bottom.Visibility = if ($ui.SsdTab.IsChecked -and -not $pending) { 'Collapsed' } else { 'Visible' }
                # with nothing being sent, look now and then whether the TV is still there
                if (-not $state.up -and [DateTime]::UtcNow -ge $state.nextFind) { Start-Find }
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
                        $job.Row.Detail.Text = if ($state.up.retrying) { $state.up.retrying } else { "$($job.Dir)   ·   $(Fmt $state.up.sent) of $(Fmt $job.File.Length)" }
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
                    if (-not @($jobs | Where-Object { $_.State -ne 'ignored' }).Count) { $ui.Status.Text = ''; $tb.ProgressState = 'None'; return }
                    if ($state.phase -eq 'done') { return }
                    $copied = @($jobs | Where-Object { $_.State -eq 'done' -and -not $_.Old }).Count; $skipped = @($jobs | Where-Object { $_.State -eq 'skipped' -and -not $_.Old }).Count; $failed = @($jobs | Where-Object { $_.State -eq 'failed' -and -not $_.Old }).Count
                    if ($state.paused) { Set-Paused $false }
                    if ($copied -and -not $state.rescanned) { try { [void](Api 'POST' '/rescan') } catch { }; $state.rescanned = $true }
                    $ui.Status.Foreground = if ($failed) { $amber } else { $green }
                    $ui.Status.Text = "Done: $copied sent" + $(if ($skipped) { ", $skipped already there" }) + $(if ($failed) { ", $failed didn't finish" }) + $(if ($copied) { '. Aurora is showing them now.' } else { '.' })
                    $tb.ProgressState = if ($failed) { 'Error' } else { 'None' }
                    $state.phase = 'done'
                    if ($copied -and $ui.SsdTab.IsChecked) { Open-Folder $ssd.dir }
                }
            }
        }
    } catch [Net.WebException] {
        Go-Offline
    } catch {
        $ui.Status.Foreground = $red; $ui.Status.Text = $_.Exception.Message
        Add-Content -LiteralPath (Join-Path $env:TEMP 'ToTV.log') -Value ("{0}  {1}  {2}" -f (Get-Date -Format s), $_.Exception.Message, $_.InvocationInfo.PositionMessage)
    }
})

# ---------- buttons, drag and drop ----------
$win.Add_DragOver({ $_.Effects = if ($_.Data.GetDataPresent([Windows.DataFormats]::FileDrop)) { 'Copy' } else { 'None' }; $_.Handled = $true })
$win.Add_Drop({ $ui.SendTab.IsChecked = $true; Add-Files ($_.Data.GetData([Windows.DataFormats]::FileDrop)) })
$ui.AddFilesBtn.Add_Click({
    $d = New-Object Microsoft.Win32.OpenFileDialog
    $d.Title = 'Choose videos or subtitles to send to the TV'; $d.Multiselect = $true
    $d.Filter = 'Videos and subtitles|' + (($VideoExt + $SubExt | ForEach-Object { "*.$_" }) -join ';') + '|All files|*.*'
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
        foreach ($j in $jobs) { if ($j.State -eq 'failed') { Retry-Job $j } }
        $state.phase = 'work'; $state.rescanned = $false; Set-Paused $false
    } else { Set-Paused (-not $state.paused) }
})
$ui.CancelBtn.Add_Click({
    if (-not (Pending)) { foreach ($j in @($jobs)) { Remove-QueueItem $j }; return }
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
$timer.Start(); $callTimer.Start()
[void]$win.ShowDialog()
$only.ReleaseMutex()
