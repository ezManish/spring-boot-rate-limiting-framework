# Benchmark Environment & Reproduction Commands

- **Date:** 2026-12-12
- **OS / Kernel:** Arch Linux (`Linux 7.3.8-arch1-1 x86_64`)
- **CPU:** AMD Ryzen 5 5600H with Radeon Graphics (12 logical CPUs)
- **JDK:** OpenJDK 21.0.13.1 (`OpenJDK Runtime Environment 21.0.13.1+2`)
- **Redis Container (`redis:7`):** Redis server `v=7.4.12` (`malloc=jemalloc-5.3.0 bits=64`) exposed on `127.0.0.1:6379`

## JMH Microbenchmarks (In-Process Engine + Local Store)

Parameters: `-f 1 -wi 2 -i 5 -w 500ms -r 1s -prof gc -bm thrpt,sample -tu us` (`-Xms256m -Xmx256m`)

```bash
mvn -B -pl bench -am package -DskipTests
mvn -B -f bench/pom.xml dependency:build-classpath -Dmdep.outputFile=target/cp.txt
java -Xms256m -Xmx256m -cp "bench/target/classes:$(cat bench/target/cp.txt)" \
  org.openjdk.jmh.Main "TokenBucketBenchmark" -f 1 -wi 2 -i 5 -w 500ms -r 1s -prof gc -bm thrpt,sample -tu us -o bench/results/local-token-bucket.txt
java -Xms256m -Xmx256m -cp "bench/target/classes:$(cat bench/target/cp.txt)" \
  org.openjdk.jmh.Main "AlgorithmSweepBenchmark" -f 1 -wi 2 -i 5 -w 500ms -r 1s -prof gc -bm thrpt,sample -tu us -o bench/results/algorithm-sweep.txt
java -Xms256m -Xmx256m -cp "bench/target/classes:$(cat bench/target/cp.txt)" \
  org.openjdk.jmh.Main "MultiRuleBenchmark" -f 1 -wi 2 -i 5 -w 500ms -r 1s -prof gc -bm thrpt,sample -tu us -o bench/results/multi-rule.txt
```

## Live Redis Latency & Throughput (`RedisRateLimitStore` + Lua `EVALSHA`)

Parameters: 16 rotating client keys (`k-0..k-15`), `2,000` warmup ops + `10,000` measured synchronous ops per scenario against localhost Docker `redis:7` (`127.0.0.1:6379`).

```bash
docker run -d --name tc-bench-redis -p 127.0.0.1:6379:6379 redis:7
java -Xms256m -Xmx256m -cp "bench/target/classes:$(cat bench/target/cp.txt)" \
  io.github.ezmanish.trafficcontrol.bench.RedisLatencyBenchmark redis://127.0.0.1:6379 > bench/results/redis-store-latency.txt
docker rm -f tc-bench-redis
```

## Archived Outputs

- [local-token-bucket.txt](local-token-bucket.txt)
- [algorithm-sweep.txt](algorithm-sweep.txt)
- [multi-rule.txt](multi-rule.txt)
- [redis-store-latency.txt](redis-store-latency.txt)
