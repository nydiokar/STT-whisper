# Voice Input - Android

A voice keyboard and voice notes app. Speech is turned into text on the phone. The app has no internet permission, so it cannot send anything itself. Android's own backup, if you have it on, may copy app data to your Google account.

## Install

Download the APK from [Releases](https://github.com/nydiokar/STT-whisper/releases/latest) and open it on the phone
(Android 15 or newer). It installs over an earlier version and keeps your notes. **Do not uninstall to update**:
that deletes the notes. Export them first from the main screen (share icon, Spreadsheet).

## Engines

**TinyASR is the default and the one to use** for English, Russian, Ukrainian, Bulgarian and the South Slavic languages:
on a mid-range Samsung phone the text arrives in 0.3 s (English) or 1 s (Bulgarian) against 5 to 7 s with Whisper. Choose Whisper in
Settings for other languages. Numbers and method: [TINYASR.md](../docs/android/TINYASR.md).

## Build

Needs JDK 17+ and the Android SDK (36).

    powershell -ExecutionPolicy Bypass -File android\tinyasr\build.ps1 -ModelsOnly

    cd android; .\gradlew :app:assembleRelease

The release APK is signed with the local debug key, so a build from another PC cannot update an installed one.
