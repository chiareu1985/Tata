# Stemo server with the high-quality Demucs (AI) engine baked in.
FROM python:3.11-slim

RUN apt-get update \
 && apt-get install -y --no-install-recommends ffmpeg \
 && rm -rf /var/lib/apt/lists/*

WORKDIR /srv

COPY requirements.txt .
# torch + demucs provide the AI engine. We install torch from the default PyPI
# index so the image builds in any environment; on hosts that can reach
# download.pytorch.org you may swap in its smaller CPU-only wheel.
RUN pip install --no-cache-dir -r requirements.txt \
 && pip install --no-cache-dir torch demucs

# Pre-download the Demucs weights so the first request is fast and the
# container needs no network access at runtime.
RUN python -c "from demucs.pretrained import get_model; get_model('htdemucs')"

COPY app ./app
COPY web ./web

ENV PORT=8000
EXPOSE 8000
CMD ["sh", "-c", "python -m uvicorn app.main:app --host 0.0.0.0 --port ${PORT}"]
