"""Metrics over {id, text} hypotheses against the corpus manifest."""

from __future__ import annotations

import json
import re
import sys
from collections import Counter
from collections.abc import Iterable
from pathlib import Path

from pydantic import BaseModel
from rapidfuzz.distance import Levenshtein
from whisper_normalizer.basic import BasicTextNormalizer
from whisper_normalizer.english import EnglishTextNormalizer

from build_corpus import Item

EN = EnglishTextNormalizer()
BASIC = BasicTextNormalizer()
MARKS: str = ".,?!"


class Score(BaseModel):
    items: int
    ref_words: int
    wer: float
    cer: float
    deletions: float
    insertions: float
    empty: int
    repeats: int
    punct_f1: float | None = None
    end_punct_f1: float | None = None
    case_acc: float | None = None
    term_recall: float | None = None


def load_manifest(corpus: Path) -> dict[str, Item]:
    with (corpus / "manifest.jsonl").open(encoding="utf-8") as f:
        return {it.id: it for it in (Item.model_validate_json(line) for line in f)}


def normalize(text: str, lang: str) -> list[str]:
    return (EN if lang == "en" else BASIC)(text).split()


def tokens(text: str) -> list[tuple[str, str, bool]]:
    """(bare lowercase word, trailing mark or '', starts with a capital)."""
    out: list[tuple[str, str, bool]] = []
    for raw in text.split():
        bare = re.sub(r"^\W+|\W+$", "", raw)
        if bare:
            tail = raw[raw.rfind(bare) + len(bare) :]
            mark = next((c for c in tail if c in MARKS), "")
            out.append((bare.lower(), mark, bare[0].isupper()))
    return out


def repeats(words: list[str]) -> int:
    """Immediately repeated runs of 3+ words: duplicated windows and decoder loops."""
    count, i = 0, 0
    while i < len(words):
        for n in range(min(25, (len(words) - i) // 2), 2, -1):
            if words[i : i + n] == words[i + n : i + 2 * n]:
                count += 1
                i += n - 1
                break
        i += 1
    return count


def f1(tp: int, hyp: int, ref: int) -> float:
    return 2 * tp / (hyp + ref) if hyp + ref else 0.0


def score(pairs: Iterable[tuple[Item, str]]) -> Score:
    n = ref_words = edits = dele = ins = chars = char_edits = empty = rep = 0
    tp: Counter[str] = Counter()
    hyp_marks: Counter[str] = Counter()
    ref_marks: Counter[str] = Counter()
    case_ok = case_all = found = wanted = 0
    for item, text in pairs:
        n += 1
        ref, hyp = normalize(item.ref, item.lang), normalize(text, item.lang)
        ops = Levenshtein.editops(ref, hyp)
        ref_words += len(ref)
        edits += len(ops)
        dele += sum(op.tag == "delete" for op in ops)
        ins += sum(op.tag == "insert" for op in ops)
        a, b = " ".join(ref), " ".join(hyp)
        chars += len(a)
        char_edits += Levenshtein.distance(a, b)
        empty += not text.strip()
        rep += max(0, repeats(hyp) - repeats(ref))
        rt, ht = tokens(item.ref), tokens(text)
        for group, side in ((hyp_marks, ht), (ref_marks, rt)):
            group.update(m for _, m, _ in side if m)
        for block in Levenshtein.opcodes([w for w, _, _ in rt], [w for w, _, _ in ht]):
            if block.tag == "equal":
                for r, h in zip(rt[block.src_start : block.src_end], ht[block.dest_start : block.dest_end]):
                    case_all += 1
                    case_ok += r[2] == h[2]
                    if r[1] and r[1] == h[1]:
                        tp[r[1]] += 1
        if item.terms:
            flat: str = f" {b} "
            for term in item.terms:
                wanted += 1
                found += f" {' '.join(normalize(term, item.lang))} " in flat
    ends = "".join(m for m in MARKS if m != ",")
    return Score(
        items=n,
        ref_words=ref_words,
        wer=edits / max(ref_words, 1),
        cer=char_edits / max(chars, 1),
        deletions=dele / max(ref_words, 1),
        insertions=ins / max(ref_words, 1),
        empty=empty,
        repeats=rep,
        punct_f1=f1(sum(tp.values()), sum(hyp_marks.values()), sum(ref_marks.values())),
        end_punct_f1=f1(sum(tp[m] for m in ends), sum(hyp_marks[m] for m in ends), sum(ref_marks[m] for m in ends)),
        case_acc=case_ok / case_all if case_all else None,
        term_recall=found / wanted if wanted else None,
    )


def read_hyps(path: Path, field: str = "text") -> dict[str, str]:
    with path.open(encoding="utf-8") as f:
        return {row["id"]: row[field] for row in map(json.loads, f)}


def table(corpus: Path, runs: dict[str, dict[str, str]]) -> str:
    items = load_manifest(corpus)
    groups: list[str] = list(dict.fromkeys(it.set for it in items.values()))
    lines: list[str] = [
        "| set | engine | n | WER | CER | del | ins | rep | empty | punct F1 | end F1 | case | terms |",
        "|---|---|---|---|---|---|---|---|---|---|---|---|---|",
    ]
    pct = lambda v: "-" if v is None else f"{100 * v:.1f}"  # noqa: E731
    for group in groups:
        for name, hyps in runs.items():
            pairs = [(items[i], t) for i, t in hyps.items() if i in items and items[i].set == group]
            if not pairs:
                continue
            if group == "nonspeech":
                bad = [f"{it.id.split('-')[1]}: {t!r}" for it, t in pairs if t.strip()]
                lines.append(f"| {group} | {name} | {len(pairs)} | {len(bad)} with text | {'; '.join(bad)[:300]} ||||||||||")
                continue
            s = score(pairs)
            lines.append(
                f"| {group} | {name} | {s.items} | {pct(s.wer)} | {pct(s.cer)} | {pct(s.deletions)} | {pct(s.insertions)} | {s.repeats} "
                f"| {s.empty} | {pct(s.punct_f1)} | {pct(s.end_punct_f1)} | {pct(s.case_acc)} | {pct(s.term_recall)} |"
            )
    return "\n".join(lines)


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    print(table(Path(sys.argv[1]), {Path(p).stem: read_hyps(Path(p)) for p in sys.argv[2:]}))
