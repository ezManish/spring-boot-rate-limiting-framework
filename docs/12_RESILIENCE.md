# 12 — Resilience

## 1. Failure handling

| Event | Behavior |
|---|---|
| Redis connection failure or timeout | Apply the policy failure mode, falling back to the global setting. A timeout can leave the client uncertain whether a write reached Redis. |
| Open breaker | Skip the store attempt and apply the failure mode. |
| Missing Lua script | On NOSCRIPT, reload with SCRIPT LOAD and retry EVALSHA once. |
| Invalid script version, arguments or CROSSSLOT | Apply failure handling and investigate configuration or code. These errors do not count toward the Redis outage threshold. |
| Redis promotion | The cluster client refreshes its topology. Recovery depends on election time, connection timeouts, discovery and breaker state. Asynchronous replication can lose recent decisions. |
| Application crash | Unreleased permits expire. Local quota state disappears when its owning process stops. |
| Rejected admin update | The existing revision stays active. Inspect the HTTP status and validation details. |
| Missed policy notification | Periodic polling checks for a newer revision. |

## 2. Policy choices

The global default is `FAIL_OPEN`. A degraded admission proceeds without quota headers. For a route that must stop when the store is unavailable, select `FAIL_CLOSED`. The default rejection is 429 with a `store-unavailable` problem. Set `trafficcontrol.fail-closed-status=503` to distinguish outages by HTTP status. The starter has no automatic Redis-to-local fallback.

## 3. Circuit breaker

Five consecutive qualifying failures open the breaker by default. After five seconds a single caller can probe recovery. A successful probe closes the breaker. A failed or abandoned probe allows subsequent recovery attempts. Configure `failure-threshold` and `open-duration` under `trafficcontrol.redis.circuit-breaker`. See the [breaker implementation](../store-redis/src/main/java/io/github/ezmanish/trafficcontrol/store/redis/CircuitBreaker.java).

## 4. Operational boundaries

- Normal Redis admission takes one script evaluation. Loading, retries, concurrency waits, renewals and releases add work.
- Choose lease TTLs with handler duration and transient outages in mind. A lost renewal can let the lease expire while the handler is still active. See [concurrency leases](07_DATA_MODEL.md#7-concurrency-lease-semantics).
- Redis TIME provides the decision clock on each owning server. Monitor synchronization across hosts, especially after promotion. Local decisions and relative reset headers can use the application clock.
- Review the [runbook](23_OPERATIONS_RUNBOOK.md), [cluster drills](26_SCALE_VERIFICATION.md) and [multi-host results](28_VERIFICATION.md) before choosing deployment-specific timeouts.
