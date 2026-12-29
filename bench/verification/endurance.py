"""Two-hour loopback-only HTTP endurance check. Start a fresh QA app before running."""

import collections
import concurrent.futures
import http.client
import json
import math
import os
import time

PORT = 18200
WORKERS = 4
PER_SECOND = 50
MINUTES = 120


def worker(index, start):
    conn = http.client.HTTPConnection("127.0.0.1", PORT, timeout=2)
    codes, latency = collections.Counter(), []
    for i in range(60 * PER_SECOND):
        target = start + (i + index / WORKERS) / PER_SECOND
        time.sleep(max(0, target - time.monotonic()))
        if time.monotonic() - target > 1:
            codes["missed"] += 1
            continue
        # A key recurs after 60 s. The 5-token bucket fully refills in 16.67 s.
        ip = f"198.{18 + index}.{i // 256}.{i % 256}"
        try:
            conn.request(
                "GET", "/api/alg/token-bucket", headers={"X-Forwarded-For": ip}
            )
            resp = conn.getresponse()
            resp.read()
            if resp.status == 200 and resp.getheader("X-RateLimit-Remaining") == "4":
                codes["enforced"] += 1
            else:
                codes[str(resp.status) + "_unexpected"] += 1
        except (OSError, http.client.HTTPException) as exc:
            codes[type(exc).__name__] += 1
            conn.close()
        latency.append((time.monotonic() - target) * 1000)
    conn.close()
    return codes, latency


def quota_probe(minute):
    conn = http.client.HTTPConnection("127.0.0.1", PORT, timeout=3)
    statuses = []
    try:
        for _ in range(6):
            conn.request(
                "GET", "/api/orders", headers={"X-Forwarded-For": f"192.0.2.{minute}"}
            )
            response = conn.getresponse()
            response.read()
            statuses.append(response.status)
    except (OSError, http.client.HTTPException):
        return False
    finally:
        conn.close()
    return statuses == [200] * 5 + [429]


if __name__ == "__main__":
    pid = int(os.environ["QA_PID"])
    started = time.monotonic()
    with concurrent.futures.ThreadPoolExecutor(WORKERS) as pool:
        for minute in range(1, MINUTES + 1):
            start = started + (minute - 1) * 60
            jobs = [pool.submit(worker, i, start) for i in range(WORKERS)]
            probe = quota_probe(minute)
            counts, times = collections.Counter(), []
            for j in jobs:
                c, t = j.result()
                counts.update(c)
                times.extend(t)
            times.sort()
            with open(f"/proc/{pid}/status") as f:
                rss = next(
                    int(line.split()[1]) for line in f if line.startswith("VmRSS:")
                )
            print(
                json.dumps(
                    {
                        "minute": minute,
                        "elapsed": round(time.monotonic() - started, 2),
                        "counts": counts,
                        "quota_probe": probe,
                        "rss_kib": rss,
                        "p99_ms": round(times[math.ceil(len(times) * 0.99) - 1], 3)
                        if times
                        else None,
                    }
                ),
                flush=True,
            )
