"""Desktop entry point for Stemo.

Runs the Stemo server locally and opens the web UI in the default browser, so the
whole thing works as a self-contained desktop app with no server setup. When
frozen with PyInstaller it also wires up the bundled ffmpeg and Demucs weights.
"""
from __future__ import annotations

import os
import sys
import socket
import threading
import webbrowser


def _resource(*parts: str) -> str:
    base = getattr(sys, "_MEIPASS", os.path.dirname(os.path.abspath(__file__)))
    return os.path.join(base, *parts)


def _setup_bundled_paths() -> None:
    # Bundled ffmpeg (Windows: bin/ffmpeg.exe, otherwise bin/ffmpeg).
    for name in ("ffmpeg.exe", "ffmpeg"):
        cand = _resource("bin", name)
        if os.path.exists(cand):
            os.environ.setdefault("STEMO_FFMPEG", cand)
            break
    # Bundled Demucs weights live under a packaged torch hub cache.
    torch_home = _resource("torch_home")
    if os.path.isdir(torch_home):
        os.environ.setdefault("TORCH_HOME", torch_home)


def _free_port(preferred: int = 8000) -> int:
    for p in (preferred, 8001, 8080, 0):
        try:
            s = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
            s.bind(("127.0.0.1", p))
            port = s.getsockname()[1]
            s.close()
            return port
        except OSError:
            continue
    return preferred


def main() -> None:
    _setup_bundled_paths()
    # Import after env is set so the app picks up ffmpeg/weights paths.
    import uvicorn
    from app.main import app

    port = _free_port(8000)
    url = f"http://127.0.0.1:{port}"
    print("=" * 56)
    print(f"  Stemo is running at {url}")
    print("  Your browser should open automatically.")
    print("  Keep this window open while you use Stemo.")
    print("=" * 56)
    threading.Timer(1.5, lambda: webbrowser.open(url)).start()
    uvicorn.run(app, host="127.0.0.1", port=port, log_level="warning")


if __name__ == "__main__":
    main()
