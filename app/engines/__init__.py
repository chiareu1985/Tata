from .base import STEMS, SeparationEngine, EngineUnavailable
from .dsp import DspEngine

__all__ = ["STEMS", "SeparationEngine", "EngineUnavailable", "DspEngine", "get_engine"]


def get_engine(name: str):
    """Return an engine instance by name.

    "ai" / "demucs" tries Demucs and raises EngineUnavailable if it can't run.
    "dsp" / "auto" (or anything else) uses the always-available DSP engine.
    """
    name = (name or "auto").lower()
    if name in ("ai", "demucs"):
        from .demucs_engine import DemucsEngine
        return DemucsEngine()
    return DspEngine()
