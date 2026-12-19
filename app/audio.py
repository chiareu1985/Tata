"""Audio I/O helpers built on top of ffmpeg.

We deliberately avoid libsndfile / soundfile so the app has no system-level
audio dependencies beyond ffmpeg (which is already present). All decoding and
encoding goes through ffmpeg via subprocess pipes, and audio lives in memory as
float32 numpy arrays shaped (num_samples, num_channels).
"""
from __future__ import annotations

import os
import subprocess
import shutil
import numpy as np

SR = 44100  # internal working sample rate


def _ffmpeg() -> str:
    # A bundled build (e.g. the Windows .exe) points here to its own ffmpeg.
    env = os.environ.get("STEMO_FFMPEG")
    if env and os.path.exists(env):
        return env
    exe = shutil.which("ffmpeg")
    if not exe:
        raise RuntimeError("ffmpeg not found on PATH")
    return exe


def have_mp3() -> bool:
    """True if this ffmpeg build can encode mp3 (libmp3lame)."""
    try:
        out = subprocess.run(
            [_ffmpeg(), "-hide_banner", "-encoders"],
            capture_output=True, text=True, timeout=20,
        ).stdout
        return "libmp3lame" in out
    except Exception:
        return False


def decode(path: str, sr: int = SR) -> np.ndarray:
    """Decode any audio/video file to a float32 (N, 2) stereo array at `sr`."""
    cmd = [
        _ffmpeg(), "-hide_banner", "-loglevel", "error",
        "-i", path,
        "-f", "f32le", "-acodec", "pcm_f32le",
        "-ac", "2", "-ar", str(sr),
        "pipe:1",
    ]
    proc = subprocess.run(cmd, capture_output=True)
    if proc.returncode != 0:
        raise RuntimeError(
            "ffmpeg could not decode the file:\n" + proc.stderr.decode(errors="replace")[-2000:]
        )
    audio = np.frombuffer(proc.stdout, dtype="<f4")
    if audio.size == 0:
        raise RuntimeError("Decoded audio is empty (unsupported or silent file).")
    audio = audio.reshape(-1, 2).astype(np.float32)
    return audio


def encode(audio: np.ndarray, path: str, sr: int = SR, fmt: str = "mp3") -> None:
    """Encode a float32 (N, 2) array to `path` as mp3 or wav."""
    audio = np.clip(audio, -1.0, 1.0).astype("<f4")
    if audio.ndim == 1:
        audio = np.stack([audio, audio], axis=1)
    raw = audio.reshape(-1).tobytes()

    if fmt == "mp3":
        codec = ["-codec:a", "libmp3lame", "-qscale:a", "2"]
    else:
        codec = ["-codec:a", "pcm_s16le"]

    cmd = [
        _ffmpeg(), "-hide_banner", "-loglevel", "error", "-y",
        "-f", "f32le", "-ar", str(sr), "-ac", "2",
        "-i", "pipe:0",
        *codec,
        path,
    ]
    proc = subprocess.run(cmd, input=raw, capture_output=True)
    if proc.returncode != 0:
        raise RuntimeError(
            "ffmpeg could not encode the file:\n" + proc.stderr.decode(errors="replace")[-2000:]
        )


def duration_seconds(audio: np.ndarray, sr: int = SR) -> float:
    return audio.shape[0] / float(sr)
