"""Speed and memory of both engines on this machine. Each configuration gets a fresh process. Run with nothing else busy."""

from __future__ import annotations

import subprocess
import sys
import time
from pathlib import Path
from statistics import median

import psutil
from pydantic import BaseModel

from engines import SAMPLE_RATE, TinyAsr, Transcript, WhisperOnnx, load_pcm
from score import load_manifest

CLIPS: int = 40
THREADS: list[int] = [1, 2, 4, 8]


class Row(BaseModel):
    engine: str
    threads: int
    load_s: float  # new process, model files already in the OS cache
    first_s: float  # first clip after loading
    rtf: float
    cpu_per_audio_s: float
    clip_median_s: float
    loaded_mb: float
    peak_mb: float
    first_partial_s: float | None = None  # seconds of audio heard before text shows (live API only)
    first_commit_s: float | None = None
    finish_s: float | None = None


def measure(root: Path, engine: str, threads: int) -> Row:
    clips = [load_pcm(root / "corpus" / i.path) for i in load_manifest(root / "corpus").values() if i.set == "fleurs_en"][:CLIPS]
    process = psutil.Process()
    base: int = process.memory_info().rss
    t0: float = time.perf_counter()
    if engine == "whisper":
        whisper = WhisperOnnx(Path(__file__).resolve().parents[2] / "android/app/src/main/assets/models", threads)
        run = lambda x: whisper.transcribe(x, "en")
    else:
        tiny = TinyAsr(root / "target/release/tinyasr.dll", root / "models/en-ru-uk.tzf", root / "models/silero_vad.onnx", threads)
        run = (lambda x: tiny.stream(x, "en")) if engine == "tiny_live" else (lambda x: tiny.transcribe_file(x, "en"))
    load_s: float = time.perf_counter() - t0
    loaded: int = process.memory_info().rss - base
    first: Transcript = run(clips[0])
    cpu0 = process.cpu_times()
    t0 = time.perf_counter()
    results: list[Transcript] = [run(x) for x in clips]
    wall: float = time.perf_counter() - t0
    cpu1 = process.cpu_times()
    audio: float = sum(len(x) for x in clips) / SAMPLE_RATE

    def middle(values: list[float | None]) -> float | None:
        known = [v for v in values if v is not None]
        return median(known) if known else None

    return Row(
        engine=engine, threads=threads, load_s=load_s, first_s=first.seconds, rtf=wall / audio,
        cpu_per_audio_s=(cpu1.user + cpu1.system - cpu0.user - cpu0.system) / audio,
        clip_median_s=median(r.seconds for r in results), loaded_mb=loaded / 2**20,
        peak_mb=(process.memory_info().peak_wset - base) / 2**20,
        first_partial_s=middle([r.first_partial_audio_s for r in results]),
        first_commit_s=middle([r.first_commit_audio_s for r in results]), finish_s=middle([r.finish_s for r in results]),
    )


def main(root: Path) -> None:
    configs = [(e, t) for e in ("tiny_file", "whisper") for t in THREADS] + [("tiny_live", 1), ("tiny_live", 4)]
    with (root / "results/bench.jsonl").open("w", encoding="utf-8") as f:
        for engine, threads in configs:
            line: str = subprocess.run(
                [sys.executable, __file__, str(root), engine, str(threads)], check=True, capture_output=True, text=True
            ).stdout.strip()
            print(line, flush=True)
            f.write(line + "\n")


if __name__ == "__main__":
    if len(sys.argv) == 4:
        print(measure(Path(sys.argv[1]), sys.argv[2], int(sys.argv[3])).model_dump_json())
    else:
        main(Path(sys.argv[1]))
