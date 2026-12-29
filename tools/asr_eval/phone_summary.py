"""Wait after stop and CPU cost per engine and language, from a phone run of CorpusEvaluationTest.

uv run python phone_summary.py ../../docs/evals/phone
"""

from __future__ import annotations

import sys
from pathlib import Path
from statistics import median

from pydantic import BaseModel


class Clip(BaseModel):
    id: str
    lang: str


class Run(BaseModel):
    id: str
    audioMs: int
    finalMs: int
    cpuMs: int


def table(folder: Path) -> str:
    clips = (folder / "clips.jsonl").read_text(encoding="utf-8").splitlines()
    lang_of: dict[str, str] = {c.id: c.lang for c in map(Clip.model_validate_json, clips)}
    lines: list[str] = [
        "| engine | lang | clips | wait median s | wait p90 s | wait worst s | CPU s per audio s |",
        "|---|---|---|---|---|---|---|",
    ]
    for engine in ("tinyasr", "whisper"):
        path: Path = folder / f"app_{engine}_realtime.jsonl"
        runs = [Run.model_validate_json(line) for line in path.read_text(encoding="utf-8").splitlines()]
        for lang in ("en", "bg"):
            group = [r for r in runs if lang_of[r.id] == lang]
            waits: list[int] = sorted(r.finalMs for r in group)
            cpu: float = sum(r.cpuMs for r in group) / sum(r.audioMs for r in group)
            lines.append(
                f"| {engine} | {lang} | {len(group)} | {median(waits) / 1000:.2f} "
                f"| {waits[int(0.9 * (len(waits) - 1))] / 1000:.2f} | {waits[-1] / 1000:.2f} | {cpu:.2f} |"
            )
    return "\n".join(lines)


if __name__ == "__main__":
    print(table(Path(sys.argv[1])))
