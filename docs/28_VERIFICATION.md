# TrafficControl release verification

## 1.0.1 release checks

The [v1.0.1 tag](https://github.com/ezManish/spring-boot-rate-limiting-framework/tree/v1.0.1) points to `0af7c73`. The [release workflow](https://github.com/ezManish/spring-boot-rate-limiting-framework/actions/runs/52584810073) passed 223 reactor tests on Linux, including nine Redis integration tests, and all 25 standalone consumer tests against locally installed artifacts. No tests were skipped. The Windows job verified demo health, five approvals, two HTTP 429 responses and search.

[CI for the same commit](https://github.com/ezManish/spring-boot-rate-limiting-framework/actions/runs/52584211641) also passed with Redis 6.2, 7 and 8 and verified cluster routing and failover. The earlier capacity and endurance measurements below were not repeated for this patch.

### Published artifacts for 1.0.1

[Maven Central](https://repo.maven.apache.org/maven2/io/github/ezmanish/trafficcontrol-bom/1.0.1/) listed 1.0.1 as the latest release for the parent, BOM and five libraries on 29 December 2026 (UTC). The deployment ID was `bd8a8e54-af9f-4403-99c2-ce2becd5e24b`.

- All seven POMs and 15 JARs (binary, sources and Javadoc for each library) matched Central's SHA-1 checksums. GnuPG verified all 22 detached signatures with fingerprint `2AA348623531FC4CED83018B1F252753A46E2520`, also present on the 1.0.0 parent POM signature.
- The 88 published Java sources and both packaged Redis Lua scripts matched the tagged files after line ending normalization. Each of the seven [CycloneDX SBOMs](https://github.com/ezManish/spring-boot-rate-limiting-framework/releases/tag/v1.0.1) identified its expected module and version.
- With an empty Maven repository and strict checksums, the standalone consumer passed all 25 tests with no skips. Its five packaged TrafficControl libraries matched the direct Central downloads byte for byte.

To repeat the consumer check from the repository root, use a new, empty directory for `maven.repo.local`.

```shell
mvn -B -C -Dmaven.repo.local=target/central-check-101 -f integration-tests/consumer/pom.xml clean verify
```

## 1.0.0 release checks

29 December 2026 · Spring Boot 3.5.16 · Java 21 · Redis 7

## Published artifacts

The [release workflow](https://github.com/ezManish/spring-boot-rate-limiting-framework/actions/runs/52527553995) published seven Maven coordinates on 29 December 2026 at 13:18:05 UTC. The Central deployment ID was `92a01f8b-a105-4204-a285-6ff4fddfe5ca`. The [release tag](https://github.com/ezManish/spring-boot-rate-limiting-framework/tree/v1.0.0) points to `e529ebe`. Checks against [Maven Central](https://repo.maven.apache.org/maven2/io/github/ezmanish/trafficcontrol-bom/1.0.0/) confirmed seven POMs and five sets of binary, source and Javadoc JARs. The 22 files matched Central's SHA-1 checksums and had detached signature files. All seven [CycloneDX SBOMs](https://github.com/ezManish/spring-boot-rate-limiting-framework/releases/tag/v1.0.0) identified the expected components and version.

The standalone consumer passed all 25 tests with strict Maven checksums and a separate repository containing no preinstalled TrafficControl artifacts. See the [download and test summary](../bench/verification/results/recheck/2026-12-29/central.txt).

## Pre-publication build checks

The Linux Java 21 build with Maven coordinates `1.0.0` passed Spotless and 210 tests, including nine integration tests with Redis 7. All 25 tests in the standalone consumer passed with the locally installed BOM and libraries. Neither suite skipped tests. See the [Maven summary](../bench/verification/results/recheck/2026-12-29/candidate.txt) and [release checklist](18_CI_CD.md#4-release).

The [Windows Server 2022 verification](https://github.com/ezManish/spring-boot-rate-limiting-framework/actions/runs/52520425506) passed on Temurin 21. Windows PowerShell built the demo and verified health, five approvals, two HTTP 429 responses with Retry-After and problem details, and a successful search. The temporary branch was deleted after verification.

### Consumer burst check

The original `v1.0.0` consumer test compared the total successes during a burst with the maximum number of simultaneous requests. The first two Linux attempts saw six and five successes respectively. A controller sleep of 25 ms allowed slots to become available before every client had arrived.

The corrected check holds three requests inside the controller until the other 22 receive concurrency rejections. It then verifies that three simultaneous requests can enter again, four further approvals consume the remaining rate budget and the next request receives a rate rejection. It passed four targeted runs and a full consumer suite locally. The [release workflow](https://github.com/ezManish/spring-boot-rate-limiting-framework/actions/runs/52527553995) compares the tested tree with the tag, except for the standalone consumer test and release orchestration, before checking out the tagged sources for packaging.

The HTTP, partition and profiling results below were collected before the version change. They describe the development build used in each run. No distributed workload was repeated for the version change.

Rates are combined across all applications. The latest results appear first. The earlier Azure test used two application hosts and a lower rate.

## Single-application endurance on 29 December

One Redis-backed application on a single host enforced all **1,440,000 requests** over two hours at 200 requests/s. Every minute recorded 12,000 successful responses with the expected remaining quota. There were no skips or errors. All 120 separate quota probes returned five approvals followed by HTTP 429.

The median of the 120 one-minute p99 latencies was 1.439 ms. The worst minute had a p99 of 3.154 ms. JVM resident memory started at 299.6 MiB, peaked at 346.5 MiB and ended at 320.9 MiB.

[Minute records](../bench/verification/results/recheck/2026-12-29/endurance.jsonl) · [Single-host verification summary](../bench/verification/results/recheck/2026-12-29/check.txt)

## Shared Redis endurance on 29 December

Three applications shared one Redis instance. The driver scheduled 3,000 requests/s **in total** for 24 five-minute intervals. Each interval began with a separate shared quota check. Counts exclude the one-minute warm-up.

| Environment | Intervals completed | HTTP 200 with quota headers | Failed | Skipped | Quota checks |
|---|---:|---:|---:|---:|---:|
| Single host, passed | 24/24 | 21,600,000 | 0 | 0 | 24/24 |
| Azure Central India, stopped early | 15/24 | 13,487,611 | 10,786 | 1,603 | 15/15 attempted |

On the single host, the median interval p99 was 1.7 ms and the worst was 1.8 ms. The warm-up skipped 653 arrivals. All measured requests received HTTP 200 with the expected limit header.

**The Azure run failed its safety check.** Each of three `Standard_B2s_v2` VMs ran an application. One also hosted Redis and the driver. After 70 clean minutes, interval 15 recorded 10,786 failures out of 900,000 scheduled arrivals (1.20%, above the 1% cutoff). The 1,603 skipped arrivals were counted separately. Neither run recorded missing limit headers or unexpected quota denials during uniform traffic.

From 12:03 to 12:08 PM IST, one VM (`tc-two`) showed a CPU increase from about 20% to 63% and wrote 131 MB in one minute. The driver grouped transport errors, body read errors and unexpected HTTP statuses together without recording the affected host. The VM metrics alone cannot establish the cause. The successful single-host run leaves distributed endurance at 3,000/s unverified.

## Single-host capacity on 29 December

Each configuration completed five five-minute trials at 10,000 requests/s. All 60 million arrivals returned HTTP 200 with quota headers. A separate sweep measured one five-minute run at 20,000/s per configuration. The spike lasted one minute at 30,000/s.

| Store and applications | Median trial p99 at 10,000/s | Skipped at 20,000/s | Skipped at 30,000/s |
|---|---:|---:|---:|
| Local, one | 0.9 ms | 0 | 0 |
| Redis, one | 1.7 ms | 0 | 30,342 |
| Redis, three | 1.4 ms | 0 | 4,534 |
| Redis, five | 2.2 ms | 39,074 | 399,782 |

The local spike returned 1,438,470 allows and 361,530 HTTP 429 responses. Its p99 was 51.7 ms. The driver skips arrivals more than 250 ms late. These requests never reached the application. Latency includes time from scheduled arrival through response processing. Cold starts, controls and spikes are excluded from the sustained trial totals.

The driver and services shared hardware. These results describe the tested workloads and do not establish a production throughput ceiling.

[Single-host intervals](../bench/verification/results/recheck/2026-12-29/multi-hour.jsonl) · [Azure intervals](../bench/verification/results/recheck/2026-12-29/azure.jsonl) · [Azure VM metrics in UTC](../bench/verification/results/recheck/2026-12-29/azure-metrics.csv) · [Capacity trials](../bench/verification/results/recheck/2026-12-29/capacity.jsonl) · [Rate sweep](../bench/verification/results/recheck/2026-12-29/sweep.jsonl) · [Java 21 Maven summary](../bench/verification/results/recheck/2026-12-29/maven.txt)

The single-host applications used virtual threads and Parallel GC. Each JVM used a heap limit of 320 MiB with six active processors for one instance, 210 MiB with three processors for three instances and 150 MiB with three processors for five instances. All four cold starts skipped arrivals. The second warm-up minute completed without skips in each configuration.

## Azure partition and endurance checks on 28 December

[Environment](../bench/verification/results/azure/environment.txt) · [Partition probes](../bench/verification/results/azure/partition.txt) · [Stage data](../bench/verification/results/azure/distributed.jsonl) · [Cleanup](../bench/verification/results/azure/cleanup.txt)

Three Standard_B2s_v2 VMs in Central India occupied separate fault domains. Two ran the same application jar. The third ran authenticated standalone Redis and the driver. Private network traffic alternated between the two applications. The [Redis Cluster results](26_SCALE_VERIFICATION.md) come from a separate lab.

| Workload | Observations |
|---|---|
| Cold first minute | 59,996 responses and four skipped arrivals |
| Two hours, 24 five-minute intervals | 7,200,000 successful decisions, zero skips, failures or missing limit headers. Median interval p99 was 2.1 ms and worst interval p99 was 2.4 ms. |
| Hot identities, one minute | 26,410 allows and 33,590 denials |
| Spike at 3,000/s, one minute | 179,440 allows and 560 denials. All arrivals reached the service. |
| Shared quota | All 27 stage probes returned five allows with remaining counts from four to zero, then HTTP 429. |

Three tests interrupted the Redis link of one application in both directions, outbound only and inbound only. The isolated node returned 200 without a quota header under fail-open and 503 under fail-closed. The peer continued enforcing the shared quota. After each repair the formerly isolated node rejected the exhausted identity. Recovery probes took 0.529–1.05 seconds after verification started. Those timings exclude connection setup and are not an outage-duration guarantee.

The temporary resource group was deleted. An independent Azure CLI check returned zero regional and Bsv2 vCPUs in use.

## Single-host capacity on 28 December

[Isolated follow-up results](../bench/verification/results/recheck/evening/capacity.jsonl)

Each row covers five five-minute trials of three million arrivals each. The one-instance rows come from the isolated follow-up. The three- and five-instance rows come from the [earlier serial run](../bench/verification/results/recheck/serial/capacity.jsonl). All 60 million uniform arrivals returned HTTP 200 with quota headers. The control, cold start, skew and spike stages are excluded from that total.

| Store and application count | Trial p99 in order (ms) | Median trial p99 | Skipped at 30,000/s |
|---|---|---:|---:|
| Local, one | 2.1, 3.1, 1.8, 2.6, 2.6 | 2.6 ms | 688,488 |
| Redis, one | 6.2, 16.3, 6.4, 17.9, 13.3 | 13.3 ms | 782,157 |
| Redis, three | 2.8, 2.9, 7.5, 4.0, 4.7 | 4.0 ms | 717,803 |
| Redis, five | 8.9, 3.0, 2.1, 2.1, 2.1 | 2.1 ms | 535,751 |

The last column covers a separate one-minute spike of 1.8 million scheduled arrivals per configuration. The driver skips arrivals more than 250 ms late. Those requests never reach the service and cannot be counted as quota denials. No configuration sustained the spike. The driver and services shared one machine, so this test cannot isolate a framework throughput ceiling.

## Earlier attempts

[First retest](../bench/verification/results/recheck/capacity.jsonl) · [Serial capacity runs](../bench/verification/results/recheck/serial/capacity.jsonl) · [Single application](../bench/verification/results/recheck/endurance.jsonl) · [Shared Redis](../bench/verification/results/recheck/multi-hour.jsonl)

Each capacity trial scheduled three million arrivals in five minutes. The table preserves the earlier runs separately from the completed one-instance retests. It excludes cold start, control, skew and spike traffic.

| Mode | Trials recorded | HTTP 200 | Skipped | Median trial p99 |
|---|---:|---:|---:|---:|
| One local store, serial retest | 4/5 | 10,814,661 | 1,185,339 | 161.9 ms |
| One application with Redis | 5/5 | 14,997,540 | 2,460 | 5.7 ms |
| Three applications with Redis | 5/5 | 15,000,000 | 0 | 4.0 ms |
| Five applications with Redis | 5/5 | 15,000,000 | 0 | 2.1 ms |

All recorded uniform trials above had zero unexpected responses, missing limit headers and denials. The local store run stopped after over 20% of arrivals missed the fourth trial. With three and five Redis-backed applications, the first cold minute skipped 95,355 and 217,785 arrivals respectively. Both subsequent warm minutes completed 600,000 requests. During the 30,000/s spike, the driver skipped 717,803 and 535,751 arrivals respectively.

The single-application Redis endurance run passed 120 quota probes but skipped 1,170 arrivals in minute 22. The shared run passed 16 probes and 14.4 million requests before available host memory dropped below 250 MiB. Capacity tests overlapped these runs. The evidence does not identify a single cause of the local slowdown. The isolated follow-up completed both the [single application](../bench/verification/results/recheck/evening/endurance.jsonl) and [shared Redis](../bench/verification/results/recheck/evening/multi-hour.jsonl) runs with all probes passing. Keep incomplete attempts separate from subsequent results.

## Regression coverage and profiling

[Maven](../bench/verification/results/recheck/maven.txt) · [Java 25](../bench/verification/results/recheck/java-25.txt) · [Java 27](../bench/verification/results/recheck/java-27.txt)

The earlier Java 21 Maven verification passed 207 tests, including nine integration tests. Java 25 and 27 each passed 207 tests against the Java 21 classes with dynamic agent loading disabled and Netty configured with `-Dio.netty.noUnsafe=true`. These flags apply to the compatibility checks only.

The starter reuses parsed address bytes during trusted-proxy resolution and avoids repeated digest initialization when cloning is supported. Decision logging skips formatting when disabled. JFR samples attributed about 9.49 GB of allocations to framework code [before](../bench/verification/results/recheck/qa-allocations.txt) and 1.37 GB [after](../bench/verification/results/recheck/fixed-allocations.txt) in paired profiling windows. These are sampled allocations. They do not measure retained heap or guarantee higher throughput.

See the [verification guide](../bench/verification/README.md) for commands and the [changelog](../CHANGELOG.md) for migration details.

## JVM comparison and request processing, 29 December

The [settings comparison](../bench/verification/results/recheck/jvm/settings.jsonl) used one application, standalone Redis on loopback and 96 HTTP workers. Each fresh JVM ran 20 seconds at 12,000/s followed by 25 seconds at 20,000/s. All five settings used the same pre-optimization application with virtual threads. The JVM processor count changes internal sizing and scheduling. The operating system still schedules threads across the laptop.

| Heap (MiB) | Collector | JVM processors | Responses/s | Skipped of 500,000 | HTTP p99 | Longest GC pause |
|---:|---|---:|---:|---:|---:|---:|
| 150 | Serial | 3 | 14,439 | 135,399 | 12.7 ms | 78.8 ms |
| 320 | Serial | 3 | 15,139 | 117,684 | 12.7 ms | 68.0 ms |
| 320 | G1 | 3 | 17,450 | 59,356 | 9.8 ms | 5.7 ms |
| 320 | Parallel | 3 | 18,511 | 33,682 | 9.2 ms | 91.5 ms |
| 320 | Parallel | 6 | 20,000 | 0 | 6.2 ms | 71.0 ms |

The last configuration completed every request. Its p99 from scheduled arrival was 68.2 ms. The HTTP column starts at client dispatch and omits scheduling delay. These short runs guide further testing. Each setting has only one measurement.

### Flight Recorder comparison

[Before](../bench/verification/results/recheck/jvm/before.jsonl) · [After](../bench/verification/results/recheck/jvm/after.jsonl) · [Sampled allocation estimates](../bench/verification/results/recheck/jvm/allocations.txt)

With the last configuration, each application warmed for 25 seconds at 12,000/s. Flight Recorder sampled 20 seconds of the following 25-second stage at 16,000/s. Sampled allocation weight attributed to the nearest interceptor frame fell from 885 to 170 MB locally and from 1,147 to 92 MB with Redis. Whole-process sampled allocation weight with Redis stayed near 56 GB in both windows. These samples include transient allocation and can vary between recordings.

Both profiled builds skipped arrivals in both store modes. Compare capacity separately with recording disabled. The updated Java 21 build passed 210 Maven tests including nine Redis integration tests.

### Thread comparison

With recording disabled, the [updated one-instance application](../bench/verification/results/recheck/jvm/threads.jsonl) completed 500,000 requests at 20,000/s in each thread mode after a 20-second warm-up. HTTP p99 was 6.5 ms with virtual threads and 6.1 ms with platform threads. At 30,000/s, virtual threads skipped 61,064 of 750,000 arrivals and platform threads skipped 50,720. Neither mode reached the target. The small throughput difference in one pair of runs is insufficient to recommend switching application thread models.
