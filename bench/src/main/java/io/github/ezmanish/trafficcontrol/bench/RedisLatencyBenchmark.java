package io.github.ezmanish.trafficcontrol.bench;

import io.github.ezmanish.trafficcontrol.core.api.Algorithm;
import io.github.ezmanish.trafficcontrol.core.api.RateRule;
import io.github.ezmanish.trafficcontrol.store.redis.RedisRateLimitStore;
import io.lettuce.core.RedisClient;
import io.lettuce.core.api.StatefulRedisConnection;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Reproducible live Redis latency & throughput benchmark for {@link RedisRateLimitStore} across all
 * 5 algorithms and multi-rule atomic evaluation (1, 2, 4 rules).
 */
public final class RedisLatencyBenchmark {

  private static final int WARMUP_OPS = 2_000;
  private static final int MEASURE_OPS = 10_000;

  private RedisLatencyBenchmark() {}

  public static void main(String[] args) {
    String url =
        args.length > 0
            ? args[0]
            : System.getenv().getOrDefault("REDIS_URL", "redis://127.0.0.1:6379");
    String namespace = "bench-" + UUID.randomUUID();
    System.out.printf(
        Locale.ROOT,
        "Live Redis Latency Benchmark (url=%s, warmup=%d, measured=%d, keys=16)%n",
        url,
        WARMUP_OPS,
        MEASURE_OPS);
    System.out.println(
        "------------------------------------------------------------------------------------------");
    System.out.printf(
        Locale.ROOT,
        "%-30s %10s %9s %9s %9s %9s %9s%n",
        "Scenario",
        "Thrpt(op/s)",
        "Avg(us)",
        "p50(us)",
        "p95(us)",
        "p99(us)",
        "Max(us)");
    System.out.println(
        "------------------------------------------------------------------------------------------");

    try (RedisClient client = RedisClient.create(url);
        StatefulRedisConnection<String, String> conn = client.connect()) {
      var store = new RedisRateLimitStore(conn.sync(), null, null, namespace);

      for (Algorithm algorithm : Algorithm.values()) {
        long limit = algorithm == Algorithm.SLIDING_WINDOW_LOG ? 10_000L : 1_000_000L;
        var rules = List.of(new RateRule("r1", algorithm, limit, Duration.ofSeconds(60), limit));
        runScenario(store, "single/" + algorithm.name(), "alg-" + algorithm.name(), rules);
      }

      runScenario(
          store,
          "multi/1-rule-tb",
          "m1",
          List.of(
              new RateRule(
                  "r1", Algorithm.TOKEN_BUCKET, 1_000_000, Duration.ofSeconds(60), 1_000_000)));
      runScenario(
          store,
          "multi/2-rule-tb",
          "m2",
          List.of(
              new RateRule(
                  "r1", Algorithm.TOKEN_BUCKET, 1_000_000, Duration.ofSeconds(10), 1_000_000),
              new RateRule(
                  "r2", Algorithm.TOKEN_BUCKET, 5_000_000, Duration.ofMinutes(1), 5_000_000)));
      runScenario(
          store,
          "multi/4-rule-tb",
          "m4",
          List.of(
              new RateRule(
                  "r1", Algorithm.TOKEN_BUCKET, 1_000_000, Duration.ofSeconds(10), 1_000_000),
              new RateRule(
                  "r2", Algorithm.TOKEN_BUCKET, 1_000_000, Duration.ofMinutes(1), 1_000_000),
              new RateRule("r3", Algorithm.TOKEN_BUCKET, 1_000_000, Duration.ofHours(1), 1_000_000),
              new RateRule(
                  "r4", Algorithm.TOKEN_BUCKET, 2_000_000, Duration.ofDays(1), 2_000_000)));
    }
    System.out.println(
        "------------------------------------------------------------------------------------------");
  }

  private static void runScenario(
      RedisRateLimitStore store, String label, String policy, List<RateRule> rules) {
    for (int i = 0; i < WARMUP_OPS; i++) {
      var res = store.tryConsume("w-" + (i & 15), policy, rules, 1, null, null);
      if (!res.allowed()) {
        throw new IllegalStateException("Unexpected denial during warmup in " + label);
      }
    }

    long[] nanos = new long[MEASURE_OPS];
    long wallStart = System.nanoTime();
    for (int i = 0; i < MEASURE_OPS; i++) {
      long t0 = System.nanoTime();
      var res = store.tryConsume("k-" + (i & 15), policy, rules, 1, null, null);
      long dt = System.nanoTime() - t0;
      if (!res.allowed()) {
        throw new IllegalStateException("Unexpected denial during measurement in " + label);
      }
      nanos[i] = dt;
    }
    long wallNs = System.nanoTime() - wallStart;

    Arrays.sort(nanos);
    double sumUs = 0;
    for (long n : nanos) {
      sumUs += n / 1_000.0;
    }
    double avgUs = sumUs / MEASURE_OPS;
    double p50Us = percentileUs(nanos, 0.50);
    double p95Us = percentileUs(nanos, 0.95);
    double p99Us = percentileUs(nanos, 0.99);
    double maxUs = nanos[MEASURE_OPS - 1] / 1_000.0;
    double thrpt = MEASURE_OPS / (wallNs / 1_000_000_000.0);

    System.out.printf(
        Locale.ROOT,
        "%-30s %10.1f %9.1f %9.1f %9.1f %9.1f %9.1f%n",
        label,
        thrpt,
        avgUs,
        p50Us,
        p95Us,
        p99Us,
        maxUs);
  }

  private static double percentileUs(long[] sortedNanos, double p) {
    int idx =
        Math.min(sortedNanos.length - 1, Math.max(0, (int) Math.ceil(p * sortedNanos.length) - 1));
    return sortedNanos[idx] / 1_000.0;
  }
}
