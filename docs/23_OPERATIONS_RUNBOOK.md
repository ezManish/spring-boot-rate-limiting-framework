# 23 — Deployment and Operations Runbook

Use this guide for deployment changes and incidents. Verify settings with the workload and Redis topology you intend to operate.

## 1. Supported Redis topology and upgrade

The default store is local. Selecting Redis uses standalone mode unless Cluster is enabled. For Redis Cluster set `trafficcontrol.redis.cluster=true` and supply a reachable seed in `trafficcontrol.redis.url`. Lettuce discovers the topology and refreshes it periodically and on redirects. If a partition silently drops packets, the old primary cannot redirect the client. Tune `trafficcontrol.redis.topology-refresh-period` (default 30s, minimum 1s) to the deployment. Try 5s during failover drills and monitor discovery traffic across replicas. Election time, connection timeouts and breaker probes can extend recovery beyond one interval. Every primary and replica must advertise an address reachable from the application. Set `trafficcontrol.redis.namespace` to a unique deployment ID shared by replicas. Use separate credentials and ACLs for mutually untrusted applications.

The namespaced layout starts a fresh quota epoch and revision history. For an existing installation, coordinate a maintenance cutover across every replica, drain requests, preserve the old audit history, export the desired policy configuration, and restart all replicas with the same namespace and baseline. For a strict quota cutover wait through the longest outstanding quota recovery horizon before reopening admission. Do not mix the two layouts during a rolling deployment. Old decision keys expire under their original TTLs. Preserve legacy policy records for rollback. The latest 20 revisions and up to 10,000 audit entries in the new namespace require normal Redis persistence and backup.

## 2. Redis capacity and persistence

Use a dedicated deployment where possible. Size memory for active rule keys, log events, leases, policy history and replication overhead. Measure the actual key mix. Monitor evictions and rejected writes together.

Eviction can discard live quota or lease state, allowing additional traffic. Refusing writes instead can trigger the policy's store failure behavior. Exercise the intended memory policy under pressure before rollout. Confirm the actual response on sensitive routes.

If runtime configuration must survive restarts, back up the policy hash and audit list together. Test a restore into a separate environment and compare revision, checksum and policy contents. A YAML baseline cannot recover subsequent admin edits. Losing rate state can create a fresh burst allowance.

## 3. Client settings

The default command and connection timeouts are each two seconds. The breaker opens after five consecutive qualifying failures. A single probe can run after five seconds. Policy polling defaults to 30 seconds. Choose timeouts against the service latency budget. Include reconnects, lease operations and concurrency waits in testing.

## 4. Rollout and rollback

1. Validate configuration and dependencies in staging. Use [separate credentials and network isolation](13_SECURITY.md#3-redis).
2. Record the namespace, current policy revision, ETag, checksum and baseline rejection rate. Check key compatibility before mixing versions.
3. Apply named policy changes through the [admin API](05_API_SPECIFICATION.md#5-admin-api). Check the version on every replica and test a shared quota from different instances.
4. If behavior regresses, fetch the latest ETag and roll back to a retained version. Rollback creates a new revision. Recheck policy convergence and traffic. Configuration changes outside named policies require a deployment.

## 5. Incident checks

| Symptom | Checks |
|---|---|
| Unexpected approvals | Verify handler mapping, identity and plan resolution. Check degraded fail-open decisions, cache eviction, namespace changes and recent promotions. |
| Sudden rejection increase | Check problem type, policy revision and quota consumption. Store failures can return 429 or 503. |
| Breaker stays open | Check connectivity, credentials, TLS, advertised Cluster addresses and timeout settings. Distinguish transport failures from deterministic script errors. |
| Replicas disagree | Compare version and checksum, check subscriber logs and allow for the configured polling interval. |
| Concurrency loss | Compare handler duration with lease TTL, look for lost renewals and verify completion callbacks. |
| Reset times look wrong | Compare application and Redis clocks. Redis uses server time for decisions. Relative headers also depend on application time. |

See the [observability guide](11_OBSERVABILITY.md) and [fault test results](26_SCALE_VERIFICATION.md).
