package io.github.ezmanish.trafficcontrol.spring.web.policy;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.ezmanish.trafficcontrol.core.api.*;
import io.github.ezmanish.trafficcontrol.core.spi.RateLimitStore;
import io.github.ezmanish.trafficcontrol.spring.autoconfigure.TrafficControlAutoConfiguration;
import io.lettuce.core.cluster.RedisClusterClient;
import io.lettuce.core.cluster.SlotHash;
import io.lettuce.core.cluster.api.StatefulRedisClusterConnection;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * Explicit integration test against an isolated six-node cluster provisioned by the test runner.
 */
class RedisClusterVerification {
  @Test
  void routesToEveryPrimaryAndPreservesQuotaAfterPromotion() {
    String seed =
        Objects.requireNonNull(
            System.getenv("TC_DISPOSABLE_CLUSTER_URL"),
            "Requires an isolated writable Redis Cluster");
    String namespace = UUID.randomUUID().toString();
    new ApplicationContextRunner()
        .withUserConfiguration(TrafficControlAutoConfiguration.class)
        .withPropertyValues(
            "trafficcontrol.store=redis",
            "trafficcontrol.redis.cluster=true",
            "trafficcontrol.redis.url=" + seed,
            "trafficcontrol.redis.namespace=" + namespace)
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              var client = context.getBean(RedisClusterClient.class);
              var store = context.getBean(RateLimitStore.class);
              var rules = List.of(RateRule.of(1, Duration.ofMinutes(3)));
              var primaries = new HashSet<String>();
              for (int i = 0; i < 128 && primaries.size() < 3; i++) {
                String identity = "client-" + i;
                assertThat(store.tryConsume(identity, "test", rules, 1, null, null).allowed())
                    .isTrue();
                assertThat(store.tryConsume(identity, "test", rules, 1, null, null).allowed())
                    .isFalse();
                primaries.add(
                    client
                        .getPartitions()
                        .getPartitionBySlot(SlotHash.getSlot(identity))
                        .getNodeId());
              }
              assertThat(primaries).hasSize(3);
              int slot = SlotHash.getSlot("client-0");
              var original = client.getPartitions().getPartitionBySlot(slot);
              var replica =
                  client.getPartitions().stream()
                      .filter(node -> original.getNodeId().equals(node.getSlaveOf()))
                      .findFirst()
                      .orElseThrow();
              var connection = context.getBean(StatefulRedisClusterConnection.class);
              assertThat(
                      connection.getConnection(replica.getNodeId()).sync().clusterFailover(false))
                  .isEqualTo("OK");
              org.awaitility.Awaitility.await()
                  .atMost(Duration.ofSeconds(25))
                  .until(
                      () -> {
                        client.refreshPartitions();
                        return replica
                            .getNodeId()
                            .equals(client.getPartitions().getPartitionBySlot(slot).getNodeId());
                      });
              assertThat(store.tryConsume("client-0", "test", rules, 1, null, null).allowed())
                  .isFalse();
            });
  }
}
