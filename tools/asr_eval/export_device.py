"""Writes the corpus as the raw 16 kHz PCM that CorpusEvaluationTest reads on a device."""

from __future__ import annotations

import json
import sys
from pathlib import Path

import numpy as np

from engines import load_pcm
from score import load_manifest


def main(corpus: Path, out: Path) -> None:
    out.mkdir(parents=True, exist_ok=True)
    rows: list[str] = []
    for item in load_manifest(corpus).values():
        name: str = f"{item.id}.pcm"
        pcm = np.clip(np.round(load_pcm(corpus / item.path) * 32768.0), -32768, 32767).astype("<i2")
        (out / name).write_bytes(pcm.tobytes())
        rows.append(json.dumps({"id": item.id, "lang": item.lang, "path": name}))
    (out / "items.jsonl").write_text("\n".join(rows) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main(Path(sys.argv[1]), Path(sys.argv[2]))
