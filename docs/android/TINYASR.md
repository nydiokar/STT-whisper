# TinyASR in the Android app

TinyASR is a second speech engine next to Whisper. Whisper stays the default. Settings has Engine, Language, Model,
Personal words (TinyASR only) and Keep recordings; a change applies the next time the keyboard opens. All processing is
on the device. Measured 2026-12-29 on branch `tinyasr-engine`.

## Recommendation

Use TinyASR for Bulgarian and for long dictation. For short English dictation it is slightly less accurate than Whisper
(WER 8.3 against 7.2) and much faster; with a personal word list it is the better one on technical English.
Keep Whisper as the default until the A34 run below confirms the speed on the phone.

Do not expect either engine to handle English phrases inside a Bulgarian sentence: both drop them.

## Results

575 clips, 6111 s. FLEURS has human-verified reference texts (CC BY 4.0). `long` is FLEURS sentences joined to about
3 minutes, `noisy` is FLEURS with pink noise at 10 dB. `tech`, `everyday` and `mixed` are synthetic voices: good for comparing the
two engines on the same audio, not for predicting your own error rate. Lower WER is better.

| WER % | clips | Whisper alone | Whisper in app | TinyASR alone | TinyASR in app |
|---|---|---|---|---|---|
| English | 200 | 7.0 | 7.2 | 8.5 | 8.3 |
| Bulgarian | 200 | 43.0 | 43.4 | 10.3 | 10.3 |
| Long English | 3 | 38.6 | 32.0 | 9.3 | 9.0 |
| Long Bulgarian | 3 | 41.3 | 65.1 | 7.9 | 7.8 |
| Noisy English | 50 | 9.3 | 9.0 | 11.0 | 11.0 |
| Technical English | 60 | 6.9 | 6.3 | 7.5 | 7.5 (4.8 with word list) |
| Everyday phrases | 45 | 4.0 | 6.2 | 5.2 | 4.6 |
| Bulgarian with English | 6 | 59.6 | 63.5 | 50.0 | 50.0 |

| Other measures | Whisper | TinyASR |
|---|---|---|
| CER, English / Bulgarian, in app | 3.5 / 13.5 | 4.2 / 3.9 |
| Technical terms right, in app | 81.3 % | 78.0 % (85.3 % with word list) |
| Punctuation F1, English / Bulgarian, in app | 74.4 / 43.8 | 73.1 / 78.9 |
| Correct letter case, English / Bulgarian, in app | 98.0 / 98.0 | 97.3 / 98.7 |
| Text on 8 clips without speech, raw / in app | 8 / 0 | 0 / 0 |
| Repeated passages, in app | 10 (all in long audio, from the 5 s window overlap) | 0 |
| Speech that came out empty, in app | 3 ("Thank you." alone is filtered) | 1 (one voice saying "Yes.") |

Whisper loses whole sentences after pauses inside its 30 s window: 31 % of the words of long English audio alone, 13 % in the app.

**Speed and memory on the PC** (Ryzen 7 7800X3D, 40 English clips, idle machine, new process each):

| | threads | load s | RTF | CPU s per audio s | median clip s | peak MB |
|---|---|---|---|---|---|---|
| TinyASR | 1 | 0.17 | 0.024 | 0.024 | 0.19 | 103 |
| TinyASR | 2 | 0.13 | 0.020 | 0.036 | 0.15 | 102 |
| TinyASR | 4 | 0.13 | 0.013 | 0.041 | 0.11 | 102 |
| TinyASR | 8 | 0.13 | 0.011 | 0.051 | 0.09 | 109 |
| Whisper | 1 | 0.58 | 0.235 | 0.235 | 2.39 | 541 |
| Whisper | 2 | 0.27 | 0.196 | 0.392 | 2.00 | 541 |
| Whisper | 4 | 0.29 | 0.125 | 0.499 | 1.27 | 546 |
| Whisper | 8 | 0.31 | 0.100 | 0.789 | 1.02 | 551 |
| TinyASR live API | 1 | 0.13 | 0.299 | 0.299 | - | 102 |
| TinyASR live API | 4 | 0.13 | 0.221 | 0.529 | - | 115 |

**In the app on an x86-64 emulator** (4 cores, network off). These are not A34 numbers.

| | Whisper | TinyASR |
|---|---|---|
| Stop to text, spoken at normal speed, 30 clips: median / 90th percentile / worst | 2074 / 2196 / 2240 ms | 138 / 245 / 484 ms |
| RTF over the corpus | 0.237 | 0.037 |
| Engine load | 1.6-1.7 s | 0.15-0.19 s |
| Process memory (PSS) with the engine loaded, before / after 367 dictations | 357 / 368 MB | 101 / 97 MB |

The app uses TinyASR's recording API: text of a sentence is final at the pause that ends it. The live API also shows
provisional words after about 1.5 s of speech, with the same accuracy (English 8.3, Bulgarian 10.6), for 12 times the CPU
on one thread. No screen of the app shows provisional words, so that would be spent for nothing.

**Text rules** (evaluation 3: raw engine text through the app's own `TextProcessor`), WER on everyday phrases:

| | raw | rules before | rules now |
|---|---|---|---|
| Whisper | 4.0 | 19.4 | 6.2 |
| TinyASR | 5.2 | 9.3 (20.4 through Whisper's filter) | 5.9 |

What remains is "Thank you." for Whisper, and spoken e-mail addresses that are correctly written with @ for both. On FLEURS the rules now change nothing.

**Personal words** (biasing): technical WER 7.5 to 4.2 and terms right 78.0 to 86.7 % on the PC with a list holding the tested
terms; ordinary English unchanged at 8.5. The library uses at most 32 phrases. Its default strength is right: 3 already
costs accuracy, 5 ruins it (English 25.4).

## Defects found and fixed

- TinyASR library: with audio in microphone-sized chunks it cut the first word ("Aerosmith" became "Smith"), English WER in the app 10.2
  instead of 8.3. Present in the current upstream revision; `android/tinyasr/keep-speech-onset.patch`.
- Pipeline: the last ~0.4 s before stop was dropped for streaming engines; a start during the previous stop was lost.
- Text rules: every "at" became "@" and "dot" "."; "GitHub" became "Git Hub", "3.5" "3. 5", "1990 г. поради" "г. Поради"; real
  sentences starting with "Thank you", "Welcome", "Check out" lost those words.
- Whisper ignored the language setting, and did not load on x86-64 and 32-bit ARM (the Moonshine library brings another ONNX Runtime
  there). The arm64 library is unchanged. Moonshine itself now falls back to Whisper on those two.
- Main screen and Recorder were drawn under the status bar on Android 15.

## Checklist

| | Evidence |
|---|---|
| Works outside the app, offline, checksums verified | `tools/asr_eval/smoke.py`; upstream's own tests pass |
| Both engines selectable without code changes, Whisper default | tapped through Settings and dictated into a contact form and a dialog, English and Bulgarian |
| Regression tests | 55 JVM tests, 20 device tests (`EngineWorkflowTest`) |
| Silence, long pauses, 5.5-minute recording, rapid start/stop, consecutive sessions, switching, cancel, release during inference, leaks, damaged model, invalid language, offline | `EngineWorkflowTest` |
| Three evaluations | above |
| Moonshine after the shared changes | **not verified**: its model files are not on this PC and it runs on arm64 only |
| Speed, heat and battery on the A34 | **needs the phone**, below |
| Your own recordings | **none exist**, below |
| TinyASR's language detector, paragraph model and low-CPU mode | not evaluated; the app does not use them |

## Your past recordings

The app never kept keyboard audio. The Recorder keeps only its last recording, overwritten each time
(`files/voice_input_data/diagnostics/last_recorder_audio.pcm`). Your 200+ transcriptions are all kept as notes, without the engine
that made them. Without audio they cannot be used to compare engines. The PC has 19 desktop transcripts from April 2025, also without audio.

Export the text: in the app tap 📤, then Spreadsheet (.csv). Nothing needs to be installed for that.

The last Recorder audio needs a debuggable build. The backup from July is one; if the phone has a release build, `run-as` refuses until the debug APK below is installed:

    cmd /c "adb exec-out run-as com.voiceinput cat files/voice_input_data/diagnostics/last_recorder_audio.pcm > last_recorder_audio.pcm"

To collect new audio turn on Keep recordings, dictate as usual, then:

    adb pull /sdcard/Android/data/com.voiceinput/files/recordings

Each dictation is a WAV and a JSON with engine, model, raw and final text. The archive stops at 1 GB. To score them, correct the text by ear
and list the clips in a `manifest.jsonl` as `build_corpus.py` does.

## Measuring on the A34

**Never run Gradle's `connectedAndroidTest` on the phone: it uninstalls the app, and your notes with it.** Do not uninstall. Export
the notes first. From the repository, with USB debugging on:

    adb install -r android\app\build\outputs\apk\debug\app-debug.apk

    adb install -r android\app\build\outputs\apk\androidTest\debug\app-debug-androidTest.apk

    adb push ..\_tinyasr_eval\device\eval /sdcard/Android/data/com.voiceinput/files/

    adb shell am instrument -w -e class com.voiceinput.CorpusEvaluationTest -e asrEngine TINYASR -e realtime true -e items rt.jsonl com.voiceinput.test/androidx.test.runner.AndroidJUnitRunner

    adb shell am instrument -w -e class com.voiceinput.CorpusEvaluationTest -e asrEngine WHISPER -e realtime true -e items rt.jsonl com.voiceinput.test/androidx.test.runner.AndroidJUnitRunner

    adb pull /sdcard/Android/data/com.voiceinput/files/eval results-a34

`finalMs` is the wait after stop, `cpuMs` the CPU time, `*.memory.json` the memory. For heat, leave out `-e realtime true -e items rt.jsonl`
(all 575 clips back to back) and compare `totalMs / audioMs` of the first and last clips; `adb shell dumpsys thermalservice` shows the temperature.
The tests put your settings back.

## Build and evaluate

    powershell -ExecutionPolicy Bypass -File android\tinyasr\build.ps1 -ModelsOnly

    cd android; .\gradlew :app:assembleRelease

The first command downloads the models (checked against SHA-256; they are not in git). Without `-ModelsOnly` it also rebuilds the native libraries from the
pinned, patched source; that needs rustup and NDK 27.0.12077973. The release APK is 469 MB, of which 82 MB are TinyASR's models.

Evaluation, in `tools\asr_eval` with `uv sync` and a work directory `W` (here `..\_tinyasr_eval`) holding `target\release\tinyasr.dll`, `models\` and `voices\`:
`build_corpus.py`, `run_standalone.py W`, `score.py W\corpus FILE...`, `run_context.py W`, `bench.py W` (idle PC), `export_device.py W\corpus OUT`.
The DLL comes from the same patched source: `cargo rustc --release --features c-api --lib --crate-type cdylib`.
Text rules: set `ASR_REPLAY_DIR` to a directory of result files and run `gradlew :app:testDebugUnitTest --rerun`.

Pins: tinyasr `c2e03f26442ab2e4b9e14c3919a85eede2f86d84` (Apache-2.0), models `0b8ad96c026b90e3d47e20fa2b3d7b0c87a68239` (Apache-2.0),
Silero VAD (MIT), FLEURS `70bb2e84b976b7e960aa89f1c648e09c59f894dd`.

## Adding another engine

Implement `TranscriptionEngine` (or `StreamingTranscriptionEngine` if it finds the pauses itself), describe it in an `EngineProvider`, add a
`TranscriptionEngineType` and list it in `TranscriptionEngineFactory.providers`. Settings, keyboard, Recorder, archive and the evaluation tests pick it up.

What still stands in the way:

- Two engines that bring different ONNX Runtime builds conflict; all must use 1.23.0.
- Whisper's 30 s windows live in `AudioProcessor`, shared by every engine that is not streaming.
- The voice detector for those engines is off by default. If it is ever turned on, `AudioProcessor.isSilent` must first stop re-testing the last
  speech frame, or it never hears a pause.
- Models are packed in the APK. A third large engine would need downloads.
- `TextProcessor` turns "need your car" into "Nydiokar" for every engine. That is an old personal rule, left alone; Personal words is the safer way.
