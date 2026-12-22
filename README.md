# To TV

A small Windows 11 app: drop movies, episodes or whole folders on it and they are sent over the home network
to Aurora on the TV, which files them on the SSD (`Movies/<Show>/<Show> S01/`, `Movies/<Title (Year)>/`).
Subtitles go along; one dropped on its own goes next to its video on the SSD.
Pause, resume (also after closing, and by itself when the TV was off), retry, remove, and an optional move to the Recycle Bin. No USB debugging needed.

The window stays open after sending; dropping more files on the icon adds to the same window, and it reconnects by itself
when the TV was off. The **SSD files** tab shows what is on the SSD, with rename and delete inside `Movies` (needs the matching Aurora).

Open **To TV** in this folder (or on the desktop); the scripts behind it are in `app/`.
On a new PC, run `app/Install-ToTV.ps1` once to make the shortcuts.

- `app/ToTV.ps1`: the app (PowerShell + WPF). The shortcuts start it through `conhost --headless`, so no console window shows.
  `app/ToTV.vbs` is only for older shortcuts: Windows is phasing VBScript out.
- `app/Install-ToTV.ps1`: makes the icon and the desktop and Send to shortcuts.
- The first time, the TV shows a 6-digit code to pair the PC. The pairing key is saved in `%APPDATA%\ToTV\config.json`, not here.
