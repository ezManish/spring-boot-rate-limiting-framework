package io.github.ezmanish.trafficcontrol.spring.web.policy;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.ezmanish.trafficcontrol.core.api.*;
import io.github.ezmanish.trafficcontrol.core.spi.RateLimitStore;
import io.github.ezmanish.trafficcontrol.spring.autoconfigure.TrafficControlAutoConfiguration;
import io.lettuce.core.cluster.RedisClusterClient;
import io.lettuce.core.cluster.SlotHash;
import io.lettuce.core.cluster.api.StatefulRedisClusterConnection;
import io.lettuce.core.cluster.models.partitions.RedisClusterNode;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.http.HttpMessageConvertersAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.DispatcherServletAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.ServletWebServerFactoryAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.WebMvcAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.result.MockMvcResultMatchers;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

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

  @Test
  void verifiesAllAlgorithmsKeysMultiRuleRollbackConcurrencyAndNoscriptOnCluster() {
    String seed =
        Objects.requireNonNull(
            System.getenv("TC_DISPOSABLE_CLUSTER_URL"),
            "Requires an isolated writable Redis Cluster");
    String namespace = "cluster-e2e-" + UUID.randomUUID();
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
              var connection = context.getBean(StatefulRedisClusterConnection.class);
              var store = context.getBean(RateLimitStore.class);

              // 1. All 5 algorithms across empty key, braced key, and standard keys (no CROSSSLOT)
              List<String> trickyKeys = List.of("", "{bad}{client}", "normal-cluster-key");
              for (int idx = 0; idx < trickyKeys.size(); idx++) {
                String key = trickyKeys.get(idx);
                for (var algorithm : Algorithm.values()) {
                  String pol = "pol-" + idx + "-" + algorithm.name();
                  var rules =
                      List.of(
                          new RateRule(
                              "r-" + algorithm.name(), algorithm, 2, Duration.ofSeconds(30), 2));
                  assertThat(store.tryConsume(key, pol, rules, 3, null, null).allowed()).isFalse();
                  var d1 = store.tryConsume(key, pol, rules, 1, null, null);
                  assertThat(d1.allowed()).isTrue();
                  assertThat(d1.remaining()).isEqualTo(1L);
                  var d2 = store.tryConsume(key, pol, rules, 1, null, null);
                  assertThat(d2.allowed()).isTrue();
                  assertThat(d2.remaining()).isZero();
                  assertThat(store.tryConsume(key, pol, rules, 1, null, null).allowed()).isFalse();
                }
              }

              // 2. Multi-rule atomic rollback across keys routed to multiple Cluster primaries
              var rTight =
                  new RateRule("tight", Algorithm.TOKEN_BUCKET, 2, Duration.ofMinutes(1), 2);
              var rNarrow =
                  new RateRule("narrow", Algorithm.TOKEN_BUCKET, 1, Duration.ofMinutes(1), 1);
              for (int k = 0; k < 12; k++) {
                String key = "atomic-" + k;
                var first =
                    store.tryConsume(key, "atomic-pol", List.of(rTight, rNarrow), 1, null, null);
                assertThat(first.allowed()).isTrue();
                assertThat(first.bindingRuleIndex()).isEqualTo(2);
                assertThat(first.remaining()).isZero();

                var second =
                    store.tryConsume(key, "atomic-pol", List.of(rTight, rNarrow), 1, null, null);
                assertThat(second.allowed()).isFalse();
                assertThat(second.bindingRuleIndex()).isEqualTo(2);

                // Rollback check: 'tight' must still have 1 remaining permit untouched by failed
                // call
                var afterRollback =
                    store.tryConsume(key, "atomic-pol", List.of(rTight), 1, null, null);
                assertThat(afterRollback.allowed()).isTrue();
                assertThat(afterRollback.remaining()).isZero();
              }

              // 3. Concurrency lease acquire, renew (tc_lease_extend.lua), release, and TTL
              // expiration
              var leaseRule = new ConcurrencyRule(1, Duration.ZERO, Duration.ofMillis(300));
              var l1 = store.tryConsume("lease-user", "lease-pol", List.of(), 1, leaseRule, "l1");
              assertThat(l1.allowed()).isTrue();
              assertThat(store.renew("lease-user", "lease-pol", "l1", 1500)).isTrue();
              assertThat(
                      store
                          .tryConsume("lease-user", "lease-pol", List.of(), 1, leaseRule, "l2")
                          .allowed())
                  .isFalse();
              Thread.sleep(450);
              // Still locked past original 300ms TTL thanks to renew(1500ms)
              assertThat(
                      store
                          .tryConsume("lease-user", "lease-pol", List.of(), 1, leaseRule, "l2")
                          .allowed())
                  .isFalse();
              store.release("lease-user", "lease-pol", "l1");
              assertThat(
                      store
                          .tryConsume("lease-user", "lease-pol", List.of(), 1, leaseRule, "l3")
                          .allowed())
                  .isTrue();
              org.awaitility.Awaitility.await()
                  .atMost(Duration.ofSeconds(3))
                  .until(
                      () ->
                          store
                              .tryConsume("lease-user", "lease-pol", List.of(), 1, leaseRule, "l4")
                              .allowed());
              store.release("lease-user", "lease-pol", "l4");

              // 4. NOSCRIPT recovery after flushing Lua script caches across all Cluster primaries
              for (RedisClusterNode node : client.getPartitions()) {
                if (node.is(RedisClusterNode.NodeFlag.MASTER)) {
                  connection.getConnection(node.getNodeId()).sync().scriptFlush();
                }
              }
              var postFlush =
                  store.tryConsume(
                      "post-flush-user",
                      "post-flush-pol",
                      List.of(RateRule.of(5, Duration.ofMinutes(1))),
                      1,
                      null,
                      null);
              assertThat(postFlush.allowed()).isTrue();
            });
  }

  @Test
  void synchronizesAdminMutationsAndAuditAcrossTwoClusterInstances() {
    String seed =
        Objects.requireNonNull(
            System.getenv("TC_DISPOSABLE_CLUSTER_URL"),
            "Requires an isolated writable Redis Cluster");
    String namespace = "cluster-admin-" + UUID.randomUUID();
    WebApplicationContextRunner runner =
        new WebApplicationContextRunner()
            .withConfiguration(
                AutoConfigurations.of(
                    ServletWebServerFactoryAutoConfiguration.class,
                    DispatcherServletAutoConfiguration.class,
                    WebMvcAutoConfiguration.class,
                    JacksonAutoConfiguration.class,
                    HttpMessageConvertersAutoConfiguration.class,
                    TrafficControlAutoConfiguration.class))
            .withUserConfiguration(AdminSecurityStubConfig.class)
            .withPropertyValues(
                "trafficcontrol.store=redis",
                "trafficcontrol.redis.cluster=true",
                "trafficcontrol.redis.url=" + seed,
                "trafficcontrol.redis.namespace=" + namespace,
                "trafficcontrol.admin.enabled=true",
                "trafficcontrol.admin.poll-interval=100ms");

    runner.run(
        ctxA ->
            runner.run(
                ctxB -> {
                  assertThat(ctxA).hasNotFailed();
                  assertThat(ctxB).hasNotFailed();
                  var mvcA = MockMvcBuilders.webAppContextSetup(ctxA).build();
                  var mvcB = MockMvcBuilders.webAppContextSetup(ctxB).build();
                  var regA = ctxA.getBean(PolicyRegistry.class);
                  var regB = ctxB.getBean(PolicyRegistry.class);

                  // Give Cluster Pub/Sub a brief moment to connect on both instances
                  Thread.sleep(300);

                  org.springframework.test.web.servlet.request.RequestPostProcessor asAdmin =
                      req -> {
                        req.setUserPrincipal(() -> "cluster-admin");
                        req.addUserRole("TRAFFICCONTROL_ADMIN");
                        return req;
                      };

                  // Node A creates policy using LEAKY_BUCKET alias
                  mvcA.perform(
                          MockMvcRequestBuilders.put("/trafficcontrol/admin/policies/cluster-lb")
                              .header("If-Match", "\"1\"")
                              .with(asAdmin)
                              .contentType(MediaType.APPLICATION_JSON)
                              .content(
                                  "{\"algorithm\":\"LEAKY_BUCKET\",\"rules\":[{\"requests\":25,\"window\":\"1m\"}]}"))
                      .andExpect(MockMvcResultMatchers.status().isCreated())
                      .andExpect(MockMvcResultMatchers.header().string("ETag", "\"2\""));

                  org.awaitility.Awaitility.await()
                      .atMost(Duration.ofSeconds(5))
                      .until(() -> regB.getSnapshot().version() == 2L);
                  assertThat(regB.getNamedPolicy("cluster-lb").orElseThrow().policy().algorithm())
                      .isEqualTo(Algorithm.GCRA);

                  // Node B deletes policy (using cluster pre-sync + ETag)
                  mvcB.perform(
                          MockMvcRequestBuilders.delete("/trafficcontrol/admin/policies/cluster-lb")
                              .header("If-Match", "\"2\"")
                              .with(asAdmin))
                      .andExpect(MockMvcResultMatchers.status().isNoContent());

                  org.awaitility.Awaitility.await()
                      .atMost(Duration.ofSeconds(5))
                      .until(
                          () ->
                              regA.getSnapshot().version() == 3L && !regA.hasPolicy("cluster-lb"));

                  // Node A rolls back to version 2
                  mvcA.perform(
                          MockMvcRequestBuilders.post("/trafficcontrol/admin/rollback")
                              .header("If-Match", "\"3\"")
                              .with(asAdmin)
                              .contentType(MediaType.APPLICATION_JSON)
                              .content("{\"toVersion\":2}"))
                      .andExpect(MockMvcResultMatchers.status().isOk())
                      .andExpect(MockMvcResultMatchers.header().string("ETag", "\"4\""));

                  org.awaitility.Awaitility.await()
                      .atMost(Duration.ofSeconds(5))
                      .until(
                          () -> regB.getSnapshot().version() == 4L && regB.hasPolicy("cluster-lb"));

                  // Verify shared distributed audit log on both instances
                  String auditA =
                      mvcA.perform(
                              MockMvcRequestBuilders.get("/trafficcontrol/admin/audit?limit=10")
                                  .with(asAdmin))
                          .andExpect(MockMvcResultMatchers.status().isOk())
                          .andReturn()
                          .getResponse()
                          .getContentAsString();
                  String auditB =
                      mvcB.perform(
                              MockMvcRequestBuilders.get("/trafficcontrol/admin/audit?limit=10")
                                  .with(asAdmin))
                          .andExpect(MockMvcResultMatchers.status().isOk())
                          .andReturn()
                          .getResponse()
                          .getContentAsString();
                  assertThat(auditA).contains("CREATE", "DELETE", "ROLLBACK", "cluster-lb");
                  assertThat(auditB).contains("CREATE", "DELETE", "ROLLBACK", "cluster-lb");
                }));
  }

  @Configuration(proxyBeanMethods = false)
  static class AdminSecurityStubConfig {
    @Bean("securityFilterChain")
    org.springframework.security.web.SecurityFilterChain securityFilterChain() {
      return new org.springframework.security.web.DefaultSecurityFilterChain(
          org.springframework.security.web.util.matcher.AnyRequestMatcher.INSTANCE,
          new org.springframework.security.web.servletapi
              .SecurityContextHolderAwareRequestFilter());
    }
  }
}
