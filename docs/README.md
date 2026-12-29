# TrafficControl documentation

Start with the [quickstart](QUICKSTART.md) or browse the [searchable documentation site](https://ezmanish.github.io/spring-boot-rate-limiting-framework/). The [changelog](../CHANGELOG.md) lists migration steps for 1.0.1 and earlier releases.

## Use and operate TrafficControl

| Task | Guide |
|---|---|
| Configure policies, keys, algorithms, leases and metrics | [User and operator guide](USER_GUIDE.md) |
| Run an example built with the workspace modules | [Demo](../demo/) and [Windows PowerShell showcase](../demo/run-showcase.ps1) |
| Verify a release from a separate Spring Boot project | [Consumer integration tests](../integration-tests/consumer/README.md) |
| Deploy, monitor and troubleshoot | [Operations runbook](23_OPERATIONS_RUNBOOK.md) |
| Build or contribute | [Contributing](../CONTRIBUTING.md), [CI and releases](18_CI_CD.md), [dependency policy](22_REPOSITORY_AND_DEPENDENCY_POLICY.md) |

## Test results

The [project audit](29_PROJECT_AUDIT.md) maps findings to fixes and preserves the original assessment.

See the [1.0.1 release checks](28_VERIFICATION.md#101-release-checks) and the [1.0.0 evaluation](28_VERIFICATION.md#100-release-checks) for the earlier capacity sweep, shared Redis endurance results and partition tests. The [verification guide](../bench/verification/README.md) explains the drivers, checks and [raw results](../bench/verification/results/).

Earlier measurements used different builds or workloads. Keep their test counts and throughput figures separate.

- [Local test notes](27_LOCAL_TEST_NOTES.md) cover clock corrections, JVM compatibility and resource pressure.
- [Partition, endurance and capacity tests](26_SCALE_VERIFICATION.md) cover Linux guests, cluster recovery and sustained traffic.
- [Redis verification and framework audit](25_QA_RETEST.md) cover TLS, failover and regression cases.
- [Benchmark report](24_EVALUATION_REPORT.md) covers JMH and Redis latency.

## Design and historical records

The original specifications include proposed features and targets. Check the user guide and the implementation before relying on a proposed capability.

| Area | Documents |
|---|---|
| Scope | [Charter](00_PROJECT_CHARTER.md), [product requirements](01_PRD.md), [technical requirements](02_TRD.md), [user stories](04_USER_STORIES.md) |
| Design | [Architecture](03_ARCHITECTURE.md), [API](05_API_SPECIFICATION.md), [policies](06_POLICY_SPECIFICATION.md), [data model](07_DATA_MODEL.md) |
| Enforcement | [Algorithms](19_ALGORITHM_SPECIFICATION.md), [Redis Lua contract](20_REDIS_LUA_CONTRACT.md), [adaptive control](21_ADAPTIVE_SPECIFICATION.md) |
| Operations | [Observability](11_OBSERVABILITY.md), [resilience](12_RESILIENCE.md), [security](13_SECURITY.md) |
| Verification plans | [Test plan](08_TEST_PLAN.md), [test cases](09_TEST_CASES.md), [benchmark plan](10_BENCHMARK_PLAN.md), [acceptance criteria](15_ACCEPTANCE_CRITERIA.md) |
| Project records | [Implementation plan](14_IMPLEMENTATION_PLAN.md), [decisions](16_DECISION_LOG.md), [AI rules](17_AI_RULES.md), [project history](PROJECT_HISTORY.md) |
