import collections
import json
import os
import socket
import struct
import subprocess as sp
import sys
import threading
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from common import http


class Fabric:
    def __init__(self, mode):
        self.mode = mode
        self.socks = {}
        self.cut = set()
        self.drops = collections.Counter()
        self.procs = []
        self.locks = {}

    def boot(self, node):
        sock, guest = socket.socketpair()
        self.socks[node] = sock
        self.locks[node] = threading.Lock()
        app = node < 11
        forwards = (
            [(18210 + node, 8080)]
            if app
            else [(18300 + node, 6379)]
            if self.mode != "cluster"
            else [(18300 + node, 7001), (18400 + node, 7002)]
        )
        user = "user,id=client,restrict=on" + "".join(
            f",hostfwd=tcp:127.0.0.1:{host}-10.0.2.15:{guest}"
            for host, guest in forwards
        )
        args = [
            "qemu-system-x86_64",
            "-nodefaults",
            "-no-reboot",
            "-display",
            "none",
            "-serial",
            "stdio",
            "-accel",
            "kvm",
            "-cpu",
            "host",
            "-m",
            "536M" if app else "220M",
            "-smp",
            "2" if app else "1",
            "-kernel",
            os.environ["VM_KERNEL"],
            "-initrd",
            ("afs" if app else "rfs") + ".cpio.zst",
            "-append",
            f"console=ttyS0 rootfstype=ramfs quiet panic=1 net.ifnames=0 host={node} mode={self.mode} random.trust_cpu=on",
            "-netdev",
            "socket,id=lab,fd=" + str(guest.fileno()),
            "-device",
            f"virtio-net-pci,netdev=lab,mac=52:54:00:00:01:{node:02x},romfile=",
            "-netdev",
            user,
            "-device",
            f"virtio-net-pci,netdev=client,mac=52:54:00:00:02:{node:02x},romfile=",
        ]
        with open(f"{self.mode}-{node}.log", "wb") as out:
            self.procs.append(
                sp.Popen(
                    args,
                    pass_fds=(guest.fileno(),),
                    stdout=out,
                    stderr=sp.STDOUT,
                    stdin=sp.DEVNULL,
                )
            )
        guest.close()
        threading.Thread(target=self.route, args=(node,), daemon=True).start()

    def route(self, node):
        try:
            with self.socks[node].makefile("rb") as fd:
                while head := fd.read(4):
                    frame = fd.read(struct.unpack("!I", head)[0])
                    if not frame:
                        return
                    for other, dest in list(self.socks.items()):
                        if other == node or (frame[0] & 1 == 0 and frame[5] != other):
                            continue
                        if (node, other) in self.cut:
                            self.drops[node, other] += 1
                            continue
                        with self.locks[other]:
                            dest.sendall(head + frame)
        except OSError:
            pass

    def isolate(self, n, others, both=True):
        self.cut = {(n, i) for i in others}
        if both:
            self.cut.update((i, n) for i in others)

    def close(self):
        for p in self.procs:
            if p.poll() is None:
                p.terminate()
        for p in self.procs:
            try:
                p.wait(3)
            except sp.TimeoutExpired:
                p.kill()
                p.wait()
        for sock in self.socks.values():
            sock.close()


def cli(port, *args):
    with socket.create_connection(("127.0.0.1", port), timeout=3) as s:
        s.sendall((" ".join(args) + "\r\n").encode())
        f = s.makefile("rb")
        line = f.readline().strip()
        return (
            f.read(int(line[1:])).decode() if line.startswith(b"$") else line.decode()
        )


def wait(f, seconds=40):
    t = time.monotonic()
    while time.monotonic() - t < seconds:
        try:
            if f():
                return round(time.monotonic() - t, 3)
        except (OSError, ValueError):
            pass
        time.sleep(0.2)
    raise TimeoutError(f)


def health(p):
    return json.loads(http(p, "/actuator/health")[2])["components"]["trafficControl"][
        "details"
    ]


if __name__ == "__main__":
    lab = Fabric("single")
    try:
        lab.boot(11)
        print("redis", wait(lambda: cli(18311, "PING") == "+PONG", 10))
        lab.boot(1)
        print("app", wait(lambda: health(18211)["circuitBreaker"] == "CLOSED", 25))
        print(http(18211, "/api/orders")[1].get("X-RateLimit-Limit"))
    finally:
        lab.close()
