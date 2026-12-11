# Quickstart

Goal: protect an endpoint in under 5 minutes (AC-19).

1. Build the checkout with `mvn install` using JDK 21. In a Spring Boot MVC application with `spring-boot-starter-web`, add the dependency
```xml
<dependency>
  <groupId>io.github.ezmanish</groupId>
  <artifactId>trafficcontrol-spring-boot-starter</artifactId>
  <version>0.1.0-SNAPSHOT</version>
</dependency>
```
2. For Redis, also add `io.github.ezmanish:trafficcontrol-store-redis:0.1.0-SNAPSHOT`. Start a standalone server (skip this step for local mode)
```bash
docker run -d --name redis -p 6379:6379 redis:7
```
3. **Configure** (`application.yml`)
```yaml
trafficcontrol:
  store: redis            # or: local
  redis: { url: redis://localhost:6379, namespace: example-api }
  policies:
    login: { key: IP, fail-mode: FAIL_CLOSED, rules: [{ requests: 5, window: 1m }] }
```
4. **Annotate an endpoint**
```java
@RateLimit(requests = 100, window = "1m", key = RateLimitKey.USER)
@GetMapping("/api/products")
public List<Product> products() { ... }

@RateLimitPolicy("login")
@PostMapping("/api/login")
public LoginResponse login(@RequestBody LoginRequest r) { ... }
```
5. **Run and test**
```bash
for i in $(seq 1 6); do curl -s -o /dev/null -w "%{http_code}\n" -X POST localhost:8080/api/login; done
# 200 (or your normal status) ×5, then 429
curl -i -X POST localhost:8080/api/login      # shows Retry-After and X-RateLimit-* headers, problem+json body
```
6. For Prometheus, add `trafficcontrol-metrics` at the same version, `spring-boot-starter-actuator` and `micrometer-registry-prometheus`. Expose the Prometheus actuator endpoint on a secured management interface. Query `GET /actuator/prometheus` → `trafficcontrol_requests_total{policy="login",outcome="reject"}`.
7. **Next:** change limits live (admin API), add a concurrency cap, choose an algorithm per rule. See `06_POLICY_SPECIFICATION.md`.
