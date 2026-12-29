# Redis and HTTP verification

Check the completed single-host runs from the repository root.

```bash
python3 bench/verification/status.py bench/verification/results/recheck/2026-12-29 --check
```

The [verification report](../../docs/28_VERIFICATION.md) covers the separate Azure failure and the limits of each workload.

Run `python3 bench/verification/live.py` to monitor a run in the default scratch directory `bench/target/review` every ten seconds. Pass a run directory containing logs and a results subdirectory to monitor another run. Use `--once` for a single snapshot. Status is inferred from stage records and recent log timestamps. Closing this view leaves the tests running.

From the project root, run `python3 bench/verification/status.py` to see completed minutes and stages. Use `watch -n 10 python3 bench/verification/status.py` for periodic updates. The drivers write a JSON line per minute or completed stage. The [archived results](results/) preserve incomplete attempts. Running `python3 bench/verification/status.py --check` on the original data reports those failures. The checker verifies both two-hour runs, all four capacity groups and Azure stage records when present. A failed target check does not distinguish machine saturation from a product defect.

## Repeat on a disposable Linux test host

Use JDK 21, Docker with Redis 7, Python 3 with the `python` command, and Go 1.21 or newer. Run from the repository root. The HTTP harness requires the separately supplied QA application. Put it in `Test_TrafficControl/` at the project root, or set `QA_JAR` to a compatible executable jar and skip the fixture build. The external handoff is excluded from Git. Exclude the archived QA tests when packaging that application. Keep the framework tests enabled during normal verification.

```bash
mvn install
mvn -f Test_TrafficControl/pom.xml -Dtrafficcontrol.version=1.0.1 -Dmaven.test.skip=true package
export QA_JAR="$PWD/Test_TrafficControl/target/trafficcontrol-qa-backend-1.0.0.jar"
export DRIVERS="$PWD/bench/verification"
work=$(mktemp -d)
cd "$work"
mkdir results
go build -o arrivals "$DRIVERS/arrivals.go"
for mode in local1 redis1 redis3 redis5 redis3-soak; do
    python -u "$DRIVERS/capacity.py" "$mode" >"$mode.log" 2>&1 || echo "Review $mode.log"
done
python -u "$DRIVERS/endure.py" >endure.log 2>&1 || echo "Review endure.log"
python "$DRIVERS/status.py" results --check
```

### Comparing JVM settings

The capacity driver accepts per-process overrides. Use `QA_VIRTUAL_THREADS=false` to compare platform threads with the virtual-thread default. The historical defaults are a 150 MiB heap, Serial GC and three JVM-visible processors. The last setting affects JVM sizing and scheduling, without pinning threads to cores. These flags apply only to the QA applications.

```bash
QA_HEAP_MB=320 QA_GC=Parallel QA_PROCESSORS=6 python3 -u "$DRIVERS/capacity.py" redis1
```

Use a separate results directory for each comparison. Choose `Serial`, `G1` or `Parallel`, a heap of 128–512 MiB and 1–64 processors. Each application gets the configured heap, plus native memory. Check headroom before scaling the number of JVMs. Compare skipped arrivals, errors and latency after warm-up at the same offered rate.

### Parallel shared Redis run

To use a parallel three-application run, write its environment name to `results/use-remote-soak` in a fresh work directory before the run. Have the collector publish `results/shared-remote.jsonl` atomically after completion. Include `environment` and `jar_sha256` on the stage records. The `redis3-soak` step checks the QA jar digest, the offered load, 24 five-minute intervals, every quota probe and all response counts. It records the environment with the accepted results. Missing or failed measurements leave the local run enabled. Without the opt-in file the driver always runs locally.

### Workload and ports

Use free ports 18200, 18501–18505, 16380 and 16381. Reserve CPU and memory for up to five application JVMs, one disposable Redis container and the driver. Run the stages sequentially in the same fresh directory for a combined check. Keep the host awake. Prevent overlapping workloads and avoid Maven clean while a test is using files under target/. The drivers bind services to loopback and stop their own processes on normal exit. The QA app must trust loopback for forwarded addresses. Do not point the harness at a live application.

The Go client schedules 96 (or 192 with `-workers 192`) independent sequences of requests with a two-second HTTP timeout. Missed arrivals never reached the application. For requests attempted, `DispatchMean` measures mean pre-send delay, including request construction. `HTTPMean` and `HTTP99` measure HTTP client time through response processing. All three fields use milliseconds. Durations include delay from scheduled arrival and are rounded up to 0.1 ms buckets. `Enforced` counts HTTP 200, including unprotected controls. `Denied` counts HTTP 429. Protected responses must include a limit of five. A uniform run rotates through 65,536 identities. Skew assigns 80% of requests to 655 identities. The spike triples the offered rate. Each capacity group records a cold minute followed by an identical warm minute before the control and measurement phases. All stages share the same JVMs. Skipped arrivals above 20% stop a warm stage at 10,000/s or less. The cold sample is retained even if that threshold is exceeded. The memory and unexpected error checks apply throughout. The endurance client checks the remaining count on every decision and exercises a separate quota each minute.

## Linux guests

The VM recipes target x86-64 Arch Linux with KVM, QEMU with user networking, mkinitcpio BusyBox, zstd, cpio and a kernel with matching compressed virtio_net modules. Run only in a fresh directory. The guest init file runs inside the RAM disk only. Never run it directly on the host. Redis has no authentication inside this isolated network. The second NIC only exposes loopback management ports 18211–18212, 18311–18313 and 18411–18413. No host bridge or firewall changes are needed.

With QA_JAR and DRIVERS set as above, export `VM_KERNEL` pointing to the installed `/usr/lib/modules/<release>/vmlinuz` and set `QA_ADMIN` to the disposable QA admin username and password separated by a colon. Use the QA fixture credentials only. Keep Python assertions enabled.

```bash
cd "$(mktemp -d)"
jlink --add-modules java.se,jdk.charsets,jdk.crypto.ec,jdk.management,jdk.naming.dns,jdk.unsupported,jdk.zipfs --output jre --strip-debug --no-header-files --no-man-pages
cid=$(docker create redis:7)
docker export "$cid" > redis.tar
docker rm "$cid"
bash "$DRIVERS/vm/mk.sh"
python "$DRIVERS/vm/partition.py"
python "$DRIVERS/vm/tuned.py"
```

The private switch forwards Ethernet frames by guest MAC address and drops selected directed edges without closing the TCP sockets. Standalone checks use two application VMs and one Redis VM. Cluster checks use one application VM and three Redis VMs, each with two Redis processes. The tuned test requires recovery before a three-per-minute bucket replenishes its first token. The initial 30s observation used a separate probe without that deadline. Each VM boots with a fresh RAM disk. The tests check the TrafficControl health component because the disk-space indicator sees the RAM disk as zero capacity.

## Two-hour shared Redis test

The loop above includes this stage. To run it separately, use `python "$DRIVERS/capacity.py" redis3-soak` in a fresh working directory containing the arrivals binary and an empty results directory. The driver runs three Spring Boot JVMs and one Redis on the same host. It warms up for a minute, then schedules 24 five-minute intervals at 3,000 requests/s total. The rate is a test choice based on the QA report's short soak. Each interval starts by alternating six requests across all three JVMs. The first five must consume one shared bucket and the sixth must return 429. See `results/multi-hour.jsonl` for the quota probes, process RSS, Redis memory and response statistics. The run stops early on an incorrect shared quota or excessive memory pressure. Any missed, denied or failed uniform requests fail the final enforcement check.

The default status view shows a separate recheck summary above the archived measurements when available. Run `python3 bench/verification/status.py bench/verification/results/recheck --check` to check the follow-up run alone. For the Java 25 and 27 compatibility checks, the Java 21 classes were run with `-XX:-EnableDynamicAgentLoading -Dio.netty.noUnsafe=true`. The latter selects a process-wide Netty option. It is not set by the starter.

## Reading the retests

The [distributed verification report](../../docs/28_VERIFICATION.md) links the individual runs. Historical failures stay in their original files. The serial retest under `results/recheck/serial/` contains local, three-instance and five-instance capacity attempts. The isolated follow-up uses fresh one-instance measurements and retains the three- and five-instance records from the serial retest. Compare trial results separately from cold starts and overload stages. Each run uses a combined rate across all application instances.

The [29 December results](results/recheck/2026-12-29/) separate the short rate sweep (`sweep.jsonl`), repeated trials (`capacity.jsonl`), single-application endurance (`endurance.jsonl`), completed single-host run (`multi-hour.jsonl`) and failed distributed run (`azure.jsonl`). The local summary (`check.txt`) covers the single-host runs. The checker reads the earlier two-application Azure format from `azure/distributed.jsonl` and does not assess the separate three-application `azure.jsonl` failure. The Azure CSV contains one-minute VM metrics in UTC. Blank cells indicate missing samples. For the earlier isolated follow-up, see [evening results](results/recheck/evening/).
