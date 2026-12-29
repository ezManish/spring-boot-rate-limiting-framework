# 06 — Policy Specification

A **policy** = rate rules + concurrency + identity + endpoint + plan. Policies are immutable, versioned snapshots. YAML shape follows `01_PRD.md §10.3`.

## 1. Working configuration

This example uses the Redis store module. Use a distinct namespace for each deployment. The [configuration reference](USER_GUIDE.md#2-configuration-schema-trafficcontrol) covers optional fields.

```yaml
trafficcontrol:
  store: redis
  redis:
    url: redis://localhost:6379
    namespace: example-api
  policies:
    login:
      key: IP
      fail-mode: FAIL_CLOSED
      rules:
        - { id: login-ip, requests: 5, window: 1m }
    heavy-report:
      key: USER
      on-missing-key: REJECT
      rules:
        - { id: hourly, requests: 100, window: 1h }
      concurrency: { max: 3, wait: 0ms, lease-ttl: 30s }
  rules:
    - { path: /api/login, method: POST, policy: login }
    - { path: /api/reports/**, policy: heavy-report }
```

## 2. Algorithms

| Value | State per key | Notes |
|---|---|---|
| `TOKEN_BUCKET` | tokens, lastRefill | Bursts up to `burst`; default |
| `GCRA` (alias `LEAKY_BUCKET`) | theoretical arrival time (TAT) | One value per key; smooth rate; low memory; leaky-bucket-as-meter |
| `FIXED_WINDOW` | count, windowStart | Cheapest; up to 2× burst at window edge |
| `SLIDING_WINDOW_COUNTER` | prevCount, currCount, windowStart | Weighted estimate; bounded error |
| `SLIDING_WINDOW_LOG` | timestamp set | Exact; O(n) memory per key; capped at 10,000 requests per window |

Leaky-bucket-as-queue (shaping) is an **overflow strategy**, not an algorithm (Could, last in cut order).

## 3. Field Rules

| Field | Rule |
|---|---|
| `window` | `^\d+(ms\|s\|m\|h\|d)$`, 1 ms to 7 days |
| `requests`, `concurrency.max` | integer ≥ 1 |
| `burst` | ≥ 1; default `requests`; rejected for window algorithms |
| `concurrency.lease-ttl` | defaults to 30s, choose for expected handler duration |
| `fail-mode` | enum; missing → global default |
| `rules[].id` | unique within policy |
| `algorithm` | enum above; unknown → startup failure |

Startup validation fails fast with policy + field in the message (FR-46).

## 4. Evaluation Semantics
1. Resolve policy: method annotation > class annotation > path rule (most specific) > no throttling.
2. Resolve identity key; apply plan override.
3. Apply adaptive multiplier to rate limits (if enabled).
4. Evaluate **all rate rules and the concurrency rule in one atomic step** (Redis: one Lua script; local: striped locking). Commit only if every rule passes; otherwise consume no quota or permits. No token refund logic exists or is needed.
5. The engine selects the lowest remaining ratio on approval and the longest retry delay on rate denial. Problem details omit rule names by default.
6. Permit released on completion (separate call); lease TTL reclaims lost permits.

## 5. Failure Semantics

| Mode | Behavior when store unreachable / breaker open |
|---|---|
| FAIL_OPEN | Allow, `degraded=true`, `trafficcontrol.degraded` counter |
| FAIL_CLOSED | Reject with **429** (status configurable), problem type `store-unavailable`, positive `Retry-After` |

Examples: `login` → FAIL_CLOSED; `products` → FAIL_OPEN.

## 6. Live Updates
Validate → compile to `PolicySnapshot(version=N+1)` → store + publish the version → instances fetch, validate, **atomically swap**. Invalid snapshot rejected, last-known-good kept. Poll fallback if a pub/sub message is missed. In-flight requests finish on the snapshot they started with. The admin API is disabled by default. When enabled, it requires authorization and records policy changes in the audit log.

## 7. Examples

Place these entries under `trafficcontrol.policies`.
```yaml
login:   { key: IP,   fail-mode: FAIL_CLOSED, rules: [{requests: 5, window: 1m}] }
search:  { key: USER, rules: [{algorithm: GCRA, requests: 10, window: 1s},
                              {algorithm: SLIDING_WINDOW_COUNTER, requests: 1000, window: 1h}] }
export:  { key: USER, rules: [{requests: 20, window: 1m}], concurrency: {max: 2, lease-ttl: 5m} }
```

## 8. Key-Resolution Failure Behavior (`on-missing-key`)
Applies when the configured key type cannot be resolved (for example `USER` on an unauthenticated request, missing API-key header, missing JWT claim).

| Value | Behavior |
|---|---|
| `FALLBACK_IP` (default) | Use the client IP key |
| `ANONYMOUS` | Use one shared bucket per policy for all unidentified callers |
| `SKIP` | Bypass evaluation. Use only when unidentified traffic may proceed |
| `REJECT` | 429 with problem kind `identity-required` |

If even the IP cannot be determined (no remote address), the value is treated as unresolved and the same setting applies (`FALLBACK_IP` degrades to `ANONYMOUS`). IP resolution always honors `trusted-proxies`.

## 9. Validation rules

See the [validation code reference](USER_GUIDE.md#13-startup-validation-codes-v-001v-030--troubleshooting) for V-001 through V-030, including severity and supported bounds. The starter validates named policies, path mappings, annotations and store settings at startup. Unknown configuration properties are errors in strict mode. Unsupported schema versions always fail. A rejected live edit leaves the active version unchanged.

## 10. Key Types (final, ADR-037)
Every key is resolved to a string, then hashed (`clientHash`, [identity and privacy](07_DATA_MODEL.md#5-identity-and-privacy)). Resolution failure follows `on-missing-key` (§8).

| Type | Resolved from | Notes |
|---|---|---|
| `USER` | Authenticated principal name | Needs authentication; otherwise unresolved |
| `IP` | Client IP honoring `trusted-proxies` | Never trusts `X-Forwarded-For` from untrusted sources |
| `API_KEY` | Header `api-key-header` (default `X-API-Key`) | Stored only as a hash |
| `JWT_CLAIM` | Claim `claim` (default `sub`) of the authenticated JWT | |
| `TENANT` | `tenant.source: CLAIM` (default) reads claim `tenant.name`; `HEADER` reads that header | HEADER is spoofable unless set by a trusted gateway (V-030) |
| `ENDPOINT` | HTTP method and matched MVC route template, with request URI fallback if unavailable | Bounded cardinality; typically used inside `COMPOSITE` |
| `GLOBAL` | Constant `global` | One shared bucket per policy |
| `COMPOSITE` | Length-prefixed encoding of 2–3 components, then hashed | |
| `CUSTOM` | Bean `key-resolver` implementing `RateLimitKeyResolver` | Core SPI is framework-neutral (`RateLimitContext`) |

**Plans:** `PLAN` is deliberately not a key type. Plan-specific limits come from `plans:` selected by a `PlanResolver` (default: JWT claim `plan`, absent ⇒ base rules). A shared cap per plan is expressed with a `CUSTOM` key that returns the plan name.
