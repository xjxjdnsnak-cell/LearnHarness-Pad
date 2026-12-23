"""Private stdin/stdout adapter. All network messages use authenticated iroh streams."""
import asyncio
import json
import secrets
import struct
import sys
import threading
import zlib

import iroh

LIMIT = 8 * 1024 * 1024


def emit(**msg):
    print(json.dumps(msg, separators=(",", ":")), flush=True)


async def main():
    cfg = json.loads(sys.stdin.readline())
    ep = await iroh.Endpoint.bind(iroh.EndpointOptions(
        secret_key=bytes.fromhex(cfg["key"]), alpns=[b"lh-pad/iroh-1"]))
    connections = {}
    done = asyncio.Event()
    loop = asyncio.get_running_loop()

    async def accept(inc):
        cid = secrets.token_hex(12)
        conn = None
        try:
            conn = await asyncio.wait_for((await inc.accept()).connect(), 10)
            peer = conn.remote_id().to_bytes().hex()
            stream = await asyncio.wait_for(conn.accept_bi(), 12)
            send, recv = stream.send(), stream.recv()
            queue = asyncio.Queue(32)

            async def writer():
                while True:
                    packet = await queue.get()
                    if packet is None:
                        return
                    raw = json.dumps(packet, ensure_ascii=False, separators=(",", ":")).encode()
                    data = zlib.compress(raw, 1)
                    await send.write_all(struct.pack(">I", len(data)) + data)

            async def reader():
                initial = True
                while True:
                    hdr = await asyncio.wait_for(recv.read_exact(4), 10 if initial else 60)
                    n = int.from_bytes(hdr, "big")
                    limit = 2048 if initial else LIMIT
                    if not 0 < n <= limit:
                        return
                    data = await asyncio.wait_for(recv.read_exact(n), 10 if initial else 60)
                    unpack = zlib.decompressobj()
                    raw = unpack.decompress(data, limit + 1)
                    if len(raw) > limit or not unpack.eof:
                        return
                    packet = json.loads(raw)
                    if not isinstance(packet, dict):
                        return
                    path = next((p for p in conn.paths() if p.is_selected), None)
                    route = "unknown" if path is None else "relay" if path.is_relay else (
                        "ipv6" if path.remote_addr.count(":") > 1 else "ipv4")
                    emit(cid=cid, peer=peer, route=route, packet=packet)
                    if initial:
                        await asyncio.wait_for(authorized.wait(), 125)
                        initial = False

            authorized = asyncio.Event()
            connections[cid] = (queue, authorized)
            tasks = [asyncio.create_task(fn()) for fn in (reader, writer)]
            await asyncio.wait(tasks, return_when=asyncio.FIRST_COMPLETED)
            for task in tasks:
                task.cancel()
            await asyncio.gather(*tasks, return_exceptions=True)
        except Exception:
            pass
        finally:
            if connections.pop(cid, None):
                emit(cid=cid, closed=True)
            if conn:
                conn.close(0, b"")

    async def listen():
        while True:
            inc = await ep.accept_next()
            if not inc:
                return
            if len(connections) >= 4:
                await inc.refuse()
            else:
                asyncio.create_task(accept(inc))

    def dispatch(line):
        msg = json.loads(line)
        item = connections.get(msg["cid"])
        if item:
            q, auth = item
            if msg.get("authorize"):
                auth.set()
            if not q.full():
                q.put_nowait(msg.get("packet"))

    def stdin():
        for line in sys.stdin:
            loop.call_soon_threadsafe(dispatch, line)
        loop.call_soon_threadsafe(done.set)

    threading.Thread(target=stdin, daemon=True).start()
    listener = asyncio.create_task(listen())
    try:
        try:
            await asyncio.wait_for(ep.online(), 9)
        except asyncio.TimeoutError:
            pass
        emit(ticket=str(iroh.EndpointTicket.from_addr(ep.addr())))
        await done.wait()
    finally:
        listener.cancel()
        await ep.close()


asyncio.run(main())
