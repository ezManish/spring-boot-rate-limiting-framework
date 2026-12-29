"""Read-only terminal dashboard for the current TrafficControl verification run."""

import argparse
import json
import sys
import time
from pathlib import Path

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument(
    "run",
    type=Path,
    nargs="?",
    default=Path(__file__).resolve().parents[1] / "target/review",
)
parser.add_argument("--once", action="store_true")
run = parser.parse_args()
folder = run.run / "results"
stages = (
    ["warmup", "warm-repeat", "control"]
    + [f"trial-{i}" for i in range(1, 6)]
    + ["skew", "spike"]
)


def read(name, source=folder):
    file = source / (name + ".jsonl")
    if not file.exists():
        return [], 0
    return [
        json.loads(line)
        for line in file.read_text().splitlines(keepends=True)
        if line.endswith("\n")
    ], file.stat().st_mtime


def age(t):
    return time.strftime("%H:%M:%S", time.localtime(t)) if t else "—"


def bar(n, total):
    filled = round(12 * n / total)
    return "█" * filled + "·" * (12 - filled)


def active(name, directory=run.run):
    file = directory / (name + ".log")
    if not file.exists():
        return "queued"
    log = file.read_text()
    if "Waiting for memory" in log:
        return "wait RAM"
    if any(
        x in log
        for x in [
            "Traceback",
            "Run stopped",
            "cannot sustain",
            "unexpected errors",
            "Incomplete enforcement",
        ]
    ):
        return "stopped"
    return "running" if time.time() - file.stat().st_mtime < 390 else "check log"


def render():
    capacity, _ = read("capacity")
    serial = run.run / "serial"
    rerunning = (serial / "queue.log").exists()
    if rerunning:
        retries, _ = read("capacity", serial / "results")
        capacity = [r for r in capacity if r["mode"] == "redis1"] + retries
    isolated = run.run / "isolated"
    queue = isolated / "queue.log"
    current = isolated if queue.exists() else run.run
    if queue.exists():
        fresh, _ = read("capacity", isolated / "results")
        capacity = [r for r in capacity if r["mode"] in ("redis3", "redis5")] + fresh
    endurance, et = read("endurance", current / "results")
    shared, st = read("multi-hour", current / "results")
    samples = [r for r in shared if r["stage"].startswith("interval-")]
    print(
        f"  TRAFFICCONTROL    /    LIVE RETEST      {time.strftime('%d %b  %H:%M:%S %Z')}     ↻ 10s"
    )
    print("  " + "─" * 79)
    print(
        "  ENDURANCE                 Completed        Enforced      Probes     Last result"
    )
    for title, rows, n, t in [
        ("Single", endurance, 120, et),
        ("Shared", samples, 24, st),
    ]:
        if n == 120:
            count = sum(r["counts"].get("enforced", 0) for r in rows)
            probes = sum(r["quota_probe"] for r in rows)
            status = "running" if t and time.time() - t < 95 else "check log"
        else:
            count = sum(r["Enforced"] for r in rows)
            probes = sum(
                r["probe"] == [[200, str(k)] for k in range(4, -1, -1)] + [[429, "0"]]
                for r in rows
            )
            status = active("redis3-soak", current)
        if queue.exists():
            job = "endure" if n == 120 else "redis3-soak"
            if not rows:
                status = active(job, current)
            if f"stopped {job}" in queue.read_text():
                status = "stopped"
        if len(rows) == n:
            status = "done"
        if count != len(rows) * (12000 if n == 120 else 900000) or probes != len(rows):
            status = "review"
        print(
            f"  {title:7} {status:10} {bar(len(rows), n)} {len(rows):3}/{n:<3} {count:12,}    {probes:3}/{len(rows):<3}    {age(t)}"
        )
    azure, heartbeat = read(
        "distributed", Path(__file__).resolve().parent / "results/azure"
    )
    if azure:
        measured = [r for r in azure if r["stage"].startswith("interval-")]
        probe = [[200, str(k)] for k in range(4, -1, -1)] + [[429, "0"]]
        probes = sum(r["probe"] == probe for r in measured)
        count = sum(r["Enforced"] for r in measured)
        t = azure[-1]["ts"]
        state = "running" if time.time() - t < 390 else "check log"
        if azure[-1]["stage"] == "spike":
            state = "done"
        if probes != len(measured) or any(
            r["Scheduled"] != r["Enforced"] for r in measured
        ):
            state = "review"
        print(
            f"  Azure   {state:10} {bar(len(measured), 24)} {len(measured):3}/24  {count:12,}    {probes:3}/{len(measured):<3}    {age(t)}"
        )
        logs = Path(__file__).resolve().parents[1] / "target/azure-review"
        verified = any(
            path.exists() and "Verified absent tc-distributed-" in path.read_text()
            for path in (logs / "watch.log", logs / "cleanup.log")
        )
        if verified:
            print("  Azure cleanup verified — test resource group deleted")
        elif azure[-1]["stage"] == "spike":
            print("  Azure workload ended — waiting for deletion confirmation")
        elif time.time() - heartbeat > 100:
            print(
                f"  Azure heartbeat delayed. Last results sync {age(heartbeat)}. Check watch.log."
            )
        else:
            next_stage = (
                f"interval {len(measured) + 1}/24"
                if len(measured) < 24
                else ("hot keys" if azure[-1]["stage"] != "hot" else "spike")
            )
            due = t + (300 if len(measured) < 24 else 60)
            print(
                f"  Azure sync {age(heartbeat)}    In progress: {next_stage}    Next result ~{age(due)}"
            )
    print("  Single = minutes  •  Shared and Azure = five-minute intervals")
    print(
        "\n  CAPACITY    Status      Stage          Trials   Trial misses   Errors   Last p99"
    )
    if queue.exists():
        print(
            "  Isolated queue: local1 → redis1 → shared → single. Redis3/5 from prior run."
        )
    elif rerunning:
        print(
            "  Serial reruns on local1, redis3 and redis5. Redis1 shows the previous run."
        )
    for mode in ["local1", "redis1", "redis3", "redis5"]:
        rows = [r for r in capacity if r["mode"] == mode]
        trials = [r for r in rows if r["stage"].startswith("trial-")]
        state = active(mode, serial if rerunning and mode != "redis1" else run.run)
        if queue.exists() and mode in ("local1", "redis1"):
            state = active(mode, isolated)
            if f"stopped {mode}" in queue.read_text():
                state = "stopped"
        if rows and rows[-1]["stage"] == "spike":
            state = "done"
        nxt = next((s for s in stages if s not in {r["stage"] for r in rows}), "—")
        missed = sum(r["Missed"] for r in trials)
        errors = sum(r["Failed"] + r["MissingHeaders"] for r in rows)
        if state == "done" and (missed or errors or any(r["Denied"] for r in trials)):
            state = "review"
        latest = f"{rows[-1]['P99ms']:.1f} ms" if rows else "—"
        print(
            f"  {mode:10}  {state:10}  {nxt:12}   {len(trials)}/5   {missed:12,} {errors:9,} {latest:11}"
        )
    print(
        "\n  MOST RECENT STAGES     Scheduled        200         429       Missed    p99 ms"
    )
    for r in capacity[-5:]:
        print(
            f"  {r['mode']:7} {r['stage']:12} {r['Scheduled']:10,} {r['Enforced']:11,} {r['Denied']:10,} {r['Missed']:11,} {r['P99ms']:9.1f}"
        )
    print(
        "\n  Done means completed. Misses are skipped arrivals. Errors include absent headers."
    )
    print("  Results update at stage boundaries. Ctrl+C closes this monitor only.")


if run.once or not sys.stdout.isatty():
    render()
else:
    try:
        print("\033[?1049h\033[?25l", end="")
        while True:
            print("\033[2J\033[H", end="")
            render()
            sys.stdout.flush()
            time.sleep(10)
    except KeyboardInterrupt:
        pass
    finally:
        print("\033[?25h\033[?1049l", end="", flush=True)
