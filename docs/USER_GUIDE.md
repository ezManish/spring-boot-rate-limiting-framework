# TrafficControl Complete User & Operator Guide

This reference follows the 1.0.0 release. See the [quickstart](QUICKSTART.md) for installation instructions and the [upgrade notes](../CHANGELOG.md#100) for changes since 0.1.0.

---

## Table of Contents

1. [Architecture & Module Selection](#1-architecture--module-selection)
2. [Configuration Schema (`trafficcontrol.*`)](#2-configuration-schema-trafficcontrol)
3. [Defining Policies: Annotations vs. YAML vs. Path Rules](#3-defining-policies-annotations-vs-yaml-vs-path-rules)
4. [Algorithms & Multi-Rule Atomicity](#4-algorithms--multi-rule-atomicity)
5. [Identity Resolution, Trusted Proxies, SpEL & Plans](#5-identity-resolution-trusted-proxies-spel--plans)
6. [Concurrency Limiting & Permit Leases](#6-concurrency-limiting--permit-leases)
7. [Adaptive Rate Limiting](#7-adaptive-rate-limiting)
8. [HTTP Headers & RFC 9457 Problem Details](#8-http-headers--rfc-9457-problem-details)
9. [Redis Standalone, Redis Cluster & Resilience](#9-redis-standalone-redis-cluster--resilience)
10. [Live Policy Admin API & Distributed Sync](#10-live-policy-admin-api--distributed-sync)
11. [Observability: Micrometer, Prometheus, Logs & Health](#11-observability-micrometer-prometheus-logs--health)
12. [Using `trafficcontrol-core` Standalone (Pure Java)](#12-using-trafficcontrol-core-standalone-pure-java)
13. [Startup Validation Codes (`V-001`–`V-030`) & Troubleshooting](#13-startup-validation-codes-v-001v-030--troubleshooting)

---

## 1. Architecture & Module Selection

TrafficControl separates the pure rate-limiting engine from stores, metrics, and Spring Boot wiring:

- **`trafficcontrol-bom`**: Import in `<dependencyManagement>` / Gradle `platform(...)` to align versions.
- **`trafficcontrol-core`**: Pure Java 21 rate-limit engine (`DefaultRateLimitEngine`), 5 algorithms, `AdaptiveController`, SPI interfaces (`RateLimitStore`, `RateLimitKeyResolver`, `PlanResolver`, `AdaptiveSignalProvider`, `AdaptiveEventListener`, `DecisionListener`, `FailureStrategy`, `Clock`). **Zero external runtime dependencies.**
- **`trafficcontrol-store-local`**: Thread-safe Caffeine-backed `LocalRateLimitStore` using 256 striped `ReentrantLock`s, per-rule TTL retention, and a separate bounded registry of expiring permits.
- **`trafficcontrol-store-redis`**: Lettuce-backed `RedisRateLimitStore` executing atomic multi-rule + concurrency Lua (`tc_decide.lua` and `tc_lease_extend.lua`), Cluster hash tagging (`RedisKeyFormatter`), `NOSCRIPT` auto-reload (`RedisScriptManager`), and `CircuitBreaker`.
- **`trafficcontrol-metrics`**: `MetricsDecisionListener`, `MetricsAdaptiveListener`, `TrafficControlMetrics`, and JSON `DecisionLoggerListener`.
- **`trafficcontrol-spring-boot-starter`**: Auto-configures everything above in **Spring Boot 3.5.x Servlet MVC**, registers `RateLimitInterceptor`, validates configuration at startup (`PolicyConfigValidator` + `TrafficControlFailureAnalyzer`), and exposes the secured `PolicyAdminController`.

### Which Dependencies Should a New App Add?

- **Local single-instance app:** `trafficcontrol-spring-boot-starter` only (`trafficcontrol-store-local` is included transitively).
- **Multi-instance app (Redis / Cluster):** add `trafficcontrol-store-redis`.
- **Production metrics + logs:** add `trafficcontrol-metrics` (+ `spring-boot-starter-actuator` and `micrometer-registry-prometheus` if scraping Prometheus).
- **JWT / OAuth2 Principal claims (`JWT_CLAIM`, `TENANT` source `CLAIM`):** `spring-boot-starter-oauth2-resource-server` (or `spring-security-oauth2-core`); optional integration activates automatically when `ClaimAccessor` is on the classpath.

---

## 2. Configuration Schema (`trafficcontrol.*`)

By default, `trafficcontrol.strict=true` **fails startup** (`[V-024]`) if any unknown property appears under `trafficcontrol.*` (complete with "did you mean ...?" hints), and `trafficcontrol.schema-version` must be `1`.

### Top-Level & Global Properties

| Property | Type / Values | Default | Description |
|---|---|---|---|
| `trafficcontrol.enabled` | `boolean` | `true` | Master switch disabling all interception & validation when `false` |
| `trafficcontrol.strict` | `boolean` | `true` | Fail startup on unknown `trafficcontrol.*` keys (`V-024`) |
| `trafficcontrol.schema-version` | `Integer` | `1` | Schema guard; must equal `1` |
| `trafficcontrol.store` | `local` \| `redis` | `local` | Backing store (`redis` requires `trafficcontrol-store-redis`) |
| `trafficcontrol.fail-mode` | `FAIL_OPEN` \| `FAIL_CLOSED` | `FAIL_OPEN` | Default store-failure handling when a policy omits `fail-mode` |
| `trafficcontrol.fail-closed-status` | `429` \| `503` | `429` | HTTP status emitted on `FAIL_CLOSED` rejections (`V-015`) |
| `trafficcontrol.trusted-proxies` | `List<String>` CIDRs | `[]` | Trusted reverse-proxy CIDRs for `X-Forwarded-For` parsing (`V-025`) |
| `trafficcontrol.adaptive.enabled` | `boolean` | `true` | Global adaptive controller kill switch (`false` pins all multipliers at `1.0`) |

### Headers (`trafficcontrol.headers.*`)

| Property | Type / Values | Default | Description |
|---|---|---|---|
| `trafficcontrol.headers.enabled` | `boolean` | `true` | Emit rate-limit headers on non-degraded responses |
| `trafficcontrol.headers.style` | `LEGACY` \| `IETF` \| `BOTH` | `LEGACY` | `X-RateLimit-*` (`LEGACY`), `RateLimit-*` (`IETF`), or both (`V-026`) |

### RFC 9457 Problem Body (`trafficcontrol.problem.*`)

| Property | Type | Default | Description |
|---|---|---|---|
| `trafficcontrol.problem.base-uri` | `String` | `urn:trafficcontrol:problem:` | Prefix for RFC 9457 `type` URNs |
| `trafficcontrol.problem.expose-details` | `boolean` | `false` | Include `policy` and `rule` JSON fields in error responses (keep `false` for public APIs) |
| `trafficcontrol.problem.include-instance` | `boolean` | `false` | Include `instance: urn:uuid:<X-Request-Id or random UUID>` |

### Local Store (`trafficcontrol.local.*`)

| Property | Type | Default | Description |
|---|---|---|---|
| `trafficcontrol.local.max-keys` | `long` | `100000` | Maximum Caffeine entries in state cache & concurrency lease key bound |
| `trafficcontrol.local.idle-ttl` | `Duration` | `10m` | Minimum entry retention (automatically extended to `max(idleTtl, resetDelta, 2 * window)`) |

### Redis Store (`trafficcontrol.redis.*`)

| Property | Type | Default | Description |
|---|---|---|---|
| `trafficcontrol.redis.url` | `String` | — | **Required when `store: redis`.** Standalone URL (`redis://host:6379`) or comma-separated Cluster seeds |
| `trafficcontrol.redis.namespace` | `String` | — | **Required when `store: redis`.** Deployment isolation prefix (`[a-zA-Z0-9_.-]{1,80}`, no braces) |
| `trafficcontrol.redis.topology-refresh-period` | `Duration` | `30s` | Periodic cluster discovery interval (minimum 1s) |
| `trafficcontrol.redis.cluster` | `boolean` | `false` | Enable topology-aware `RedisClusterClient` routing |
| `trafficcontrol.redis.ssl` | `boolean` | `false` | Enable TLS (`rediss://` also enables SSL via Lettuce URI) |
| `trafficcontrol.redis.username` | `String` | `null` | Redis ACL username |
| `trafficcontrol.redis.password` | `String` | `null` | Redis AUTH password |
| `trafficcontrol.redis.command-timeout` | `Duration` | `2s` | Lettuce per-command timeout |
| `trafficcontrol.redis.connect-timeout` | `Duration` | `2s` | Lettuce TCP connect timeout |
| `trafficcontrol.redis.circuit-breaker.failure-threshold` | `int` | `5` | Consecutive failures to open circuit breaker |
| `trafficcontrol.redis.circuit-breaker.open-duration` | `Duration` | `5s` | Open wait time before single half-open probe |

### Admin Control Plane (`trafficcontrol.admin.*`)

| Property | Type | Default | Description |
|---|---|---|---|
| `trafficcontrol.admin.enabled` | `boolean` | `false` | Exposes REST admin API; requires a Spring Security `SecurityFilterChain` (`V-027`) |
| `trafficcontrol.admin.base-path` | `String` | `/trafficcontrol/admin` | HTTP controller prefix |
| `trafficcontrol.admin.role` | `String` | `TRAFFICCONTROL_ADMIN` | Required role checked via `request.isUserInRole(role)` |
| `trafficcontrol.admin.poll-interval` | `Duration` | `30s` | Background Redis snapshot poll interval (`PolicyPollScheduler` currently schedules with a `1s` minimum floor) |

### Policy & Path Rules (`trafficcontrol.policies.<name>.*` & `trafficcontrol.rules[]`)

| Property | Type / Values | Default | Description |
|---|---|---|---|
| `policies.<name>.key` | `RateLimitKey` | `USER` | `USER`, `IP`, `API_KEY`, `JWT_CLAIM`, `TENANT`, `ENDPOINT`, `GLOBAL`, `COMPOSITE`, `CUSTOM` |
| `policies.<name>.components` | `List<RateLimitKey>` | `[]` | 2–3 distinct components when `key: COMPOSITE` (no nesting) |
| `policies.<name>.api-key-header` | `String` | `X-API-Key` | Header name when `key: API_KEY` |
| `policies.<name>.claim` | `String` | `sub` | JWT claim name when `key: JWT_CLAIM` |
| `policies.<name>.tenant.source` | `CLAIM` \| `HEADER` | `CLAIM` | Tenant source (`HEADER` emits `V-030` warning) |
| `policies.<name>.tenant.name` | `String` | `tenant_id` | Claim/header name for `TENANT` |
| `policies.<name>.key-resolver` | `String` | `null` | Spring bean name implementing `RateLimitKeyResolver` (`key: CUSTOM`) |
| `policies.<name>.plan-resolver` | `String` | `null` | Spring bean name implementing `PlanResolver` |
| `policies.<name>.algorithm` | `Algorithm` | `TOKEN_BUCKET` | Default algorithm for rules omitting `algorithm` (`LEAKY_BUCKET` aliases `GCRA`) |
| `policies.<name>.fail-mode` | `FAIL_OPEN` \| `FAIL_CLOSED` | inherits global | Store-outage override for this policy |
| `policies.<name>.on-missing-key` | `OnMissingKeyStrategy` | `FALLBACK_IP` | `FALLBACK_IP`, `ANONYMOUS`, `SKIP`, or `REJECT` |
| `policies.<name>.rules[].id` | `String` | `r1`, `r2`, … | `^[a-z0-9-]{1,32}$` unique within policy (`V-003`) |
| `policies.<name>.rules[].algorithm` | `Algorithm` | policy default | Per-rule algorithm override |
| `policies.<name>.rules[].requests` | `long` | — | `1..1,000,000,000` (`≤ 10,000` for `SLIDING_WINDOW_LOG`) |
| `policies.<name>.rules[].window` | `Duration` string | — | `^\d+(ms\|s\|m\|h\|d)$`, `1ms..7d` (`V-005`, `V-006`) |
| `policies.<name>.rules[].burst` | `long` | `requests` | Allowed only on `TOKEN_BUCKET` & `GCRA` (`V-007`) |
| `policies.<name>.concurrency.max` | `int` | — | `1..100,000` concurrent permits per identity (`V-010`) |
| `policies.<name>.concurrency.wait` | `Duration` string | `0ms` | Bounded client-side wait (`0ms..30s`, `V-013`) |
| `policies.<name>.concurrency.lease-ttl` | `Duration` string | `30s` | Lease expiry (`1s..1h`, `V-011`) |
| `policies.<name>.plans.<tier>.*` | `requests`, `window`, `burst`, `algorithm` | `{}` | Overrides policy rate rules when resolved plan matches `<tier>` |
| `policies.<name>.adaptive.enabled` | `boolean` | `false` | Enables per-policy AIMD rate scaling |
| `policies.<name>.adaptive.min-multiplier` | `double` | `0.25` | Lower scaling floor strictly in `(0, 1)` (`V-023`) |
| `policies.<name>.adaptive.target-p95` | `Duration` string | `200ms` | Target p95 (`>= 1ms`) when `adaptive.enabled=true` |
| `policies.<name>.adaptive.freeze` | `boolean` | `false` | Pins current multiplier without changing its level |
| `rules[].path` | Ant pattern | — | URL pattern relative to servlet context path (`V-018`) |
| `rules[].method` | HTTP method \| `*` | `*` (any) | HTTP method filter |
| `rules[].policy` | Policy name | — | Must reference an entry in `trafficcontrol.policies` |

---

## 3. Defining Policies: Annotations vs. YAML vs. Path Rules

Precedence when multiple sources match a request (highest to lowest):
1. **Method annotation:** `@RateLimit(...)` or `@RateLimitPolicy("name")` on the controller method.
2. **Class annotation:** `@RateLimit(...)` or `@RateLimitPolicy("name")` on the controller class.
3. **YAML Path Rule:** `trafficcontrol.rules[]` sorted by Spring `AntPathMatcher` specificity (and method specificity).
4. **No match:** Request proceeds unthrottled.

> **Important:** Placing both `@RateLimit` and `@RateLimitPolicy` on the same class or method fails startup (`V-021`). Overloaded methods or separate controllers get distinct synthetic policy IDs (`Fqcn#method(ParamType...)`) so limits never collide.

### Annotation Attributes Reference

```java
@RateLimit(
    requests = 10,                        // single-rule requests
    window = "1m",                        // e.g. "500ms", "30s", "1m", "2h", "1d"
    burst = 0,                            // 0 = defaults to requests (TOKEN_BUCKET / GCRA only)
    key = RateLimitKey.COMPOSITE,
    components = {RateLimitKey.TENANT, RateLimitKey.ENDPOINT},
    apiKeyHeader = "X-API-Key",
    claim = "sub",
    keyResolver = "",                     // bean name when key = CUSTOM
    keyExpression = "",                   // optional SpEL overriding built-in key strategies
    onMissingKey = OnMissingKeyStrategy.FALLBACK_IP,
    algorithm = Algorithm.TOKEN_BUCKET,
    onFailure = ""                        // "FAIL_OPEN", "FAIL_CLOSED", or "" (global default)
)
```

---

## 4. Algorithms & Multi-Rule Atomicity

| Algorithm | YAML / Enum Name | State Cost | Burst Behavior | Best Use Case |
|---|---|---|---|---|
| Token Bucket | `TOKEN_BUCKET` | 2 numbers (`tokens`, `ts`) | Allows burst up to `burst`; refills smoothly at `requests / window` | General APIs needing burst tolerance (default) |
| GCRA / Leaky Bucket | `GCRA` (or alias `LEAKY_BUCKET`) | 1 timestamp (`tat` in µs) | Metered arrivals (`T = ceil(window in microseconds / requests)`), burst tolerance `burst * T` | Burst-aware metering for payment and search endpoints |
| Fixed Window | `FIXED_WINDOW` | 2 numbers (`count`, `ws`) | Allows up to `2×` requests straddling an epoch boundary | Low-cost coarse quotas (daily/hourly caps) |
| Sliding Window Counter | `SLIDING_WINDOW_COUNTER` | 3 numbers (`prev`, `curr`, `ws`) | Weighted interpolation between current & previous windows | Near-sliding accuracy with O(1) memory |
| Sliding Window Log | `SLIDING_WINDOW_LOG` | O(R) timestamps (`R ≤ 10,000`) | Exact sliding window, zero boundary burst | Sensitive strict quotas (`login`, OTP, admin API) |

### Atomic Multi-Rule Evaluation

For multiple inline rules, use `@RateLimit(rules = {...})` in place of the top-level requests and window. See the [search example](QUICKSTART.md).
A single policy can stack up to **8 rate rules** plus **1 concurrency rule** (e.g., `5 req/s` AND `100 req/min` AND `maxConcurrent = 3`). Every rule is evaluated first; state mutations commit **only if every rule and the concurrency check allow**. When multiple rules pass, response headers reflect the **most constraining rule** (lowest `remaining / limit` ratio). When multiple rules reject, `Retry-After` reflects the rule with the longest wait (`retryAfterMs`).

---

## 5. Identity Resolution, Trusted Proxies, SpEL & Plans

The starter passes the first eight bytes of the identity’s SHA-256 digest as 16 hexadecimal characters. Direct callers must provide a suitable pseudonymous client key. Avoid logging raw identities in custom resolvers.

### Built-in Key Types (`RateLimitKey`)

- `USER`: `request.getUserPrincipal().getName()` (never read from raw headers).
- `IP`: Client remote IP honoring `trafficcontrol.trusted-proxies`. Without matching trusted CIDRs, `X-Forwarded-For` / `Forwarded` headers are ignored so clients cannot spoof IPs. With trusted CIDRs configured, rightmost-trusted-hop validation selects the first untrusted client hop.
- `API_KEY`: Value of `api-key-header` (default `X-API-Key`).
- `JWT_CLAIM`: Value of `claim` (default `sub`) read from `ClaimAccessor` (Spring Security OAuth2/JWT `Authentication` principal) or `claim.<name>` / `jwt.<name>` request attributes.
- `TENANT`: Reads claim `tenant.name` (default `CLAIM` -> `tenant_id`) or header `tenant.name` (if `tenant.source: HEADER`, logs `[V-030]` warning).
- `ENDPOINT`: Normalized `"<METHOD>:<routeTemplate>"` using Spring MVC's `BEST_MATCHING_PATTERN_ATTRIBUTE` (prevents cardinality explosions on path variables like `/users/{id}`).
- `GLOBAL`: Shared bucket (`"global"`) across all callers.
- `COMPOSITE`: Joins 2–3 distinct components with length-prefixed encoding (`len:val|len:val`) to prevent delimiter collision.
- `CUSTOM`: Invokes a Spring bean (`keyResolver`) implementing `RateLimitKeyResolver` (`Optional<String> resolve(RateLimitContext)`).

### Dynamic SpEL Keys (`keyExpression`)

`@RateLimit` supports `keyExpression` evaluated safely via `SimpleEvaluationContext` (`forReadOnlyDataBinding`). Available variables:

| Variable | Type | Value |
|---|---|---|
| `#principal` | `String` | Authenticated principal name, or `""` |
| `#clientIp` | `String` | Trusted-proxy-resolved client IP, or `""` |
| `#routeTemplate` | `String` | Spring MVC best matching pattern, or request URI |
| `#httpMethod` | `String` | HTTP method (e.g. `GET`, `POST`) |
| `#headers` | `Map<String, String>` | Lowercased HTTP request headers |
| `#claims` | `Map<String, Object>` | Extracted JWT / `claim.*` / `jwt.*` attributes |

Example:
```java
@RateLimit(
    requests = 20,
    window = "1m",
    key = RateLimitKey.CUSTOM,
    keyExpression = "#claims['tenant_id']",
    onMissingKey = OnMissingKeyStrategy.FALLBACK_IP)
```

### Unresolved Identity Strategy (`on-missing-key`)

- `FALLBACK_IP` (default): Falls back to resolved client IP (or `"anonymous"` if no IP exists).
- `ANONYMOUS`: Uses one shared `"anonymous"` bucket for the policy.
- `SKIP`: Bypasses rate limiting for unresolvable callers (useful for optional-auth routes).
- `REJECT`: Rejects with HTTP `429` (`type = urn:trafficcontrol:problem:identity-required`).

### Subscription Tiers (`plans` & `PlanResolver`)

```yaml
trafficcontrol:
  policies:
    catalog:
      key: USER
      plan-resolver: headerOrJwtPlanResolver # name the bean explicitly to use it
      rules: # default/fallback rule when no plan matches
        - { id: base, requests: 30, window: 1m }
      plans:
        FREE: { requests: 10, window: 1m }
        PRO:  { requests: 500, window: 1m, algorithm: GCRA, burst: 50 }
```

When a policy omits `plan-resolver`, TrafficControl reads the `plan` claim even if the application registers a custom resolver. Set the bean name explicitly to use that resolver. A **plan-only** policy (defining `plans` with empty `rules` and no `concurrency`) skips `RateLimitStore` cleanly when no plan matches.

---

## 6. Concurrency Limiting & Permit Leases

Limit concurrent in-flight executions alongside or independently of rate quotas:

```yaml
trafficcontrol:
  policies:
    pdf-export:
      key: USER
      concurrency:
        max: 2          # at most 2 concurrent requests per user
        wait: 2s        # optional bounded wait with exponential backoff (5ms..50ms)
        lease-ttl: 2m   # lease expires automatically if JVM crashes (1s..1h)
```

- **Atomic acquisition:** Acquired inside the same `tc_decide.lua` script / local lock as rate rules.
- **Automatic cleanup:** Released cleanly on normal completion (`afterCompletion`), async Servlet completion, async errors, and async timeouts (`AsyncListener`). `DispatcherType.ERROR`, `FORWARD`, `INCLUDE`, and resumed `ASYNC` dispatches are never double-charged.
- **Background renewal:** While long requests run, `RateLimitInterceptor` schedules periodic `renew()` extensions every `leaseTtl / 3`, up to a 10-minute background renewal cap.
- **Timeout alignment warning (`V-012`):** If `concurrency.lease-ttl` is shorter than `spring.mvc.async.request-timeout` or `server.tomcat.connection-timeout`, startup logs a `[V-012]` warning.

---

## 7. Adaptive Rate Limiting

Opt-in per policy to shed rate quotas dynamically under overload using AIMD (Additive Increase / Multiplicative Decrease):

```yaml
trafficcontrol:
  adaptive:
    enabled: true            # global kill switch (default true)
  policies:
    search:
      key: IP
      rules: [{ requests: 100, window: 1m }]
      adaptive:
        enabled: true
        min-multiplier: 0.25 # floor = 25% of configured requests & burst
        target-p95: 150ms    # defaults to 200ms
        freeze: false        # set true to lock current multiplier in an incident
```

- **Default Telemetry (`HttpAdaptiveTelemetry`):** In Servlet apps, TrafficControl auto-configures `HttpAdaptiveTelemetry`, measuring JVM process CPU (`EWMA α=0.3`), inflight request ratio against `server.tomcat.threads.max` (`EWMA α=0.3`, default `200`), interval HTTP `p95_ms`, and `err5xx` (ignoring windows with `< 20` requests).
- **Custom Signals:** Define an `@Bean AdaptiveSignalProvider` to supply custom downstream/DB latency or queue depth signals.
- **Control Law (5s sample interval):**
  - **Overload** (`cpu > 0.85` OR `inflight_ratio > 0.80` OR `p95_ms > target-p95` OR `err5xx > 0.05`) for **2 consecutive intervals** with a **15s cooldown**: multiplies `m = max(minMultiplier, m * 0.7)`.
  - **Healthy** (`cpu < 0.70` AND `inflight_ratio < 0.60` AND `p95_ms < 0.8 * target-p95` AND `err5xx < 0.01`) for **6 consecutive intervals**: adds `m = min(1.0, m + 0.05)`.
  - Effective `requests = max(1, floor(requests * m))` and `burst = max(1, floor(burst * m))`. Concurrency `max` is **not** scaled.
- **Shared samples:** `HttpAdaptiveTelemetry` currently maintains one shared interval buffer across all Servlet requests. If you enable `adaptive` on *multiple* policies simultaneously, register a policy-aware `AdaptiveSignalProvider` bean.

---

## 8. HTTP Headers & RFC 9457 Problem Details

### Response Headers

| Header (`LEGACY` / `BOTH`) | Header (`IETF` / `BOTH`) | Value |
|---|---|---|
| `X-RateLimit-Limit` | `RateLimit-Limit` | Configured limit (or `burst` for Token Bucket/GCRA) of binding rule |
| `X-RateLimit-Remaining` | `RateLimit-Remaining` | Remaining permits (`>= 0`) |
| `X-RateLimit-Reset` | — | **Unix epoch seconds** for the binding rule’s reset time |
| — | `RateLimit-Reset` | **Delta seconds** (`ceil((resetAtMs - nowMs) / 1000)`) from now |
| `Retry-After` (on reject) | `Retry-After` (on reject) | Wait time in integer seconds (`>= 1`), omitted when identity is required |
| `Cache-Control: no-store` (on reject) | `Cache-Control: no-store` (on reject) | Prevents intermediate caching of `429`/`503` denials |

Degraded responses (`fail-mode: FAIL_OPEN` or `store-unavailable`) and unmatched plan-only bypasses omit rate-limit headers.

### RFC 9457 `application/problem+json` Rejections

All denials share `Content-Type: application/problem+json;charset=UTF-8`:
- `rate-limit-exceeded` (`429`)
- `concurrency-limit-exceeded` (`429`)
- `store-unavailable` (`429`, or `503 Service Unavailable` when `trafficcontrol.fail-closed-status=503`)
- `identity-required` (`429`, `on-missing-key: REJECT`; omits `retryAfterSeconds`)

---

## 9. Redis Standalone, Redis Cluster & Resilience

### Redis Cluster Configuration

```yaml
trafficcontrol:
  store: redis
  redis:
    cluster: true
    url: redis://node1:7000,redis://node2:7000,redis://node3:7000
    namespace: checkout-api
    ssl: true
    username: ratelimiter
    password: ${REDIS_PASSWORD}
    command-timeout: 150ms
    connect-timeout: 500ms
    circuit-breaker:
      failure-threshold: 5
      open-duration: 5s
```

- **Slot safety:** Every rate rule key and concurrency key for a client decision uses `{sha256_prefix}` in `RedisKeyFormatter` (`empty` client keys and braced `{bad}` inputs are hashed cleanly), guaranteeing single-slot Lua execution across Cluster primaries.
- **Topology & failover:** `ClusterTopologyRefreshOptions` enables all adaptive refresh triggers (`MOVED`, `ASK`, disconnect) plus a periodic refresh (default 30s), and `RedisScriptManager` automatically reloads Lua scripts on `NOSCRIPT` errors.
- **Lazy startup resilience:** Both `ResilientStandaloneConnection` and `ResilientClusterConnection` catch initial Redis outage errors at boot so your Spring Boot service can still start in `FAIL_OPEN` (or fail requests gracefully until Redis returns).
- **Circuit Breaker:** Trips `OPEN` after `failure-threshold` consecutive I/O failures (deterministic script/slot errors do not trip the breaker). While `OPEN`, `FAIL_OPEN` policies immediately allow (`degraded=true`) without waiting for Redis timeouts, and `FAIL_CLOSED` policies immediately fail with `store-unavailable`. After `open-duration`, one caller enters `HALF_OPEN` to probe recovery.

---

## 10. Live Policy Admin API & Distributed Sync

Disabled by default. Requires Spring Security (`SecurityFilterChain`) plus an authenticated user carrying `ROLE_TRAFFICCONTROL_ADMIN` (`trafficcontrol.admin.role`). Built-in protection rate-limits Admin endpoints to **60 req/min per actor** using `SLIDING_WINDOW_LOG`.

```yaml
trafficcontrol:
  admin:
    enabled: true
    base-path: /trafficcontrol/admin
    role: TRAFFICCONTROL_ADMIN
    poll-interval: 30s
```

### Endpoints

| Method | Path | Headers / Body | Responses |
|---|---|---|---|
| `GET` | `/trafficcontrol/admin/policies` | — | `200 OK` `{version, checksum, policies}`, `ETag: "<v>"` |
| `GET` | `/trafficcontrol/admin/policies/{name}` | — | `200 OK` policy config + `ETag`, `404` |
| `PUT` | `/trafficcontrol/admin/policies/{name}` | `If-Match: "<v>"` (or `*`), policy JSON | `201 Created` / `200 OK` (`200` with unchanged version if identical), `400`, `412`, `422` validation details, `428`, `503` |
| `DELETE` | `/trafficcontrol/admin/policies/{name}` | `If-Match: "<v>"` | `204 No Content`, `404`, `409 policy-in-use` (if bound to route/annotation), `412`, `428` |
| `POST` | `/trafficcontrol/admin/rollback` | `If-Match: "<v>"`, `{"toVersion": 1}` | `200 OK` + `ETag`, `400`, `404`, `409`, `412`, `428` |
| `GET` | `/trafficcontrol/admin/audit?limit=50` | — | `200 OK` `{entries: [...]}` |

The 1.0.1 candidate accepts only a positive JSON integer as `toVersion` and rejects extra rollback fields with 400. Send the current quoted ETag in `If-Match`. Malformed tags return 412. The wildcard and bare numeric version remain supported. Admin problem types use `trafficcontrol.problem.base-uri`. Startup checks also cover the rollback path. A polling interval below one second produces a `W-001` warning and uses one second.

In Redis mode, commits run an atomic Lua compare-and-set on `tc:{namespace}:policies` + `tc:{namespace}:policies:audit` (`LRANGE` capped history) and publish invalidations via Redis Pub/Sub (`tc:{namespace}:policies:channel`) backed by `PolicyPollScheduler`. Pre-operation `pollAndSync()` ensures even secondary instances reject stale `If-Match` headers accurately.

> `"LEAKY_BUCKET"` is accepted seamlessly as a JSON alias for `Algorithm.GCRA` in both YAML configuration and Admin API payloads.

---

## 11. Observability: Micrometer, Prometheus, Logs & Health

With `trafficcontrol-metrics` and a Micrometer registry, the starter registers the following meters as their features become active. Client identities are excluded from tags.

| Meter Name | Type | Tags | Meaning |
|---|---|---|---|
| `trafficcontrol.requests` | Counter | `policy`, `outcome` (`allow`/`reject`), `rule`, `degraded` (`true`/`false`) | Decision count |
| `trafficcontrol.decision.latency` | Timer | `policy` | Engine evaluation duration (histogram enabled) |
| `trafficcontrol.degraded` | Counter | `policy`, `mode` (`fail_open`/`fail_closed`) | Degraded evaluations during Redis outages |
| `trafficcontrol.breaker.state` | Gauge | `store` (`redis`) | `0` (`CLOSED`), `1` (`HALF_OPEN`), `2` (`OPEN`) |
| `trafficcontrol.policy.version` | Gauge | — | Current active policy snapshot version |
| `trafficcontrol.adaptive.factor` | Gauge | `policy` | Current AIMD rate multiplier (`m_min..1.0`) |
| `trafficcontrol.adaptive.signal` | Gauge | `policy` (1.0.1+), `name` (`cpu`, `inflight_ratio`, `p95_ms`, `err5xx`) | Latest sampled adaptive telemetry value |
| `trafficcontrol.adaptive.decreases` | Counter | `policy` | Adaptive step-down count |
| `trafficcontrol.adaptive.increases` | Counter | `policy` | Adaptive step-up recovery count |
| `trafficcontrol.adaptive.signal_errors` | Counter | `signal` | Invalid/NaN/failing adaptive signal intervals |

### Sample Prometheus Queries
- Rejection rate by policy: `sum(rate(trafficcontrol_requests_total{outcome="reject"}[1m])) by (policy)`
- Fail-closed outage alerts: `increase(trafficcontrol_degraded_total{mode="fail_closed"}[5m]) > 0`
- Version drift across pods sharing one job and deployment: `max by (job) (trafficcontrol_policy_version) != min by (job) (trafficcontrol_policy_version)`

### Actuator Health Indicator (`/actuator/health`)
- **Local mode:** `UP` with `store=local`, `policyVersion`, `policiesCount`.
- **Redis mode:** Adds `circuitBreaker` (`CLOSED`/`HALF_OPEN`/`OPEN`). When `OPEN`, stays `UP` with `degraded=true` if all policies are `FAIL_OPEN`, and flips to `DOWN` (`HTTP 503`) if global `fail-mode=FAIL_CLOSED` or any policy uses `FAIL_CLOSED`.

### Structured JSON Decision Logs
Rejections and degraded decisions log via `DecisionLoggerListener` with sanitized JSON escaping (`key_hash` truncated SHA-256, never raw client keys):
```json
{"event":"rate_limit","policy":"login","outcome":"reject","rule":"per-min","key_hash":"8001c27439650c5c","remaining":0,"retry_after_ms":19986,"degraded":false}
```

---

## 12. Using `trafficcontrol-core` Standalone (Pure Java)

If you want rate limiting in a plain Java daemon, gRPC interceptor, or non-Spring app without Spring Boot dependencies (`trafficcontrol-core` + `trafficcontrol-store-local` or `trafficcontrol-store-redis`):

```java
RateLimitStore store = new LocalRateLimitStore();
RateLimitEngine engine = new DefaultRateLimitEngine(store);

Policy policy =
    Policy.builder("api-quota")
        .key(RateLimitKey.USER)
        .rules(
            List.of(
                new RateRule("burst", Algorithm.TOKEN_BUCKET, 20, Duration.ofSeconds(10), 40),
                new RateRule("daily", Algorithm.FIXED_WINDOW, 10_000, Duration.ofDays(1), 10_000)))
        .build();

Decision decision = engine.evaluate(new RequestContext("8001c27439650c5c", "api-quota", null, 1), policy);
if (!decision.allowed()) {
  // Reject the request. Use decision.retryAfter() to communicate a retry delay.
}
```

---

## 13. Startup Validation Codes (`V-001`–`V-030`) & Troubleshooting

Configuration errors fail cleanly via `TrafficControlFailureAnalyzer` with human-readable `[V-*]` diagnostics instead of buried bean-creation stack traces. Warnings log `[V-*]` and continue startup.

| Code | Sev | Meaning & Resolution |
|---|---|---|
| `V-001` | E | Policy name must match `^[a-z][a-z0-9-]{1,62}$` (lowercase letters, digits, hyphens) |
| `V-002` | E | Policy must define 1–8 rate rules, a `concurrency` block, or `plans` |
| `V-003` | E | Rule IDs must match `^[a-z0-9-]{1,32}$` and be unique within a policy |
| `V-004` | E | `requests` must be `1..1,000,000,000` |
| `V-005`, `V-006` | E | `window` must match `^\d+(ms\|s\|m\|h\|d)$` in range `1ms..7d` |
| `V-007` | E | `burst >= 1` only allowed on `TOKEN_BUCKET`/`GCRA`; `requests * windowMs` and `burst * windowMs` must be `<= 4e15` |
| `V-008` | E | `GCRA` emission interval must be `>= 1us` (`requests <= windowMs * 1000`). Burst times the rounded-up interval must be at most 4 × 10¹⁵ microseconds. |
| `V-009` | E | `SLIDING_WINDOW_LOG` capped at `<= 10,000` requests/window |
| `V-010`, `V-011`, `V-013` | E | `concurrency.max` `1..100,000`; `lease-ttl` `1s..1h`; `wait` `0ms..30s` |
| `V-012` | W | `concurrency.lease-ttl` is shorter than `spring.mvc.async.request-timeout` or `server.tomcat.connection-timeout` |
| `V-014` | E | Missing `key-resolver`, `api-key-header`, or `claim` for selected `RateLimitKey` (or invalid SpEL `keyExpression`) |
| `V-015` | E | `fail-mode` must be `FAIL_OPEN`/`FAIL_CLOSED`; `fail-closed-status` must be `429` or `503` |
| `V-016` | E | Invalid `on-missing-key` strategy |
| `V-017` | E | Plan overrides must declare positive valid `requests`, `window`, `burst` bounds, and `GCRA` precision |
| `V-018` | E | Path rules must have non-blank pattern, unique `(method, path)`, and valid `policy` reference |
| `V-019` | W | Distinct path rules of equal Ant specificity overlap (e.g. `/api/*/items` vs `/api/v1/*`) |
| `V-020`, `V-021` | E | `@RateLimitPolicy` references unknown policy, or `@RateLimit` + `@RateLimitPolicy` combined on one element |
| `V-022` | E | Invalid `store`, invalid/missing `redis.url` / `redis.namespace`, or negative timeouts |
| `V-023` | E | Adaptive `min-multiplier` must be in `(0, 1)` and `target-p95` `>= 1ms` |
| `V-024` | E/W | Unknown properties become warnings with `strict: false`. Unsupported schema versions always fail startup. |
| `V-025`, `V-026` | E | Malformed CIDR in `trusted-proxies`, or invalid `headers.style` |
| `V-027` | E | `admin.enabled=true` requires a `SecurityFilterChain` bean protecting the admin path |
| `V-028` | W | Duplicate identical rules inside one policy |
| `V-029` | E | `COMPOSITE` requires 2–3 distinct components from `{USER, IP, API_KEY, JWT_CLAIM, TENANT, ENDPOINT}`; forbidden for other keys |
| `V-030` | E/W | `TENANT` requires `tenant.name`; `tenant.source: HEADER` emits a warning |

### Common Troubleshooting
- **Startup fails with `[V-024] Unknown configuration key`:** Check indentation/spelling in `application.yml` (for instance `fail-mode`, not `on-failure`) or temporarily set `trafficcontrol.strict=false` while migrating properties.
- **All users share one limit behind NGINX/ALB:** Configure `trafficcontrol.trusted-proxies` with your load balancer CIDR (`10.0.0.0/8`, `172.16.0.0/12`) so `RateLimitKey.IP` trusts `X-Forwarded-For`.
- **`PUT /trafficcontrol/admin/policies/...` returns `412 Precondition Failed`:** Re-fetch `GET /policies` or `GET /policies/{name}`, read the current `ETag` header, and retry with `If-Match: "<version>"`.
- **`PUT /trafficcontrol/admin/policies/...` returns `403 Forbidden`:** Ensure the authenticated principal holds the `TRAFFICCONTROL_ADMIN` authority (mapped via `GrantedAuthority("ROLE_TRAFFICCONTROL_ADMIN")` in Spring Security).
- **Redis Cluster throws `CROSSSLOT`:** Verify custom direct calls to `RedisRateLimitStore` are not using keys without `RedisKeyFormatter` and that `trafficcontrol.redis.namespace` does not contain `{` or `}`.
