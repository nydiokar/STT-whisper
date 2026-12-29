# Voice Input

**Talk instead of typing. Speech is turned into text on your own device.**

A voice keyboard and voice notes app for Android, with a companion dictation tool for Windows.

**[⬇ Download the latest Android APK](https://github.com/nydiokar/STT-whisper/releases/latest)** · Android 15 or newer · about 470 MB, speech models included

<p>
  <img src="docs/images/keyboard.png" width="250" alt="The voice keyboard open under the notes screen">
  <img src="docs/images/notes.png" width="250" alt="The notes screen with search, sort and favorites">
  <img src="docs/images/settings.png" width="250" alt="Settings: engine, language, model, personal words">
</p>

## What it does

- **Voice keyboard.** Works in any app's text field. Tap to start and stop, or hold while you speak. Cancel, space and backspace are on the keyboard.
- **Voice notes.** What you dictate is also kept as a note. Search, sort, tag and favorite notes, type them by hand, and export them as text or CSV.
- **Private.** The app has no internet permission, so it cannot send your voice or text anywhere itself.
- **Personal words.** List names and terms you often say, so they are spelled right.
- **Your choice of engine.** TinyASR by default, Whisper when you need another language.

## Why TinyASR is the default

On a mid-range Samsung phone, 60 recordings played at speaking speed through the app, one engine at a time:

| | TinyASR | Whisper (Small) |
|---|---|---|
| Wait for the text after you stop, English | **0.3 s** | 5.4 s |
| Wait for the text after you stop, Bulgarian | **1.0 s** | 7.1 s |
| CPU time per second of speech | **0.16 to 0.21 s** | 2.4 to 2.9 s |
| Memory, engine loaded | **109 to 231 MB** | 501 to 567 MB |
| Engine start | **0.3 to 0.5 s** | 2.9 s |

Waits are medians. Neither engine made the phone throttle. Battery drain was not measured.

Accuracy over a larger set, as **word error rate (lower is better)**, run through the app on an Android emulator:

| Speech | Recordings | TinyASR | Whisper (Small) |
|---|---|---|---|
| Bulgarian | 200 | **10.3 %** | 43.4 % |
| English | 200 | 8.3 % | **7.2 %** |
| English with background noise | 50 | 11.0 % | **9.0 %** |
| Long dictation, English (about 3 minutes each) | 3 | **9.0 %** | 32.0 % |
| Long dictation, Bulgarian | 3 | **7.8 %** | 65.1 % |
| Technical English (synthetic voice) | 60 | 7.5 % (**4.8 %** with personal words) | 6.3 % |
| Everyday phrases (synthetic voice) | 45 | **4.6 %** | 6.2 % |
| Bulgarian with English phrases (synthetic voice) | 6 | **50.0 %** | 63.5 % |

In short: TinyASR is far faster, and far better at Bulgarian and long dictation. Whisper is slightly more accurate on short and noisy English. Neither copes with English phrases inside a Bulgarian sentence.

**Evidence:** [raw outputs and how to re-score them](docs/evals/README.md) · [full method and results](docs/android/TINYASR.md)

## Install on Android

1. Download the APK from [Releases](https://github.com/nydiokar/STT-whisper/releases/latest) and open it. Allow your browser to install apps if Android asks. On Samsung, **Auto Blocker** may need to be off.
2. Open **Voice Input**, tap the microphone button and allow microphone access.
3. In Android settings, search for **keyboard**, and turn on **Voice Input**.
4. In any text field, switch keyboards to **Voice Input**.

To update, install the new APK over the old one. **Do not uninstall first**: that deletes your notes. Export them now and then with 📤.

## Languages

| Engine | Languages |
|---|---|
| TinyASR (default) | English, Russian, Ukrainian, Bulgarian, Serbian, Croatian, Bosnian, Slovenian, Macedonian |
| Whisper | Many more. Choose it under Settings → Engine first, then pick the language |

You speak one language at a time, chosen in Settings.

## Privacy

Recognition runs on the phone, and the app has no internet permission. Keyboard audio is not kept unless you turn on **Keep recordings**; the in-app recorder keeps only its last recording. Android's own backup, if you have it on, may copy app data (including notes) to your Google account.

## Windows dictation tool

A Python app that types what you say into other programs, using Whisper on your PC. See [desktop/README.md](desktop/README.md).

## Build the Android app

Needs JDK 17 or newer and Android SDK 36. From the repository root, in PowerShell:

```powershell
powershell -ExecutionPolicy Bypass -File download_whisper_models.ps1
powershell -ExecutionPolicy Bypass -File android\tinyasr\build.ps1 -ModelsOnly
cd android; .\gradlew :app:assembleRelease
```

The release APK is signed with your local debug key, so your build cannot update an install of the published one.

## Repository

| Folder | Contents |
|---|---|
| `android/` | The Android app (Kotlin) |
| `desktop/` | The Windows tool (Python) |
| `tools/asr_eval/` | Scripts that build the test set and score engines |
| `docs/evals/` | Test results behind the numbers above |

## Credits and license

[TinyASR](https://github.com/dkaraush/tinyasr) and its [models](https://huggingface.co/TelegramMessenger/TinyASR) (Apache-2.0) · [Whisper](https://github.com/openai/whisper), with ONNX models from [RTranslator](https://github.com/niedev/RTranslator) · [Silero VAD](https://github.com/snakers4/silero-vad) · [Moonshine](https://github.com/moonshine-ai/moonshine) · [ONNX Runtime](https://onnxruntime.ai) · test speech from [FLEURS](https://huggingface.co/datasets/google/fleurs) (CC BY 4.0)

This project is under the [MIT License](LICENSE).
