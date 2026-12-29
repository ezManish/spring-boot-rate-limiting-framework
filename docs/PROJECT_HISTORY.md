# Project history through 11 December 2026

This historical snapshot covers the first six commits and the initial audit. Commit dates are Git author dates. See the [changelog](../CHANGELOG.md) for later releases and the [verification report](28_VERIFICATION.md) for subsequent tests. See the [project audit](29_PROJECT_AUDIT.md) for the remediation record.

## Timeline

| Date | Commit | Change |
|---|---|---|
| 2026-10-08 | `88b8040` | Bootstrapped the Maven reactor and framework-independent core engine. |
| 2026-10-09 | `b4a375c` | Added Spring annotations, identity resolution, configuration validation, MVC admission, and auto-configuration. |
| 2026-10-09 | `5120a63` | Added the Redis decision script, hash-tagged keys, Redis store, and circuit breaker. |
| 2026-10-09 | `07d45ea` | Added immutable policy snapshots, Redis publication, polling, and the admin API. |
| 2026-10-09 | `a4b3a54` | Added metrics, health reporting, adaptive control primitives, and sliding-window log. |
| 2026-10-09 | `487564f` | Added security tests, the demo, JMH benchmarks, and an evaluation report. |
| 2026-12-11 | Working tree | Addressed the 32 audit findings, expanded verification, upgraded dependencies, and revised operational guidance. |

## Architecture at the time of the audit

The parent builds the BOM, core, local and Redis stores, metrics, Spring Boot starter, benchmarks, and demo. An MVC interceptor resolves the policy and identity, calls the core engine, emits headers or a problem response, and releases any concurrency permit. Local mode stores bounded state in Caffeine. Redis mode runs one atomic Lua decision per request. The admin API commits versioned policies to a namespaced Redis record and replicas synchronize through notification and polling. Cluster mode uses Lettuce topology discovery.

## Verification and evidence

The clean reactor completed with 129 passing unit and demo tests and Spotless checks. Live admission tests passed on Redis 6.2.24, 7.4.11, and 8.12.2. A six-node Redis 7 cluster test covered three primaries and replica promotion. The packaged demo returned five successful public requests followed by two 429 responses. A local JMH run is archived in `bench/results/local-token-bucket.txt`. Its measurements replace the earlier unsubstantiated performance claims in the evaluation report.

A scan of 66 public runtime Maven coordinates found three advisories in Spring Framework 6.2.19. The owner decision in ADR-025 retains Spring Boot 3.5.16. The affected features are MVC SSE fragment rendering, XsltView, and EscapedErrors. This framework does not invoke those features directly. A consuming application that uses them needs a supported vendor patch or migration to a supported Spring line. See the [updated dependency review](../DEPENDENCY_OVERRIDES.md) for the later scan, additional advisories and version overrides.

## Upgrade procedure

Set `trafficcontrol.redis.namespace` to a stable, deployment-specific value on every replica. Export the current policy map and audit records. Drain requests across all replicas. Back up Redis. Deploy every replica with the new key layout and namespace together, then restore the desired policy configuration and check quota admission, policy version, audit retrieval, and rollback. The key layout starts fresh counters. For strict continuity, keep traffic drained until the longest previous quota recovery horizon has passed. Retain the old Redis records through the rollback window. The detailed sequence is in `docs/23_OPERATIONS_RUNBOOK.md`.

## Open items at the time of the audit

The three Spring advisories remain on the chosen 6.2 line. The current CI covers Java 21 and Redis admission and cluster routing. The repository policy also calls for wrapper, additional Java and Boot compatibility, dependency update, coverage, and release gates. The JMH run covers one local workload. Distributed performance, allocation and end-to-end latency targets still need measured results. No deployment or migration has been performed in this workspace.

## Document map

`docs/00` through `docs/24` contain the charter, requirements, architecture, API and policy contracts, state model, tests, benchmark plan, security, resilience, operations, decisions, and evaluation. The [project audit](29_PROJECT_AUDIT.md) preserves the original audit and remediation map. `DEPENDENCY_OVERRIDES.md` records dependency decisions. `README.md` and `docs/QUICKSTART.md` provide entry points for consumers.
