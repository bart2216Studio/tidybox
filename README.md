# Tidybox

Android app (Java, zero dependency): photo & video cleaner, image converter/compressor, local Wi-Fi file transfer.
Dark UI, English (default) / French, no ads, no tracking, no account.

## Features (2.0)
- **Cleaner**: JPEG, PNG and MP4/MOV (GPS, device, dates, XMP, comments, thumbnails), lossless. Before/after
  preview of the metadata found, batch report (files cleaned, metadata size removed).
- **Converter / compressor**: JPEG, PNG, WebP, PDF. Preset or custom size (`1000` or `1280x720`), HEIC to JPEG
  (Android 9+), batch rename (`IMG_###`, `{name}`), per-file and total size comparison with % gain.
- **Wi-Fi transfer**: PIN or one-time QR code login, multi-file drag and drop in the browser, local transfer
  history, automatic stop after inactivity (off / 5 / 15 / 30 min).
- **General**: "Share to Tidybox" from any app (image/video, ACTION_SEND), home-screen widget, icon long-press
  shortcuts, lifetime statistics (kept on the phone only).

## Build
Open in Android Studio, or run `./gradlew assembleRelease` (Gradle 8.7, AGP 8.5.2, compileSdk 34, minSdk 26).

## Security notes
- No outgoing connection. The INTERNET permission is only used by the local Wi-Fi server.
- Wi-Fi server: bound to the Wi-Fi/hotspot address only, LAN clients only, random 6-digit PIN per session,
  lockout after 5 wrong PINs, HttpOnly + SameSite=Strict session cookie, Host header check,
  strict CSP, CSRF header on uploads. Traffic is plain HTTP: use a trusted network.
- QR code: contains a random 96-bit token valid for one login only, replaced right after use. The PIN is never in the QR.
- Inactivity timeout: only logins, page loads and transfers count as activity (not the page's background refresh).
- Files are read/written through Android's folder picker (no storage permission).
- Cleaning: JPEG/PNG are stripped losslessly (EXIF, XMP, IPTC, comments, thumbnails, trailing data).
  MP4/MOV: `udta`, `meta`, `uuid`/XMP boxes removed, creation dates zeroed, chunk offsets fixed, no re-encoding.
  Timed-metadata tracks stored inside the video stream (rare, some phones) are not removed.

License: MIT.
