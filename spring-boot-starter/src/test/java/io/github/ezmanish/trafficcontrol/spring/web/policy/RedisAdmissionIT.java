package io.github.ezmanish.trafficcontrol.spring.web.policy;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.ezmanish.trafficcontrol.core.api.*;
import io.github.ezmanish.trafficcontrol.spring.autoconfigure.TrafficControlProperties;
import io.github.ezmanish.trafficcontrol.spring.web.admin.*;
import io.github.ezmanish.trafficcontrol.spring.web.policy.update.*;
import io.github.ezmanish.trafficcontrol.store.redis.*;
import io.lettuce.core.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.testcontainers.containers.GenericContainer;

class RedisAdmissionIT {
  private static GenericContainer<?> container;
  private static RedisClient client;

  @BeforeAll
  static void start() {
    String url = System.getenv("TC_REDIS_URL");
    if (url == null) {
      container =
          new GenericContainer<>(System.getenv().getOrDefault("TC_REDIS_IMAGE", "redis:7"))
              .withExposedPorts(6379);
      container.start();
      url = "redis://" + container.getHost() + ":" + container.getMappedPort(6379);
    }
    client = RedisClient.create(url);
  }

  @AfterAll
  static void stop() {
    if (client != null) client.shutdown();
    if (container != null) container.stop();
  }

  @Test
  void reclaimAbandonedLeaseOnLiveRedis() {
    try (var connection = client.connect()) {
      var store =
          new RedisRateLimitStore(connection.sync(), null, null, UUID.randomUUID().toString());
      var lease = new ConcurrencyRule(1, Duration.ZERO, Duration.ofMillis(300));
      assertThat(store.tryConsume("u", "p", List.of(), 1, lease, "one").allowed()).isTrue();
      assertThat(store.tryConsume("u", "p", List.of(), 1, lease, "two").allowed()).isFalse();
      org.awaitility.Awaitility.await()
          .atMost(Duration.ofSeconds(3))
          .until(() -> store.tryConsume("u", "p", List.of(), 1, lease, "two").allowed());
      store.release("u", "p", "two");
      if (container != null) connection.sync().scriptFlush();
      assertThat(store.tryConsume("u", "p", List.of(), 1, lease, "three").allowed()).isTrue();
    }
  }

  @Test
  void atomicAdmissionSurvivesAlgorithmChangesAndIsolatesDeployments() {
    try (var connection = client.connect()) {
      String ns = UUID.randomUUID().toString();
      var store = new RedisRateLimitStore(connection.sync(), null, null, ns);
      var independent = new RedisRateLimitStore(connection.sync(), null, null, ns + "-other");
      for (var algorithm : Algorithm.values()) {
        var rules = List.of(new RateRule("conc", algorithm, 1, Duration.ofSeconds(30), 1));
        var lease = ConcurrencyRule.of(1);
        assertThat(store.tryConsume("key", "policy", rules, 1, lease, "first").allowed()).isTrue();
        assertThat(store.renew("key", "policy", "first", 30000)).isTrue();
        store.release("key", "policy", "first");
        assertThat(store.tryConsume("key", "policy", rules, 1, lease, "second").allowed())
            .isFalse();
        assertThat(independent.tryConsume("key", "policy", rules, 1, null, "third").allowed())
            .isTrue();
      }
    }
  }

  @Test
  void oneWriterWinsAndOtherNodesCanAuditAndRecover() {
    try (var connection = client.connect()) {
      String ns = UUID.randomUUID().toString();
      var registry = new PolicyRegistry(new TrafficControlProperties());
      var first = registry.getSnapshot();
      var second = registry.compileSnapshot(2, "alice", Map.of(), List.of());
      var backend = new RedisPolicyUpdateBroadcaster(connection.sync(), null, ns);
      var entry =
          new PolicyAuditEntry("abc", 2, Instant.now(), "alice", "UPDATE", "all", null, null);
      assertThat(backend.commit(first, second, entry, "")).isTrue();
      assertThat(backend.commit(first, second, entry, "")).isFalse();
      var reader = new RedisPolicyUpdateBroadcaster(connection.sync(), null, ns);
      assertThat(reader.retained(1)).isPresent();
      assertThat(reader.audit(20)).containsExactly(entry);
      var sub = new RedisPolicyUpdateSubscriber(registry, connection.sync(), null, null, ns);
      try {
        assertThat(sub.pollAndSync()).isTrue();
        assertThat(registry.getSnapshot().checksum()).isEqualTo(second.checksum());
        assertThat(sub.pollAndSync()).isFalse();
      } finally {
        sub.close();
      }
    }
  }

  @Test
  void pureConcurrencyReportsRemainingAndSubscriberHandlesRealPoliciesWithPubSubReconnect() {
    try (var connection = client.connect()) {
      String ns = UUID.randomUUID().toString();
      var store = new RedisRateLimitStore(connection.sync(), null, null, ns);
      var lease = new ConcurrencyRule(3, Duration.ZERO, Duration.ofSeconds(10));
      var r1 = store.tryConsume("k1", "conc", List.of(), 1, lease, "l1");
      assertThat(r1.allowed()).isTrue();
      assertThat(r1.limit()).isEqualTo(3L);
      assertThat(r1.remaining()).isEqualTo(2L);
      var r2 = store.tryConsume("k1", "conc", List.of(), 1, lease, "l2");
      assertThat(r2.remaining()).isEqualTo(1L);
      store.release("k1", "conc", "l1");
      store.release("k1", "conc", "l2");

      // Test non-empty policy sync & Pub/Sub reconnect via PolicyPollScheduler
      var registry = new PolicyRegistry(new TrafficControlProperties());
      var first = registry.getSnapshot();
      var pCfg = new TrafficControlProperties.PolicyConfig();
      var rc = new TrafficControlProperties.RuleConfig();
      rc.setRequests(42);
      rc.setWindow("1m");
      pCfg.setRules(List.of(rc));
      var second = registry.compileSnapshot(2, "alice", Map.of("orders", pCfg), List.of());

      var broadcaster = new RedisPolicyUpdateBroadcaster(connection.sync(), null, ns);
      var sub = new RedisPolicyUpdateSubscriber(registry, connection.sync(), null, null, ns);
      var scheduler =
          new PolicyPollScheduler(
              sub, Duration.ofSeconds(1), () -> sub.ensureSubscribed(client::connectPubSub));
      try {
        scheduler.start();
        org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(5)).until(sub::isSubscribed);

        sub.ensureSubscribed(
            () -> {
              throw new AssertionError("A healthy subscription should be reused");
            });
        var entry =
            new PolicyAuditEntry("e2", 2, Instant.now(), "alice", "CREATE", "orders", null, null);
        assertThat(broadcaster.commit(first, second, entry, "")).isTrue();
        org.awaitility.Awaitility.await()
            .atMost(Duration.ofSeconds(5))
            .until(() -> registry.getSnapshot().version() == 2L);
        assertThat(registry.getNamedPolicy("orders")).isPresent();
      } finally {
        scheduler.stop();
      }
    }
  }

  @Test
  void costExceedingBurstFastDeniesWithoutWritingState() {
    try (var connection = client.connect()) {
      String ns = UUID.randomUUID().toString();
      var store = new RedisRateLimitStore(connection.sync(), null, null, ns);
      for (var algorithm : Algorithm.values()) {
        var rules = List.of(new RateRule("burst2", algorithm, 2, Duration.ofSeconds(30), 2));
        var denied = store.tryConsume("k-" + algorithm, "p", rules, 3, null, null);
        assertThat(denied.allowed()).isFalse();
        if (algorithm == Algorithm.TOKEN_BUCKET || algorithm == Algorithm.GCRA) {
          assertThat(denied.remaining()).isZero();
          assertThat(denied.retryAfterMs()).isPositive();
        }
        // State must remain unpolluted so a normal cost=2 request is still admitted
        var admitted = store.tryConsume("k-" + algorithm, "p", rules, 2, null, null);
        assertThat(admitted.allowed()).isTrue();
      }
    }
  }

  @Test
  void invalidNumbersAreContractErrorsAndBackwardTimeCannotRefill() {
    try (var connection = client.connect()) {
      var commands = connection.sync();
      var scripts = new RedisScriptManager();
      String key = UUID.randomUUID().toString();
      String[] keys = {key};
      org.assertj.core.api.Assertions.assertThatThrownBy(
              () -> scripts.evalDecide(commands, keys, new String[] {"1", "bad", "0", "1", "evt"}))
          .hasMessageContaining("TC_ERR_ARGS");
      org.assertj.core.api.Assertions.assertThatThrownBy(
              () -> scripts.evalLeaseExtend(commands, keys, new String[] {"evt", "bad"}))
          .hasMessageContaining("TC_ERR_ARGS");
      long future = System.currentTimeMillis() + 60000;
      commands.hset(key, Map.of("ts", Long.toString(future), "t", "10000"));
      String[] args = {"1", "1", "0", "1", "evt", "1", "5", "10000", "5", "0"};
      assertThat(scripts.evalDecide(commands, keys, args).getFirst()).isEqualTo(1);
      assertThat(commands.hget(key, "ts")).isEqualTo(Long.toString(future));
      assertThat(scripts.evalDecide(commands, keys, args).getFirst()).isZero();
      commands.del(key);
    }
  }

  @Test
  void rejectsUnsafeGcraToleranceAndPreservesExactLargeSafeState() {
    try (var connection = client.connect()) {
      var commands = connection.sync();
      var scripts = new RedisScriptManager();
      String key = UUID.randomUUID().toString();
      String[] keys = {key};
      String[] args = {"1", "1", "0", "1", "evt", "2", "7", "604799999", "1000003", "0"};
      org.assertj.core.api.Assertions.assertThatThrownBy(
              () -> scripts.evalDecide(commands, keys, args))
          .hasMessageContaining("TC_ERR_ARGS");
      // A large but safe TAT can be persisted exactly even with 16 decimal digits.
      long initial = System.currentTimeMillis() * 1000 + 1_000_000_000_000_007L;
      commands.setex(key, 60, Long.toString(initial));
      args[8] = "40000";
      assertThat(scripts.evalDecide(commands, keys, args).getFirst()).isEqualTo(1);
      assertThat(commands.get(key))
          .isEqualTo(Long.toString(initial + Math.ceilDiv(604799999000L, 7)));
      commands.del(key);
    }
  }

  @Test
  void veryLargeCostsAreQuotaDenialsWithoutStoreFailure() {
    try (var connection = client.connect()) {
      var store =
          new RedisRateLimitStore(connection.sync(), null, null, UUID.randomUUID().toString());
      for (Algorithm algorithm : Algorithm.values()) {
        var rules = List.of(RateRule.of("r", algorithm, 5, Duration.ofMinutes(1)));
        assertThat(store.tryConsume("user", "p", rules, 1, null, "one").allowed()).isTrue();
        assertThat(store.tryConsume("user", "p", rules, Long.MAX_VALUE, null, "two").allowed())
            .isFalse();
        assertThat(store.tryConsume("user", "p", rules, 4, null, "three").allowed()).isTrue();
      }
    }
  }

  @Test
  void weightedSlidingCounterRetryMatchesLocalAtRedisTime() {
    try (var connection = client.connect()) {
      var commands = connection.sync();
      String key = UUID.randomUUID().toString();
      var scripts = new RedisScriptManager();
      var rule = RateRule.of("r", Algorithm.SLIDING_WINDOW_COUNTER, 10, Duration.ofMinutes(1));
      var local =
          new io.github.ezmanish.trafficcontrol.core.algorithm.SlidingWindowCounterAlgorithm();
      String[] keys = {key};
      var first =
          scripts.evalDecide(
              commands,
              keys,
              new String[] {"1", "1", "0", "10", "evt", "4", "10", "60000", "10", "0"});
      var second =
          scripts.evalDecide(
              commands,
              keys,
              new String[] {"1", "1", "0", "5", "evt2", "4", "10", "60000", "10", "0"});
      var state = local.evaluate(first.get(7), rule, 10, null).newState();
      var expected = local.evaluate(second.get(7), rule, 5, state);
      assertThat(second.get(0)).isZero();
      assertThat(second.get(6)).isEqualTo(expected.retryAfterMs());
      commands.del(key);
    }
  }
}
