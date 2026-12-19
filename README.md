# Stemo — self-hosted audio stem separator

Split any song into **vocals / drums / bass / other**, preview each stem in the
browser, and download them individually or as a zip. It's a small, open,
self-hosted alternative to tools like Moises — built entirely from
open-source parts, with nothing proprietary and no audio ever leaving your
server.

![UI](docs/ui.png)

## Two engines

| Engine | Quality | Needs | Notes |
|--------|---------|-------|-------|
| **DSP** (built-in) | moderate | nothing — just `numpy`/`scipy`/`ffmpeg` | Always works. HPSS + REPET + frequency split. Fast (~a few seconds per minute of audio). |
| **AI (Demucs)** | high, Moises-like | `torch` + `demucs` + weights download | Optional. Much cleaner separation; slower on CPU. |

The app **auto-falls back** to DSP if the AI engine isn't installed or its
weights can't be downloaded, so it's never dead.

## How the DSP engine works

Per channel, in the STFT domain:

1. **HPSS** (Harmonic/Percussive Source Separation, Fitzgerald 2010) via median
   filtering → percussive part becomes **drums**.
2. **REPET** (Rafii & Pardo 2013) on the harmonic part: the repeating spectral
   template is the musical background; the non-repeating residual is the lead
   **vocals**.
3. The harmonic background is split by frequency into **bass** (low band) and
   **other** (mid/high) with a smooth crossover.

All masks are soft (Wiener-style), so the stems add back up to the original mix.

## Quick start

```bash
pip install -r requirements.txt
./run.sh                      # or: python3 -m uvicorn app.main:app --host 0.0.0.0 --port 8000
# open http://localhost:8000
```

### Enable the high-quality AI engine (optional)

```bash
pip install demucs torch
```

On first use Demucs downloads its pretrained weights from
`dl.fbaipublicfiles.com`. If your environment blocks that host, the app keeps
working with the DSP engine.

## Project layout

```
app/
  main.py              FastAPI server (upload, background jobs, downloads)
  audio.py             ffmpeg-based decode/encode (float32 numpy, no libsndfile)
  engines/
    base.py            engine interface + canonical stem list
    dsp.py             classic DSP separator (no model, no network)
    demucs_engine.py   optional neural engine
web/                   single-page UI (vanilla HTML/CSS/JS)
```

## API

| Method | Path | Purpose |
|--------|------|---------|
| POST | `/api/jobs` | upload (`file`, `engine`) → `{id}` |
| GET  | `/api/jobs/{id}` | status + progress + stem list |
| GET  | `/api/jobs/{id}/stems/{name}` | download one stem |
| GET  | `/api/jobs/{id}/zip` | download all stems as zip |
| GET  | `/api/health` | engine availability |

## Limits & notes

- Upload limit 60 MB, track limit ~11 min (CPU-friendly defaults; change in `app/main.py`).
- Stems are encoded to MP3 when ffmpeg has `libmp3lame`, otherwise WAV.
- Output files live in `output/` keyed by job id; clean it periodically.

## Android app (on-device, offline)

`android/` is a native Android app (Kotlin) that runs the same DSP separation
**entirely on the phone** — no server, no network, no model download. It decodes
audio with `MediaCodec`, reimplements the STFT/HPSS/REPET pipeline in pure
Kotlin (`Dsp.kt`, `Fft.kt`), and writes the four stems as WAV files you can play
and share.

```bash
cd android
./gradlew :app:assembleDebug          # -> app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:testDebugUnitTest      # validates the DSP engine on the JVM
```

- minSdk 24 (Android 7.0+), targetSdk 34.
- Audio is decimated to ~22 kHz internally for speed/memory; tracks capped at 5 min.
- Install the debug APK by enabling "install unknown apps" for your file manager.

## License / legal

Uses only open-source techniques and (optionally) the open-source Demucs model.
It does not include, decompile, or depend on any proprietary application.
