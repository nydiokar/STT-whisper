"""Context biasing: what a personal word list gains on technical terms and costs on ordinary speech."""

from __future__ import annotations

import sys
from pathlib import Path

from engines import TinyAsr, load_pcm
from score import load_manifest

SETS: list[str] = ["tech_en", "everyday_en", "fleurs_en"]
SCORES: dict[str, float] = {"default": 0.0, "3": 3.0, "5": 5.0}


def main(root: Path) -> None:
    corpus, out = root / "corpus", root / "results/context"
    out.mkdir(parents=True, exist_ok=True)
    items = [i for i in load_manifest(corpus).values() if i.set in SETS]
    words: str = ", ".join(dict.fromkeys(t for i in items for t in i.terms))
    engine = TinyAsr(root / "target/release/tinyasr.dll", root / "models/en-ru-uk.tzf", root / "models/silero_vad.onnx", 4)
    for name, score in {"none": None, **SCORES}.items():
        with (out / f"context_{name}.jsonl").open("w", encoding="utf-8", newline="\n") as f:
            for it in items:
                pcm = load_pcm(corpus / it.path)
                r = engine.transcribe_file(pcm, "en") if score is None else engine.transcribe_file(pcm, "en", context=words, context_score=score)
                f.write(r.model_copy(update={"events": []}).model_dump_json()[:-1] + f',"id":"{it.id}"}}\n')


if __name__ == "__main__":
    main(Path(sys.argv[1]))
