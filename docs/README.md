# API Traffic Control Framework — Documentation Set
Start here for application integration and operations:
- **[Documentation Website (Astro Starlight)](https://ezmanish.github.io/spring-boot-rate-limiting-framework/)** — Searchable GitHub Pages reference site (`website/`, local preview via `npm --prefix website run dev`)
- **[5-Minute Quickstart](QUICKSTART.md)** — Maven/Gradle setup, annotations, local & Redis config, `curl`, and tests
- **[Complete User & Operator Guide](USER_GUIDE.md)** — Full configuration schema, algorithms, SpEL/keys, leases, adaptive controller, Admin API, metrics, standalone Core API, and `V-001`..`V-030`
- **[Operations & Deployment Runbook](23_OPERATIONS_RUNBOOK.md)** — Redis sizing, rollouts, alerts, and troubleshooting
- **[Evaluation & Benchmark Report](24_EVALUATION_REPORT.md)** — Verified JMH + live `redis:7` latency benchmarks

Architectural specifications & owner decisions (generated from project charter/PRD and aligned with `16_DECISION_LOG.md`; historical items marked **[Assumption]** are preserved for context):

00 Charter • 01 PRD • 02 TRD • 03 Architecture • 04 User Stories • 05 API Spec • 06 Policy Spec • 07 Data Model • 08 Test Plan • 09 Test Cases • 10 Benchmark Plan • 11 Observability • 12 Resilience • 13 Security • 14 Implementation Plan • 15 Acceptance Criteria • 16 Decision Log • 17 AI Rules

Added specifications & reports: 18 CI/CD • 19 Algorithm Specification • 20 Redis Lua Contract • 21 Adaptive Specification • 22 Repository & Dependency Policy • 23 Operations Runbook • 24 Evaluation Report

Implementation history and verification records are in [PROJECT_HISTORY](PROJECT_HISTORY.md).
