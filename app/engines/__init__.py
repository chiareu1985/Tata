from .base import STEMS, SeparationEngine, EngineUnavailable
from .dsp import DspEngine

__all__ = ["STEMS", "SeparationEngine", "EngineUnavailable", "DspEngine", "get_engine"]


def get_engine(name: str):
    """Return an engine instance by name.

    "ai" / "demucs" tries Demucs and raises EngineUnavailable if it can't run.
    "auto" prefers Demucs (high quality) and falls back to DSP when it can't run.
    "dsp" uses the always-available classic DSP engine.
    """
    name = (name or "auto").lower()
    if name in ("ai", "demucs"):
        from .demucs_engine import DemucsEngine
        return DemucsEngine()
    if name == "auto":
        try:
            from .demucs_engine import DemucsEngine
            return DemucsEngine()
        except EngineUnavailable:
            return DspEngine()
    return DspEngine()
