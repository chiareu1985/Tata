"""Common definitions for separation engines."""
from __future__ import annotations

from typing import Callable, Dict
import numpy as np

# Canonical stem order (same four stems Moises-style tools expose).
STEMS = ["vocals", "drums", "bass", "other"]

# A progress callback receives (fraction 0..1, human message).
ProgressCb = Callable[[float, str], None]


class EngineUnavailable(RuntimeError):
    """Raised when an engine cannot run in the current environment."""


class SeparationEngine:
    name = "base"
    quality = "n/a"

    def separate(self, audio: np.ndarray, sr: int, progress: ProgressCb) -> Dict[str, np.ndarray]:
        """Split a float32 (N, 2) mix into a dict {stem_name: (N, 2) array}."""
        raise NotImplementedError
