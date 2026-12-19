"""Stemo — a self-hosted audio stem separator (vocals / drums / bass / other).

A small FastAPI app: upload a song, it separates it into stems with either the
built-in DSP engine (always available) or the optional Demucs neural engine,
and lets you preview and download each stem.
"""
from __future__ import annotations

import os
import io
import uuid
import time
import zipfile
import threading
import tempfile
import traceback
from dataclasses import dataclass, field
from typing import Dict, Optional

import numpy as np
from fastapi import FastAPI, UploadFile, File, Form, HTTPException
from fastapi.responses import HTMLResponse, FileResponse, StreamingResponse, JSONResponse
from fastapi.staticfiles import StaticFiles
from fastapi.middleware.cors import CORSMiddleware

from . import audio
from .engines import get_engine, STEMS, EngineUnavailable

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
WEB_DIR = os.path.join(ROOT, "web")
# Output must be writable; when frozen (PyInstaller) ROOT is a read-only temp dir,
# so fall back to the OS temp directory unless STEMO_OUT overrides it.
OUT_DIR = os.environ.get("STEMO_OUT")
if not OUT_DIR:
    _default = os.path.join(ROOT, "output")
    try:
        os.makedirs(_default, exist_ok=True)
        _probe = os.path.join(_default, ".w")
        with open(_probe, "w") as _f:
            _f.write("ok")
        os.remove(_probe)
        OUT_DIR = _default
    except OSError:
        OUT_DIR = os.path.join(tempfile.gettempdir(), "stemo_output")
os.makedirs(OUT_DIR, exist_ok=True)

MAX_UPLOAD_MB = 60
MAX_DURATION_S = 11 * 60  # guard against huge files on a CPU box

app = FastAPI(title="Stemo", docs_url=None, redoc_url=None)

# Allow the mobile app (and any web client) to call the API from any origin.
app.add_middleware(
    CORSMiddleware,
    allow_origins=["*"],
    allow_methods=["*"],
    allow_headers=["*"],
)


@dataclass
class Job:
    id: str
    engine: str
    filename: str
    mode: str = "4stem"              # 4stem | 2stem
    fmt: str = "auto"               # auto | mp3 | wav
    status: str = "queued"           # queued | running | done | error
    progress: float = 0.0
    message: str = "Queued"
    error: Optional[str] = None
    engine_used: Optional[str] = None
    stems: Dict[str, str] = field(default_factory=dict)  # name -> file path
    ext: str = "mp3"
    created: float = field(default_factory=time.time)


JOBS: Dict[str, Job] = {}
_LOCK = threading.Lock()
_MP3 = audio.have_mp3()


def _run_job(job: Job, src_path: str):
    try:
        job.status = "running"
        job.message = "Decoding audio"
        job.progress = 0.02
        mix = audio.decode(src_path)
        dur = audio.duration_seconds(mix)
        if dur > MAX_DURATION_S:
            raise RuntimeError(
                f"Track is {dur/60:.1f} min; the limit is {MAX_DURATION_S//60} min."
            )

        try:
            engine = get_engine(job.engine)
        except EngineUnavailable as e:
            if job.engine in ("ai", "demucs"):
                job.message = f"AI engine unavailable, using DSP. ({e})"
                engine = get_engine("dsp")
            else:
                raise
        job.engine_used = engine.name

        def cb(frac: float, msg: str):
            job.progress = max(0.02, min(0.98, float(frac)))
            job.message = msg

        stems = engine.separate(mix, audio.SR, cb)

        # Split mode: 2stem combines drums+bass+other into a single instrumental.
        if job.mode == "2stem":
            instrumental = stems["drums"] + stems["bass"] + stems["other"]
            stems = {"vocals": stems["vocals"], "instrumental": instrumental}
            names = ["vocals", "instrumental"]
        else:
            names = list(STEMS)

        # Output format: wav on request, otherwise mp3 when this ffmpeg can.
        if job.fmt == "wav":
            ext = "wav"
        elif job.fmt == "mp3":
            ext = "mp3" if _MP3 else "wav"
        else:
            ext = "mp3" if _MP3 else "wav"
        job.ext = ext
        job.message = "Encoding stems"
        for name in names:
            if name not in stems:
                continue
            out_path = os.path.join(OUT_DIR, f"{job.id}_{name}.{ext}")
            audio.encode(stems[name], out_path, sr=audio.SR, fmt=ext)
            job.stems[name] = out_path

        job.progress = 1.0
        job.status = "done"
        job.message = "Done"
    except Exception as e:  # noqa: BLE001
        job.status = "error"
        job.error = str(e)
        job.message = "Error"
        traceback.print_exc()
    finally:
        try:
            os.remove(src_path)
        except OSError:
            pass


@app.post("/api/jobs")
async def create_job(
    file: UploadFile = File(...),
    engine: str = Form("auto"),
    mode: str = Form("4stem"),
    fmt: str = Form("auto"),
):
    data = await file.read()
    size_mb = len(data) / 1e6
    if size_mb > MAX_UPLOAD_MB:
        raise HTTPException(413, f"File is {size_mb:.0f} MB; limit is {MAX_UPLOAD_MB} MB.")
    if not data:
        raise HTTPException(400, "Empty file.")

    mode = mode if mode in ("4stem", "2stem") else "4stem"
    fmt = fmt if fmt in ("auto", "mp3", "wav") else "auto"

    job_id = uuid.uuid4().hex[:12]
    suffix = os.path.splitext(file.filename or "")[1][:8] or ".bin"
    fd, src_path = tempfile.mkstemp(prefix=f"stemo_{job_id}_", suffix=suffix)
    with os.fdopen(fd, "wb") as f:
        f.write(data)

    job = Job(id=job_id, engine=engine, filename=file.filename or "audio", mode=mode, fmt=fmt)
    with _LOCK:
        JOBS[job_id] = job
    threading.Thread(target=_run_job, args=(job, src_path), daemon=True).start()
    return {"id": job_id}


@app.get("/api/jobs/{job_id}")
async def job_status(job_id: str):
    job = JOBS.get(job_id)
    if not job:
        raise HTTPException(404, "Unknown job.")
    return {
        "id": job.id,
        "status": job.status,
        "progress": round(job.progress, 3),
        "message": job.message,
        "error": job.error,
        "engine_requested": job.engine,
        "engine_used": job.engine_used,
        "filename": job.filename,
        "mode": job.mode,
        "ext": job.ext,
        "stems": list(job.stems.keys()),
    }


@app.get("/api/jobs/{job_id}/stems/{name}")
async def get_stem(job_id: str, name: str):
    job = JOBS.get(job_id)
    if not job or name not in job.stems:
        raise HTTPException(404, "Unknown stem.")
    path = job.stems[name]
    media = "audio/mpeg" if job.ext == "mp3" else "audio/wav"
    base = os.path.splitext(os.path.basename(job.filename))[0]
    return FileResponse(path, media_type=media, filename=f"{base}_{name}.{job.ext}")


@app.get("/api/jobs/{job_id}/zip")
async def get_zip(job_id: str):
    job = JOBS.get(job_id)
    if not job or job.status != "done":
        raise HTTPException(404, "Job not ready.")
    base = os.path.splitext(os.path.basename(job.filename))[0]
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w", zipfile.ZIP_STORED) as zf:
        for name, path in job.stems.items():
            zf.write(path, arcname=f"{base}_{name}.{job.ext}")
    buf.seek(0)
    headers = {"Content-Disposition": f'attachment; filename="{base}_stems.zip"'}
    return StreamingResponse(buf, media_type="application/zip", headers=headers)


@app.get("/api/health")
async def health():
    ai_ok, ai_msg = False, ""
    try:
        get_engine("ai")
        ai_ok = True
    except EngineUnavailable as e:
        ai_msg = str(e)
    except Exception as e:  # noqa: BLE001
        ai_msg = str(e)
    return {"mp3": _MP3, "ai_available": ai_ok, "ai_message": ai_msg, "stems": STEMS}


@app.get("/", response_class=HTMLResponse)
async def index():
    with open(os.path.join(WEB_DIR, "index.html"), encoding="utf-8") as f:
        return HTMLResponse(f.read())


app.mount("/static", StaticFiles(directory=WEB_DIR), name="static")
