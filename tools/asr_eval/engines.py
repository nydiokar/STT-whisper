"""Standalone runners for the two engines the Android app ships.

TinyASR is driven through its C API (ctypes on a cdylib built from the pinned revision).
Whisper is driven through the same five ONNX files the APK bundles, with the same greedy
decoder as WhisperEngine.kt, so that both engines are compared on the app's own weights.
"""

from __future__ import annotations

import ctypes as C
import json
import time
from collections.abc import Callable
from pathlib import Path

import numpy as np
import numpy.typing as npt
from pydantic import BaseModel, Field

SAMPLE_RATE: int = 16_000
Floats = npt.NDArray[np.float32]


class Word(BaseModel):
    text: str
    start: float
    end: float
    join: bool = False


class Event(BaseModel):
    """One event of tinyasr_session_push / tinyasr_session_finish."""

    type: str
    words: list[Word] = Field(default_factory=list)
    open: list[Word] = Field(default_factory=list)
    tail: list[Word] = Field(default_factory=list)
    at: float | None = None
    p: float | None = None


class Transcript(BaseModel):
    text: str
    seconds: float
    first_partial_audio_s: float | None = None
    first_commit_audio_s: float | None = None
    finish_s: float | None = None
    max_push_s: float | None = None
    events: list[Event] = Field(default_factory=list)


def join_words(words: list[Word]) -> str:
    out: str = ""
    for w in words:
        if out and not w.join and not out.endswith("\n") and not w.text.startswith("\n"):
            out += " "
        out += w.text
    return out


class TinyAsrError(RuntimeError):
    pass


class TinyAsr:
    def __init__(self, dll: Path, model: Path, vad: Path, threads: int = 1, para: Path | None = None) -> None:
        self.lib = C.CDLL(str(dll))
        self._declare()
        err = C.create_string_buffer(512)
        self.models = self.lib.tinyasr_load_file(str(model).encode(), str(vad).encode(), err, len(err))
        if not self.models:
            raise TinyAsrError(err.value.decode("utf-8", "replace"))
        if para is not None and self.lib.tinyasr_set_para_file(self.models, str(para).encode(), err, len(err)) != 1:
            raise TinyAsrError(err.value.decode("utf-8", "replace"))
        self.lib.tinyasr_set_threads(self.models, threads)

    def _declare(self) -> None:
        p, s, n, u32, f32 = C.c_void_p, C.c_char_p, C.c_size_t, C.c_uint32, C.c_float
        signatures: dict[str, tuple[object, list[object]]] = {
            "tinyasr_version": (u32, []),
            "tinyasr_load_file": (p, [s, s, s, n]),
            "tinyasr_set_para_file": (C.c_int, [p, s, s, n]),
            "tinyasr_free": (None, [p]),
            "tinyasr_chunk_ms": (u32, [p]),
            "tinyasr_lang_count": (u32, [p]),
            "tinyasr_lang": (s, [p, u32]),
            "tinyasr_set_threads": (None, [p, u32]),
            "tinyasr_session_new": (p, [p, s, p, u32, C.c_int, s, n]),
            "tinyasr_session_push": (s, [p, p, n]),
            "tinyasr_session_finish": (s, [p]),
            "tinyasr_session_lang": (s, [p]),
            "tinyasr_session_set_context": (None, [p, s, s, s, f32]),
            "tinyasr_session_free": (None, [p]),
            "tinyasr_file_new": (p, [p, s, u32, s, n]),
            "tinyasr_file_set_context": (None, [p, s, s, s, f32]),
            "tinyasr_file_push": (None, [p, p, n]),
            "tinyasr_file_finish": (None, [p]),
            "tinyasr_file_next": (s, [p]),
            "tinyasr_file_free": (None, [p]),
        }
        for name, (res, args) in signatures.items():
            fn = getattr(self.lib, name)
            fn.restype, fn.argtypes = res, args

    def version(self) -> int:
        return int(self.lib.tinyasr_version())

    def chunk_ms(self) -> int:
        return int(self.lib.tinyasr_chunk_ms(self.models))

    def languages(self) -> list[str]:
        count: int = self.lib.tinyasr_lang_count(self.models)
        return [self.lib.tinyasr_lang(self.models, i).decode() for i in range(count)]

    def transcribe_file(
        self, pcm: Floats, lang: str, beam: int = 0, context: str | None = None, context_score: float = 0.0
    ) -> Transcript:
        err = C.create_string_buffer(512)
        handle = self.lib.tinyasr_file_new(self.models, lang.encode(), beam, err, len(err))
        if not handle:
            raise TinyAsrError(err.value.decode("utf-8", "replace"))
        words: list[Word] = []

        def drain() -> None:
            while (raw := self.lib.tinyasr_file_next(handle)) is not None:
                words.extend(Word(**w) for w in json.loads(raw))

        t0: float = time.perf_counter()
        try:
            if context:
                self.lib.tinyasr_file_set_context(handle, context.encode(), None, None, context_score)
            for i in range(0, len(pcm), SAMPLE_RATE):
                part = np.ascontiguousarray(pcm[i : i + SAMPLE_RATE])
                self.lib.tinyasr_file_push(handle, part.ctypes.data, len(part))
                drain()
            self.lib.tinyasr_file_finish(handle)
            drain()
        finally:
            self.lib.tinyasr_file_free(handle)
        return Transcript(text=join_words(words), seconds=time.perf_counter() - t0)

    def stream(
        self,
        pcm: Floats,
        lang: str,
        beam: int = 0,
        low_cpu: bool = False,
        chunk: int = 1600,
        context: str | None = None,
        realtime: bool = False,
        keep_events: bool = False,
    ) -> Transcript:
        err = C.create_string_buffer(512)
        s = self.lib.tinyasr_session_new(self.models, lang.encode(), None, beam, int(low_cpu), err, len(err))
        if not s:
            raise TinyAsrError(err.value.decode("utf-8", "replace"))
        committed: list[Word] = []
        kept: list[Event] = []
        first_partial: float | None = None
        first_commit: float | None = None
        busy: float = 0.0
        max_push: float = 0.0
        try:
            if context:
                self.lib.tinyasr_session_set_context(s, context.encode(), None, None, 0.0)
            start: float = time.perf_counter()
            for i in range(0, len(pcm), chunk):
                part = np.ascontiguousarray(pcm[i : i + chunk])
                heard: float = (i + len(part)) / SAMPLE_RATE
                if realtime:
                    time.sleep(max(0.0, start + heard - time.perf_counter()))
                t0 = time.perf_counter()
                events = [Event(**e) for e in json.loads(self.lib.tinyasr_session_push(s, part.ctypes.data, len(part)))]
                took: float = time.perf_counter() - t0
                busy += took
                max_push = max(max_push, took)
                for e in events:
                    if e.type == "partial" and (e.open or e.tail) and first_partial is None:
                        first_partial = heard
                    if e.type == "commit" and first_commit is None:
                        first_commit = heard
                    committed = apply_event(committed, e)
                if keep_events:
                    kept.extend(events)
            t0 = time.perf_counter()
            events = [Event(**e) for e in json.loads(self.lib.tinyasr_session_finish(s))]
            finish: float = time.perf_counter() - t0
            for e in events:
                committed = apply_event(committed, e)
            if keep_events:
                kept.extend(events)
        finally:
            self.lib.tinyasr_session_free(s)
        return Transcript(
            text=join_words(committed),
            seconds=busy + finish,
            first_partial_audio_s=first_partial,
            first_commit_audio_s=first_commit,
            finish_s=finish,
            max_push_s=max_push,
            events=kept,
        )

    def close(self) -> None:
        if self.models:
            self.lib.tinyasr_free(self.models)
            self.models = None


def apply_event(committed: list[Word], event: Event) -> list[Word]:
    """commit appends, replace supersedes everything, partial / eou never touch final text."""
    if event.type == "commit":
        return committed + event.words
    if event.type == "replace":
        return event.words
    return committed


class WhisperOnnx:
    """Whisper small INT8, split encoder / decoder, exactly as WhisperEngine.kt runs it (CPU EP)."""

    SOT, TRANSCRIBE, NO_TIMESTAMPS, EOS = 50258, 50359, 50363, 50257
    LANG: dict[str, int] = {"en": 50259, "bg": 50292}
    LAYERS: int = 12

    def __init__(self, model_dir: Path, threads: int = 0) -> None:
        import onnxruntime as ort
        from onnxruntime_extensions import get_library_path

        def session(name: str) -> ort.InferenceSession:
            opt = ort.SessionOptions()
            opt.register_custom_ops_library(get_library_path())
            opt.enable_cpu_mem_arena = False
            opt.enable_mem_pattern = False
            opt.graph_optimization_level = ort.GraphOptimizationLevel.ORT_DISABLE_ALL
            opt.intra_op_num_threads = threads
            opt.log_severity_level = 3
            return ort.InferenceSession(str(model_dir / f"Whisper_{name}.onnx"), opt, providers=["CPUExecutionProvider"])

        self.init, self.encoder, self.cache, self.decoder, self.detok = (
            session(n) for n in ("initializer", "encoder", "cache_initializer", "decoder", "detokenizer")
        )
        self.present: list[str] = [o.name for o in self.decoder.get_outputs()]

    def transcribe(self, pcm: Floats, lang: str, on_text: Callable[[str], None] | None = None) -> Transcript:
        t0: float = time.perf_counter()
        mel = self.init.run(None, {"audio_pcm": pcm[None, :]})[0]
        hidden = self.encoder.run(None, {"input_features": mel})[0]
        cache = dict(zip([o.name for o in self.cache.get_outputs()], self.cache.run(None, {"encoder_hidden_states": hidden})))
        cross = {
            f"past_key_values.{i}.encoder.{k}": cache[f"present.{i}.encoder.{k}"] for i in range(self.LAYERS) for k in ("key", "value")
        }
        empty = np.zeros((1, self.LAYERS, 0, 64), dtype=np.float32)
        own = {f"past_key_values.{i}.decoder.{k}": empty for i in range(self.LAYERS) for k in ("key", "value")}
        prompt: list[int] = [self.SOT, self.LANG[lang], self.TRANSCRIBE, self.NO_TIMESTAMPS]
        limit: int = min(int(len(pcm) / SAMPLE_RATE * 30), 445)
        special: set[int] = {*prompt, self.EOS}
        tokens: list[int] = []
        current: int = -1
        step: int = 1
        # Same loop as WhisperEngine.runAutoregressiveDecoder, including its handling of prompt-step outputs.
        while step <= 4 or current != self.EOS:
            token = prompt[step - 1] if step <= 4 else current
            out = dict(zip(self.present, self.decoder.run(None, {"input_ids": np.array([[token]], np.int64), **own, **cross})))
            own = {f"past_key_values.{i}.decoder.{k}": out[f"present.{i}.decoder.{k}"] for i in range(self.LAYERS) for k in ("key", "value")}
            current = int(np.argmax(out["logits"][0, 0]))
            if current not in special:
                tokens.append(current)
            if step >= limit:
                break
            step += 1
        text: str = ""
        if tokens:
            text = str(self.detok.run(None, {"sequences": np.array([[tokens]], np.int32)})[0][0][0])
        return Transcript(text=correct_text(text), seconds=time.perf_counter() - t0)


def correct_text(text: str) -> str:
    """WhisperEngine.correctText."""
    import re

    out: str = re.sub(r"<\|[^>]*\|>\s*", "", text).strip()
    if len(out) >= 2:
        out = (out[0].upper() + out[1:]).replace("...", "")
    return out.strip()


def load_pcm(path: Path) -> Floats:
    """Any WAV / FLAC / raw app .pcm as 16 kHz mono float32."""
    import soundfile as sf
    from scipy.signal import resample_poly

    if path.suffix == ".pcm":
        return np.frombuffer(path.read_bytes(), np.int16).astype(np.float32) / 32768.0
    data, rate = sf.read(str(path), dtype="float32", always_2d=True)
    mono: Floats = data.mean(axis=1).astype(np.float32)
    if rate != SAMPLE_RATE:
        g: int = int(np.gcd(rate, SAMPLE_RATE))
        mono = resample_poly(mono, SAMPLE_RATE // g, rate // g).astype(np.float32)
    return mono
