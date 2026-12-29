# 22 — Repository, Dependency, Versioning and Release Policy

## Enforcement status

The checked-in workflow runs Java 21 verification, formatting and a Redis 6.2/7/8 integration matrix plus a six-node cluster job. The [release workflow](../.github/workflows/release.yml) handles publication. The Maven wrapper, Java 25 and Boot 4 compatibility jobs, automated dependency updates and ArchUnit are planned gates. Use an installed Maven 3.9.x for this checkout.

## 1. Coordinates (frozen)

| Item | Value |
|---|---|
| groupId | `io.github.ezmanish` |
| Java package root | `io.github.ezmanish.trafficcontrol` |
| Project name / YAML prefix / Redis key prefix | `trafficcontrol` / `trafficcontrol` / `tc` with a configurable deployment namespace |
| Version scheme | SemVer, currently 0.x |
| License | [Apache-2.0](../LICENSE) |

## 2. Modules and Artifacts

| Directory | artifactId | Packages (under the package root) | Depends on |
|---|---|---|---|
| `core` | `trafficcontrol-core` | `.core.api`, `.core.algorithm`, `.core.concurrency`, `.core.adaptive`, `.core.spi` | nothing but the JDK (plus SLF4J API only if logging is needed [proposal]) |
| `store-local` | `trafficcontrol-store-local` | `.store.local` | `core`; Caffeine |
| `store-redis` | `trafficcontrol-store-redis` | `.store.redis` | `core`; Lettuce (`lettuce-core`) |
| `metrics` | `trafficcontrol-metrics` | `.metrics` | `core`; Micrometer core |
| `spring-boot-starter` | `trafficcontrol-spring-boot-starter` | `.spring.annotation`, `.spring.web`, `.spring.autoconfigure`, `.spring.web.admin` | `core`, `store-local`, `store-redis` (optional), `metrics` (optional), Spring Boot |
| `bench` | `trafficcontrol-bench` | `.bench` | core, local and Redis stores, JMH and Bucket4j (never published) |
| `demo` | `trafficcontrol-demo` | `.demo` | starter and metrics (never published) |
| `bom` | `trafficcontrol-bom` | — | version alignment for users |
| parent | `trafficcontrol-parent` | — | manages versions and plugins |

The [standalone consumer](../integration-tests/consumer/README.md) is a separate Spring Boot project outside the reactor. It uses `com.example.consumer` and imports the BOM like a downstream application. The release workflow does not publish this test application.

## 3. Dependency direction

Core has no dependency on the other reactor modules. The two stores and metrics depend on core independently. The starter includes the local store, with optional Redis and metrics support. Runtime modules must not depend on bench, demo or the standalone consumer.

## 4. Version policy

- Use Java 21 and installed Maven 3.9.x. The [parent POM](../pom.xml) defines the build baseline, the Spring Boot 3.5.16 dependency import and plugin versions.
- The [TrafficControl BOM](../bom/pom.xml) manages the five consumer modules. The application manages its external dependency versions. Record exceptions in the [override register](../DEPENDENCY_OVERRIDES.md).
- The Redis CI matrix covers 6.2, 7 and 8. Java 25 and 27 checks were run separately. See [verification](28_VERIFICATION.md) for the test flags.
- Review changes to the public API, serialization, supported runtimes and managed dependencies before release. Document migration steps in the changelog.

## 5. Compatibility Policy (public surface)

| Surface | Rule |
|---|---|
| Annotations (`@RateLimit`, `@RateLimitPolicy`, `@Limit`) | SemVer: no breaking change in a minor; deprecate for one minor before removal |
| YAML schema | Optional `schema-version: 1`; unknown keys are an error (fail fast) in `strict` mode (default) so typos never silently disable limits; new keys only in minors |
| SPIs | SemVer; new methods only as `default` methods in minors |
| Policy revisions | Check reader compatibility before sharing a namespace between versions. |
| Redis keys and state | Coordinate incompatible encoding changes using the [migration runbook](23_OPERATIONS_RUNBOOK.md). |
| Metrics and HTTP | Document changes to tags, headers, statuses and problem types in the changelog. |

## 6. Release packaging

Use the [release workflow](18_CI_CD.md#4-release) to publish signed Maven artifacts and attach SBOMs to tagged GitHub releases. The demo and benchmarks are excluded from publication. Keep the [changelog](../CHANGELOG.md) and compatibility notes current.

## 7. Code standards

Use Spotless for reactor Java sources and follow the [contribution guide](../CONTRIBUTING.md).
