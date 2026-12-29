# Changelog

All notable changes to this project are documented in this file.

The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## 1.0.1

Released on 29 December 2026 (UTC). [Maven Central](https://central.sonatype.com/artifact/io.github.ezmanish/trafficcontrol-bom/1.0.1) · [GitHub release and SBOMs](https://github.com/ezManish/spring-boot-rate-limiting-framework/releases/tag/v1.0.1) · [Release checks](docs/28_VERIFICATION.md#101-release-checks)

### Fixed

- Equivalent IPv6 literals in the two trusted forwarding headers now agree. The resolver preserves the selected address spelling for existing quota keys and rejects numeric forwarded ports above 65535.
- Active adaptive controllers survive unrelated snapshot swaps, history eviction, garbage collection and freeze toggles. Removing or disabling a policy or changing its adaptive minimum or target starts a fresh controller.
- Startup diagnostics identify null path rules (V-018), invalid Redis topology refresh periods (V-022) and polling below the one-second floor (W-001). Admin startup checks handle a trailing slash and include the rollback path.
- Admin problem types use the configured base URI, including invalid policy responses.

### Compatibility

- Rollback requires exactly one positive integer field, `toVersion`. Strings and extra fields return 400. Malformed or mismatched `If-Match` values return 412. The wildcard, bare current version and quoted current ETag still work.
- Adaptive signal gauges now include a `policy` tag. Update dashboards that expect one series per signal.
- Standalone engines retain up to 4,096 recently used adaptive controllers outside the managed policy snapshot. Applications with a larger active set can register it via `synchronizeAdaptivePolicies`.

## 1.0.0

Released on 29 December 2026. [Maven Central](https://central.sonatype.com/artifact/io.github.ezmanish/trafficcontrol-bom/1.0.0) · [GitHub release and SBOMs](https://github.com/ezManish/spring-boot-rate-limiting-framework/releases/tag/v1.0.0) · [Verification](docs/28_VERIFICATION.md)

### Migration from 0.1.0

Set the TrafficControl BOM to `io.github.ezmanish:trafficcontrol-bom:1.0.0`. Verify the dependency tree, trusted proxy configuration, resolver selection and policy JSON before rolling out the change.

### Release preparation

- Add a [candidate workflow](.github/workflows/release-checks.yml) for the standalone consumer and Windows showcase. Run it before submitting signed artifacts.
- Align the standalone consumer with Tomcat 10.1.63, Jackson 2.23.0, Netty 4.1.142.Final and Log4j 2.26.1. Manage Commons Compress 1.28.0 and Commons Lang 3.20.0 in the reactor. See [remaining advisory matches](DEPENDENCY_OVERRIDES.md).
- Credit Manish Kumar and Ishita Katiyar in project metadata, documentation and new GitHub release notes.

- Upgrade Astro, Starlight and Sharp and patch the SVG dependency tree. The documentation build requires Node.js 22.23.4 or newer.

### Repository layout

- Moved the standalone Maven consumer to [integration-tests/consumer](integration-tests/consumer/README.md). Its launchers are now `run-consumer.sh` and `run-consumer.ps1`. Its default Redis namespace is `consumer`. Set `REDIS_NAMESPACE` explicitly to reuse existing test keys. The demo remains in the root reactor.
- Moved the [Windows showcase](demo/run-showcase.ps1) into the demo project. It now selects the current executable JAR even when sources, Javadocs or older builds are present.

### Upgrade notes

- **Proxy identity (TC-QA-01, 02)** — Repeated forwarding headers are evaluated in wire order. Configure trusted proxies to strip client-supplied forwarding headers. If XFF and Forwarded disagree, TrafficControl uses the immediate peer.
- **Policies (TC-QA-08, 10, 11)** — Unknown policy JSON fields return 400. Failed SpEL evaluation follows `onMissingKey`. Set `plan-resolver` explicitly to keep using a custom bean. An omitted resolver uses the JWT plan claim.
- **Dependency management (TC-QA-09)** — The BOM manages only the five TrafficControl modules. Verify the third-party versions managed by your application.
- **Arithmetic (TC-QA-12, 13)** — Clock rollback cannot double-refill a token bucket. GCRA burst tolerance above 4 × 10¹⁵ microseconds fails validation. Existing sliding counter product limits remain in place.
- **Admin and HTTP (TC-QA-17)** — Startup checks representative admin paths. Continue to protect all methods with role-based authorization. Audit policy values are objects, and the API clamps audit limits to 1–100. Unsafe or oversized request IDs receive generated identifiers. Unsupported schema versions remain startup errors even in lenient mode.
- **Redis integrations** — Use `commit` with the original snapshot for the first direct policy update. The HTTP Admin API already does this. Subscription monitoring uses `PING`.

### Performance and verification

- Avoid enumerating headers and unrelated attributes for simple built-in identities. Keep full request data available to custom resolvers and expressions.
- Reduce temporary strings and arrays in local keys, HTTP headers and Redis script calls. Only generate missing event IDs for sliding logs and concurrency leases.
- Separate HTTP latency from driver delays in the benchmark and expose [JVM tuning options](bench/verification/README.md#comparing-jvm-settings).

- Reuse parsed proxy addresses during resolution, reduce SHA-256 initialization overhead and avoid formatting disabled decision logs.
- Use locale-independent numeric formatting in decision logs.
- Add [multi-host verification and capacity results](docs/28_VERIFICATION.md) and [repeatable load drivers](bench/verification/README.md).

### Other fixes

- Added `trafficcontrol.redis.topology-refresh-period` to tune cluster recovery during silent packet loss. The default remains 30s.

- Fixed oversized cost handling across window algorithms and aligned direct store validation for nonpositive costs.
- Corrected weighted sliding-counter retry times across window boundaries in Java and Lua.
- Isolated local quota state by algorithm and removed ambiguity between standalone client and policy names containing separators.
- Reject null rule, plan and composite entries as validation errors before publishing an admin update.

- **TC-QA-03** — Corrected the standalone lease example and client-key argument order.
- **TC-QA-04, 05** — Expire abandoned breaker probes, ignore stale outcomes and distinguish script contract errors from Redis unavailability in both admission and renewal.
- **TC-QA-06, 14, 16** — Reject nonfinite multipliers, reset the overload streak after a decrease, sample across the full interval and skip unavailable CPU readings.
- **TC-QA-07** — Normalize protocol and configuration strings independently of the default locale.
- **TC-QA-15** — Reclaim expired local concurrency identities by deadline, including subsecond leases.

## [0.1.0] - 2026-12-12

First public release of **TrafficControl** (`io.github.ezmanish:trafficcontrol-*`), consolidating all fixes and verification work from `0.1.0-beta.1`–`0.1.0-beta.5`.

### Added
- Comprehensive new-user [5-Minute Quickstart](docs/QUICKSTART.md), complete [User & Operator Guide](docs/USER_GUIDE.md) (Maven/Gradle + BOM setup, full property table, SpEL variables, all 5 algorithms, concurrency/adaptive/Admin API/metrics examples, pure-Java standalone usage, and `V-001`..`V-030` troubleshooting), and overhauled root [README.md](README.md) & [docs/README.md](docs/README.md).

### Changed
- Detached CycloneDX SBOMs from Maven Central upload bundles (`cyclonedx-maven-plugin` `skipAttach=true`) and switched `central-publishing-maven-plugin` to `<checksums>required</checksums>`, reducing Maven Central uploaded bundle file count from `216` to `88` files per 7-module release while idempotently attaching module `-cyclonedx.json` SBOMs to GitHub Releases in `.github/workflows/release.yml` (documented in [docs/18_CI_CD.md](docs/18_CI_CD.md)).
- Updated standalone starter references (`README.md`, `docs/QUICKSTART.md`, `docs/USER_GUIDE.md`, and `integration-tests/consumer/`) to `0.1.0`.

## [0.1.0-beta.5] - 2026-12-12

### Added
- Built-in default HTTP adaptive telemetry (`HttpAdaptiveTelemetry` recording EWMA process CPU load, EWMA inflight concurrency ratio, interval `p95_ms`, and `err5xx` ignoring sparse `< 20`-request windows per `docs/21_ADAPTIVE_SPECIFICATION.md`), automatically wired in Spring Boot Web starters when no custom `AdaptiveSignalProvider` is supplied.
- Global adaptive kill switch (`trafficcontrol.adaptive.enabled`, default `true`) and per-policy adaptive freeze flag (`policies.<name>.adaptive.freeze`, default `false`).
- Adaptive Micrometer observability gauges/counters and transition listener (`AdaptiveEventListener`, `MetricsAdaptiveListener`) emitting `trafficcontrol.adaptive.factor`, `trafficcontrol.adaptive.signal`, `trafficcontrol.adaptive.decreases`, `trafficcontrol.adaptive.increases`, `trafficcontrol.adaptive.signal_errors`, and multiplier-change INFO logs.
- `RedisLatencyBenchmark` and archived JMH + live `redis:7` (`7.4.12`) benchmark outputs under `bench/results/` (`ENVIRONMENT.md`, `local-token-bucket.txt`, `algorithm-sweep.txt`, `multi-rule.txt`, `redis-store-latency.txt`) along with updated results in `docs/24_EVALUATION_REPORT.md` and [the project audit](docs/29_PROJECT_AUDIT.md).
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
- Full-feature consumer test matrix (`FullFeatureAuditTest` + Spring Security/OAuth2 test harness) and BOM consumption showcase in `integration-tests/consumer/`.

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
- Cross-platform `integration-tests/consumer/run-consumer.sh` runner and `/api/public` coverage in `integration-tests/consumer/run-consumer.ps1`.

### Changed
- Renamed the standalone developer test application to distinguish it from external beta testing and expanded its consumer audit tests.

### Fixed
- Fixed `integration-tests/consumer/src/main/resources/application.yml` using `fail-mode` instead of invalid `on-failure` (which silently degraded `login` to `FAIL_OPEN`).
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
