import time

from vms import Fabric, cli, health, http, wait

a, b = 18211, 18212


def check(p, path, ip="192.0.2.55"):
    start = time.monotonic()
    r, h, _ = http(p, "/api/" + path, ip)
    return (r, h.get("X-RateLimit-Remaining"), int(1000 * (time.monotonic() - start)))


def update(p, ver):
    return http(
        p,
        "/trafficcontrol/admin/policies/sync-test",
        method="PUT",
        body={
            "key": "IP",
            "rules": [
                {
                    "id": "r1",
                    "algorithm": "FIXED_WINDOW",
                    "requests": ver + 5,
                    "window": "1m",
                }
            ],
        },
        etag=f'"{ver}"',
    )[0]


def recovered(p):
    return (
        check(p, "resilience/closed", "192.0.2.178")[1] is not None
        and health(p)["circuitBreaker"] == "CLOSED"
    )


def standalone():
    lab = Fabric("single")
    try:
        lab.boot(11)
        wait(lambda: cli(18311, "PING") == "+PONG")
        for i in [1, 2]:
            lab.boot(i)
            wait(lambda i=i: health(18210 + i)["circuitBreaker"] == "CLOSED")
        quota = [check(p, "orders")[:2] for p in [a, b] * 3]
        print("shared before partition", quota)
        assert quota == [(200, str(i)) for i in range(4, -1, -1)] + [(429, "0")]
        for ver, edges in enumerate([[(1, 11), (11, 1)], [(11, 1)], [(1, 11)]], 1):
            lab.cut = set(edges)
            start = time.monotonic()
            ip = "192.0.2." + str(ver)
            results = [
                check(a, "resilience/" + x, ip)
                for x in ["open", "closed", "closed", "open"]
            ]
            print(
                "cut", edges, "open closed closed open", results, "breaker", health(a)
            )
            assert [x[:2] for x in results] == [
                (200, None),
                (503, None),
                (503, None),
                (200, None),
            ]
            ok = [check(b, "orders", ip)[0] for _ in range(6)]
            assert ok == [200] * 5 + [429], ok
            assert update(b, ver) == (201 if ver == 1 else 200)
            time.sleep(3)
            assert health(a)["policyVersion"] == ver
            assert health(b)["policyVersion"] == ver + 1
            print(
                "isolated %0.2fs; healthy peer still enforced 5/6; versions"
                % (time.monotonic() - start),
                ver,
                ver + 1,
            )
            lab.cut.clear()
            print("enforcement recovered in", wait(lambda: recovered(a)), "s")
            print(
                "additional policy catchup seconds",
                wait(lambda ver=ver: health(a)["policyVersion"] == ver + 1),
            )
            print("healed", health(a), "shared quota", check(a, "orders", ip))
            assert check(a, "orders", ip)[0] == 429
        print("dropped frames", lab.drops)
    finally:
        lab.close()


if __name__ == "__main__":
    standalone()
