# 05 — API specification

This document describes TrafficControl 1.0.0. For changes since 0.1.0 see the [upgrade notes](../CHANGELOG.md#100).

## 1. Spring MVC annotations

The starter resolves a method annotation first, then a controller annotation, then a matching path rule. An unmatched handler continues without a limiter. Applying both annotation types to the same element fails validation.

```java
@RateLimit(requests = 5, window = "1m", key = RateLimitKey.IP)
```

Use `@RateLimitPolicy("login")` to select a named policy. For multiple inline rules use `@RateLimit(rules = {...})` with `@Limit` entries. See the [annotation definitions](../spring-boot-starter/src/main/java/io/github/ezmanish/trafficcontrol/spring/annotation/) and [complete controller](QUICKSTART.md).

## 2. HTTP contract

### 2.1 Headers

With `trafficcontrol.headers.enabled=true`, a binding rule supplies the limit, remaining permits and reset time. The [binding rule](19_ALGORITHM_SPECIFICATION.md) can differ between an approval and a denial. The reset time can be later than the next available permit.

| Style | Headers | Reset units |
|---|---|---|
| LEGACY (default) | X-RateLimit-Limit, X-RateLimit-Remaining, X-RateLimit-Reset | Epoch seconds, rounded up |
| IETF | RateLimit-Limit, RateLimit-Remaining, RateLimit-Reset | Nonnegative seconds from the application clock, rounded up |
| BOTH | Both sets | Each keeps its own units |

Degraded decisions and requests that bypass evaluation omit quota headers. The rejection writer sets `Cache-Control: no-store` independently of the quota header switch. When present, `Retry-After` is a positive whole number of seconds, rounded up with a minimum of one.

### 2.2 Problem body

The response uses `application/problem+json`. For example, an exhausted token bucket might produce this response.

```json
{
  "type": "urn:trafficcontrol:problem:rate-limit-exceeded",
  "title": "Too Many Requests",
  "status": 429,
  "detail": "Request rate limit exceeded.",
  "retryAfterSeconds": 12
}
```

| Problem suffix | Status | Retry-After and retryAfterSeconds |
|---|---|---|
| rate-limit-exceeded | 429 | Based on the decision |
| concurrency-limit-exceeded | 429 | Based on the decision, with a one-second fallback |
| identity-required | 429 | Both omitted |
| store-unavailable | 429 by default, optionally 503 | Based on the decision, with a one-second fallback |

The title follows the HTTP status. The detail is generic. The prefix is configurable via `trafficcontrol.problem.base-uri`. Enabling `expose-details` includes available policy and rule names. Enabling `include-instance` prefixes a request ID with `urn:uuid:`. In TrafficControl 1.0.0 a missing ID or one outside `[A-Za-z0-9._~-]{1,128}` is replaced with a generated UUID. Both options default to false.

## 3. Core Java API

Call `RateLimitEngine.evaluate(RequestContext, Policy)`. The [standalone example](USER_GUIDE.md#12-using-trafficcontrol-core-standalone-pure-java) shows the argument order. Check `Decision.allowed()` and `Decision.degraded()` separately. A fail-open admission can proceed without quota enforcement. Standalone callers own the lifecycle of an acquired permit.

## 4. Extension interfaces

Use the [core API](../core/src/main/java/io/github/ezmanish/trafficcontrol/core/api/) and [SPI declarations](../core/src/main/java/io/github/ezmanish/trafficcontrol/core/spi/) for exact signatures. `RateLimitKeyResolver` and `PlanResolver` receive a framework-neutral context. `RateLimitStore.tryConsume` evaluates rate rules and concurrency together. Implementations must preserve atomic admission and handle lease release and renewal.

## 5. Admin API

Disabled by default. Set `trafficcontrol.admin.enabled=true` only with a security chain covering the configured base path and its descendants. The default base path is `/trafficcontrol/admin` and the default role is `TRAFFICCONTROL_ADMIN`. The controller also applies a per-actor limit of 60 requests per minute.

| Relative path | Request | Successful response |
|---|---|---|
| GET /policies | List named policies | 200 with version, checksum, policies and ETag |
| GET /policies/{name} | Read one policy | 200 with policy and ETag |
| PUT /policies/{name} | JSON policy and If-Match | 201 on creation or 200 on update. Identical content preserves the version. |
| DELETE /policies/{name} | If-Match | 204 |
| POST /rollback | If-Match and a body such as `{"toVersion":1}` | 200 with a new revision |
| GET /audit | Optional limit, clamped to 1–100 | 200 with entries |

The 1.0.1 candidate accepts only a positive JSON integer as `toVersion` and rejects extra rollback fields with 400. Send the current quoted ETag in `If-Match`. Malformed tags return 412. The wildcard and bare numeric version remain supported. Admin problem types use `trafficcontrol.problem.base-uri`. Startup checks also cover the rollback path. A polling interval below one second produces a `W-001` warning and uses one second.

For updates, read the ETag and send it unchanged in `If-Match`. A missing precondition returns 428. After 412, fetch the latest version and reconcile changes before retrying. A referenced policy cannot be deleted (409). Malformed input and unknown policy fields return 400. Invalid policy definitions return 422. A missing policy or unavailable rollback version returns 404. See the [admin controller](../spring-boot-starter/src/main/java/io/github/ezmanish/trafficcontrol/spring/web/admin/PolicyAdminController.java).

Policy writes change named policies. Changing path mappings requires configuration and a restart. See the [data model](07_DATA_MODEL.md) for persistence and the [runbook](23_OPERATIONS_RUNBOOK.md) for rollout guidance.
