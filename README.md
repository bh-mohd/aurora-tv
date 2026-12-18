# To TV

A small Windows 11 app: drop movies, episodes or whole folders on it and they are sent over the home network
to Aurora on the TV, which files them on the SSD (`Movies/<Show>/<Show> S01/`, `Movies/<Title (Year)>/`).
Pause, resume (also after closing), retry, remove, and an optional move to the Recycle Bin. No USB debugging needed.

- `ToTV.ps1`: the app (PowerShell + WPF). `ToTV.vbs` starts it without a console window.
- `Install-ToTV.ps1`: makes the icon and the desktop and Send to shortcuts.
- The first time, the TV shows a 6-digit code to pair the PC. The pairing key is saved in `%APPDATA%\ToTV\config.json`, not here.
