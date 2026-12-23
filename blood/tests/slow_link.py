"""A bad network between two devices: slow_link.py LISTEN TARGET BYTES_PER_SECOND DELAY_MS

SIGUSR1 kills it the way Wi-Fi does: open connections go silent without closing, and new ones
aren't answered for 5 seconds.
"""
import asyncio, signal, socket, sys, time

listen, target, rate, delay = sys.argv[1], sys.argv[2], int(sys.argv[3]), int(sys.argv[4]) / 1000
era, dead_until = 0, 0.0


def die():
    global era, dead_until
    era, dead_until = era + 1, time.monotonic() + 5


async def carry(reader, writer, born, line):
    late = asyncio.Queue()

    async def deliver():
        while (item := await late.get()) is not None:
            await asyncio.sleep(max(0, item[0] - time.monotonic()))
            if born != era:
                await asyncio.sleep(3600)
            writer.write(item[1])
            await writer.drain()
        writer.close()

    task = asyncio.create_task(deliver())
    while data := await reader.read(8192):
        # Everything going one way shares the same line.
        line[0] = max(line[0], time.monotonic()) + len(data) / rate
        await asyncio.sleep(max(0, line[0] - time.monotonic()))
        late.put_nowait((time.monotonic() + delay, data))
    late.put_nowait(None)
    await task


up, down = [0.0], [0.0]


async def serve(reader, writer):
    while time.monotonic() < dead_until:
        await asyncio.sleep(0.1)
    born = era
    try:
        there = socket.socket()
        there.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, 32768)
        there.setblocking(False)
        await asyncio.get_running_loop().sock_connect(there, (target.split(":")[0], int(target.split(":")[1])))
        r, w = await asyncio.open_connection(sock=there, limit=16384)
        await asyncio.gather(carry(reader, w, born, up), carry(r, writer, born, down))
    except OSError:
        writer.close()


async def main():
    s = socket.socket()
    s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    s.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, 32768)
    s.bind((listen.split(":")[0], int(listen.split(":")[1])))
    asyncio.get_running_loop().add_signal_handler(signal.SIGUSR1, die)
    await (await asyncio.start_server(serve, sock=s, limit=16384)).serve_forever()


asyncio.run(main())
