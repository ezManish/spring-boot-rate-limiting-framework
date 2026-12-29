# Evaluation evidence

> Historical benchmark baseline. See the [later verification report](28_VERIFICATION.md) for end-to-end HTTP, multi-host and endurance measurements.

Surefire executes unit suites across `core`, `store-local`, `store-redis`, `metrics`, `spring-boot-starter`, `bench`, and `demo`. Under `-Pintegration`, Failsafe runs live container-backed integration suites (`RedisAdmissionIT`) using Testcontainers (`TC_REDIS_IMAGE`, default `redis:7`) or an external server (`TC_REDIS_URL`). Under `TC_DISPOSABLE_CLUSTER_URL`, `RedisClusterVerification` exercises a live six-node Redis Cluster (routing across 3 primaries, all 5 algorithms, empty/braced keys, multi-rule rollback, concurrency lease `renew`/`release`/TTL expiry, `SCRIPT FLUSH` `NOSCRIPT` reload, two-instance Admin API + Pub/Sub sync, and planned `CLUSTER FAILOVER`).

All raw benchmark outputs and hardware/JVM details are archived under [the benchmark environment log](../bench/results/ENVIRONMENT.md). Note that JMH measures single-thread in-process local engine calls and `RedisLatencyBenchmark` measures synchronous localhost Docker `redis:7` roundtrips without HTTP servlet overhead; production end-to-end latency includes Spring MVC servlet dispatch and network RTT.

## JMH Microbenchmarks (Arch Linux, JDK 21.0.13.1, Ryzen 5 5600H)

Parameters: single fork, 2 warmup (500 ms), 5 measurement iterations (1 s), GC profiler, throughput + sample latency modes.

### Engine vs. Bucket4j Baseline (`TokenBucketBenchmark`)

| Benchmark | Throughput (ops/us) | Avg Latency (us/op) | p50 (us) | p95 (us) | p99 (us) | Alloc Rate (B/op) |
|---|---:|---:|---:|---:|---:|---:|
| `TrafficControl` (`DefaultRateLimitEngine` + `LocalRateLimitStore`) | 3.338 ± 2.068 | 0.337 | 0.270 | 0.491 | 1.904 | 283.6 |
| `Bucket4j` (single-bucket baseline) | 33.390 ± 2.179 | 0.056 | 0.050 | 0.060 | 0.070 | 64.0 |

Raw log: [local-token-bucket.txt](../bench/results/local-token-bucket.txt)

### Algorithm Sweep (`AlgorithmSweepBenchmark`, limit = 10,000 / 60s)

| Algorithm | Throughput (ops/us) | Avg Latency (us/op) | p50 (us) | p95 (us) | p99 (us) | Alloc Rate (B/op) |
|---|---:|---:|---:|---:|---:|---:|
| `FIXED_WINDOW` | 4.030 ± 0.105 | 0.288 | 0.231 | 0.331 | 1.232 | 288.0 |
| `SLIDING_WINDOW_COUNTER` | 4.036 ± 0.217 | 0.293 | 0.240 | 0.360 | 1.222 | 288.0 |
| `TOKEN_BUCKET` | 3.991 ± 0.021 | 0.292 | 0.241 | 0.331 | 1.212 | 288.0 |
| `GCRA` | 3.982 ± 0.021 | 0.291 | 0.240 | 0.331 | 1.222 | 296.0 |
| `SLIDING_WINDOW_LOG` | 0.020 ± 0.001 | 52.433 | 50.560 | 57.472 | 69.760 | 249,504.4 |

Raw log: [algorithm-sweep.txt](../bench/results/algorithm-sweep.txt)

### Multi-Rule Evaluation (`MultiRuleBenchmark`)

| Rule Count | Throughput (ops/us) | Avg Latency (us/op) | p50 (us) | p95 (us) | p99 (us) | Alloc Rate (B/op) |
|---|---:|---:|---:|---:|---:|---:|
| 1 rule | 3.953 ± 0.022 | 0.291 | 0.241 | 0.341 | 1.242 | 288.1 |
| 2 rules | 2.699 ± 0.030 | 0.450 | 0.331 | 1.282 | 1.637 | 536.2 |
| 4 rules | 1.481 ± 0.024 | 0.710 | 0.501 | 2.132 | 2.372 | 856.7 |

Raw log: [multi-rule.txt](../bench/results/multi-rule.txt)

## Live Redis `EVALSHA` Latency & Throughput (`RedisLatencyBenchmark`)

Measured against Docker `redis:7` (`v7.4.12`) on `127.0.0.1:6379` (2,000 warmup ops + 10,000 synchronous ops across 16 keys per scenario):

| Scenario | Throughput (ops/s) | Avg (us) | p50 (us) | p95 (us) | p99 (us) | Max (us) |
|---|---:|---:|---:|---:|---:|---:|
| `single/TOKEN_BUCKET` | 9,109.7 | 109.4 | 102.0 | 157.9 | 184.8 | 3,732.5 |
| `single/GCRA` | 11,774.1 | 84.6 | 82.7 | 103.4 | 130.3 | 2,150.5 |
| `single/FIXED_WINDOW` | 11,394.8 | 87.4 | 86.0 | 107.9 | 134.0 | 269.2 |
| `single/SLIDING_WINDOW_COUNTER` | 11,879.9 | 84.1 | 81.7 | 104.1 | 133.0 | 271.8 |
| `single/SLIDING_WINDOW_LOG` | 11,439.9 | 87.4 | 84.7 | 107.8 | 137.6 | 626.0 |
| `multi/1-rule-tb` | 12,370.5 | 80.8 | 78.5 | 101.7 | 132.8 | 519.2 |
| `multi/2-rule-tb` | 10,738.6 | 93.1 | 89.4 | 116.3 | 144.7 | 753.4 |
| `multi/4-rule-tb` | 9,138.2 | 109.4 | 105.3 | 137.8 | 171.0 | 284.6 |

Raw log: [redis-store-latency.txt](../bench/results/redis-store-latency.txt)

## Admin Audit Persistence Guarantees

Admin history is bounded. Distributed mode stores revisions and audit entries in Redis and inherits the Redis service’s persistence and access controls. Local mode keeps history in process memory. Neither storage mode provides cryptographic tamper evidence.
