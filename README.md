# Tidybox

Android app (Java, zero dependency): photo cleaner, image converter/compressor, local Wi-Fi file transfer.
Dark UI, English (default) / French, no ads, no tracking, no account.

## Build
Open in Android Studio, or run `./gradlew assembleRelease` (Gradle 8.7, AGP 8.5.2, compileSdk 34, minSdk 26).

## Security notes
- No outgoing connection. The INTERNET permission is only used by the local Wi-Fi server.
- Wi-Fi server: bound to the Wi-Fi/hotspot address only, LAN clients only, random 6-digit PIN per session,
  lockout after 5 wrong PINs, HttpOnly + SameSite=Strict session cookie, Host header check,
  strict CSP, CSRF header on uploads. Traffic is plain HTTP: use a trusted network.
- Files are read/written through Android's folder picker (no storage permission).
- Cleaning: JPEG/PNG are stripped losslessly (EXIF, XMP, IPTC, comments, thumbnails, trailing data).

## Publish on F-Droid
1. Push to GitHub/GitLab and tag `v1.0.0`.
2. Replace `VOTRE_COMPTE` in `metadata/fr.bart2216.tidybox.yml`.
3. Open a merge request on https://gitlab.com/fdroid/fdroiddata with that file.
4. `fastlane/` provides descriptions, changelogs and icon.

License: MIT.
# tidybox
