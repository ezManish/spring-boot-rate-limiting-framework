# 11 — Observability

## Metrics

Add `trafficcontrol-metrics` and provide a Micrometer registry. For a Spring Boot application, use Actuator and the Prometheus registry when exporting to Prometheus. The [meter reference](USER_GUIDE.md#11-observability-micrometer-prometheus-logs--health) lists the emitted names and tags. See the [metrics implementation](../metrics/src/main/java/io/github/ezmanish/trafficcontrol/metrics/).

| Operator question | Signal |
|---|---|
| Is rejection increasing? | Compare `trafficcontrol.requests` for outcome `reject` with total decisions by policy. |
| Is enforcement degraded? | Inspect `trafficcontrol.degraded` by policy and mode. Fail-open requests may still return HTTP 200. |
| Is Redis available? | Compare `trafficcontrol.breaker.state` with Redis latency and application logs. Values 0, 1 and 2 mean closed, half-open and open. |
| Are replicas serving the same revision? | Compare `trafficcontrol.policy.version` across instances of the same deployment. |
| Is adaptive control active? | Inspect the factor, signals, increase and decrease counters and signal errors. |
| Where is the latency? | Compare `trafficcontrol.decision.latency` with end-to-end HTTP latency. |

Decision counters measure engine evaluations. Unmatched handlers, skipped identities and early identity rejections can bypass the engine. Measure total traffic separately. Lease release failures, cache evictions and store errors need separate instrumentation if required. Avoid identity, IP, request ID and raw path labels.

## Logs

The [decision logger](../metrics/src/main/java/io/github/ezmanish/trafficcontrol/metrics/DecisionLoggerListener.java) uses DEBUG for regular approvals and INFO for rejections and degraded decisions. Configure log collection and volume limits for bursts. The starter supplies a hashed client key. Standalone callers must protect the key themselves.

```json
{"event":"rate_limit","policy":"login","outcome":"reject","rule":"per-minute","key_hash":"8001c27439650c5c","remaining":0,"retry_after_ms":23000,"degraded":false}
```

## Health and alerts

Check the Actuator `trafficControl` component and restrict access to health details. A fail-open service can remain UP while enforcement is degraded. Set alerts on sustained degradation and version divergence as well as application availability. See the [operations runbook](23_OPERATIONS_RUNBOOK.md).
