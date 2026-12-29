# Evaluation evidence

The raw output of each engine, behind the numbers in the [main README](../../README.md) and
[TINYASR.md](../android/TINYASR.md). Measured 2026-12-29 and 2026-12-30.

| Files | What they are |
|---|---|
| [manifest.jsonl](manifest.jsonl) | The 575 recordings: id, set, language, reference text, length |
| [app/](app) | Text produced through the Android app's pipeline (emulator): Whisper, TinyASR, TinyASR with personal words |
| [standalone/](standalone) | Text produced by each engine alone on a PC, without the app |
| [phone/](phone) | A mid-range Samsung phone, 60 recordings at speaking speed: text, wait after stop, CPU time, memory |
| [bench.jsonl](bench.jsonl) | PC speed and memory by thread count |

Each line of an output file is one recording. `raw` is the engine's text, `text` what the app would type,
`finalMs` the wait after stop, `cpuMs` the CPU time.

## Check the numbers yourself

From `tools/asr_eval`, with [uv](https://docs.astral.sh/uv/):

    uv sync

    uv run python score.py ../../docs/evals ../../docs/evals/app/app_whisper.jsonl ../../docs/evals/app/app_tinyasr.jsonl

    uv run python phone_summary.py ../../docs/evals/phone

`score.py` prints word and character error rates, punctuation and letter case for each set.

## The recordings

The audio is not stored here. `fleurs_*`, `long_*` and `noisy_*` come from [FLEURS](https://huggingface.co/datasets/google/fleurs)
(CC BY 4.0), with human-verified reference texts; long recordings are joined sentences, noisy ones have pink noise at
10 dB. `tech_en`, `everyday_en` and `mixed` are synthetic voices: good for comparing engines on the same audio, not for
predicting your own error rate. `tools/asr_eval/build_corpus.py` rebuilds the set.
