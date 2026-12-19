"""Demucs neural-network engine (optional, high quality).

This engine only works if:
  * the `demucs` and `torch` packages are installed, and
  * the pretrained weights are available (downloaded on first use from
    dl.fbaipublicfiles.com, or already cached under ~/.cache/torch).

If any of that is missing it raises EngineUnavailable, and the app falls back
to the built-in DSP engine. We keep the dependency import lazy so the rest of
the app runs even when torch is not installed.
"""
from __future__ import annotations

from typing import Dict
import numpy as np

from .base import SeparationEngine, EngineUnavailable, STEMS


class DemucsEngine(SeparationEngine):
    name = "demucs"
    quality = "neural network (high quality, Moises-like)"

    def __init__(self, model_name: str = "htdemucs"):
        try:
            import torch  # noqa: F401
            from demucs.pretrained import get_model
            from demucs.apply import apply_model
        except Exception as e:  # ImportError or anything during import
            raise EngineUnavailable(
                "Demucs/torch not installed. Install with: pip install demucs"
            ) from e

        self._torch = __import__("torch")
        self._apply_model = apply_model
        try:
            self._model = get_model(model_name)
        except Exception as e:
            raise EngineUnavailable(
                "Demucs weights could not be loaded/downloaded. The weights host "
                "(dl.fbaipublicfiles.com) may be blocked by this environment. "
                f"Underlying error: {e}"
            ) from e
        self._model.eval()
        # demucs source order, e.g. ['drums', 'bass', 'other', 'vocals']
        self._sources = list(self._model.sources)

    def separate(self, audio: np.ndarray, sr: int, progress) -> Dict[str, np.ndarray]:
        torch = self._torch
        progress(0.1, "Loading mix into Demucs")

        # demucs expects (channels, samples) float32 tensor, batched.
        wav = torch.from_numpy(audio.T.copy()).float()
        ref = wav.mean(0)
        wav = (wav - ref.mean()) / (ref.std() + 1e-8)

        progress(0.2, "Running neural separation (this can take a while on CPU)")
        with torch.no_grad():
            est = self._apply_model(
                self._model, wav[None], device="cpu",
                split=True, overlap=0.25, progress=False,
            )[0]
        est = est * (ref.std() + 1e-8) + ref.mean()

        out: Dict[str, np.ndarray] = {}
        for i, src in enumerate(self._sources):
            arr = est[i].cpu().numpy().T.astype(np.float32)  # (N, 2)
            out[src] = arr

        # Ensure the four canonical stems exist.
        for s in STEMS:
            if s not in out:
                out[s] = np.zeros_like(audio)
        progress(0.99, "Finalising")
        return {s: out[s] for s in STEMS}
