"""Evaluation 1: both engines outside the app, same audio, same machine. One JSONL per configuration."""

from __future__ import annotations

import sys
from collections.abc import Callable
from pathlib import Path

from engines import SAMPLE_RATE, Floats, TinyAsr, Transcript, WhisperOnnx, load_pcm
from score import load_manifest

THREADS: int = 4
PACKS: dict[str, str] = {"en": "en-ru-uk.tzf", "bg": "bg-sr-hr-bs-sl-mk.tzf"}


def whisper_windows(engine: WhisperOnnx, pcm: Floats, lang: str) -> Transcript:
    """Whisper sees at most 30 s; longer audio is cut into plain consecutive windows."""
    parts = [engine.transcribe(pcm[i : i + 30 * SAMPLE_RATE], lang) for i in range(0, len(pcm), 30 * SAMPLE_RATE)]
    return Transcript(text=" ".join(p.text for p in parts if p.text), seconds=sum(p.seconds for p in parts))


def main(root: Path, only: list[str]) -> None:
    corpus, out = root / "corpus", root / "results/standalone"
    out.mkdir(parents=True, exist_ok=True)
    dll, vad = root / "target/release/tinyasr.dll", root / "models/silero_vad.onnx"
    packs: dict[str, TinyAsr] = {lang: TinyAsr(dll, root / "models" / f, vad, THREADS) for lang, f in PACKS.items()}
    runs: dict[str, Callable[[Floats, str], Transcript]] = {
        "tiny_file": lambda x, lang: packs[lang].transcribe_file(x, lang),
        "tiny_file_greedy": lambda x, lang: packs[lang].transcribe_file(x, lang, beam=1),
        "tiny_live": lambda x, lang: packs[lang].stream(x, lang),
        "tiny_live_lowcpu": lambda x, lang: packs[lang].stream(x, lang, low_cpu=True),
    }
    if not only or "whisper" in only:
        whisper = WhisperOnnx(Path(__file__).resolve().parents[2] / "android/app/src/main/assets/models", THREADS)
        runs["whisper"] = lambda x, lang: whisper_windows(whisper, x, lang)
    items = load_manifest(corpus).values()
    for name, fn in runs.items():
        if only and name not in only:
            continue
        busy: float = 0.0
        with (out / f"{name}.jsonl").open("w", encoding="utf-8", newline="\n") as f:
            for it in items:
                r = fn(load_pcm(corpus / it.path), it.lang)
                busy += r.seconds
                f.write(r.model_copy(update={"events": []}).model_dump_json()[:-1] + f',"id":"{it.id}"}}\n')
        print(f"{name}: {busy:.1f}s for {sum(i.seconds for i in items):.0f}s audio, RTF {busy / sum(i.seconds for i in items):.4f}", flush=True)


if __name__ == "__main__":
    main(Path(sys.argv[1]), sys.argv[2:])
