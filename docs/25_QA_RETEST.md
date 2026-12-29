# Redis verification and independent framework review

This report covers an earlier build. See the [follow-up verification](28_VERIFICATION.md) for the later runtime and distributed tests.

The patched `0.1.0-SNAPSHOT` build ran on Java 21 with the Spring Boot 3.5.16 QA application and Redis 7.4.12. All services used loopback on one Linux host. A temporary copy of the supplied QA backend imported the locally built BOM and modules. The original QA archive was left intact.

## What changed during the review

| Finding | Correction | Regression check |
|---|---|---|
| Adding a large positive cost to an existing count could overflow in the fixed window, sliding counter and sliding log. | Compare cost to residual capacity before addition. Skip out-of-range log lookups in Java and Redis. | All five algorithms reject `Long.MAX_VALUE` after a prior admission and still accept the remaining valid cost. |
| Direct store calls handled zero and negative costs inconsistently. | Both stores reject them before reading or writing state. | `LocalRateLimitStoreTest` and `RedisRateLimitStoreTest` |
| A weighted sliding counter could report the next window boundary even when the previous count would still prevent admission. | Include the time needed for the carried count to decay. | Live Java/Lua parity test and a separate exhaustive comparison with the first admissible millisecond for 1,050,174 denied cases, windows 1–20 ms and limits 1–12. |
| Local state keys conflated some client and policy names containing separators and reused a rule key across algorithm changes. | Encode the lengths of the identity fields and include the algorithm in the rule key. | Local isolation test for both permits and rate counters |
| Null entries in rules, plans or composite components could reach compilation or throw during validation. | Reject these inputs before committing a revision. | Admin tests require HTTP 422 and unchanged version. |

## Live results after fixes

| Scenario | Observed outcome |
|---|---|
| Three primaries and three replicas | All 16,384 slots healthy after recovery. The cluster verification suite passed all three tests. |
| Two JVMs and script cache flush | Five shared approvals followed by 429. All 30 eight-rule decisions after the flush returned 200 with quota headers. No CROSSSLOT errors in the app logs. |
| Admin consistency | The concurrent update returned one 200 and one 412. Rollbacks to versions 2 and 1 succeeded. Rollback to the evicted revision returned 404. Both nodes caught up after forced Pub/Sub disconnects. |
| Slot migration | During and after moving slot 9463, the same client's remaining quota went from 4 to 3. |
| Planned promotion | All 25 requests returned 200 with quota headers. |
| Abrupt primary loss | All 50 requests targeting that primary returned 200. Only 22 had quota headers. The other 28 used configured fail-open behavior during election and recovery. The replica took ownership and the original primary rejoined as a replica. |
| Full cluster outage | Three fail-open requests returned 200. Fail-closed returned 503 and the breaker opened. After restart a fail-closed decision again had a quota header and the breaker closed. |
| TLS | With the test certificate trusted, five requests succeeded and the sixth returned 429. Without the test truststore, the handshake failed and fail-closed returned 503. |
| Restricted Redis user | Quota sharing, a policy update and cross-JVM propagation succeeded. Across two JVMs, 60 admin requests succeeded and five received 429. Denied scripting triggered the configured 503. |
| Eviction and read-only replica | At an 8 MiB volatile-LRU setting Redis reported 384 evictions. Both the policy hash and audit list survived. A read-only replica triggered 429 and an open breaker. Promotion restored enforcement. |
| Concurrency | With 600 ms wait, a 280 ms holder allowed the queued request and a 950 ms holder caused 429. A 7.2 s holder retained a 6 s lease against a second JVM. |
| Contention | Each 64-worker, single-identity race admitted exactly three and rejected 61. |

## Load measurements

The driver used Python HTTP workers, rotating IP identities and the token bucket endpoint. A success required HTTP 200 and the expected limit header. The bursts and soak measure the whole local HTTP stack. Other verification processes shared the host, so these timings are unsuitable for a capacity guarantee or a performance regression claim.

| Mode | Workers | Requests | Errors | Requests/s | p50 ms | p95 ms | p99 ms |
|---|---:|---:|---:|---:|---:|---:|---:|
| Local burst | 32 | 6,000 | 0 | 1,584.7 | 18.55 | 38.46 | 53.09 |
| Redis burst | 32 | 6,000 | 0 | 1,983.3 | 14.72 | 29.75 | 39.76 |
| Redis virtual threads, burst | 64 | 2,000 | 0 | 1,131.3 | 53.37 | 103.59 | 122.65 |
| Redis virtual threads, 60 s with concurrent verification | 32 | 133,137 | 0 | 2,214.8 | 11.98 | 32.81 | 49.39 |
| Redis virtual threads, 60 s without concurrent test jobs | 32 | 203,568 | 0 | 3,390.2 | 8.89 | 16.52 | 20.94 |

The isolated run had 67.76 ms maximum latency. The JVM's resident memory changed from 342,056 KiB at 15 seconds to 343,056 KiB at 60 seconds. Redis reported zero rejected connections and zero evictions on this instance. The separate eviction test used its own server. The earlier 194,137-request soak preceded the additional audit fixes and is excluded from the final measurements.

## Verification and scope

The full Maven build with Spotless and the integration profile passed 204 tests including nine standalone Redis integration tests. Three additional tests in the explicitly selected cluster suite passed. [Selected test output](../bench/verification/results/qa-retest-results.txt) includes the HTTP driver results and Maven summaries.

To repeat the repository tests, point these variables at disposable services. The cluster suite promotes replicas and flushes script caches.

```bash
TC_REDIS_URL=redis://127.0.0.1:6379 mvn spotless:check verify -Pintegration
TC_DISPOSABLE_CLUSTER_URL=redis://127.0.0.1:7001,redis://127.0.0.1:7002,redis://127.0.0.1:7003 \
  mvn -pl spring-boot-starter -am test -Dtest=RedisClusterVerification -Dsurefire.failIfNoSpecifiedTests=false
```

The HTTP scenarios were additional runs against the QA application. TLS was tested on standalone Redis. The six-node cluster used plain loopback TCP. This review covered quota arithmetic, store consistency, policy input validation, and distributed recovery. See the [follow-up tests](26_SCALE_VERIFICATION.md) for virtual-host partitions, endurance and measured capacity.
