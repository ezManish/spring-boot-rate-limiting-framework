import contextlib
import hashlib
import json
import os
import pathlib
import subprocess as sp
import sys
import time

from common import cmd, http, status


def mem():
    return (
        int(
            next(
                l for l in open("/proc/meminfo") if l.startswith("MemAvailable")
            ).split()[1]
        )
        // 1024
    )


ROOT = pathlib.Path.cwd() / "results"
base = int(os.getenv("QA_PORT", "18501"))
heap = int(os.getenv("QA_HEAP_MB", "150"))
collector = os.getenv("QA_GC", "Serial")
processors = int(os.getenv("QA_PROCESSORS", "3"))
virtual = os.getenv("QA_VIRTUAL_THREADS", "true").lower()
if virtual not in {"true", "false"}:
    raise SystemExit("invalid QA_VIRTUAL_THREADS")
if collector not in {"Serial", "Parallel", "G1"} or not 1 <= processors <= 64:
    raise SystemExit("invalid QA_GC or QA_PROCESSORS")
if base not in (18501, 18511) or not 128 <= heap <= 512:
    raise SystemExit("invalid port or heap")
redis_port = "16382" if base == 18511 else "16381"
container = "tc-perf-capacity" + ("-serial" if base == 18511 else "")
plan = sys.argv[1:]
if not plan or set(plan) - {"local1", "redis1", "redis3", "redis5", "redis3-soak"}:
    raise SystemExit("choose local1 redis1 redis3 redis5 redis3-soak")


@contextlib.contextmanager
def boot(port, profile, ns):
    if mem() < 420:
        raise RuntimeError("insufficient free memory for additional JVM")
    args = [
        "java",
        f"-Xmx{heap}m",
        f"-Xlog:gc:file={profile}-{port}-{ns}.gc:time:filecount=2,filesize=4m",
        "-Xss512k",
        f"-XX:ActiveProcessorCount={processors}",
        "-XX:MaxDirectMemorySize=44m",
        f"-XX:+Use{collector}GC",
        "-jar",
        os.environ["QA_JAR"],
        "--server.address=127.0.0.1",
        "--server.port=" + str(port),
        "--spring.profiles.active=" + profile,
        f"--spring.threads.virtual.enabled={virtual}",
        "--logging.level.io.github.ezmanish.trafficcontrol=WARN",
        f"--trafficcontrol.redis.url=redis://127.0.0.1:{redis_port}",
        "--trafficcontrol.redis.namespace=" + ns,
        "--trafficcontrol.local.max-keys=90000",
    ]
    with open(f"{profile}-{port}-{ns}.log", "w") as log:
        p = sp.Popen(args, stdout=log, stderr=sp.STDOUT)
        try:
            for _ in range(100):
                if p.poll() is not None:
                    raise RuntimeError("JVM failed " + str(port))
                try:
                    if status(port, "/actuator/health") == 200:
                        break
                except OSError:
                    pass
                time.sleep(0.25)
            else:
                raise TimeoutError("startup")
            print(
                "Ready",
                port,
                "RSS KiB",
                cmd("ps", "-p", p.pid, "-o", "rss="),
                "available MB",
                mem(),
            )
            yield p
        finally:
            if p.poll() is None:
                p.terminate()
            try:
                p.wait(10)
            except sp.TimeoutExpired:
                p.kill()
                p.wait()


def load(name, n, scenario, duration, rate, stage, **extra):
    proc = sp.Popen(
        [
            "./arrivals",
            "-base",
            str(base),
            "-nodes",
            str(n),
            "-scenario",
            scenario,
            "-seconds",
            str(duration),
            "-rate",
            str(rate),
        ],
        env=dict(os.environ, GOMAXPROCS="3"),
        stdout=sp.PIPE,
        text=True,
    )
    try:
        while proc.poll() is None:
            if mem() < 250:
                raise RuntimeError("memory headroom below 250MiB")
            time.sleep(1)
        if proc.returncode:
            raise RuntimeError(
                f"Load driver failed in {name}/{stage} (exit {proc.returncode})"
            )
        r = json.loads(proc.stdout.read())
    finally:
        if proc.poll() is None:
            proc.terminate()
            proc.wait()
    r.update(
        **extra,
        mode=name,
        stage=stage,
        heap_mib=heap,
        collector=collector,
        processors=processors,
        virtual_threads=virtual == "true",
        available_mib=mem(),
        ended=time.strftime("%FT%T%z"),
    )
    print(r)
    filename = "multi-hour.jsonl" if name == "redis3-soak" else "capacity.jsonl"
    with open(ROOT / filename, "a") as f:
        print(json.dumps(r), file=f)
    if r["Failed"] + r["MissingHeaders"] > r["Scheduled"] * 0.01:
        raise ValueError("unexpected errors above 1%")
    # Cold-start JIT contention can saturate the host for the first 30 seconds.
    # Preserve the cold result and apply the rate guard to the matched warm interval.
    if stage != "warmup" and r["Missed"] > r["Scheduled"] * 0.2 and rate <= 10000:
        raise ValueError("cannot sustain offered rate")

    return r


def shared_soak(name, apps, cid):
    # 65,536 keys rotate across three apps. At 3k/s each key has time to refill.
    load(name, 3, "uniform", 60, 3000, "warmup")
    failed = False
    start = time.monotonic()
    for i in range(24):
        responses = []
        for j in range(6):
            code, headers, _ = http(base + j % 3, "/api/orders", f"192.0.2.{i + 1}")
            responses.append((code, headers.get("X-RateLimit-Remaining")))
        expected = [(200, str(k)) for k in range(4, -1, -1)] + [(429, "0")]
        if responses != expected:
            raise RuntimeError(f"Shared quota failure at interval {i + 1}: {responses}")
        memory = cmd(
            "docker", "exec", cid, "redis-cli", "-p", redis_port, "INFO", "memory"
        )
        used = next(
            int(l.split(":")[1])
            for l in memory.splitlines()
            if l.startswith("used_memory:")
        )
        r = load(
            name,
            3,
            "uniform",
            300,
            3000,
            f"interval-{i + 1}",
            probe=responses,
            redis_bytes_before=used,
            elapsed_before=time.monotonic() - start,
            rss_kib_before=[int(cmd("ps", "-p", p.pid, "-o", "rss=")) for p in apps],
        )
        failed |= r["Enforced"] != 900000
    if failed:
        raise ValueError("Incomplete enforcement during shared soak")


def import_remote_soak():
    """Accept a completed parallel run only when this queue explicitly opted in."""
    request = ROOT / "use-remote-soak"
    source = ROOT / "shared-remote.jsonl"
    output = ROOT / "multi-hour.jsonl"
    if not request.exists() or not source.exists() or output.exists():
        return False
    try:
        environment = request.read_text().strip()
        if not environment or source.stat().st_mtime < request.stat().st_mtime:
            return False
        sha = hashlib.sha256()
        with open(os.environ["QA_JAR"], "rb") as jar:
            for chunk in iter(lambda: jar.read(1024 * 1024), b""):
                sha.update(chunk)
        digest = sha.hexdigest()
        rows = [json.loads(line) for line in source.read_text().splitlines()]
        expected = [[200, str(i)] for i in range(4, -1, -1)] + [[429, "0"]]
        if len(rows) != 25 or rows[0]["stage"] != "warmup":
            return False
        for i, row in enumerate(rows[1:], 1):
            if (
                row["jar_sha256"] != digest
                or row["environment"] != environment
                or row["stage"] != f"interval-{i}"
                or row["Scenario"] != "uniform"
                or row["Nodes"] != 3
                or row["OfferedPerSecond"] != 3000
                or row["Seconds"] != 300
                or row["Elapsed"] < 299.9
                or row["Scheduled"] != 900000
                or row["Enforced"] != 900000
                or row["Failed"]
                or row["MissingHeaders"]
                or row["Missed"]
                or row["Denied"]
                or row["probe"] != expected
            ):
                return False
    except (OSError, ValueError, KeyError, TypeError):
        return False
    with output.open("x") as f:
        for row in rows:
            print(json.dumps(row), file=f)
    print("Verified parallel shared Redis run from", rows[-1]["environment"])
    return True


def run(name):
    if name == "redis3-soak" and import_remote_soak():
        return
    n = 3 if name == "redis3-soak" else int(name[-1])
    profile = "local" if name.startswith("local") else "redis"
    ns = "scale" + str(int(time.time()))
    with contextlib.ExitStack() as stack:
        if profile == "redis":
            cid = cmd(
                "docker",
                "run",
                "--rm",
                "-d",
                "--network",
                "host",
                "--label",
                "tc.perf=capacity",
                "--name",
                container,
                "redis:7",
                "redis-server",
                "--bind",
                "127.0.0.1",
                "--port",
                redis_port,
                "--maxmemory",
                "112mb",
                "--save",
                "",
            )
            stack.callback(cmd, "docker", "stop", cid)
        apps = [stack.enter_context(boot(base + i, profile, ns)) for i in range(n)]
        if name == "redis3-soak":
            return shared_soak(name, apps, cid)
        load(name, n, "uniform", 60, 10000, "warmup")
        load(name, n, "uniform", 60, 10000, "warm-repeat")
        load(name, n, "baseline", 60, 10000, "control")
        for i in range(5):
            load(name, n, "uniform", 300, 10000, "trial-" + str(i + 1))
        load(name, n, "hot", 60, 10000, "skew")
        load(name, n, "uniform", 60, 30000, "spike")


failed = False
for group in plan:
    try:
        run(group)
    except ValueError as e:
        print(group, e)
        failed = True
if failed:
    sys.exit(1)
