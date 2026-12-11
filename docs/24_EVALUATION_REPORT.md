# Evaluation evidence

Surefire runs the core and local algorithm tests, Redis command mapping tests, Spring MVC tests, metrics tests, benchmark smoke tests and the demo suite. Failsafe executes the live Redis admission and revision suite under the integration profile. The CI matrix selects the Redis version with `TC_REDIS_IMAGE`. A disposable external test server can be supplied via `TC_REDIS_URL`.

The JMH benchmarks measure local throughput. An ordinary Maven verification invokes smoke tests only. The repository has no archived raw run establishing Redis latency, end-to-end p99, allocation rates or comparisons with Bucket4j. Those acceptance targets await measured runs under the workloads in [the benchmark plan](10_BENCHMARK_PLAN.md).

Admin history is bounded. Distributed mode stores revisions and audit entries in Redis and inherits the service’s persistence and access controls. Local mode keeps history in process memory. Neither storage mode provides cryptographic tamper evidence.

The recorded Java 21 single-thread JMH run sampled a local token-bucket throughput of 3.310 ops/us (p99 2.400 microseconds, 277 B/op) for TrafficControl and 49.647 ops/us (p99 0.100 microseconds, 64 B/op) for Bucket4j. Each fork used one one-second warmup and three one-second measurement intervals. These figures cover only this local workload. [Raw JMH output](../bench/results/local-token-bucket.txt)
