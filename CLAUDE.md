# Aurora TV

A personal project in two parts. Neither has anything to do with the owner's other projects.

- **Aurora** (`main` branch, `launcher/aurora`): the Home screen, video player, screensaver and file receiver on the owner's TV.
- **To TV** (`to-tv` branch; on the PC it is its own folder): the Windows 11 app that sends films and shows to the SSD on the TV.

This repository is PUBLIC. Never commit the TV's address, user names, SSD ids, the TMDB key, the pairing key, the signing key,
the TV backup, screenshots or the owner's Refract export. Scan every diff for them before a push.

## Working with the owner

- Programming background but rusty; Windows and PowerShell, no administrator rights. Prefers acting directly over long plans.
- After each task: what was done and why, files changed, how to test it, what comes next. Explain a new term once.
- Ask before big decisions, installing packages, deleting files, or changing the TV's system settings.

## Design decisions (do not undo)

- Design "A2": liquid glass over real artwork. No side menu, no Inputs or Settings buttons (they are on the remote), no plot text.
- Episode cards show no stills (spoilers). "Just added" has no subtitle line.
- Any title with a Japanese track plays Japanese audio with Arabic subtitles; a manual pick for a title wins.
- Arabic subtitles come first everywhere. Styling is shown only when an `.ass` file already has it, never invented; "Original style" turns it off.
  Only its spoken lines are made smaller, to follow "Text size" (`Subs.smallerSpeech`); signs and songs stay as made.
- Playback always starts at the beginning. A title that is only opened for a moment keeps its old place and its "watched" mark (`Watch.kt`).
- The picture mode is remembered for each title, "Original" unless changed. Only Original and Fill screen exist: the owner had Stretch removed.
- Season cards wear the show's other posters; holding OK on one puts the next poster there.
- "Opening…" appears only after 10 seconds. The screensaver changes picture every 40 seconds (asked for 30 to 45).
- To TV is plain dark with native Windows title buttons: no logo, no colours, no pink. Its window stays open after sending.

## The TV

TCL G07 Google TV: Android 11 (SDK 30), 32-bit armeabi-v7a, 2 GB RAM, interface 1920x1080 at a fixed 60 Hz, 4K panel.
Ethernet is 100 Mbit (about 11 MB/s at best). The library is in `Movies/` on the SSD.

- The GPU is weak: one backdrop image with everything baked in, no shadows, no constant motion.
- The app sees the SSD through a slow layer: players need big reads (`FastFileSource`, 512 KB), or long 4K files take 12 s to open.
- The video layer keeps its old size and crop while paused: a changed picture mode needs a new frame (`redrawPaused`).
- Frames grabbed from HEVC video come out green; `Store.kt` detects this.
- TCL ignores the normal "default Home" choice while Google's launcher is enabled; `make-aurora-home.ps1` handles it.
- Turning the TV off is only a sleep: apps stay in memory. The SSD is taken away about a second later (Android ends apps that still have a file on it
  open) and is back about 3 seconds after turning on. The player closes its file when it is left and waits for the SSD afterwards (`letGo`, `reopen`).
- Prime Video can come back from that sleep as a black screen. Force stop ends the stuck copy and keeps the sign-in
  (Clear data signs out), but this TV refuses it to Aurora: `killBackgroundProcesses` is blocked, and a new window keeps the same running engine.
  Holding OK on an app's card opens the page with the button.
- `KeyService` (remote buttons) was once found switched off for no known reason. Check it if the gear, YouTube or Netflix buttons stop working.

## Rules that live in two places

- **Episode and film names:** `Names` in `Library.kt` and `$Rx`/`Parse` in `ToTV.ps1`. Change both together, then run both over the
  same list of real file names and compare. If they disagree, a show is sent as one thing and shown as another.
- **Receiver protocol:** `ReceiverService.kt` and `ToTV.ps1` (HTTP 8090, discovery on UDP 8091, 6-digit pairing). Uploads resume from a `.part` file,
  but only when the fingerprint of its last 64 KB (`tail` in `/stat`) matches the file on the PC. Without `tail` the PC starts over.

## Building and installing

- `gradlew assembleRelease --no-daemon` in `launcher/aurora` with JDK 17. Without `--no-daemon`, a file stays locked on Windows.
- Media3 stays at 1.5.0: the FFmpeg decoder and the subtitle library are matched to it.
- The release is signed with the PC's debug key. An update must be signed with the same key, or Android refuses it and Aurora has to be
  uninstalled first, losing watch progress. So only the owner's PC can make an update the TV accepts.
- After every install, reopen Home (no force-stop) with
  `am start -a android.intent.action.MAIN -c android.intent.category.HOME --activity-clear-task -n app.aurora.launcher/.Home`,
  then open YouTube, press Home and take a screenshot. `mResumedActivity` can say Aurora while YouTube is still what is drawn;
  `occludesParent` in `dumpsys activity activities` must be `true` for Aurora's Home.
- Installing needs that PC on the home network, with USB debugging on at the TV. A cloud session can change and build code, not install it.
- `ToTV.ps1` must stay UTF-8 with a BOM and work in Windows PowerShell 5.1 (variable names ignore case: `$g` hides `$G`).

## Testing on the TV

- Check that nothing is playing or being sent before installing. Do not force-stop Aurora: it can switch off `KeyService`.
- Video never shows in screenshots. Use `/sdcard/Aurora/player.log`.
- Player controls hide after 5 seconds, so send remote keys in one go.
- Test deleting only on a made-up show, never on the real library.

## Not tested yet

Extra subtitle fonts from `Movies/Fonts`, HDR films, and styled subtitles stored inside an MKV (they show as plain text).
