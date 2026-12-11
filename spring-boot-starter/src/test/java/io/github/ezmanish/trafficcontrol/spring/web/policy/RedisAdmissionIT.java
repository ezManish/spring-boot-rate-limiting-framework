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
}
