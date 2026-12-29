# Virtual-host failover, endurance and HTTP load

This report covers an earlier build. See the [follow-up verification](28_VERIFICATION.md) for the later runtime and distributed tests.

See [the test drivers](../bench/verification/README.md) for reproduction steps and [the raw measurements](../bench/verification/results/) for per-stage results. The archived QA application ran against the workspace framework. All tests shared one Ryzen 5 5600H machine with 12 logical CPUs and about 7.1 GiB usable RAM. Only the fault tests used independent Linux kernels. A physical rack failure, cross-region latency and production traffic patterns remain outside these measurements.

## Network partitions

Three KVM guests ran two Spring Boot applications and one Redis server on a private Ethernet switch. Before the cut the clients shared five permits and the sixth request was rejected. Each trial silently dropped selected Ethernet frames. A second management interface remained reachable. Redis command timeout was 500 ms, breaker threshold two failures and open duration two seconds.

| Dropped traffic | Enforcement resumed after restoring the link | Additional time to observe current policy |
|---|---:|---:|
| Both directions | 2.630 s | 0.006 s |
| Redis to application | 7.858 s | 0.007 s |
| Application to Redis | 2.640 s | 0.411 s |

The isolated application returned HTTP 200 without quota headers on fail-open routes and 503 on fail-closed routes. The connected application still rejected request six and updated the policy. The isolated application recovered the missed version and enforced the exhausted quota. The first failing HTTP calls took 780–802 ms including application work. A command timeout does not cap the entire HTTP request. [Standalone transcript](../bench/verification/results/partition.txt)

### Redis Cluster

Four KVM guests ran one application and three Redis hosts with two Redis processes each. The test isolated one host from both peers and the application while directing requests at identities mapped to the isolated primary. The majority promoted a replica, the minority reported cluster failure and every host reported 16,384 healthy slots after healing.

| Periodic discovery | Observed time to successful enforcement during isolation | Fail-closed 503 samples |
|---|---:|---:|
| [Default 30s](../bench/verification/results/cluster-default.txt) | 29.312 s | 51 |
| [Configured 5s](../bench/verification/results/cluster-5s.txt) | 9.752 s | 16 |

A silent partition can prevent redirects while a stale connection remains open. The previous starter hardcoded periodic discovery. The new `trafficcontrol.redis.topology-refresh-period` lets operators shorten this interval. The 30s default preserves discovery load. The configured run exhausted a separate three-per-minute quota before the partition and verified a 429 from the promoted replica before the first refill. The initial run used a replenishing probe and cannot establish quota retention. These are two observations with different election timing and probe details. Redis replication is asynchronous and this test cannot guarantee preservation of every acknowledged decision.

Spotless and Maven verification with the integration profile passed 205 tests, including the property binding, lower bound and default checks. [Operations guidance](23_OPERATIONS_RUNBOOK.md)

## Decision benchmarks

The [JMH local token bucket](../bench/verification/results/local-jmh.txt) measured 2.990 ± 0.028 million evaluations/s and a sampled p99 of 2.084 µs. This meets the PRD engine targets for that workload. The benchmark uses one hot identity and includes rejections as the initial burst is depleted. Each mode used three forks, five one-second warm-ups and ten one-second measurement iterations.

The [Redis latency driver](../bench/verification/results/redis-latency.txt) measured p99 of 160.3–414.8 µs across five single-rule algorithms and 188.6–305.7 µs across the one-, two- and four-rule token bucket cases. Each scenario used 2,000 warm-ups and 10,000 measurements across 16 keys on a separate loopback Redis. These sequential store calls do not measure incremental HTTP latency. Both microbenchmarks overlapped the third local HTTP trial.
