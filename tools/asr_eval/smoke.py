"""Phase 1 gate: exercise the C API standalone and print what comes back."""

from __future__ import annotations

import sys
from pathlib import Path

from engines import TinyAsr, TinyAsrError, WhisperOnnx, load_pcm

ROOT = Path(sys.argv[1])
APP_ASSETS = Path(__file__).resolve().parents[2] / "android/app/src/main/assets"
DLL, MODELS = ROOT / "target/release/tinyasr.dll", ROOT / "models"
VAD = MODELS / "silero_vad.onnx"

sys.stdout.reconfigure(encoding="utf-8")
pcm = load_pcm(APP_ASSETS / "jfk.wav")
engine = TinyAsr(DLL, MODELS / "en-ru-uk.tzf", VAD)
print("version", engine.version(), "chunk_ms", engine.chunk_ms(), "langs", engine.languages(), "audio", len(pcm) / 16000)
print("file  ", engine.transcribe_file(pcm, "en").model_dump(exclude={"events"}))
live = engine.stream(pcm, "en", keep_events=True)
print("stream", live.model_dump(exclude={"events"}))
for e in live.events:
    if e.type != "partial":
        print("   ", e.type, e.at, e.p, " ".join(w.text for w in e.words))
print("partials", sum(e.type == "partial" for e in live.events))
for bad in ("", "en,ru", "de"):
    try:
        engine.transcribe_file(pcm, bad)
    except TinyAsrError as e:
        print("lang", repr(bad), "->", e)
engine.close()
bg = TinyAsr(DLL, MODELS / "bg-sr-hr-bs-sl-mk.tzf", VAD)
print("bg pack", bg.languages())
bg.close()
corrupt = ROOT / "scratch_corrupt.tzf"
corrupt.write_bytes((MODELS / "en-ru-uk.tzf").read_bytes()[:5_000_000])
for path in (corrupt, ROOT / "missing.tzf"):
    try:
        TinyAsr(DLL, path, VAD)
    except TinyAsrError as e:
        print(path.name, "->", e)
corrupt.unlink()
print("whisper", WhisperOnnx(APP_ASSETS / "models").transcribe(pcm, "en").model_dump(exclude={"events"}))
