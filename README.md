# TV setup: TCL G07 cleanup and the Aurora launcher

- `launcher/aurora/`: Aurora, the custom Home screen (Kotlin): posters from TMDB, the video player,
  the screensaver from Refract favorites and ratings, and the receiver that the To TV app on the PC sends files to.
- `launcher/mockups/`: the first design mockups.
- `my-debloat.txt`: the apps that were disabled.
- `restore.ps1`: turns the disabled apps back on. A few others were uninstalled instead: get
  those from the Play Store, or install their copies from the owner's private backup with `adb install`.
- `make-aurora-home.ps1` / `restore-google-home.ps1`: switch between Aurora and Google's Home screen.
  The scripts read the TV's address (like `192.168.1.50:5555`) from a `tv-address.txt` you create next to them.

Styled `.ass` subtitles (signs and songs in their own look) are drawn with libass, through
[libass-android](https://github.com/peerless2012/libass-android) (MIT). Extra fonts for them can go in a `Fonts` folder inside `Movies`.

Build: `gradlew assembleRelease --no-daemon` in `launcher/aurora` (JDK 17, Android SDK).
The TMDB key is not stored here: Aurora reads it from `aurora-tmdb-key.txt` on the SSD.
The PC app, **To TV**, is on the [`to-tv` branch](../../tree/to-tv) of this repository.
