# Moonshine Android Integration: Executable Spec and Adversarial Review

**Status:** reviewed implementation spec  
**Reviewed against code:** 2026-06-29  
**Target:** `android/app` native Android app  
**Primary goal:** add Moonshine Small Streaming as a second on-device ASR engine without breaking the current Whisper IME and recorder flows.

This document replaces the previous plan because that plan described a desirable end state but did not fit the current Android architecture closely enough to execute safely.

## 1. Current Project Reality

`.ai/CONTEXT.md` was not present in the repo root during review, so this map is derived from the live code, not from stale docs.

The Android app is currently a single native Android application with:

- `RecorderActivity`: full-screen voice note recorder.
- `VoiceInputIME`: custom input method service.
- `VoiceInputService`: foreground service scaffold with local binder.
- `AudioRecorder`: owns `AudioRecord` microphone capture and emits PCM chunks.
- `AudioProcessor`: owns VAD/buffering and calls `WhisperEngine.transcribe(audioData)`.
- `VoiceInputPipeline`: wires `AudioRecorder -> AudioProcessor -> WhisperEngine -> TextProcessor`.
- `WhisperEngine`: hard-coded ONNX Runtime Whisper Small INT8 implementation loaded from packaged assets.
- `ConfigRepository`: has a `filesDir/voice_input_data/models` directory helper, but no real installed-model registry.

Current model/runtime facts:

- Whisper models are packaged under `android/app/src/main/assets/models`.
- The app depends on `com.microsoft.onnxruntime:onnxruntime-android:1.23.0` and `onnxruntime-extensions-android:0.13.0`.
- There is no Gradle version catalog; dependencies are declared directly in `android/app/build.gradle.kts`.
- There is no `SpeechEngine`, `TranscriptionCoordinator`, `TranscriptionCapability`, `ModelRegistry`, or `ModelDownloadManager`.
- The native recorder and IME instantiate their own `AudioRecorder`, `WhisperEngine`, and `VoiceInputPipeline`.
- The IME commits only final text with `InputConnection.commitText()`. It does not currently stream partials with `setComposingText()`.
- The manifest does not place the IME in a separate `android:process`, so it is in the app process unless changed later.

## 2. Adequacy Verdict

The previous spec is directionally useful but not adequate as an implementation plan.

It correctly says:

- do not create a new app;
- keep Whisper as fallback/baseline;
- avoid PyTorch, Transformers, MoonshineJS, and localhost HTTP as the native architecture;
- avoid appending mutable partial hypotheses;
- keep external PWA transport separate from the internal ASR capability;
- verify Moonshine model architecture and avoid Hugging Face FP32 checkpoints on Android;
- inspect ONNX Runtime dependency collisions.

It is wrong or overconfident where it assumes the current code already has clean seams. It does not. The current code is built around a concrete `WhisperEngine` type, and `AudioProcessor` cannot accept another engine without code changes. Treating the coordinator/model-registry/download system as a near-term step would turn a model integration into a broad rewrite.

## 3. Wrong Assumptions and Non-Executable Parts

### 3.1 "Shared application and IME logic" is overstated

The IME and native recorder both use `VoiceInputPipeline`, but they instantiate separate pipelines and engines. `RecorderActivity` also records audio itself, then feeds the recorded bytes back through `VoiceInputPipeline.feedFileAudio()`. There is reuse, but not centralized ownership.

Required correction:

- Do not start by designing a global capability provider.
- First create the smallest engine seam inside `AudioProcessor`/`VoiceInputPipeline`.

### 3.2 The proposed `SpeechEngine.start()/events: Flow<SpeechEvent>` contract does not match current Whisper

`WhisperEngine` is not a streaming session engine. It is a batch function:

```kotlin
suspend fun transcribe(audioData: ByteArray): TranscriptionResult
```

`AudioProcessor` performs segmentation and calls `transcribe()` on buffered chunks. A `start/stop/events` interface would force an artificial wrapper around Whisper and a different wrapper around Moonshine before proving Moonshine works.

Required correction:

- Introduce a minimal batch-compatible engine interface first.
- Add richer streaming events only after Moonshine proof and UI behavior are validated.

Initial executable contract:

```kotlin
interface TranscriptionEngine {
    val engineId: String
    suspend fun initialize(): Boolean
    suspend fun transcribe(audioData: ByteArray): TranscriptionResult
    fun getModelInfo(): ModelInfo
    fun release()
}
```

This fits `WhisperEngine` immediately and lets `AudioProcessor` depend on a stable engine type without rewriting its buffering behavior.

### 3.3 "Use the existing stable microphone pipeline" is not automatically true for Moonshine streaming

The current microphone path emits PCM chunks, but `AudioProcessor` accumulates chunks and calls Whisper on segments. Moonshine Small Streaming may be most useful when driven continuously by its own streaming transcriber API. If the official Moonshine API owns microphone capture internally, forcing it through `AudioProcessor` may be impossible or wasteful.

Required correction:

- Phase 1 must verify the actual Moonshine Android API shape locally before committing to the final abstraction.
- The first proof may be either:
  - Moonshine accepts app-owned PCM chunks; or
  - Moonshine owns its own `MicTranscriber`, in which case it must be isolated to `RecorderActivity` proof only and not wired into IME yet.

Do not pretend the current `AudioProcessor` can feed Moonshine until the API is inspected.

### 3.4 The download/model registry plan is premature

The repo has packaged Whisper assets and a directory helper, but no installed-model metadata, no checksum format, no updater, no cancellation UI, no WorkManager, and no storage policy. Implementing a robust downloader before a local Moonshine proof is scope inflation.

Required correction:

- First load Moonshine from a developer-provided internal-storage or asset-copied model directory.
- Only add downloads after Moonshine is proven useful and the model file sizes, ABI requirements, hashes, and source URLs are pinned.

### 3.5 Version-catalog snippets are wrong for this repo

The previous spec shows `libs.versions.toml` usage, but the Android project does not use a version catalog. Dependencies currently live directly in `android/app/build.gradle.kts`.

Required correction:

```kotlin
dependencies {
    implementation("ai.moonshine:moonshine-voice:0.0.68")
}
```

Before implementation, verify the latest stable Maven version. As of 2026-07-12, Maven Central lists `0.0.68` as the latest indexed `ai.moonshine:moonshine-voice` version.

### 3.6 ONNX Runtime collision risk is higher than the previous spec admits

The app already packages ONNX Runtime for Whisper and Silero VAD. The previous spec says to inspect collisions, but this is not a gotcha; it is a blocking Phase 1 check.

Required correction:

- Add Moonshine dependency in a branch/checkpoint.
- Run Gradle dependency inspection.
- Build debug APK.
- Inspect native libraries if packaging fails or duplicate `.so` files appear.
- Do not add another explicit ONNX Runtime dependency for Moonshine unless the official library requires it.

### 3.7 IME partial composing is a later feature, not a first migration requirement

Current IME behavior is final-only: record, stop, transcribe, commit final text once. Moving to composing partials changes user-visible keyboard behavior and cancellation semantics.

Required correction:

- Keep IME final-only until Moonshine is proven in `RecorderActivity`.
- Only add `setComposingText()` after normalized partial events exist and are tested.

### 3.8 The service/capability-provider language is too vague for Android security reality

`VoiceInputService` exists but is internal and not currently the owner used by the IME or recorder. Turning the app into a provider for external consumers is a separate service-boundary task with concurrency, authorization, process death, payload limits, and timeout handling.

Required correction:

- External adapters are out of scope for the Moonshine proof and initial engine seam.
- If a WebView/Capacitor bridge is later added, it must call a hardened internal capability and pass the service boundary checklist before closure.

### 3.9 The previous phase order is backwards

The old plan puts a side-by-side Moonshine proof before the engine abstraction, but also requires using the existing microphone path and showing partial/final behavior. That cannot be guaranteed before inspecting the Moonshine API.

Required correction:

- First create only enough seam to avoid hard-coding Whisper in `AudioProcessor`.
- Then add a quarantined Moonshine proof.
- Then decide whether the final abstraction is batch-compatible, streaming-first, or hybrid.

### 3.10 Some text is stale or corrupt

The previous file contained mojibake and broken box art. Keep this spec in plain ASCII.

## 4. Executable Target Architecture

Target architecture must be incremental:

```text
RecorderActivity / VoiceInputIME / VoiceInputService
        |
        v
VoiceInputPipeline
        |
        v
AudioProcessor
        |
        v
TranscriptionEngine
        |-- WhisperTranscriptionEngine adapter around current WhisperEngine
        |-- MoonshineTranscriptionEngine after API proof
```

Later, after both engines work:

```text
RecorderActivity / VoiceInputIME
        |
        v
TranscriptionCoordinator
        |
        v
TranscriptionEngine
```

Do not introduce `TranscriptionCapability`, external caller ownership, model downloads, or PWA bridges until local Android engine selection is real.

## 5. Minimal Implementation Plan

### Phase 0 - Confirm Moonshine API and dependency viability

Tasks:

- Add `implementation("ai.moonshine:moonshine-voice:0.0.68")` in `android/app/build.gradle.kts`.
- Run Gradle dependency inspection and debug build.
- Inspect the library API from local Gradle cache or official example source.
- Confirm whether Moonshine can consume existing PCM chunks or requires its own microphone transcriber.
- Confirm exact model directory layout and architecture constant.

Verified findings from local execution on 2026-07-11:

- `ai.moonshine:moonshine-voice:0.0.62` resolved, but declared `minSdkVersion="35"`; the previous app config was `minSdk = 26`, so the debug manifest merge failed before APK packaging.
- On 2026-07-12, the app minSdk was raised to 35, compile/target SDK were raised to 36, Moonshine was updated to `0.0.68`, and ONNX Runtime was aligned to Moonshine's embedded `1.23.0` native runtime with extensions `0.13.0`.
- `0.0.68` still packages `libonnxruntime.so`. The debug APK now uses `pickFirst` for `libonnxruntime.so` and dependency order keeps Moonshine's bundled runtime. The APK ABI set is constrained to Moonshine's shipped ABIs: `arm64-v8a`, `armeabi-v7a`, and `x86_64`.
- The AAR packages `jni/arm64-v8a/libonnxruntime.so` alongside `libmoonshine.so` and `libmoonshine-jni.so`, so ONNX native library packaging must still be checked if a compatible artifact or approved minSdk path is used.
- The Java API exposes `Transcriber.transcribeWithoutStreaming(float[], ...)`, `Transcriber.addAudio(float[], ...)`, and stream handles, so app-owned PCM remains a viable integration path; `MicTranscriber` is optional and owns microphone capture.
- `JNI.MOONSHINE_MODEL_ARCH_SMALL_STREAMING` is constant value `4`.
- Phase 2 started on 2026-07-12 with `MoonshineTranscriptionEngine`, a batch-compatible adapter over Moonshine JNI. It loads from `filesDir/voice_input_data/models/moonshine-small-streaming`.
- The chosen model is English Moonshine Small Streaming, downloaded with `python -m moonshine_voice.download --language en --model-arch 4 --stt`. The streaming model layout is `adapter.ort`, `cross_kv.ort`, `decoder_kv.ort`, `encoder.ort`, `frontend.ort`, `streaming_config.json`, `tokenizer.bin`, and optional `decoder_kv_with_attention.ort`.
- Local host validation on 2026-07-12: Moonshine Python wrapper transcribed `android/app/src/main/assets/jfk.wav` as "And so my fellow Americans... Ask not. What your country can do for you. Ask what you can do for your country."
- `RecorderActivity` is the only consumer wired to try Moonshine. If the Moonshine model directory is absent or initialization fails, it logs the condition and falls back to Whisper. The IME remains Whisper-only.

Exit criteria:

- App builds with a Moonshine dependency that is compatible with the app minSdk, or an explicit product decision approves raising minSdk / overriding the library manifest.
- ONNX/native library conflicts are known.
- The integration mode is chosen based on actual API, not assumptions.

### Phase 1 - Add the smallest engine seam

Tasks:

- Add `TranscriptionEngine` matching the current batch `transcribe(audioData)` model.
- Make `WhisperEngine` implement it directly if clean, or add a thin `WhisperTranscriptionEngine` adapter.
- Change `AudioProcessor` constructor from `WhisperEngine` to `TranscriptionEngine`.
- Change `VoiceInputPipeline` constructor from `WhisperEngine` to `TranscriptionEngine`.
- Preserve existing behavior in `RecorderActivity`, `VoiceInputIME`, and `VoiceInputService`.

Tests/checks:

- Existing unit tests pass.
- Android debug build passes.
- IME still commits final text once.
- Recorder still records and saves notes.

Exit criteria:

- No Moonshine behavior yet.
- Current Whisper behavior preserved behind a non-Whisper-specific engine type.

### Phase 2 - Quarantined Moonshine proof in `RecorderActivity`

Tasks:

- Load Moonshine Small Streaming model from a known developer-installed app-internal directory or copied test assets.
- Use `RecorderActivity` only for the first proof.
- Do not route IME through Moonshine yet.
- Show a simple active-engine indicator in dev UI/logs if needed.
- Capture timing, initialization failure, and model path errors.

If Moonshine consumes PCM:

- Implement `MoonshineTranscriptionEngine.transcribe(audioData)` or a compatible adapter.
- Feed it through existing `AudioProcessor`.

If Moonshine requires its own streaming mic API:

- Do not fake it through `AudioProcessor`.
- Keep proof isolated.
- Revisit architecture with a hybrid engine contract before touching IME.

Exit criteria:

- Moonshine produces text in the native recorder without modifying IME behavior.
- Whisper still works.
- Failure to load Moonshine does not break Whisper.

### Phase 3 - Engine selection

Tasks:

- Add a minimal enum/preference for active engine: `WHISPER` or `MOONSHINE`.
- Resolve the selected engine during component initialization.
- Keep fallback explicit: if selected Moonshine fails, show/log fallback to Whisper.
- Do not implement full downloadable registry yet.

Exit criteria:

- Native recorder can choose Whisper or Moonshine.
- No simultaneous loading of both engines unless fallback is needed and explicitly logged.

### Phase 4 - IME migration

Tasks:

- Route IME initialization through the same engine selection path.
- Keep current final-only commit behavior at first.
- Add composing partials only if the selected engine produces reliable mutable partial events.
- On cancel, ensure uncommitted composing text is cleared if composing support exists.

Exit criteria:

- IME works with Whisper and Moonshine.
- Final text is committed exactly once.
- Cancel does not insert text.
- No duplicate words from partial revisions.

### Phase 5 - Coordinator only if needed by duplicated ownership

Tasks:

- Add `TranscriptionCoordinator` only after both consumers need shared session ownership.
- Enforce one active recording session.
- Prefer simple in-process ownership state before bound services or external APIs.

Exit criteria:

- Native recorder and IME cannot silently steal microphone ownership from each other.
- Busy/cancel behavior is explicit.

### Phase 6 - Model registry/downloads

Only start this phase after Moonshine is accepted by local testing.

Tasks:

- Define installed model metadata.
- Add checksum verification.
- Install into a temp directory and atomically rename.
- Keep packaged Whisper as fallback.
- Add storage reporting/removal.
- Avoid metered automatic downloads unless user policy exists.

Exit criteria:

- Model install is restart-safe.
- Partially downloaded models are never treated as ready.
- Active fallback is not deleted during upgrade.

### Phase 7 - External consumer adapter

Only start this phase after local app and IME are stable.

Allowed first adapters:

- in-process app screen;
- WebView/Capacitor bridge controlled by this app.

Do not use localhost HTTP as the default architecture.

If a bound service or bridge accepts external input, complete the service boundary checklist in this spec and document any deferrals in the relevant project context file.

## 6. Service Boundary Checklist for Later Adapters

Any future socket, HTTP endpoint, IPC receiver, WebView bridge, queue consumer, or exported service must answer:

- Concurrency: who calls it, and what caps simultaneous sessions?
- Memory at scale: what happens at 100 calls or repeated starts?
- Request size: what is the max incoming payload?
- Timeout: what stops a hanging request/session?
- Malformed input: how is garbage rejected without a crash?
- Backing resource failure: what happens if model files, microphone, or runtime are unavailable?
- Authorization: why is the caller trusted?
- Lifecycle: what happens on process death, input field loss, or app backgrounding?

For this repo, any external microphone-starting API must default to non-exported. If exported later, use explicit caller validation and signature-level permission.

## 7. Acceptance Criteria

### Phase 1 acceptance

- `AudioProcessor` no longer depends on concrete `WhisperEngine`.
- Current Whisper tests/build pass.
- Existing recorder and IME behavior is unchanged.

### Moonshine proof acceptance

- Moonshine dependency version is pinned.
- Moonshine Small Streaming architecture is confirmed.
- Model is loaded from a verified directory.
- No PyTorch/Transformers runtime is added.
- ONNX/native packaging conflicts are resolved or documented as blockers.
- Whisper fallback still works.
- Moonshine failure is surfaced; it is not silently ignored.

### IME acceptance

- Final text is committed once.
- Cancel inserts nothing.
- If partial composing is added, mutable partials use `setComposingText()` and final output uses `commitText()` followed by `finishComposingText()`.

### Quality baseline

Use fixed local audio samples:

- clean English speech;
- the user's accent;
- technical vocabulary;
- short commands;
- long sentences;
- pauses/corrections;
- background noise;
- silence;
- built-in mic and Bluetooth mic if relevant.

Compare:

- word errors;
- omitted phrases;
- hallucinations;
- repeated phrases;
- model load time;
- time to first usable text;
- time from stop/speech end to final text;
- crash/recovery behavior;
- heat and battery only if they affect usability.

## 8. Final Directive

Do not implement the old broad architecture in one pass.

Implement in this order:

1. Verify Moonshine dependency/API/build reality.
2. Add a minimal engine seam that preserves Whisper behavior.
3. Prove Moonshine in `RecorderActivity`.
4. Add minimal engine selection.
5. Migrate IME only after native recorder proof.
6. Add coordinator/session ownership only when duplication requires it.
7. Add downloads and external adapters only after the local engine path is stable.

The correct solution is not a new transcription platform. It is a controlled evolution of the existing Whisper-centered Android pipeline into a two-engine pipeline, with each architectural layer justified by observed pressure in the code.
