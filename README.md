<p align="center">
  <img src="website/public/favicon.svg" width="72" height="72" alt="TrafficControl" />
</p>

<h1 align="center">TrafficControl</h1>

<p align="center">
  Declarative distributed rate limiting, concurrency permit leases, and adaptive load shedding for <strong>Java 21+</strong> and <strong>Spring Boot 3.5.x (Servlet MVC)</strong>.
</p>

<p align="center">
  Created and maintained by <strong><a href="https://github.com/ezManish">Manish Kumar</a></strong> and <strong><a href="https://github.com/Ishita-Katiyar-06">Ishita Katiyar</a></strong>
</p>

<p align="center">
  <a href="https://github.com/ezManish/spring-boot-rate-limiting-framework/actions/workflows/ci.yml"><img src="https://github.com/ezManish/spring-boot-rate-limiting-framework/actions/workflows/ci.yml/badge.svg" alt="CI" /></a>
  <a href="https://central.sonatype.com/artifact/io.github.ezmanish/trafficcontrol-bom"><img src="https://img.shields.io/maven-central/v/io.github.ezmanish/trafficcontrol-bom?versionPrefix=0.1.0" alt="Maven Central" /></a>
  <a href="https://opensource.org/licenses/Apache-2.0"><img src="https://img.shields.io/badge/License-Apache_2.0-blue.svg" alt="License" /></a>
</p>

**TrafficControl** is a modular, production-focused rate-limiting and concurrency-control framework for **Java 21+** and **Spring Boot 3.5.x (Servlet MVC)**. It combines rate limits, in-flight concurrency leases, client identity resolution, subscription plan overrides, adaptive throttling, and live multi-instance policy synchronization into one declarative policy engine.

> **Documentation Website:** Browse the searchable [TrafficControl Reference Docs](https://ezmanish.github.io/spring-boot-rate-limiting-framework/) (built with Astro Starlight under `website/`), or start directly with the [5-Minute Quickstart](docs/QUICKSTART.md) and [User Guide](docs/USER_GUIDE.md).

---

## Why TrafficControl?

- **One-annotation onboarding, zero boilerplate:** Protect endpoints immediately with `@RateLimit(...)`, `@RateLimitPolicy("name")`, or YAML URL `rules[]`—works in-process (`local` mode) with zero external services, then switches cleanly to distributed `redis` or Redis Cluster via config.
- **Atomic multi-rule + concurrency evaluation:** Evaluate up to 8 rate rules (e.g. burst per-second + hourly cap) *plus* an in-flight concurrency lease inside a single atomic Redis Lua `EVALSHA` script (`tc_decide.lua`) or per-key local lock—never partially consuming permits when a stricter rule rejects.
- **Five algorithms, identical Local/Lua semantics:** `TOKEN_BUCKET`, `GCRA` (alias `LEAKY_BUCKET`), `FIXED_WINDOW`, `SLIDING_WINDOW_COUNTER`, and `SLIDING_WINDOW_LOG` validated by a shared conformance suite.
- **Standalone core with zero framework lock-in:** `trafficcontrol-core` has zero Spring, Servlet, Redis, or Micrometer dependencies.
- **Production Redis & Cluster resilience:** Lazy connection proxies so apps still start if Redis is temporarily down, same-slot Cluster `{key}` hashing, `NOSCRIPT` reload, built-in circuit breaker, and per-policy `FAIL_OPEN` / `FAIL_CLOSED` modes (`429` or `503`).
- **Live Admin REST API + Multi-Node Sync:** Optimistic locking (`ETag` / `If-Match`), rollback across retained snapshots, distributed audit log, and atomic Redis Pub/Sub + polling fallback.
- **Standards-compliant HTTP & Observability:** Legacy (`X-RateLimit-*`) and/or IETF (`RateLimit-*`) headers, RFC 9457 `application/problem+json` responses, Actuator `trafficControl` health indicator, Micrometer metrics, and structured JSON logs.

---

## Artifacts & Requirements

- **Java:** 21+
- **Spring Boot:** 3.5.x (`spring-boot-starter-web` Servlet MVC)
- **Redis (optional, for distributed mode):** Redis `6.2`, `7`, or `8` (Standalone or Cluster)
- **Maven Central examples:** `0.1.0`
- **Source candidate:** `1.0.0` (publication pending)

To evaluate 1.0.0, run `mvn -B install` from this checkout and change the BOM version below to `1.0.0`. For a local Gradle build, include `mavenLocal()` in the repositories. Review the [migration notes](CHANGELOG.md#100-candidate) and [release checks](docs/18_CI_CD.md#4-release).

| Artifact | Purpose |
|---|---|
| `io.github.ezmanish:trafficcontrol-bom` | Bill of Materials aligning all TrafficControl module versions |
| `io.github.ezmanish:trafficcontrol-spring-boot-starter` | Spring Boot auto-configuration, MVC interceptor, Admin API, validation (`store-local` included) |
| `io.github.ezmanish:trafficcontrol-store-redis` | Optional distributed store (Standalone Redis & Redis Cluster via Lettuce + Lua) |
| `io.github.ezmanish:trafficcontrol-metrics` | Optional Micrometer metrics, Actuator gauges, and structured decision logs |
| `io.github.ezmanish:trafficcontrol-core` | Pure-Java engine, 5 algorithms, adaptive AIMD controller, SPIs (zero external deps) |
| `io.github.ezmanish:trafficcontrol-store-local` | Pure-Java Caffeine-backed local in-memory `RateLimitStore` |

---

## 60-Second Setup

### 1. Add Dependencies

**Maven (`pom.xml`):**

```xml
<dependencyManagement>
  <dependencies>
    <dependency>
      <groupId>io.github.ezmanish</groupId>
      <artifactId>trafficcontrol-bom</artifactId>
      <version>0.1.0</version>
      <type>pom</type>
      <scope>import</scope>
    </dependency>
  </dependencies>
</dependencyManagement>

<dependencies>
  <dependency>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-web</artifactId>
  </dependency>
  <dependency>
    <groupId>io.github.ezmanish</groupId>
    <artifactId>trafficcontrol-spring-boot-starter</artifactId>
  </dependency>

  <!-- Optional: add for distributed Redis / Cluster enforcement -->
  <dependency>
    <groupId>io.github.ezmanish</groupId>
    <artifactId>trafficcontrol-store-redis</artifactId>
  </dependency>

  <!-- Optional: add for Micrometer / Prometheus metrics & structured logging -->
  <dependency>
    <groupId>io.github.ezmanish</groupId>
    <artifactId>trafficcontrol-metrics</artifactId>
  </dependency>
</dependencies>
```

**Gradle (`build.gradle.kts`):**

```kotlin
dependencies {
    implementation(platform("io.github.ezmanish:trafficcontrol-bom:0.1.0"))
    implementation("org.springframework.boot:spring-boot-starter-web")
    implementation("io.github.ezmanish:trafficcontrol-spring-boot-starter")

    // Optional: Redis + Metrics
    implementation("io.github.ezmanish:trafficcontrol-store-redis")
    implementation("io.github.ezmanish:trafficcontrol-metrics")
}
```

### 2. Protect Endpoints in Code and/or `application.yml`

```java
@RestController
@RequestMapping("/api")
public class OrderController {

  // Zero-YAML local or Redis rate limit (default key = USER, falling back to client IP)
  @GetMapping("/orders")
  @RateLimit(requests = 30, window = "1m", key = RateLimitKey.IP)
  public Map<String, Object> listOrders() {
    return Map.of("orders", List.of());
  }

  // Atomic multi-rule cap: max 5/sec AND max 100/min in one evaluation
  @GetMapping("/search")
  @RateLimit(
      key = RateLimitKey.API_KEY,
      apiKeyHeader = "X-API-Key",
      rules = {
        @Limit(id = "burst", requests = 5, window = "1s", algorithm = Algorithm.GCRA),
        @Limit(id = "sustained", requests = 100, window = "1m", algorithm = Algorithm.SLIDING_WINDOW_COUNTER)
      })
  public Map<String, String> search() {
    return Map.of("status", "ok");
  }

  // Named YAML policy reference
  @PostMapping("/login")
  @RateLimitPolicy("login")
  public Map<String, String> login() {
    return Map.of("status", "authenticated");
  }
}
```

**`application.yml` (Local defaults to zero config; switch to Redis by setting `store: redis`):**

```yaml
trafficcontrol:
  store: redis # or: local (default)
  redis:
    url: redis://localhost:6379
    namespace: orders-service
  headers:
    style: BOTH # LEGACY | IETF | BOTH
  policies:
    login:
      key: IP
      fail-mode: FAIL_CLOSED
      rules:
        - id: per-min
          algorithm: SLIDING_WINDOW_LOG
          requests: 5
          window: 1m
```

---

## Verified Performance Summary

Measured on Arch Linux (`Linux 7.3.8-arch1-1 x86_64`), OpenJDK `21.0.13.1`, AMD Ryzen 5 5600H, and localhost Docker `redis:7` (`v7.4.12`):

- **In-Process JMH (`local`):** `3.98–4.04 ops/us` (~4M decisions/s, `p50 ≈ 0.23–0.24 us`) across `TOKEN_BUCKET`, `GCRA`, `FIXED_WINDOW`, and `SLIDING_WINDOW_COUNTER`.
- **Live Redis `EVALSHA` (`redis`):** `9,110–12,371 ops/s` single-rule (`p50 = 78.5–102.0 us`); 4 atomic rules in a single Lua script reached `9,138.2 ops/s` (`p50 = 105.3 us`, `p95 = 137.8 us`).

Full raw benchmark logs and methodology live in [docs/24_EVALUATION_REPORT.md](docs/24_EVALUATION_REPORT.md) and [bench/results/ENVIRONMENT.md](bench/results/ENVIRONMENT.md).

---

The 1.0.0 candidate completed five sustained HTTP trials at 10,000 requests/s in each of four single-host configurations. Only the local store handled every arrival in a one-minute spike at 30,000/s. One Redis-backed application enforced all 1.44 million requests in two hours at 200/s. At 3,000/s with shared Redis, the single-host run passed two hours and the Azure run stopped after 75 minutes at the error threshold. See the [workloads and limitations](docs/28_VERIFICATION.md) and [upgrade notes](CHANGELOG.md#100-candidate).

## 1.0.0 scope and limitations

- **Spring MVC Servlet only:** The starter does not provide a reactive WebFlux filter.
- **Redis topologies:** Supports Standalone Redis and Redis Cluster (`cluster: true`); Redis Sentinel URIs are not yet supported.
- **Default adaptive telemetry scope:** Built-in `HttpAdaptiveTelemetry` aggregates one latency/5xx window across matched servlet requests. Applications running *multiple* independent `adaptive.enabled: true` policies should supply a policy-scoped `AdaptiveSignalProvider` bean.
- **Runtime Admin scope:** `PolicyAdminController` manages named `policies` (`PUT`/`DELETE`/`POST /rollback`/`GET /audit`); modifying URL `rules[]` mappings requires updating configuration on restart.
- **Spring Framework baseline:** Built on Spring Boot `3.5.16` / Spring Framework `6.2.19` with BOM overrides documented in [DEPENDENCY_OVERRIDES.md](DEPENDENCY_OVERRIDES.md).

---

## Examples and integration tests

- [Demo application](demo/) builds in the main Maven reactor. Run the [Windows PowerShell showcase](demo/run-showcase.ps1) with `.\demo\run-showcase.ps1` to try the workspace build.
- [Standalone consumer](integration-tests/consumer/README.md) resolves TrafficControl artifacts through its own Maven build. Run `mvn -f integration-tests/consumer/pom.xml verify` to check the default release.

## Documentation Index

### User & Operator Guides
- **[5-Minute Quickstart](docs/QUICKSTART.md)** — Start from zero in a fresh Spring Boot project (Maven & Gradle)
- **[Complete User Guide](docs/USER_GUIDE.md)** — Every annotation, property, key strategy, SpEL variable, algorithm, concurrency lease, adaptive controller, Admin API, Micrometer metric, standalone Core API, and `V-001..V-030` troubleshooting
- **[Operations & Deployment Runbook](docs/23_OPERATIONS_RUNBOOK.md)** — Redis sizing, eviction (`volatile-lru`), rollouts, alerts, and incident checks
- **[Evaluation & Benchmark Report](docs/24_EVALUATION_REPORT.md)** — Reproducible JMH + live `redis:7` benchmark results
- **[Changelog](CHANGELOG.md)** & **[Dependency Overrides](DEPENDENCY_OVERRIDES.md)**

### Architecture & Design Specifications
Full engineering specs (`00`–`22`) live under [`docs/`](docs/README.md), including [05 — API Specification](docs/05_API_SPECIFICATION.md), [06 — Policy Specification](docs/06_POLICY_SPECIFICATION.md), [19 — Algorithm Specification](docs/19_ALGORITHM_SPECIFICATION.md), [20 — Redis Lua Contract](docs/20_REDIS_LUA_CONTRACT.md), and [21 — Adaptive Specification](docs/21_ADAPTIVE_SPECIFICATION.md).

## Creators & Maintainers

<table>
  <tr>
    <td align="center" width="50%">
      <img src="https://avatars.githubusercontent.com/u/193204489?s=160" width="80" height="80" alt="" /><br />
      <strong>Manish Kumar</strong><br />
      Co-creator &amp; Maintainer<br />
      <a href="https://github.com/ezManish">GitHub</a> · <a href="https://www.linkedin.com/in/manish-kumar-16a2b932a/">LinkedIn</a> · <a href="https://ezmanish.vercel.app/">Portfolio</a>
    </td>
    <td align="center" width="50%">
      <img src="https://avatars.githubusercontent.com/u/101467106?s=160" width="80" height="80" alt="" /><br />
      <strong>Ishita Katiyar</strong><br />
      Co-creator &amp; Maintainer<br />
      <a href="https://github.com/Ishita-Katiyar-06">GitHub</a> · <a href="https://www.linkedin.com/in/ishita-katiyar-backend-developer/">LinkedIn</a> · <a href="https://ishita-katiyar-06.github.io/Portfolio/">Portfolio</a>
    </td>
  </tr>
</table>

[Authors](AUTHORS.md) · [Cite TrafficControl](CITATION.cff) · [Contributing](CONTRIBUTING.md)

## License

Licensed under the Apache License, Version 2.0. See [LICENSE](LICENSE) for details.

<!-- Scarf Analytics -->
<img referrerpolicy="no-referrer-when-downgrade"
     src="https://static.scarf.sh/a.png?x-pxid=712c1a72-3527-4ced-9ed6-4b59fdcf3c6e"
     alt=""
     width="1"
     height="1" />
