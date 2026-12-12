# Changelog

All notable changes to this project are documented in this file.

The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [0.1.0] - 2026-12-12

First public release of **TrafficControl** (`io.github.ezmanish:trafficcontrol-*`), consolidating all fixes and verification work from `0.1.0-beta.1`–`0.1.0-beta.5`.

### Added
- Comprehensive new-user [5-Minute Quickstart](docs/QUICKSTART.md), complete [User & Operator Guide](docs/USER_GUIDE.md) (Maven/Gradle + BOM setup, full property table, SpEL variables, all 5 algorithms, concurrency/adaptive/Admin API/metrics examples, pure-Java standalone usage, and `V-001`..`V-030` troubleshooting), and overhauled root [README.md](README.md) & [docs/README.md](docs/README.md).

### Changed
- Detached CycloneDX SBOMs from Maven Central upload bundles (`cyclonedx-maven-plugin` `skipAttach=true`) and switched `central-publishing-maven-plugin` to `<checksums>required</checksums>`, reducing Maven Central uploaded bundle file count from `216` to `88` files per 7-module release while idempotently attaching module `-cyclonedx.json` SBOMs to GitHub Releases in `.github/workflows/release.yml` (documented in [docs/18_CI_CD.md](docs/18_CI_CD.md)).
- Updated standalone starter references (`README.md`, `docs/QUICKSTART.md`, `docs/USER_GUIDE.md`, and `alpha-test/`) to `0.1.0`.

## [0.1.0-beta.5] - 2026-12-12

### Added
- Built-in default HTTP adaptive telemetry (`HttpAdaptiveTelemetry` recording EWMA process CPU load, EWMA inflight concurrency ratio, interval `p95_ms`, and `err5xx` ignoring sparse `< 20`-request windows per `docs/21_ADAPTIVE_SPECIFICATION.md`), automatically wired in Spring Boot Web starters when no custom `AdaptiveSignalProvider` is supplied.
- Global adaptive kill switch (`trafficcontrol.adaptive.enabled`, default `true`) and per-policy adaptive freeze flag (`policies.<name>.adaptive.freeze`, default `false`).
- Adaptive Micrometer observability gauges/counters and transition listener (`AdaptiveEventListener`, `MetricsAdaptiveListener`) emitting `trafficcontrol.adaptive.factor`, `trafficcontrol.adaptive.signal`, `trafficcontrol.adaptive.decreases`, `trafficcontrol.adaptive.increases`, `trafficcontrol.adaptive.signal_errors`, and multiplier-change INFO logs.
- `RedisLatencyBenchmark` and archived JMH + live `redis:7` (`7.4.12`) benchmark outputs under `bench/results/` (`ENVIRONMENT.md`, `local-token-bucket.txt`, `algorithm-sweep.txt`, `multi-rule.txt`, `redis-store-latency.txt`) along with updated results in `docs/24_EVALUATION_REPORT.md` and `report.md`.
- Expanded six-node `RedisClusterVerification` coverage for all 5 algorithms, empty/braced keys (`""`, `"{bad}{client}"`), multi-rule atomic rollback across primaries, concurrency lease `renew`/`release`/TTL expiry, `NOSCRIPT` reload, and two-instance Admin API + Cluster Pub/Sub synchronization, plus cluster container cleanup in `.github/workflows/ci.yml`.

### Fixed
- Hashed empty client keys cleanly in `RedisKeyFormatter.safeHashTag` so Redis Cluster never emits empty `{}` hash tags causing `CROSSSLOT` errors.
- Aligned Redis Lua `tc_decide.lua` `cost > burst` fast-deny semantics for `TOKEN_BUCKET` and `GCRA` (`allowed = 0`, `remaining = 0`, full retry/reset metadata, zero state mutation) with in-process core/local implementations.
- Fixed validation gaps in `PolicyConfigValidator`: `V-012` timeout warning comparing `concurrency.lease-ttl` against `spring.mvc.async.request-timeout` and `server.tomcat.connection-timeout`, `Duration.compareTo` precision on `V-011`/`V-013`, plan `burst`/GCRA validation (`V-017`), normalized composite component checking (`V-028`), Redis URL validation (`V-022`), strict YAML keys for `adaptive.*`, and deterministic Ant specificity `V-019` overlap detection.
- Escaped JSON control/quote characters in `DecisionLoggerListener`, skipped non-`REQUEST` dispatches (`DispatcherType.ERROR`/`FORWARD`/`INCLUDE`) in `RateLimitInterceptor` to avoid double-charging on error forwards, injected `Clock` into `RateLimitHeaderWriter` for accurate `RateLimit-Reset` deltas, emitted `HttpStatus.resolve(status)` titles (e.g., `503 Service Unavailable`) in `ProblemDetailsResponseWriter`, and registered `algorithmJacksonModule()` in `RedisPolicyUpdateBroadcaster`.

## [0.1.0-beta.4] - 2026-12-12

### Added
- Built-in `@RateLimit(requests = 60, window = "1m", key = RateLimitKey.USER, algorithm = Algorithm.SLIDING_WINDOW_LOG)` enforcement on `PolicyAdminController` per authenticated admin actor for strict 60/min bursts (skipping when test-only interceptor instances omit `RateLimitEngine`).
- `@ConfigurationPropertiesBinding` converter and Jackson module (`algorithmJacksonModule`) so `"LEAKY_BUCKET"` deserializes cleanly to `Algorithm.GCRA` in both YAML configuration and Admin JSON payloads.
- Full-feature alpha test matrix (`FullFeatureAuditTest` + Spring Security/OAuth2 test harness) and BOM consumption showcase in `alpha-test/`.

### Fixed
- Deferred compilation failures in `PolicyRegistry.forStartup` and filtered invalid CIDRs in `trafficControlClientIpResolver` so `V-004`, `V-006`, `V-007`, `V-009`, `V-023`, and `V-025` report clean `[V-*]` `InvalidConfigurationException` diagnostics via `TrafficControlFailureAnalyzer` instead of failing inside `@Bean` creation.
- Validated `PolicyConfigValidator` (including `V-018` path rules) before invoking `PolicyRegistry.setAvailablePlanResolvers` / `setAdaptiveAvailable` so `V-018` errors are never masked by `V-020`.
- Added validation check for `adaptive.target-p95` duration syntax and negative `burst` bounds (`V-023` / `V-007`).
- Updated `PolicyAdminController.putPolicy` so identical policy updates return `200 OK` without incrementing snapshot version or writing duplicate audit records.
- Implemented `SmartLifecycle` on `PolicyPollScheduler` (starting polling and Pub/Sub subscription strictly after `SmartInitializingSingleton` validation and bean registration complete) and logged ignored incompatible remote revisions in `PolicyRegistry.updateSnapshot`.

## [0.1.0-beta.3] - 2026-12-12

### Added
- Strict YAML schema validation (`V-024`) failing startup on unknown `trafficcontrol.*` keys (with `trafficcontrol.strict=false` opt-out and `schema-version: 1` check).
- Resilient lazy connection proxy for Redis Cluster (`ResilientClusterConnection`) matching Standalone startup resilience, plus comma-separated cluster seed URLs and configurable `redis.command-timeout`, `redis.connect-timeout`, `redis.ssl`, `redis.username`, and `redis.password`.
- Automatic Redis Pub/Sub reconnection inside `PolicyPollScheduler` when Redis becomes reachable after an offline startup.
- Multi-instance Admin API pre-operation sync so secondary nodes pull the latest Redis policy snapshot version before `If-Match` checks.
- Pure-concurrency remaining permit reporting (`max - active`) in both `tc_decide.lua` and `LocalRateLimitStore`.
- CycloneDX SBOM generation in the Maven `release` profile and `-Pintegration` verification gate in `.github/workflows/release.yml`.
- Cross-platform `alpha-test/run-alpha-test.sh` runner and `/api/public` coverage in `alpha-test/run-alpha-test.ps1`.

### Changed
- Renamed `beta-test/` to `alpha-test/` (`com.example.alphatest`, `trafficcontrol-alpha-test`) to clearly separate developer alpha testing from external user beta testing, and expanded standalone consumer audit tests.

### Fixed
- Fixed `alpha-test/src/main/resources/application.yml` using `fail-mode` instead of invalid `on-failure` (which silently degraded `login` to `FAIL_OPEN`).
- Bypassed `RateLimitStore` cleanly in `DefaultRateLimitEngine` (and guarded empty keys in `RedisRateLimitStore`) when a plan-only policy has no matching plan and no fallback rule, avoiding keyless `EVALSHA` calls in Redis Cluster and omitting `X-RateLimit-Limit: 0` headers.
- Excluded deterministic Lua/slot errors (`TC_ERR_ARGS`, `TC_ERR_VERSION`, `CROSSSLOT`) from tripping the Redis `CircuitBreaker`.
- Hardened `RedisKeyFormatter` against `{` / `}` characters in direct Java callers and rejected braces in Redis namespaces.
- Updated `RateLimitHealthIndicator` to stay `UP` (with `degraded=true` detail) when all policies are `FAIL_OPEN` and mark `DOWN` only when `FAIL_CLOSED` is active.
- Registered Jackson modules consistently across `RedisPolicyUpdateSubscriber`, `PolicyAdminController`, and `PolicyRegistry`.

## [0.1.0-beta.2] - 2026-12-11

### Fixed
- Hardened `@RateLimit` (`keyExpression`, `onFailure`, startup annotation validation), Redis standalone startup resilience (`ResilientStandaloneConnection`), millisecond windows, plan-only validation, CI Maven Central mirror, and local single-rule hot path.

## [0.1.0-beta.1] - 2026-12-11

### Added
- Initial Maven Central release of `trafficcontrol-core`, `trafficcontrol-store-local`, `trafficcontrol-store-redis`, `trafficcontrol-metrics`, `trafficcontrol-spring-boot-starter`, `trafficcontrol-bom`, and `trafficcontrol-parent`.
