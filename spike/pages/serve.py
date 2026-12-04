# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
"""Stand-in gateway for looking at the built pages: serves RenderPages' output and the module's
own page files at the gateway's paths, with stage.js added to every page (see stage.js).

Usage: python -I serve.py PAGES_DIR [port]      (binds 127.0.0.1 only; default port 18141)

  /system/cstrike/                the start page (start.html); signed: start-signed-in.html;
                                  empty: start-empty.html; controls; licenses
  /system/cstrike/play            client/web/play.html (xash.js is served empty: no engine runs)
  /system/cstrike/static/NAME     the module's static files
  /system/cstrike/client/NAME     client/web's files
  /system/cstrike/mp/matches      the sample matches; admin/state: no play password
"""
import http.server, json, os, sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(HERE))
PAGES = os.path.abspath(sys.argv[1])
PORT = int(sys.argv[2]) if len(sys.argv) > 2 else 18141
STATIC = os.path.join(ROOT, "ignition-module", "gateway", "src", "main", "resources", "static")
CLIENT = os.path.join(ROOT, "client", "web")
BASE = "/system/cstrike/"
ROUTES = {"": "start.html", "signed": "start-signed-in.html", "empty": "start-empty.html",
          "controls": "controls.html", "licenses": "licenses.html"}
MATCHES = {"server": "ready", "maxMatches": 4, "matches": [
    {"id": "a41c08e2f7d1", "map": "de_dust2", "players": 5, "maxPlayers": 12},
    {"id": "7be0c4419a2b", "map": "cs_office", "players": 6, "maxPlayers": 16},
    {"id": "c3d97e10b5a4", "map": "de_inferno", "players": 1, "maxPlayers": 12}]}


class Handler(http.server.BaseHTTPRequestHandler):
    def log_message(self, fmt, *args):
        pass

    def reply(self, code, body, ctype):
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(body)

    def file(self, path, ctype, stage=False):
        if not os.path.isfile(path):
            return self.reply(404, b"not found", "text/plain")
        with open(path, "rb") as f:
            body = f.read()
        if stage:
            body = body.replace(b"</body>", b'<script src="/stage.js"></script></body>')
        self.reply(200, body, ctype)

    def do_GET(self):
        path = self.path.split("?")[0]
        if path == "/stage.js":
            return self.file(os.path.join(HERE, "stage.js"), "text/javascript")
        if not path.startswith(BASE.rstrip("/")):
            return self.reply(404, b"not found", "text/plain")
        rel = path[len(BASE):] if path.startswith(BASE) else ""
        name = os.path.basename(rel)
        if rel in ROUTES:
            return self.file(os.path.join(PAGES, ROUTES[rel]), "text/html; charset=UTF-8", True)
        if rel == "play":
            return self.file(os.path.join(CLIENT, "play.html"), "text/html; charset=UTF-8", True)
        if rel.startswith("static/"):
            return self.file(os.path.join(STATIC, name), "text/javascript" if name.endswith(".js") else "image/png")
        if rel == "client/xash.js":
            return self.reply(200, b"// no engine here\n", "text/javascript")
        if rel.startswith("client/"):
            return self.file(os.path.join(CLIENT, name), "text/javascript")
        if rel == "mp/matches":
            return self.reply(200, json.dumps(MATCHES).encode(), "application/json")
        if rel == "admin/state":
            return self.reply(200, b'{"setupRequired":false,"admin":false,"playRequired":false,"playAllowed":true}', "application/json")
        self.reply(404, b"not found", "text/plain")

    def do_POST(self):
        self.reply(404, b'{"error":"Not on the stand-in."}', "application/json")


print(f"serving {PAGES} at http://127.0.0.1:{PORT}{BASE}", flush=True)
http.server.ThreadingHTTPServer.allow_reuse_address = False   # another server on the port: fail, not share it
http.server.ThreadingHTTPServer(("127.0.0.1", PORT), Handler).serve_forever()
