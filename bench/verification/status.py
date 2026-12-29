"""Summarize the JSONL evidence, including incomplete runs. Use --check for final verification."""

import argparse
import json
from collections import Counter
from pathlib import Path
from statistics import median

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument(
    "folder", nargs="?", type=Path, default=Path(__file__).parent / "results"
)
parser.add_argument("--check", action="store_true")
args = parser.parse_args()
errors = []


def records(name, folder=args.folder):
    path = folder / (name + ".jsonl")
    if not path.exists():
        return []
    return [
        json.loads(line)
        for line in path.read_text().splitlines(keepends=True)
        if line.endswith("\n")
    ]


# Keep the historical record and the current run separate, even when watching
# from a short terminal where the lower rows are clipped.
if args.folder == Path(__file__).parent / "results":
    current = Path(__file__).resolve().parents[1] / "target/review/results"
    if not (current / "capacity.jsonl").exists():
        current = args.folder / "recheck"
    runs = records("capacity", current)
    if runs:
        soak_rows = records("endurance", current)
        multi = records("multi-hour", current)
        print(
            f"Recheck    endurance {len(soak_rows)}/120 min    shared {sum(r['stage'].startswith('interval-') for r in multi)}/24 intervals"
        )
        for mode in dict.fromkeys(r["mode"] for r in runs):
            stages = [r for r in runs if r["mode"] == mode]
            measured = [r for r in stages if r["stage"].startswith("trial-")]
            print(
                f"{mode:8} {len(measured)}/5 trials   {sum(r['Missed'] for r in measured):,} missed in trials   latest {stages[-1]['stage']}   {stages[-1]['ended']}"
            )
        print("Original run")

shared = records("multi-hour")
if not shared:
    errors.append("Shared Redis soak missing")
if shared:
    intervals = [r for r in shared if r["stage"].startswith("interval-")]
    print(
        f"Shared Redis    {len(intervals)}/24 intervals   {sum(r['Enforced'] for r in intervals):,} enforced"
    )
    expected = [[200, str(i)] for i in range(4, -1, -1)] + [[429, "0"]]
    verified = sum(r.get("probe") == expected for r in intervals)
    print(
        f"Shared checks   {verified}/{len(intervals)} probes passed   "
        f"{sum(r['Missed'] for r in intervals):,} missed   "
        f"{sum(r['Failed'] + r['MissingHeaders'] for r in intervals):,} errors   "
        f"last update {shared[-1]['ended']}"
    )
    if args.check and (
        [r["stage"] for r in intervals] != [f"interval-{i}" for i in range(1, 25)]
        or verified != 24
        or any(r["Enforced"] != 900000 for r in intervals)
    ):
        errors.append("Shared Redis soak incomplete or failed")

for name in ("redis5-retry", "local150"):
    history = records(name)
    if history:
        trials = [r for r in history if r["stage"].startswith("trial-")]
        print(
            f"{name:15} {len(trials)}/5 trials   {sum(r['Enforced'] for r in trials):,} allowed   "
            f"{sum(r['Missed'] for r in trials):,} missed in trials   latest stage {history[-1]['stage']}"
        )

soak = records("endurance")
repeat = records("continuous")
if repeat:
    print(
        f"Interrupted run   {len(soak)} min   {dict(sum((Counter(r['counts']) for r in soak), Counter()))}"
    )
    soak = repeat
counts = Counter()
for row in soak:
    counts.update(row["counts"])
probes = sum(row["quota_probe"] for row in soak)
print(
    f"Endurance   {len(soak)}/120 min   {counts['enforced']:,} enforced   {probes}/{len(soak)} quota probes passed"
)
if soak:
    rss = [r["rss_kib"] / 1024 for r in soak]
    print(f"JVM RSS     {rss[0]:.1f} -> {rss[-1]:.1f} MiB   peak {max(rss):.1f} MiB")
    print(
        f"Minute p99  median {median(r['p99_ms'] or float('inf') for r in soak):.3f} ms   worst {max(r['p99_ms'] or float('inf') for r in soak):.3f} ms"
    )
if (
    [r["minute"] for r in soak] != list(range(1, 121))
    or soak[-1]["elapsed"] < 7199.9
    or probes != 120
    or any(r["counts"] != {"enforced": 12000} for r in soak)
):
    errors.append("endurance")
rows = records("capacity")
print(
    "Mode     Stage         Scheduled       200        429     Miss    Error   p99 ms"
)
for r in rows:
    bad = r["Failed"] + r["MissingHeaders"]
    if (
        bad
        or sum(r[k] for k in ("Enforced", "Denied", "Missed")) + bad != r["Scheduled"]
    ):
        errors.append(r["mode"] + "/" + r["stage"])
    print(
        f"{r['mode']:8} {r['stage']:12} {r['Scheduled']:10,} {r['Enforced']:9,} {r['Denied']:10,} {r['Missed']:8,} {bad:8,} {r['P99ms']:8.1f}"
    )
print("Miss = arrival skipped after 250 ms. Error includes missing quota headers.")
for mode in ["local1", "redis1", "redis3", "redis5"]:
    group = [r for r in rows if r["mode"] == mode]
    stages = [
        "warmup",
        "control",
        *[f"trial-{i}" for i in range(1, 6)],
        "skew",
        "spike",
    ]
    if any(r["stage"] == "warm-repeat" for r in group):
        stages.insert(1, "warm-repeat")
    if [r["stage"] for r in group] != stages:
        errors.append(mode)
    trials = [r for r in group if r["stage"].startswith("trial-")]
    if trials:
        total = sum(r["Enforced"] + r["Denied"] for r in trials)
        print(
            f"{mode:8} {len(trials)}/5 trials   {total:,} decisions   median p99 {median(r['P99ms'] for r in trials):.1f} ms"
        )
        if any(r["Missed"] or r["Denied"] or r["Enforced"] != 3000000 for r in trials):
            errors.append(mode + " uniform target")

for source in ("capacity-repeat", "redis5-retry", "local150"):
    retry = records(source)
    if retry:
        print(f"Repeat results from {source} (original checks retained)")
        for row in retry:
            print(
                f"{row['mode']:8} {row['stage']:12} {row['Scheduled']:10,} {row['Enforced']:9,} "
                f"{row['Denied']:10,} {row['Missed']:8,} {row['Failed'] + row['MissingHeaders']:8,} {row['P99ms']:8.1f}"
            )

azure = records("distributed", args.folder / "azure")
if azure:
    expected = [[200, str(i)] for i in range(4, -1, -1)] + [[429, "0"]]
    sequence = ["warmup", *[f"interval-{i}" for i in range(1, 25)], "hot", "spike"]
    if [r["stage"] for r in azure] != sequence:
        errors.append("Azure stage sequence")
    measured = [r for r in azure if r["stage"].startswith("interval-")]
    for row in azure:
        stage = row["stage"]
        rate = 3000 if stage == "spike" else 1000
        seconds = 300 if stage.startswith("interval-") else 60
        if (
            row["probe"] != expected
            or row["Nodes"] != 2
            or row["OfferedPerSecond"] != rate
            or row["Seconds"] != seconds
            or row["Scheduled"] != rate * seconds
            or row["Enforced"] + row["Denied"] + row["Missed"] != row["Scheduled"]
            or row["Failed"]
            or row["MissingHeaders"]
            or (stage != "warmup" and row["Missed"])
            or (seconds == 300 and row["Denied"])
            or (stage == "hot" and not row["Denied"])
        ):
            errors.append("Azure " + stage)
    print(
        f"Azure    {len(measured)}/24 intervals   "
        f"{sum(r['Enforced'] for r in measured):,} enforced   "
        f"{sum(r['probe'] == expected for r in azure)}/{len(azure)} stage probes passed"
    )

if args.check and errors:
    raise SystemExit("Incomplete or failed checks: " + ", ".join(errors))
