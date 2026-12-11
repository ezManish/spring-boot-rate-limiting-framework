# Changelog

All notable changes to this project are documented in this file.

The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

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
