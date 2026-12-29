# Local test notes from 28 December 2026

This historical log records the first local checks before the afternoon fixes and Azure deployment. See [verification of the 1.0.0 candidate](28_VERIFICATION.md) for the subsequent results.

## Initial observations

- **Local throughput collapse.** With a 150 MiB heap, the first four uniform trials completed 3 million requests each. Trial five missed 567,204 scheduled arrivals. In the following skew test 588,468 arrivals were skipped, 2,878 failed and 8,654 succeeded. The guard stopped before the spike. The original log was overwritten at the next startup. The queued repeat uses a separate jar, per-process GC logs and 256 MiB of heap. A passing repeat alone cannot identify the original cause. Reproduce on the original heap with logs if needed.
- **Interrupted measurements.** The laptop slept during minute 43 of the first endurance run and trial two of the one-instance Redis test. Four HTTP disconnects and 275 missed arrivals occurred in that endurance minute. The affected Redis trial had 96 errors and 29,411 missed arrivals. Keep those observations separate from uninterrupted performance. The first Redis trial missed 149 arrivals before suspension.
- **Tail latency.** Compare each control against the matched JVM count. Scheduled arrival latency includes driver queueing, GC and CPU contention. A difference of p99 values does not establish per-request overhead. Check admission counts, misses and timeout errors before using any throughput figure.
- **Resource limits.** Record groups that never started or stopped at the memory guard separately. Reaching a scheduled start time does not establish completion. This round used a single physical machine and synthetic traffic.

[Stage data](../bench/verification/results/capacity.jsonl) · [Interrupted run](../bench/verification/results/endurance.jsonl) · [Fresh endurance run](../bench/verification/results/continuous.jsonl)

## Guest clock discipline

A disposable Linux KVM guest ran Redis 7.4.12 and chronyd 4.9. An isolated NTP responder inside the guest used the raw monotonic clock as a reference and changed its offset from 0 to +95 ms, then −95 ms, then 0. Chrony slewed the guest system clock with a 10,000 ppm ceiling. The measured offset reached +95.11 and −95.01 ms. The host clock was unchanged. Only the Redis side underwent clock adjustment.

A Java 21 client sampled Redis TIME and evaluated five rules every round for 120 seconds. No sampled Redis time moved backwards. Each rule allowed four requests per two seconds, with burst four. Across 2,542 rounds per algorithm, token bucket and GCRA admitted 243 each, fixed window and sliding counter admitted 244 each, and sliding log admitted 240. All were within the broad sanity range of 225–250. This checks aggregate behavior during actual clock slewing. It does not establish every per-window boundary or behavior during a discontinuous clock step. [Measurements](../bench/verification/results/clock-slew.txt)

## Runtime compatibility

These observations predate the test configuration changes. See the [later 207-test runs](28_VERIFICATION.md#regression-coverage-and-profiling) for the flags used on Java 25 and 27.

The test launcher used the Java 21 build and its per-module JUnit classpaths, with one dedicated loopback Redis for integration checks. All 205 tests passed on [OpenJDK 25.0.5.1](../bench/verification/results/java-25.txt) and all 205 on [OpenJDK 27.0.1.1](../bench/verification/results/java-27.txt), with no skips or aborts. This tests runtime compatibility. The Maven toolchain and compilation target remain Java 21.

- **Future compatibility warning.** Mockito self-attached its Byte Buddy agent. Both runtimes warned about future restrictions on dynamic attachment. Review test JVM agent configuration before upgrading CI.
- **Dependency warning.** Netty's PlatformDependent0 called the deprecated sun.misc.Unsafe.allocateMemory method. Check the Boot-managed Netty version and supported alternatives during the dependency review. The warning did not fail a test.
- **Mixed runtimes.** Three parallel clients on Java 21, 25 and 27 used a Redis barrier before each algorithm. Each made 200 attempts using the same identity and rule, with 300 permits per hour. All five algorithms admitted exactly 300 of 600 attempts and denied the other 300. [Per-client counts](../bench/verification/results/mixed-jvm.txt)

## Capacity updates

The single Redis-backed application handled all 600,000 hot-key arrivals with 134,410 allows and 465,590 denials. During the 30,000/s spike, 1,041,256 of 1,800,000 scheduled arrivals missed the driver deadline. The remaining 758,744 returned 758,448 allows and 296 denials. No missing headers or unexpected failures were recorded in this stage. The shared host delivered about 12,590 completed requests/s during the spike. Identify the limiting component before sizing a deployment.

The guest test overlapped the fifth single-application Redis trial. The JVM compatibility checks overlapped three-application warm-up and control. The mixed-version test overlapped the first three-application trial. Treat those stages as shared-resource observations.

## Five-instance diagnosis

The first test stopped after its 60-second warm-up because the driver skipped 142,345 of 600,000 arrivals (23.7%), above its 20% threshold. It never measured a steady-state interval. The [retry](../bench/verification/results/redis5-retry.jsonl) preserved the five application JVMs, 150 MiB heaps, one Redis process, 96 workers and 10,000/s total offered load. Only the first warm-up was exempted from the missed-arrival stop condition. Memory and HTTP error guards stayed active. A second minute immediately repeated the same workload on the same processes.

The cold run reproduced the symptom with 155,222 skipped arrivals (25.9%). All 444,778 submitted requests succeeded with quota headers. The client skips a request when its assigned worker is more than 250 ms behind schedule. Skips never reached Redis or the application.

[One-second sampling summarized by stage](../bench/verification/results/redis5-telemetry.txt) supports a startup bottleneck on the shared machine.

- During the first three roughly ten-second intervals, host CPU was 98–99% busy. Five JVMs used 8.5–9.3 logical CPUs combined, including 3.7–3.9 CPUs in JIT compiler threads. Redis used 0.16–0.31 CPU. The host also swapped heavily, with 201,982 pages swapped out during cold warm-up. Those swap counters cover the entire machine.
- Redis EVALSHA counts rose from 22,170 calls in the first 10.3 seconds to about 10,000 calls/s after 40 seconds. By then the JVM compiler threads used roughly 0.1 CPU. No evictions or rejected Redis connections were observed. The longest logged JVM GC pause was 52.7 ms.
- For the review, distinguish startup behavior from warmed throughput. Test a staged traffic ramp or staggered warm-up before admitting full traffic. Preserve a separate cold-start measurement. CPU contention and memory pressure occurred together, so these observations cannot assign the entire delay to compilation or GC.

**Matched warm repeat.** Without changing any process or traffic setting, the next minute completed 600,000/600,000 with zero misses, errors, denials or missing quota headers. Median latency was 0.6 ms, p99 was 34.6 ms and maximum was 156.06 ms. Host CPU averaged 63.1%, compiler threads used 0.04 CPU and Redis used 0.44 CPU. Swap activity continued. The immediate recovery strongly supports a cold-start effect. Check the five longer trials separately for sustained degradation.

**Five-instance outcome.** The five measured intervals completed 14,999,113 of 15,000,000 scheduled requests. The driver missed 887 arrivals in trial one. Trials two through five completed in full. No submitted requests failed or lacked headers in those intervals. Median trial p99 was 5.4 ms. The initial warm-up cutoff underestimated sustained capacity, but the full run still missed its strict zero-miss target. At 30,000/s the driver skipped 638,444 of 1,800,000 arrivals.

## Endurance follow-up

The [uninterrupted run](../bench/verification/results/continuous.jsonl) completed 1,440,000 checked requests and 120 successful quota probes across 120 minutes. Median minute p99 was 3.258 ms and worst minute p99 was 16.997 ms. The [shared Redis run](../bench/verification/results/multi-hour.jsonl) began collecting five-minute intervals after 12:43 IST.

At 13:11 IST an additional local repeat started on a separate port with the original 150 MiB heap, a fixed jar, per-process garbage collection logs and lower CPU scheduling priority. It uses the same 10,000/s control, five measurement trials and skewed traffic. It omits the 30,000/s spike to limit interference with the shared run. Check overlapping shared intervals for contention. This comparison can help reproduce the late slowdown, but it cannot isolate the heap effect by itself.
