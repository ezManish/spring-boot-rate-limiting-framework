import binascii
import collections
import hashlib
import time

from partition import a, check
from vms import Fabric, cli, health, wait

lab = Fabric("cluster")


def nodes(i):
    return [v.split() for v in cli(18300 + i, "CLUSTER", "NODES").splitlines()]


def slot(ip):
    return (
        binascii.crc_hqx(hashlib.sha256(ip.encode()).hexdigest()[:16].encode(), 0)
        % 16384
    )


def owner(s):
    return next(
        (
            v[1]
            for v in nodes(12)
            if "master" in v[2]
            and "fail" not in v[2]
            and any(
                int(span.split("-")[0]) <= s <= int(span.split("-")[-1])
                for span in v[8:]
            )
        ),
        None,
    )


try:
    for i in [11, 12, 13]:
        lab.boot(i)
    for i in [11, 12, 13]:
        wait(
            lambda i=i: (
                all(
                    k in cli(18300 + i, "CLUSTER", "INFO")
                    for k in ("cluster_slots_ok:16384", "cluster_state:ok")
                )
                and sum("slave" in v[2] for v in nodes(i)) == 3
            )
        )
        print("redis host", i, cli(18300 + i, "PING"))
    print("initial cluster", nodes(12))
    s = next(
        int(v[8].split("-")[0])
        for v in nodes(12)
        if "master" in v[2] and v[1].startswith("10.44.1.11:")
    )
    ips = ["192.0.2." + str(i) for i in range(1, 240)]
    ips = [ip for ip in ips if s <= slot(ip) < s + 5000]
    lab.boot(1)
    wait(lambda: health(a)["circuitBreaker"] == "CLOSED")
    before = [check(a, "resilience/closed", ips[0])[:2] for _ in range(4)]
    print("before split", before)
    assert before == [(200, "2"), (200, "1"), (200, "0"), (429, "0")]
    time.sleep(0.3)
    print("old primary", owner(s))
    lab.isolate(11, [1, 12, 13])
    t = time.monotonic()
    samples = []
    for ip in ips[1:]:
        res = check(a, "resilience/closed", ip)
        samples.append(res)
        if len(samples) > 1 and res[0] == 200 and res[1] == "2":
            break
        time.sleep(0.4)
    print(
        "partition lasted",
        round(time.monotonic() - t, 3),
        "s; fail_closed samples",
        collections.Counter((r, h) for r, h, _ in samples),
    )
    print(
        "majority promoted",
        owner(s),
        "minority state",
        cli(18311, "CLUSTER", "INFO").splitlines()[0],
    )
    assert not owner(s).startswith("10.44.1.11:")
    assert "cluster_state:fail" in cli(18311, "CLUSTER", "INFO")
    assert all((r == 200 and h == "2") or r == 503 for r, h, _ in samples)
    assert samples[-1][:2] == (200, "2") and any(r == 503 for r, h, d in samples)
    retained = check(a, "resilience/closed", ips[0])
    print("retained quota", retained)
    assert time.monotonic() - t < 19 and retained[:2] == (429, "0")
    lab.cut.clear()
    for i in [11, 12, 13]:
        wait(
            lambda i=i: (
                all(
                    k in cli(18300 + i, "CLUSTER", "INFO")
                    for k in ("cluster_slots_ok:16384", "cluster_state:ok")
                )
                and sum("slave" in v[2] for v in nodes(i)) == 3
            )
        )
        print("healed", i, cli(18300 + i, "CLUSTER", "INFO").splitlines()[:5])
    print("final", health(a), "dropped frames", lab.drops)
finally:
    lab.close()
