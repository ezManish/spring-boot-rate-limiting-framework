# 07 — Data model

## 1. Application objects

[Core types](../core/src/main/java/io/github/ezmanish/trafficcontrol/core/api/) describe policies, rate rules, concurrency limits, request context and decisions. The starter compiles configuration into a versioned registry snapshot. Each admission uses a consistent policy. Updating a policy does not rewrite existing quota state.

## 2. Redis keyspace

The starter requires a deployment namespace. Use the same value for replicas of one application and a different value for unrelated deployments. The braces below are literal Redis Cluster hash tags.

| Purpose | Key or channel | Representation |
|---|---|---|
| Rate state | `<namespace>:tc:{<clientHash>}:<policy>:rule:<ALGORITHM>:<ruleId>` | Per-algorithm data with expiry |
| Concurrent requests | `<namespace>:tc:{<clientHash>}:<policy>:conc` | Sorted set of expiring leases |
| Configuration | `tc:{<namespace>}:policies` | Hash containing version, current revision and retained revisions |
| Audit history | `tc:{<namespace>}:policies:audit` | Newest-first list, capped at 10,000 entries |
| Invalidation | `tc:{<namespace>}:policies:channel` | Pub/Sub channel carrying a version |

The [Redis store](../store-redis/src/main/java/io/github/ezmanish/trafficcontrol/store/redis/RedisRateLimitStore.java) groups a decision by client. The [policy publisher](../spring-boot-starter/src/main/java/io/github/ezmanish/trafficcontrol/spring/web/policy/update/RedisPolicyUpdateBroadcaster.java) groups configuration and audit data by namespace. These are separate atomic operations. See the [migration runbook](23_OPERATIONS_RUNBOOK.md) before changing key formats or namespaces.

## 3. Algorithm state

| Algorithm | Stored representation |
|---|---|
| TOKEN_BUCKET | Hash fields `t` (token units) and `ts` (milliseconds) |
| GCRA | String containing theoretical arrival time in microseconds |
| FIXED_WINDOW | Hash fields `c` and `ws` |
| SLIDING_WINDOW_COUNTER | Hash fields `p`, `c` and `ws` |
| SLIDING_WINDOW_LOG | Sorted set of event members scored by epoch milliseconds |

Expiry varies by algorithm. See [time units and formulas](19_ALGORITHM_SPECIFICATION.md) and the [Lua contract](20_REDIS_LUA_CONTRACT.md).

## 4. Policy retention

Redis commits compare the expected version, write the revision, trim history and publish the new version. The publisher retains up to 20 revisions. The audit list has a separate limit. Subscribers can catch up through polling. Local state is process-local. Persist and back up Redis if runtime policy revisions must survive a restart.

## 5. Identity and privacy

The starter hashes the resolved identity to 16 hexadecimal characters before evaluation. Direct store clients should pass a pseudonymous key. Ordinary client strings can appear verbatim in Redis keys. The audit log can contain actor names and policy definitions. Restrict access and set an appropriate retention policy.

## 6. Sizing

Estimate active client and rule combinations separately from concurrent requests. Sliding logs also grow with the number of admitted cost units in the window. Measure actual memory under the intended mix, including Redis overhead, retained policy revisions and replicas.

## 7. Concurrency lease semantics

A successful admission with concurrency control acquires a permit in the same operation as rate consumption. The Redis score is the expiry time in milliseconds. A key expiry includes ten seconds of slack and preserves a longer existing TTL.

- A positive wait retries the full decision on concurrency contention. The calling thread waits with backoff from 5 to 50 ms, bounded by the remaining wait budget.
- The MVC interceptor schedules renewal at roughly one third of the lease TTL. It stops renewing on failure or after its ten-minute renewal budget. A handler can outlive a permit.
- A completion callback cancels renewal and calls release directly. Async completion, timeout and error callbacks also handle release. Redis release uses `ZREM`. If release fails, expiry recovers the permit.
- Standalone integrations own permit cleanup. Use the [consumer guide](USER_GUIDE.md#6-concurrency-limiting--permit-leases) for configuration.

## 8. Local limits

The [local store](../store-local/src/main/java/io/github/ezmanish/trafficcontrol/store/local/LocalRateLimitStore.java) uses striped locking and a Caffeine cache of rate state. The starter defaults to 100,000 keys and a ten-minute minimum idle TTL. Retention also accounts for two windows and the recovery horizon. Capacity eviction can reset a quota early. Expiring concurrency identities are tracked separately. There is no configurable global log-event cap. The sliding-log limit applies per rule.
