# 5-Minute Quickstart Guide

This tutorial takes you from an empty Spring Boot application to working local and Redis-backed rate limiting, complete with headers, RFC 9457 error responses, health checks, and tests.

> **Using Maven Central `0.1.0`:** The dependency examples use released artifacts. The [upgrade notes](../CHANGELOG.md#100-candidate) describe subsequent changes.

---

To try the 1.0.0 candidate before publication, run `mvn -B install` from the repository root. Use BOM version `1.0.0` in the application below. Gradle also needs `mavenLocal()` for this local build. See the [consumer checks](../integration-tests/consumer/README.md).

## Step 1: Create a Spring Boot Project

Create a **Java 21** Maven or Gradle project on [start.spring.io](https://start.spring.io) with:
- **Spring Boot:** `3.5.x` (Servlet MVC)
- **Dependencies:** `Spring Web` (`spring-boot-starter-web`), plus `Spring Boot Actuator` (`spring-boot-starter-actuator`) if you want `/actuator/health` and metrics.

---

## Step 2: Add TrafficControl Dependencies

### Option A — Local In-Memory Mode (1 dependency, zero external infrastructure)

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
</dependencies>
```

**Gradle (`build.gradle.kts`):**

```kotlin
dependencies {
    implementation(platform("io.github.ezmanish:trafficcontrol-bom:0.1.0"))
    implementation("org.springframework.boot:spring-boot-starter-web")
    implementation("io.github.ezmanish:trafficcontrol-spring-boot-starter")
}
```

### Option B — Add Distributed Redis & Prometheus Observability

Add the optional dependencies below. The TrafficControl BOM manages TrafficControl modules. Use Spring Boot dependency management for Actuator and the Prometheus registry.

```xml
<!-- Distributed Standalone Redis & Redis Cluster enforcement -->
<dependency>
  <groupId>io.github.ezmanish</groupId>
  <artifactId>trafficcontrol-store-redis</artifactId>
</dependency>

<!-- Micrometer metrics, Circuit Breaker gauge & structured decision logs -->
<dependency>
  <groupId>io.github.ezmanish</groupId>
  <artifactId>trafficcontrol-metrics</artifactId>
</dependency>
<dependency>
  <groupId>org.springframework.boot</groupId>
  <artifactId>spring-boot-starter-actuator</artifactId>
</dependency>
<!-- Optional for Prometheus /actuator/prometheus scraping -->
<dependency>
  <groupId>io.micrometer</groupId>
  <artifactId>micrometer-registry-prometheus</artifactId>
</dependency>
```

---

## Step 3: Add Rate Limits to a Controller

You can protect endpoints inline with `@RateLimit`, with `@RateLimitPolicy("name")` backed by `application.yml`, or without annotations using URL `trafficcontrol.rules[]`.

```java
package com.example.demo;

import io.github.ezmanish.trafficcontrol.core.api.Algorithm;
import io.github.ezmanish.trafficcontrol.core.api.RateLimitKey;
import io.github.ezmanish.trafficcontrol.spring.annotation.Limit;
import io.github.ezmanish.trafficcontrol.spring.annotation.RateLimit;
import io.github.ezmanish.trafficcontrol.spring.annotation.RateLimitPolicy;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
public class DemoApiController {

  // 1. Inline single rule: 5 requests/minute per client IP
  @GetMapping("/orders")
  @RateLimit(requests = 5, window = "1m", key = RateLimitKey.IP)
  public Map<String, String> orders() {
    return Map.of("status", "ok");
  }

  // 2. Atomic multi-rule: max 3 requests/sec AND 20 requests/min
  @GetMapping("/search")
  @RateLimit(
      key = RateLimitKey.IP,
      rules = {
        @Limit(id = "burst", requests = 3, window = "1s", algorithm = Algorithm.GCRA),
        @Limit(id = "minute", requests = 20, window = "1m", algorithm = Algorithm.TOKEN_BUCKET)
      })
  public Map<String, String> search() {
    return Map.of("results", "ok");
  }

  // 3. Named YAML policy (configured in application.yml below)
  @PostMapping("/login")
  @RateLimitPolicy("login")
  public Map<String, String> login() {
    return Map.of("authenticated", "true");
  }
}
```

---

## Step 4: Configure `application.yml`

### Local Mode (No Redis needed)

Inline limits can run with the defaults. The controller above also references a named login policy, so add this configuration before starting the application.

```yaml
trafficcontrol:
  store: local
  headers:
    enabled: true
    style: BOTH # emits both X-RateLimit-* and IETF RateLimit-* headers
  policies:
    login:
      key: IP
      fail-mode: FAIL_CLOSED
      rules:
        - id: per-minute
          algorithm: SLIDING_WINDOW_LOG
          requests: 3
          window: 1m
    reports:
      key: IP
      rules:
        - { requests: 20, window: 1m }
  rules:
    - path: /api/reports/**
      method: GET
      policy: reports
```

### Distributed Redis Mode (Standalone or Cluster)

1. Start a local Redis container:
   ```bash
   docker run --rm -d --name tc-redis -p 127.0.0.1:6379:6379 redis:7
   ```
2. Keep the headers, policies and path rules above. Change the existing store setting and add the Redis block under the same `trafficcontrol` key. Set a **unique `redis.namespace`** for your application (required in Redis mode so multiple services sharing one Redis do not collide):
   ```yaml
   trafficcontrol:
     store: redis
     redis:
       url: redis://localhost:6379
       namespace: my-orders-service
       # For Redis Cluster, set cluster: true and comma-separated seeds:
       # cluster: true
       # url: redis://10.0.0.10:7000,redis://10.0.0.11:7000,redis://10.0.0.12:7000
   ```

---

## Step 5: Run and Verify with `curl`

Start your Spring Boot application (`mvn spring-boot:run`) and call `/api/orders` 6 times:

```bash
for i in $(seq 1 6); do
  curl -i -sS http://localhost:8080/api/orders
  echo "---"
done
```

- Requests `1..5` return **`HTTP 200`** with:
  ```http
  X-RateLimit-Limit: 5
  X-RateLimit-Remaining: 4   # counts down 4 -> 3 -> 2 -> 1 -> 0
  X-RateLimit-Reset: 1765500060
  RateLimit-Limit: 5
  RateLimit-Remaining: 4
  RateLimit-Reset: 12        # after request 1, one token needs replenishing
  ```
- After five rapid requests, full refill takes about 60 seconds. The next token takes about 12 seconds.
- Request `6` returns **`HTTP 429 Too Many Requests`**, `Retry-After`, `Cache-Control: no-store`, and RFC 9457 `application/problem+json`:
  ```json
  {
    "type": "urn:trafficcontrol:problem:rate-limit-exceeded",
    "title": "Too Many Requests",
    "status": 429,
    "detail": "Request rate limit exceeded.",
    "retryAfterSeconds": 12
  }
  ```

---

## Step 6: Inspect Actuator Health & Prometheus Metrics

For this local exercise, add Actuator and the metrics dependencies from Step 2. Restrict access to these endpoints before deploying. This example exposes health details to all callers.

```yaml
management:
  endpoints:
    web:
      exposure:
        include: health,info,metrics,prometheus
  endpoint:
    health:
      show-details: always
```

- **Health Check:** `curl http://localhost:8080/actuator/health` shows the `trafficControl` component (`store`, `policyVersion`, `policiesCount`, and `circuitBreaker` state in Redis mode).
- **Prometheus:** `curl http://localhost:8080/actuator/prometheus | grep trafficcontrol_` shows:
  - `trafficcontrol_requests_total{policy="login",outcome="reject",...}`
  - `trafficcontrol_decision_latency_seconds`
  - `trafficcontrol_breaker_state{store="redis"}` (`0` = CLOSED, `1` = HALF_OPEN, `2` = OPEN)
  - `trafficcontrol_policy_version`

---

## Step 7: Test Rate Limits in JUnit

Add `spring-boot-starter-test` in test scope. Place this test in the application package under `src/test/java`. Use a fresh local application context so existing Redis counters cannot affect the check.

```java
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = "trafficcontrol.store=local")
@AutoConfigureMockMvc
class RateLimitTest {

  @Autowired MockMvc mockMvc;

  @Test
  void enforcesOrderQuota() throws Exception {
    for (int i = 0; i < 5; i++) {
      mockMvc.perform(get("/api/orders")).andExpect(status().isOk());
    }
    mockMvc
        .perform(get("/api/orders"))
        .andExpect(status().isTooManyRequests())
        .andExpect(header().exists("Retry-After"))
        .andExpect(content().contentTypeCompatibleWith("application/problem+json"));
  }
}
```

> **Tip:** Spring's `MockMvc` uses `127.0.0.1` by default, so all `RateLimitKey.IP` calls in the same test share one IP bucket unless you pass distinct headers (`X-Forwarded-For` with `trusted-proxies` configured) or distinct paths/users.

---

If you started the disposable Redis container, stop it with `docker stop tc-redis`.

## Next Steps

Read the complete **[User Guide](USER_GUIDE.md)** for full details on:
- All 9 identity keys (`USER`, `JWT_CLAIM`, `TENANT`, `COMPOSITE`, `CUSTOM`, SpEL `keyExpression`) & trusted proxy CIDR configuration
- Subscription `plans` & custom `PlanResolver`
- In-flight `concurrency` caps, bounded waits, and background lease renewal
- Adaptive AIMD load-shedding (`HttpAdaptiveTelemetry`, `adaptive.freeze`, `AdaptiveSignalProvider`)
- Runtime policy updates & rollback via the secured Admin REST API
- Startup validation codes `V-001`..`V-030` and troubleshooting
