# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
#
# The module behind a real reverse proxy: nginx (cstrike-test-nginx, host port 18146) in front of
# cstrike-test-proxy (18145), on the network cstrike-test-proxynet with two client containers
# (cstrike-test-client1 .21, client2 .22). For each nginx variant, with the proxy trusted and not:
# the address the gateway sees, forged X-Forwarded-For and X-Forwarded-Host, same-origin POSTs,
# the WebSocket's handshake; then lockouts per client and the connection log. Prints a line per
# check.
#
# Setup (Git Bash, from the repository; MSYS_NO_PATHCONV=1 for the docker cp):
#   docker network create --subnet 172.31.250.0/24 cstrike-test-proxynet
#   scripts/setup-ignition-container.sh cstrike-test-proxy --port 18145 -y
#   docker network connect --ip 172.31.250.5 cstrike-test-proxynet cstrike-test-proxy
#   docker run -d --name cstrike-test-nginx --network cstrike-test-proxynet --ip 172.31.250.10 -p 18146:80 nginx:1.27.5-alpine
#   for i in 1 2; do docker run -d --name cstrike-test-client$i --network cstrike-test-proxynet \
#     --ip 172.31.250.2$i python:3.13-alpine sleep infinity; docker cp spike/proxy/pc.py cstrike-test-client$i:/pc.py; done
#   docker create --name cstrike-test-haproxy --network cstrike-test-proxynet --ip 172.31.250.11 haproxy:3.0.5-alpine   (for --haproxy)
# Usage: python spike/proxy/proxytest.py [VARIANT...] [--no-lockouts] [--long] [--haproxy]   (the lockouts hold 5 minutes)
# --long: a long forged X-Forwarded-For and a long User-Agent through nginx; --haproxy: the forged
# X-Forwarded-For through HAProxy, which adds a line of its own rather than append to the client's
# (the script copies haproxy.cfg.in in and starts it).
# Another gateway than cstrike-test-proxy on 18145: CS_PROXY_GATEWAY and CS_PROXY_PORT (its host port).
# Afterwards: docker rm -f cstrike-test-nginx cstrike-test-haproxy cstrike-test-client1 cstrike-test-client2 cstrike-test-proxy;
# docker network rm cstrike-test-proxynet
import json, os, re, secrets, subprocess, sys, tempfile, time

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import pc  # noqa: E402

ADMIN_PW = "proxy-test-pw"
PLAY_PW = "play-proxy-123"
NGINX_IP, C1, C2 = "172.31.250.10", "172.31.250.21", "172.31.250.22"
GW = os.environ.get("CS_PROXY_GATEWAY", "cstrike-test-proxy")   # the gateway's container
GP = os.environ.get("CS_PROXY_PORT", "18145")                  # and its host port
HG = "http://127.0.0.1:%s/system/cstrike/" % GP     # the host, straight to the gateway
HN = "http://127.0.0.1:18146/system/cstrike/"      # the host, through nginx
CN = "http://cstrike-test-nginx/system/cstrike/"   # a client container, through nginx
CG = "http://%s:8088/system/cstrike/" % GW             # a client container, straight to the gateway
ORIGIN_HN, ORIGIN_CN = "http://127.0.0.1:18146", "http://cstrike-test-nginx"
VARIANTS = {
    "default": "",
    "xfh": "        proxy_set_header X-Forwarded-Host $host;",
    "host": "        proxy_set_header Host $host;",
    "http_host": "        proxy_set_header Host $http_host;",
    "host_xfh": "        proxy_set_header Host $host;\n        proxy_set_header X-Forwarded-Host $http_host;",
    "recommended": "        proxy_set_header Host $http_host;\n        proxy_set_header X-Forwarded-Host $http_host;",
}
results = []
fails = 0


def env(*a):
    return dict(os.environ, MSYS_NO_PATHCONV="1")


def run(where, reqs):
    if where == "host":
        return [pc.one(r) for r in reqs]
    out = subprocess.run(["docker", "exec", where, "python", "-I", "/pc.py", json.dumps(reqs)],
                         capture_output=True, text=True, env=env())
    if out.returncode != 0:
        raise RuntimeError(out.stderr)
    return json.loads(out.stdout)


def req(where, m, u, h=None, d=None):
    return run(where, [{"m": m, "u": u, "h": h or {}, "d": d}])[0]


def record(variant, trust, what, got, want):
    global fails
    ok = want is None or got == want
    if not ok:
        fails += 1
    results.append((variant, trust, what, got, want, ok))
    print("%-4s %-9s %-7s %-58s %s%s" % ("ok" if ok else "FAIL", variant, trust, what, got,
                                        "" if want is None or ok else "  (expected %s)" % want), flush=True)


def nginx(variant):
    conf = open(os.path.join(HERE, "nginx.conf.in")).read().replace("VARIANT_LINES", VARIANTS[variant]).replace("GATEWAY", GW)
    path = os.path.join(tempfile.gettempdir(), "cstrike-proxy-default.conf")
    open(path, "w", newline="\n").write(conf)
    subprocess.run(["docker", "cp", path, "cstrike-test-nginx:/etc/nginx/conf.d/default.conf"], check=True, env=env())
    subprocess.run(["docker", "exec", "cstrike-test-nginx", "nginx", "-s", "reload"], check=True, capture_output=True, env=env())
    time.sleep(1.5)


# The admin, straight to the gateway
logs = subprocess.run(["docker", "logs", GW], capture_output=True, text=True, env=env())
codes = re.findall(r"setup code for the master password[^:]*: ([A-Z0-9-]+)", logs.stdout + logs.stderr)
r = req("host", "POST", HG + "admin/setup", d="code=%s&password=%s" % (codes[-1] if codes else "", ADMIN_PW))
if "csadmin" not in r["c"]:
    r = req("host", "POST", HG + "admin/login", d="password=" + ADMIN_PW)
ADMIN = r["c"]["csadmin"]
AC = {"Cookie": "csadmin=" + ADMIN}
st = json.loads(req("host", "GET", HG + "admin/state", AC)["b"])


def trust(on):
    r = req("host", "POST", HG + "connections/settings", AC, "keepDays=30&proxies=" + (NGINX_IP if on else ""))
    assert r["s"] == 200, r


def play(required):
    r = req("host", "POST", HG + "admin/settings", AC, "storeMb=%s&totalMb=%s&playRequired=%s&playPassword=%s"
            % (st["storeMb"], st["totalMb"], "true" if required else "false", PLAY_PW if required else ""))
    assert r["s"] == 200, r


def passes(variant, on, port80):
    """Whether a same-origin request through nginx should pass in this setup. A host without a port
    is the default port (80 here), never another."""
    if variant in ("http_host", "recommended"):
        return True
    if variant == "host":
        return port80             # $host drops the port: the default port alone, trusted or not
    if variant == "host_xfh":
        return port80 or on       # X-Forwarded-Host ($http_host, port and all) from a trusted proxy
    if variant == "xfh":
        return on and port80      # Host rewritten; X-Forwarded-Host ($host, no port) from a trusted proxy
    return False                  # default: Host rewritten, nothing else


def you(where, base, extra=None):
    r = req(where, "GET", base + "connections/state", dict(AC, **(extra or {})))
    j = json.loads(r["b"])
    return j["you"] + (" via " + j["via"] if j["via"] else "")


# A match kept running for the tickets (the admin's, straight to the gateway)
me = secrets.token_hex(16)
r = req("host", "POST", HG + "mp/create", {"Cookie": "csplayer=%s; csadmin=%s" % (me, ADMIN), "Origin": "http://127.0.0.1:" + GP},
        "map=de_dust2&bots=0&name=Proxy&persistent=1")
for _ in range(60):
    if r["s"] == 200:
        break
    time.sleep(2)
    r = req("host", "POST", HG + "mp/create", {"Cookie": "csplayer=%s; csadmin=%s" % (me, ADMIN), "Origin": "http://127.0.0.1:" + GP},
            "map=de_dust2&bots=0&name=Proxy&persistent=1")
MATCH = json.loads(r["b"])["id"]
print("match", MATCH, flush=True)

only = [a for a in sys.argv[1:] if not a.startswith("--")] or list(VARIANTS)
for variant in only:
    nginx(variant)
    for on in (False, True):
        t = "trusted" if on else "not"
        trust(on)
        # The address the gateway sees
        record(variant, t, "address: client1 via nginx", you("cstrike-test-client1", CN), C1 + " via " + NGINX_IP if on else NGINX_IP)
        record(variant, t, "address: client1 via nginx, XFF 203.0.113.9 forged",
               you("cstrike-test-client1", CN, {"X-Forwarded-For": "203.0.113.9"}), C1 + " via " + NGINX_IP if on else NGINX_IP)
        record(variant, t, "address: client1 straight, XFF forged", you("cstrike-test-client1", CG, {"X-Forwarded-For": "203.0.113.9"}), C1)
        record(variant, t, "address: the host via nginx", you("host", HN), None)
        # Same-origin POSTs: the page's origin is where the browser addressed nginx
        pid = secrets.token_hex(16)
        ck = {"Cookie": "csplayer=" + pid}
        on18146, on80 = passes(variant, on, False), passes(variant, on, True)
        record(variant, t, "POST signout, Origin 127.0.0.1:18146",
               req("host", "POST", HN + "player/signout", dict(ck, Origin=ORIGIN_HN), "")["s"], None if on18146 else 403)
        record(variant, t, "POST mp/ticket, Origin 127.0.0.1:18146 (404: passed)",
               req("host", "POST", HN + "mp/ticket", dict(ck, Origin=ORIGIN_HN), "id=none&name=Px")["s"], 404 if on18146 else 403)
        record(variant, t, "POST mp/ticket, client1, Origin cstrike-test-nginx (port 80)",
               req("cstrike-test-client1", "POST", CN + "mp/ticket", dict(ck, Origin=ORIGIN_CN), "id=none&name=Px")["s"], 404 if on80 else 403)
        record(variant, t, "POST signout, Origin evil.example", req("host", "POST", HN + "player/signout",
               dict(ck, Origin="http://evil.example"), "")["s"], 403)
        record(variant, t, "POST mp/ticket, Origin evil + forged X-Forwarded-Host", req("host", "POST", HN + "mp/ticket",
               dict(ck, **{"Origin": "http://evil.example", "X-Forwarded-Host": "evil.example"}), "id=none&name=Px")["s"], None)
        # The WebSocket, through nginx
        tk = req("host", "POST", HN + "mp/ticket", dict(ck, Origin=ORIGIN_HN), "id=%s&name=Px" % MATCH)
        ticket = json.loads(tk["b"]).get("ticket", "none") if tk["s"] == 200 else "none"
        record(variant, t, "WebSocket handshake, Origin 127.0.0.1:18146 (ticket %s)" % ("yes" if ticket != "none" else "no"),
               req("host", "WS", "ws://127.0.0.1:18146/system/cstrike-ws?ticket=" + ticket, {"Origin": ORIGIN_HN})["s"],
               (101 if ticket != "none" else None) if on18146 else 403)
        record(variant, t, "WebSocket handshake, Origin evil.example",
               req("host", "WS", "ws://127.0.0.1:18146/system/cstrike-ws?ticket=x", {"Origin": "http://evil.example"})["s"], 403)

# Long headers: a forged X-Forwarded-For past 4 KB can't hide the proxy's own entry, and a long
# User-Agent costs the gateway no more than a short one
if "--long" in sys.argv:
    nginx("recommended")
    trust(True)
    forged = ", ".join(["203.0.113.9"] * 400) + ", 203.0.113.77"
    record("long", "trusted", "address: client1 via nginx, 5 KB XFF forged",
           you("cstrike-test-client1", CN, {"X-Forwarded-For": forged}), C1 + " via " + NGINX_IP)

    def timed(ua, n=10):
        t0 = time.time()
        codes = {req("host", "GET", HN, {"User-Agent": ua})["s"] for _ in range(n)}
        return codes, (time.time() - t0) * 1000 / n

    timed("warm-up/1.0", 3)
    short_codes, short_ms = timed("Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/142.0.0.0 Safari/537.36")
    long_codes, long_ms = timed("Mozilla/5.0 x Version/" + "1" * 7000 + "x")
    record("long", "trusted", "GET start page via nginx, 7,000-digit User-Agent", sorted(long_codes), [200])
    print("     long User-Agent %.0f ms a request, a short one %.0f ms" % (long_ms, short_ms))
    record("long", "trusted", "7,000-digit User-Agent costs under 50 ms more", long_ms < short_ms + 50, True)
    trust(False)

# HAProxy's option forwardfor adds a line of its own after the client's: a long forged first line
# must not push it out
if "--haproxy" in sys.argv:
    HAPROXY_IP = "172.31.250.11"
    CH = "http://cstrike-test-haproxy/system/cstrike/"
    conf = open(os.path.join(HERE, "haproxy.cfg.in")).read().replace("GATEWAY", GW)
    path = os.path.join(tempfile.gettempdir(), "cstrike-proxy-haproxy.cfg")
    open(path, "w", newline="\n").write(conf)
    subprocess.run(["docker", "cp", path, "cstrike-test-haproxy:/usr/local/etc/haproxy/haproxy.cfg"], check=True, env=env())
    subprocess.run(["docker", "restart", "cstrike-test-haproxy"], check=True, capture_output=True, env=env())
    time.sleep(2)
    r = req("host", "POST", HG + "connections/settings", AC, "keepDays=30&proxies=" + HAPROXY_IP)
    assert r["s"] == 200, r
    record("haproxy", "trusted", "address: client1 via HAProxy", you("cstrike-test-client1", CH), C1 + " via " + HAPROXY_IP)
    record("haproxy", "trusted", "address: client1 via HAProxy, XFF forged",
           you("cstrike-test-client1", CH, {"X-Forwarded-For": "203.0.113.77"}), C1 + " via " + HAPROXY_IP)
    forged = ", ".join(["203.0.113.9"] * 400) + ", 203.0.113.77"
    record("haproxy", "trusted", "address: client1 via HAProxy, 5 KB XFF forged",
           you("cstrike-test-client1", CH, {"X-Forwarded-For": forged}), C1 + " via " + HAPROXY_IP)
    trust(False)

# Lockouts per client: the play password, five wrong guesses from client1 through nginx
if "--no-lockouts" not in sys.argv:
    nginx("http_host")
    for on in (True, False):
        t = "trusted" if on else "not"
        trust(on)
        play(True)
        codes = [req("cstrike-test-client1", "POST", CN + "auth", d="password=wrong-%d-guess" % i)["s"] for i in range(5)]
        record("lockout", t, "client1: five wrong play passwords", ",".join(map(str, codes)), "401,401,401,401,401")
        record("lockout", t, "client1: a sixth guess", req("cstrike-test-client1", "POST", CN + "auth", d="password=sixth-guess")["s"], 429)
        record("lockout", t, "client2 through nginx: the right password",
               req("cstrike-test-client2", "POST", CN + "auth", d="password=" + PLAY_PW)["s"], 200 if on else 429)
        if on:   # client1 is locked out by its own address: forging X-Forwarded-For straight to the gateway doesn't help
            record("lockout", t, "client1 straight, XFF forged: the right password",
                   req("cstrike-test-client1", "POST", CG + "auth", {"X-Forwarded-For": "198.51.100.7"}, "password=" + PLAY_PW)["s"], 429)
            record("lockout", t, "client1 via nginx, XFF forged: the right password",
                   req("cstrike-test-client1", "POST", CN + "auth", {"X-Forwarded-For": "198.51.100.7"}, "password=" + PLAY_PW)["s"], 429)
        play(False)
    # The connection log: a visit from client2 through nginx (trusted) is logged with its address
    trust(True)
    pid = secrets.token_hex(16)
    req("cstrike-test-client2", "GET", CN + "admin/state", {"Cookie": "csplayer=" + pid})
    rows = json.loads(req("host", "GET", HG + "connections/list?address=" + C2 + "&limit=5", AC)["b"])["rows"]
    record("log", "trusted", "connection log: client2's visit", rows[0]["addr"] + " via " + rows[0]["via"] if rows else "none",
           C2 + " via " + NGINX_IP)

req("host", "POST", HG + "mp/end", {"Cookie": "csplayer=%s; csadmin=%s" % (me, ADMIN), "Origin": "http://127.0.0.1:" + GP}, "id=" + MATCH)
print("failed", fails)
sys.exit(1 if fails else 0)
