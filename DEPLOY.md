# Running the Stemo server (AI quality)

The Android app sends your song to a **Stemo server**, which runs the Demucs
neural network and sends back the stems. You need that server running somewhere
the phone can reach, then type its address into the app.

Pick whichever fits you:

---

## Option A — on your own computer, same Wi‑Fi (easiest, free, no account)

Best if you have a laptop/PC and just want it working at home. The phone and the
computer must be on the same Wi‑Fi.

### With Docker (one command)
```bash
# in the project folder (where the Dockerfile is)
docker build -t stemo .
docker run -p 8000:8000 stemo
```

### Or without Docker (Python 3.10/3.11)
```bash
pip install -r requirements.txt
pip install demucs torch        # the AI engine
python -m uvicorn app.main:app --host 0.0.0.0 --port 8000
```

Then find your computer's local IP:
- **Windows:** `ipconfig` → "IPv4 Address" (e.g. `192.168.1.23`)
- **macOS/Linux:** `ipconfig getifaddr en0` or `hostname -I`

In the app's **Server address** field, enter:  `http://192.168.1.23:8000`
(use your actual IP). Pick a song → **Separate**.

> First run downloads the Demucs model (~80 MB) once. CPU separation of a
> 3‑minute song takes roughly 1–4 minutes depending on the machine.

---

## Option B — in the cloud (reachable from anywhere)

Deploy the included `Dockerfile` to any container host. Free/cheap options that
build straight from a Git repo or a Dockerfile:

- **Render** (render.com) — "New → Web Service → Docker". A `render.yaml` is
  included. Use an instance with ≥2 GB RAM (Demucs needs memory).
- **Railway**, **Fly.io**, **Google Cloud Run**, or any VPS with Docker.

After it deploys you get a public URL like `https://stemo-xxxx.onrender.com` —
put that in the app's **Server address** field. HTTPS works out of the box.

> Demucs on a small CPU instance is slow but works. For snappy separation use an
> instance with more CPU, or a GPU host.

---

## Option C — offline mode (no server, basic quality)

Tick **"Process offline on this phone"** in the app. This uses the built-in DSP
engine — lower quality than the AI server, but needs no server and no internet.

---

## Notes

- The app allows plain `http://` so Option A works on a local network. For public
  servers prefer `https://`.
- Upload limit is 60 MB / ~11 min per track (change in `app/main.py`).
- The server also serves a web UI at its root URL, so you can use it from a
  browser too — no app required.
