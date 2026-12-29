"""Builds the evaluation corpus and its manifest under <workspace>/corpus (deterministic: fixed seed, pinned sources).

Real speech with human-verified references: FLEURS test (en_us, bg_bg).
Derived from it: long dictation (concatenated with pauses) and noisy speech (10 dB SNR pink noise).
Synthetic (Piper, local): technical dictation, everyday phrases that collide with text filters, mixed bg/en.
Non-speech: silence, noise, tones. Expected output: nothing.
"""

from __future__ import annotations

import csv
import random
import sys
from pathlib import Path

import numpy as np
from pydantic import BaseModel, Field

from engines import SAMPLE_RATE, Floats, load_pcm


class Item(BaseModel):
    id: str
    set: str
    lang: str
    path: str
    ref: str
    seconds: float
    terms: list[str] = Field(default_factory=list)


TECH: list[tuple[str, list[str]]] = [
    ("Open a pull request on GitHub and ask Claude to review the TypeScript changes.", ["GitHub", "Claude", "TypeScript"]),
    ("The Kubernetes cluster lost two nodes, so the Postgres replica fell behind.", ["Kubernetes", "Postgres"]),
    ("Run the Gradle build, then install the APK with ADB.", ["Gradle", "APK", "ADB"]),
    ("We should cache the API response in Redis and add a retry with exponential backoff.", ["API", "Redis", "exponential backoff"]),
    ("The Docker container crashes because the environment variable is missing.", ["Docker", "environment variable"]),
    ("Refactor the authentication middleware so it validates the JSON web token first.", ["authentication", "middleware", "JSON"]),
    ("Use a Python virtual environment and pin the dependencies in the lock file.", ["Python", "dependencies"]),
    ("The ONNX runtime falls back to the CPU when the NPU driver is not available.", ["ONNX", "CPU", "NPU"]),
    ("Check whether the webhook handler is idempotent before you enable retries.", ["webhook", "idempotent"]),
    ("Merge the feature branch into main and tag the release.", ["feature branch", "main"]),
    ("The React component renders twice because the hook has a missing dependency.", ["React", "component", "hook"]),
    ("Add an index on the user ID column to avoid a full table scan in PostgreSQL.", ["index", "PostgreSQL"]),
    ("Whisper hallucinates on silence, so keep the voice activity detector enabled.", ["Whisper", "hallucinates", "voice activity detector"]),
    ("Quantize the transformer to four bits and measure the word error rate.", ["Quantize", "transformer", "word error rate"]),
    ("The Kotlin coroutine is cancelled when the activity is destroyed.", ["Kotlin", "coroutine"]),
    ("Deploy the lambda function to AWS and check the CloudWatch logs.", ["lambda", "AWS", "CloudWatch"]),
    ("Solana transactions fail when the blockhash expires.", ["Solana", "blockhash"]),
    ("Write a unit test for the tokenizer and mock the HTTP client.", ["unit test", "tokenizer", "HTTP"]),
    ("Set the temperature to zero and limit the output to two thousand tokens.", ["temperature", "tokens"]),
    ("The Linux kernel killed the process because it ran out of memory.", ["Linux", "kernel"]),
]

# Ordinary dictation containing phrases the app's text rules act on.
EVERYDAY: list[str] = [
    "Thank you.",
    "Thank you for sending the report yesterday.",
    "Let's meet at the office at nine.",
    "Look at the second paragraph and tell me what you think.",
    "Welcome to the team, we are happy to have you.",
    "Check out the new restaurant near the station.",
    "I will call you back later, thanks.",
    "He was not at home when I arrived.",
    "The dot on the map marks our hotel.",
    "Send the invoice to john at gmail dot com.",
    "Please visit example dot com for details.",
    "In this video the speaker explains the plan.",
    "Yes.",
    "Can you pick up some milk on the way home?",
    "See you tomorrow morning.",
]

# (bg voice text, en voice text, bg voice text): switches language inside one utterance.
MIXED: list[tuple[str, str, str]] = [
    ("Трябва да направим", "a pull request", "преди края на деня."),
    ("Моля те, провери", "the deployment pipeline", "защото не работи."),
    ("Сървърът връща", "internal server error", "при всяка заявка."),
    ("Ще изпратя", "the meeting notes", "утре сутринта."),
    ("Колегата каза, че", "the code review", "е готов."),
    ("Нека да обсъдим", "the project roadmap", "на срещата в петък."),
]


def write(path: Path, pcm: Floats) -> None:
    import soundfile as sf

    path.parent.mkdir(parents=True, exist_ok=True)
    sf.write(str(path), np.clip(pcm, -1, 1), SAMPLE_RATE, subtype="PCM_16")


def pink(n: int, rng: np.random.Generator) -> Floats:
    spectrum = np.fft.rfft(rng.standard_normal(n))
    freq = np.arange(len(spectrum), dtype=np.float64)
    freq[0] = 1.0
    x = np.fft.irfft(spectrum / np.sqrt(freq), n)
    return (x / np.sqrt(np.mean(x**2))).astype(np.float32)


def gap(seconds: float, rng: np.random.Generator) -> Floats:
    """A pause with a quiet room-tone floor: digital zero never comes out of a microphone."""
    return pink(int(seconds * SAMPLE_RATE), rng) * 0.0008


def fleurs(root: Path, locale: str, lang: str, count: int) -> list[Item]:
    rows: dict[str, list[str]] = {}
    with (root / "fleurs" / locale / "test.tsv").open(encoding="utf-8", newline="") as f:
        for row in csv.reader(f, delimiter="\t", quoting=csv.QUOTE_NONE):
            rows.setdefault(row[0], row)
    picked = random.Random(7).sample(sorted(rows), count)
    return [
        Item(
            id=f"{lang}-{key}",
            set=f"fleurs_{lang}",
            lang=lang,
            path=f"fleurs/{locale}/test/{rows[key][1]}",
            ref=rows[key][2].strip(),
            seconds=int(rows[key][5]) / SAMPLE_RATE,
        )
        for key in picked
    ]


def piper(voices: Path, voice: str, text: str) -> Floats:
    from piper import PiperVoice
    from scipy.signal import resample_poly

    if voice not in LOADED:
        LOADED[voice] = PiperVoice.load(str(voices / f"{voice}.onnx"))
    chunks = list(LOADED[voice].synthesize(text))
    pcm = np.concatenate([c.audio_float_array for c in chunks]).astype(np.float32)
    rate: int = chunks[0].sample_rate
    g: int = int(np.gcd(rate, SAMPLE_RATE))
    return (resample_poly(pcm, SAMPLE_RATE // g, rate // g) * 0.7).astype(np.float32)


LOADED: dict[str, object] = {}
EN_VOICES: list[str] = ["en_US-lessac-medium", "en_US-ryan-medium", "en_GB-alan-medium"]
BG_VOICE: str = "bg_BG-dimitar-medium"


def main(workspace: Path) -> None:
    corpus, voices = workspace / "corpus", workspace / "voices"
    rng = np.random.default_rng(7)
    items: list[Item] = []

    def add(name: str, group: str, lang: str, pcm: Floats, ref: str, terms: list[str] | None = None) -> None:
        rel: str = f"derived/{group}/{name}.wav"
        write(corpus / rel, pcm)
        items.append(Item(id=f"{group}-{name}", set=group, lang=lang, path=rel, ref=ref, seconds=len(pcm) / SAMPLE_RATE, terms=terms or []))

    base: dict[str, list[Item]] = {"en": fleurs(corpus, "en_us", "en", 200), "bg": fleurs(corpus, "bg_bg", "bg", 200)}
    for group in base.values():
        items.extend(group)

    for lang, group in base.items():
        for k in range(3):
            parts: list[Floats] = [gap(0.4, rng)]
            refs: list[str] = []
            for it in group[k * 15 : k * 15 + 15]:
                parts += [load_pcm(corpus / it.path), gap(float(rng.uniform(0.3, 1.8)), rng)]
                refs.append(it.ref)
            add(f"{lang}{k}", f"long_{lang}", lang, np.concatenate(parts), " ".join(refs))

    for it in base["en"][100:150]:
        speech = load_pcm(corpus / it.path)
        noise = pink(len(speech), rng) * float(np.sqrt(np.mean(speech**2))) * 10 ** (-10 / 20)
        add(it.id, "noisy_en", "en", speech + noise, it.ref)

    pad = lambda x: np.concatenate([gap(0.4, rng), x, gap(0.4, rng)])  # noqa: E731
    for i, (text, terms) in enumerate(TECH):
        for v in EN_VOICES:
            add(f"{i:02d}-{v}", "tech_en", "en", pad(piper(voices, v, text)), text, terms)
    for i, text in enumerate(EVERYDAY):
        for v in EN_VOICES:
            add(f"{i:02d}-{v}", "everyday_en", "en", pad(piper(voices, v, text)), text)
    for i, (a, b, c) in enumerate(MIXED):
        sound = [piper(voices, BG_VOICE, a), gap(0.12, rng), piper(voices, EN_VOICES[1], b), gap(0.12, rng), piper(voices, BG_VOICE, c)]
        add(f"{i:02d}", "mixed", "bg", pad(np.concatenate(sound)), f"{a} {b} {c}", [b])

    n: int = 12 * SAMPLE_RATE
    t = np.arange(n) / SAMPLE_RATE
    silent: dict[str, Floats] = {
        "zero": np.zeros(n, np.float32),
        "room": pink(n, rng) * 0.0008,
        "fan": pink(n, rng) * 0.02,
        "loud_noise": pink(n, rng) * 0.1,
        "white": rng.standard_normal(n).astype(np.float32) * 0.03,
        "hum": (0.05 * np.sin(2 * np.pi * 50 * t) + 0.02 * np.sin(2 * np.pi * 150 * t)).astype(np.float32),
        "clicks": np.where(rng.random(n) < 0.0004, 0.6, 0.0).astype(np.float32),
        "melody": (0.15 * np.sin(2 * np.pi * np.repeat(rng.choice([262, 330, 392, 523], 24), n // 24) * t)).astype(np.float32),
    }
    for name, pcm in silent.items():
        add(name, "nonspeech", "en", pcm, "")

    with (corpus / "manifest.jsonl").open("w", encoding="utf-8", newline="\n") as f:
        f.writelines(it.model_dump_json() + "\n" for it in items)
    for group in dict.fromkeys(it.set for it in items):
        these = [it for it in items if it.set == group]
        print(f"{group:12} {len(these):4} items {sum(it.seconds for it in these) / 60:7.1f} min")


if __name__ == "__main__":
    main(Path(sys.argv[1]))
