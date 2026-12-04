# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
"""Screenshots of the built pages from serve.py, at the mockups' sizes (headless Chrome, full page
height where the mockup has it), to compare with media/mockups/pages' renders.

Usage: python -I shoot.py OUT_DIR [port]
Chrome's --screenshot and --dump-dom need no DevTools port.
"""
import os, re, subprocess, sys, tempfile

CHROME = "C:/Program Files/Google/Chrome/Application/chrome.exe"
OUT = os.path.abspath(sys.argv[1])
PORT = int(sys.argv[2]) if len(sys.argv) > 2 else 18141
BASE = f"http://127.0.0.1:{PORT}/system/cstrike/"

# (path, png, width, full height?)
ONLY = sys.argv[3:]   # optional: only these PNGs
JOBS = [
    ("", "1-start-1920.png", 1920, True),
    ("", "1-start-1280.png", 1280, True),
    ("signed", "2-start-signed-in-1920.png", 1920, False),
    ("?stage=join", "3-start-join-dialog-1920.png", 1920, False),
    ("play?match=a41c08e2f7d1&named=1&stage=play", "4-play-1920.png", 1920, False),
    ("play?match=a41c08e2f7d1&named=1&stage=play", "4-play-1280.png", 1280, False),
    ("play?match=a41c08e2f7d1&named=1&stage=lost", "5-play-connection-lost-1920.png", 1920, False),
    ("controls", "6-controls-1920.png", 1920, True),
    ("controls", "6-controls-1280.png", 1280, True),
    ("empty", "7-start-no-matches-1920.png", 1920, True),
    ("licenses", "8-licenses-1920.png", 1920, False),
    ("?stage=joinid", "9-start-join-by-id-1920.png", 1920, False),
    ("?stage=more", "10-start-more-settings-1920.png", 1920, False),
]


def chrome(profile, *args):
    return subprocess.run([CHROME, "--headless=new", "--disable-gpu", "--hide-scrollbars", "--no-first-run",
                           "--user-data-dir=" + profile, "--force-device-scale-factor=1", *args],
                          capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=60)


os.makedirs(OUT, exist_ok=True)
for path, png, width, full in JOBS:
    if ONLY and png not in ONLY:
        continue
    with tempfile.TemporaryDirectory() as profile:   # a fresh browser each: nothing kept between pages
        url = BASE + path
        height = 1080
        if full:
            dom = chrome(profile, f"--window-size={width},1080", "--virtual-time-budget=3000", "--dump-dom", url).stdout
            m = re.search(r'data-h="(\d+)"', dom)
            height = max(1080, int(m.group(1))) if m else 1080
        out = os.path.join(OUT, png)
        chrome(profile, f"--window-size={width},{height}", "--virtual-time-budget=3000", "--screenshot=" + out, url)
        print(png, width, "x", height, "ok" if os.path.exists(out) else "MISSING")
