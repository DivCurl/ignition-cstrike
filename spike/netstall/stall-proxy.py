# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
#
# A TCP proxy in front of a gateway that stalls the match's WebSockets as a bad internet link
# does: at set times after each socket opens, nothing passes either way for a while (TCP holds the
# bytes; they all arrive, in order, when the stall ends). Everything else passes untouched.
# The browser's own TCP is real here, so the gateway's send queue fills as it does on a stalled line.
#
#   python -I stall-proxy.py LISTEN_PORT GATEWAY SCHEDULE [ONLY]
#   GATEWAY: a local port, or HOST:PORT (a gateway elsewhere, e.g. behind a reverse proxy)
#   e.g. python -I stall-proxy.py 18143 18092 30:12,90:25
#   SCHEDULE: comma-separated AT:SECONDS, each a stall of SECONDS starting AT seconds after a
#   match socket opens. ONLY (optional): stall only every ONLY-th match socket opened (1: all).
#   STALL_GLOBAL=1: the schedule counts from the proxy's start instead, and a stall holds every
#   match socket, those opened during it too (the link is down: reconnects get nowhere either).
# Prints a line per match socket and per stall.
import asyncio, os, sys, time

LISTEN = int(sys.argv[1])
THOST, _, TPORT = sys.argv[2].rpartition(':')
THOST, TARGET = THOST or '127.0.0.1', int(TPORT)
SCHEDULE = [tuple(float(x) for x in s.split(':')) for s in sys.argv[3].split(',') if s]
ONLY = int(sys.argv[4]) if len(sys.argv) > 4 else 1
GLOBAL = os.environ.get('STALL_GLOBAL') == '1'
count = 0
T0 = time.monotonic()
link = None   # the global gate (STALL_GLOBAL)


def log(msg):
    print('[%7.1f s] %s' % (time.monotonic() - T0, msg), flush=True)


class Gate:
    """Open or shut for both directions of one connection."""
    def __init__(self):
        self.open = asyncio.Event()
        self.open.set()


async def pipe(reader, writer, gate):
    try:
        while True:
            data = await reader.read(65536)
            if not data:
                break
            await gate.open.wait()   # stalled: hold what was read, and read no more
            writer.write(data)
            await writer.drain()
    except (ConnectionError, OSError):
        pass
    finally:
        try:
            writer.close()
        except Exception:
            pass


async def stalls(gate, n, closed):
    start = time.monotonic()
    for at, secs in SCHEDULE:
        delay = at - (time.monotonic() - start)
        if delay > 0:
            done, _ = await asyncio.wait([closed], timeout=delay)
            if done:
                return
        log('socket %d: stalled for %.0f s' % (n, secs))
        gate.open.clear()
        done, _ = await asyncio.wait([closed], timeout=secs)
        gate.open.set()
        if done:
            log('socket %d: closed during the stall' % n)
            return
        log('socket %d: flowing again' % n)


async def handle(creader, cwriter):
    global count
    head = b''
    try:
        while b'\r\n' not in head:
            chunk = await creader.read(4096)
            if not chunk:
                cwriter.close()
                return
            head += chunk
    except (ConnectionError, OSError):
        return
    try:
        greader, gwriter = await asyncio.open_connection(THOST, TARGET)
    except OSError:
        cwriter.close()
        return
    gate = Gate()
    tasks = []
    line = head.split(b'\r\n', 1)[0]
    if b'cstrike-ws' in line:
        count += 1
        n = count
        closed = asyncio.get_running_loop().create_future()
        if GLOBAL:
            gate = link
            log('socket %d opened%s' % (n, '' if link.open.is_set() else ' while the link is down'))
        else:
            stalled = SCHEDULE and (n - 1) % ONLY == 0
            log('socket %d opened%s' % (n, '' if stalled else ' (not stalled)'))
            if stalled:
                tasks.append(asyncio.ensure_future(stalls(gate, n, closed)))
    if GLOBAL and b'cstrike-ws' in line:
        await gate.open.wait()   # the handshake too waits for the link
    gwriter.write(head)
    a = asyncio.ensure_future(pipe(creader, gwriter, gate))
    b = asyncio.ensure_future(pipe(greader, cwriter, gate))
    await asyncio.wait([a, b], return_when=asyncio.FIRST_COMPLETED)
    if b'cstrike-ws' in line:
        if not closed.done():
            closed.set_result(True)
        log('socket %d closed' % n)
    for t in (a, b):
        t.cancel()
    for w in (gwriter, cwriter):
        try:
            w.close()
        except Exception:
            pass


async def outages():
    """STALL_GLOBAL: the link goes down at each scheduled time, for every match socket."""
    for at, secs in SCHEDULE:
        delay = at - (time.monotonic() - T0)
        if delay > 0:
            await asyncio.sleep(delay)
        log('link down for %.0f s' % secs)
        link.open.clear()
        await asyncio.sleep(secs)
        link.open.set()
        log('link up')


async def main():
    global link
    server = await asyncio.start_server(handle, '127.0.0.1', LISTEN)
    if GLOBAL:
        link = Gate()
        asyncio.ensure_future(outages())
    log('proxy 127.0.0.1:%d -> %s:%d, stalls %s, %s' % (LISTEN, THOST, TARGET, SCHEDULE,
        'the whole link (STALL_GLOBAL)' if GLOBAL else 'every %d match socket(s)' % ONLY))
    async with server:
        await server.serve_forever()

asyncio.run(main())
