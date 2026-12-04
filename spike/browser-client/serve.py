# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
"""M0.2 stand-in for the gateway: serves the test site and keeps each player's saves and settings.

Usage: python -I serve.py <site dir> <store dir> [port]      (binds 127.0.0.1 only)

Store API (the gateway's servlet will offer the same):
  GET    /store/PLAYER/            JSON {path: {"size": n, "hash": "..."}} of the player's files
  GET    /store/PLAYER/PATH        a file
  PUT    /store/PLAYER/PATH        write a file (body = contents)
  DELETE /store/PLAYER/PATH        remove a file
PLAYER is the browser's random id; PATH is relative to the game's writable folder (save/x.sav,
config.cfg). Every store request is logged with its size, so tests can count uploads.
"""
import hashlib, http.server, json, os, re, sys, time

SITE, STORE = os.path.abspath(sys.argv[1]), os.path.abspath(sys.argv[2])
PORT = int(sys.argv[3]) if len(sys.argv) > 3 else 8091
PLAYER = re.compile(r"^[A-Za-z0-9-]{8,64}$")
PATH = re.compile(r"^[A-Za-z0-9_.-]+(/[A-Za-z0-9_.-]+){0,3}$")
MAX_FILE = 16 * 1024 * 1024


def fnv(data):
    h = 0x811C9DC5
    for b in data:
        h = ((h ^ b) * 0x01000193) & 0xFFFFFFFF
    return f"{h:08x}"


class Handler(http.server.SimpleHTTPRequestHandler):
    extensions_map = {**http.server.SimpleHTTPRequestHandler.extensions_map, ".wasm": "application/wasm"}

    def __init__(self, *a, **kw):
        super().__init__(*a, directory=SITE, **kw)

    def log_message(self, fmt, *args):
        if self.path.startswith("/store/"):
            sys.stderr.write(f"{time.strftime('%H:%M:%S')} {fmt % args}\n")

    def store_target(self):
        m = re.match(r"^/store/([^/]+)/(.*)$", self.path.split("?")[0])
        if not m or not PLAYER.match(m.group(1)):
            self.send_error(400, "bad player id")
            return None, None
        root = os.path.join(STORE, m.group(1))
        rel = m.group(2)
        if rel and (not PATH.match(rel) or ".." in rel):
            self.send_error(400, "bad path")
            return None, None
        return root, rel

    def reply(self, code, body=b"", ctype="application/octet-stream"):
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        if not self.path.startswith("/store/"):
            return super().do_GET()
        root, rel = self.store_target()
        if root is None:
            return
        if rel == "":
            files = {}
            for dp, _, fs in os.walk(root):
                for f in fs:
                    p = os.path.join(dp, f)
                    data = open(p, "rb").read()
                    files[os.path.relpath(p, root).replace(os.sep, "/")] = {"size": len(data), "hash": fnv(data)}
            return self.reply(200, json.dumps(files).encode(), "application/json")
        p = os.path.join(root, rel)
        if not os.path.isfile(p):
            return self.send_error(404)
        self.reply(200, open(p, "rb").read())

    def do_PUT(self):
        root, rel = self.store_target()
        if root is None or not rel:
            return
        n = int(self.headers.get("Content-Length", "0"))
        if n > MAX_FILE:
            return self.send_error(413)
        data = self.rfile.read(n)
        p = os.path.join(root, rel)
        os.makedirs(os.path.dirname(p), exist_ok=True)
        tmp = p + ".part"
        with open(tmp, "wb") as f:
            f.write(data)
        os.replace(tmp, p)
        self.reply(204)

    def do_DELETE(self):
        root, rel = self.store_target()
        if root is None or not rel:
            return
        p = os.path.join(root, rel)
        if os.path.isfile(p):
            os.remove(p)
        self.reply(204)


os.makedirs(STORE, exist_ok=True)
print(f"serving {SITE} on http://127.0.0.1:{PORT}/, store in {STORE}", flush=True)
class Server(http.server.ThreadingHTTPServer):
    # several test pages at once each open about ten downloads; the default backlog of 5 refuses some
    request_queue_size = 128
    daemon_threads = True


Server(("127.0.0.1", PORT), Handler).serve_forever()
