"""Classic DSP source separation — no neural network, no downloads.

Pipeline (per channel, in the STFT domain):

  1. Harmonic / Percussive Source Separation (HPSS, Fitzgerald 2010) via
     median filtering splits the mix into a percussive part (-> drums) and a
     harmonic part (everything pitched).
  2. On the harmonic part we run a REPET-style separation (Rafii & Pardo 2013):
     the repeating spectral template (median over time) is the musical
     background; the non-repeating residual is the lead vocal.
  3. The harmonic background is split by frequency into bass (low band) and
     other (mid/high band) with a smooth crossover.

Everything uses soft (Wiener-style) masks so stems sum back to roughly the
original mix with few musical-noise artefacts. Quality is well below a trained
neural net, but it is fully self-contained and runs anywhere.
"""
from __future__ import annotations

from typing import Dict
import numpy as np
from scipy.signal import stft, istft
from scipy.ndimage import median_filter

from .base import SeparationEngine, STEMS

NFFT = 4096
HOP = 1024
EPS = 1e-10


class DspEngine(SeparationEngine):
    name = "dsp"
    quality = "classic DSP (fast, moderate quality, no model)"

    def separate(self, audio: np.ndarray, sr: int, progress) -> Dict[str, np.ndarray]:
        n = audio.shape[0]
        stems = {s: np.zeros((n, 2), dtype=np.float32) for s in STEMS}

        bass_cut, other_floor = _crossover(sr)

        for ch in range(2):
            base = 0.05 + ch * 0.47
            progress(base, f"Analysing channel {ch + 1}/2")
            x = audio[:, ch]
            Z = _stft(x)
            mag = np.abs(Z)

            progress(base + 0.08, f"Separating drums (channel {ch + 1})")
            m_harm, m_perc = _hpss_masks(mag)
            drums_Z = Z * m_perc
            harm_Z = Z * m_harm
            harm_mag = mag * m_harm

            progress(base + 0.22, f"Extracting vocals (channel {ch + 1})")
            m_voc, m_bg = _repet_masks(harm_mag)
            vocals_Z = harm_Z * m_voc
            music_Z = harm_Z * m_bg

            progress(base + 0.36, f"Splitting bass / other (channel {ch + 1})")
            bass_Z = music_Z * bass_cut[:, None]
            other_Z = music_Z * other_floor[:, None]

            stems["drums"][:, ch] = _istft(drums_Z, n)
            stems["vocals"][:, ch] = _istft(vocals_Z, n)
            stems["bass"][:, ch] = _istft(bass_Z, n)
            stems["other"][:, ch] = _istft(other_Z, n)

        progress(0.99, "Finalising")
        return stems


# --------------------------------------------------------------------------- #
# STFT helpers
# --------------------------------------------------------------------------- #
def _stft(x: np.ndarray) -> np.ndarray:
    _, _, Z = stft(
        x, nperseg=NFFT, noverlap=NFFT - HOP,
        window="hann", boundary="zeros", padded=True,
    )
    return Z


def _istft(Z: np.ndarray, length: int) -> np.ndarray:
    _, x = istft(
        Z, nperseg=NFFT, noverlap=NFFT - HOP,
        window="hann", boundary=True,
    )
    if x.shape[0] >= length:
        return x[:length].astype(np.float32)
    return np.pad(x, (0, length - x.shape[0])).astype(np.float32)


# --------------------------------------------------------------------------- #
# Masks
# --------------------------------------------------------------------------- #
def _hpss_masks(mag: np.ndarray, kernel: int = 31):
    """Harmonic vs percussive soft masks from median filtering."""
    harm = median_filter(mag, size=(1, kernel))   # smooth along time -> harmonic
    perc = median_filter(mag, size=(kernel, 1))    # smooth along freq -> percussive
    hp, pp = harm ** 2, perc ** 2
    denom = hp + pp + EPS
    return hp / denom, pp / denom


def _repet_masks(mag: np.ndarray):
    """Vocal (foreground) vs background soft masks, REPET-style.

    The per-frequency median over time is the repeating musical template; what
    rises above it is the non-repeating lead (vocals).
    """
    template = np.median(mag, axis=1, keepdims=True)
    background = np.minimum(mag, template)
    foreground = np.maximum(mag - background, 0.0)
    denom = foreground + background + EPS
    return foreground / denom, background / denom


def _crossover(sr: int, low_hz: float = 180.0, width_hz: float = 120.0):
    """Smooth low/high frequency split masks over the rfft bins used by STFT."""
    freqs = np.fft.rfftfreq(NFFT, d=1.0 / sr)
    # logistic crossover centred near low_hz (clip exponent to avoid overflow)
    z = np.clip((freqs - low_hz) / (width_hz / 4.0 + EPS), -60.0, 60.0)
    low = 1.0 / (1.0 + np.exp(z))
    high = 1.0 - low
    return low.astype(np.float32), high.astype(np.float32)
