package io.github.ezmanish.trafficcontrol.spring.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.ezmanish.trafficcontrol.core.adaptive.AdaptiveSignalProvider;
import io.github.ezmanish.trafficcontrol.core.api.Algorithm;
import io.github.ezmanish.trafficcontrol.core.api.FailMode;
import io.github.ezmanish.trafficcontrol.core.api.Policy;
import io.github.ezmanish.trafficcontrol.core.api.RateLimitEngine;
import io.github.ezmanish.trafficcontrol.core.api.RateRule;
import io.github.ezmanish.trafficcontrol.core.api.RequestContext;
import io.github.ezmanish.trafficcontrol.spring.validation.InvalidConfigurationException;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;

class ResilienceAndAutoConfigTest {

  private final WebApplicationContextRunner runner =
      new WebApplicationContextRunner()
          .withConfiguration(AutoConfigurations.of(TrafficControlAutoConfiguration.class));

  @Test
  void redisDownAtStartupStillBootsAndAppliesFailModes() throws Exception {
    int closedPort;
    try (ServerSocket ss = new ServerSocket(0)) {
      closedPort = ss.getLocalPort();
    }

    runner
        .withPropertyValues(
            "trafficcontrol.store=redis",
            "trafficcontrol.fail-mode=FAIL_OPEN",
            "trafficcontrol.redis.url=redis://127.0.0.1:" + closedPort,
            "trafficcontrol.redis.namespace=test-ns",
            "trafficcontrol.redis.circuit-breaker.failure-threshold=2",
            "trafficcontrol.redis.circuit-breaker.open-duration=10s")
        .run(
            ctx -> {
              assertThat(ctx).hasNotFailed();
              RateLimitEngine engine = ctx.getBean(RateLimitEngine.class);
              Policy open =
                  Policy.builder("open")
                      .failMode(FailMode.FAIL_OPEN)
                      .rules(List.of(RateRule.of(5, Duration.ofMinutes(1))))
                      .build();
              Policy closed =
                  Policy.builder("closed")
                      .failMode(FailMode.FAIL_CLOSED)
                      .rules(List.of(RateRule.of(5, Duration.ofMinutes(1))))
                      .build();

              var openDecision = engine.evaluate(RequestContext.of("u1", "open"), open);
              assertThat(openDecision.allowed()).isTrue();
              assertThat(openDecision.degraded()).isTrue();

              var closedDecision = engine.evaluate(RequestContext.of("u1", "closed"), closed);
              assertThat(closedDecision.allowed()).isFalse();
              assertThat(closedDecision.degraded()).isTrue();
            });
  }

  @Test
  void invalidStoreTypoFailsWithV022InvalidConfigurationException() {
    runner
        .withPropertyValues("trafficcontrol.store=inmemory")
        .run(
            ctx -> {
              assertThat(ctx.getStartupFailure())
                  .hasRootCauseInstanceOf(InvalidConfigurationException.class);
              assertThat(ctx.getStartupFailure().getMessage()).contains("V-022");
            });
  }

  @Test
  void redisWithoutNamespaceFailsWithV022InvalidConfigurationException() {
    runner
        .withPropertyValues(
            "trafficcontrol.store=redis", "trafficcontrol.redis.url=redis://127.0.0.1:6379")
        .run(
            ctx -> {
              assertThat(ctx.getStartupFailure())
                  .hasRootCauseInstanceOf(InvalidConfigurationException.class);
              assertThat(ctx.getStartupFailure().getMessage()).contains("V-022");
            });
  }

  @Test
  void adaptivePolicyBootsOutOfTheBoxWithDefaultSignalProvider() {
    runner
        .withPropertyValues(
            "trafficcontrol.local.max-keys=5000",
            "trafficcontrol.local.idle-ttl=2m",
            "trafficcontrol.policies.adapt.adaptive.enabled=true",
            "trafficcontrol.policies.adapt.rules[0].algorithm=" + Algorithm.TOKEN_BUCKET,
            "trafficcontrol.policies.adapt.rules[0].requests=10",
            "trafficcontrol.policies.adapt.rules[0].window=1m")
        .run(
            ctx -> {
              assertThat(ctx).hasNotFailed();
              assertThat(ctx).hasSingleBean(AdaptiveSignalProvider.class);
            });
  }

  @Test
  void topologyRefreshDefaultsToThirtySecondsAndRejectsAggressivePolling() {
    var redis = new TrafficControlProperties.RedisConfig();
    assertThat(redis.getTopologyRefreshPeriod()).isEqualTo(Duration.ofSeconds(30));
    org.assertj.core.api.Assertions.assertThatIllegalArgumentException()
        .isThrownBy(() -> redis.setTopologyRefreshPeriod(Duration.ofMillis(999)))
        .withMessageContaining("topology-refresh-period");
  }

  @Test
  void redisClusterDownAtStartupStillBootsWithMultiSeedAndAppliesFailModes() throws Exception {
    int port1;
    int port2;
    try (ServerSocket s1 = new ServerSocket(0);
        ServerSocket s2 = new ServerSocket(0)) {
      port1 = s1.getLocalPort();
      port2 = s2.getLocalPort();
    }

    runner
        .withPropertyValues(
            "trafficcontrol.store=redis",
            "trafficcontrol.redis.cluster=true",
            "trafficcontrol.redis.url=redis://127.0.0.1:" + port1 + ",redis://127.0.0.1:" + port2,
            "trafficcontrol.redis.namespace=cluster-resilience",
            "trafficcontrol.redis.topology-refresh-period=5s",
            "trafficcontrol.redis.command-timeout=200ms",
            "trafficcontrol.redis.connect-timeout=200ms",
            "trafficcontrol.redis.circuit-breaker.failure-threshold=2",
            "trafficcontrol.redis.circuit-breaker.open-duration=10s")
        .run(
            ctx -> {
              assertThat(ctx).hasNotFailed();
              assertThat(ctx)
                  .hasSingleBean(io.lettuce.core.cluster.api.StatefulRedisClusterConnection.class);
              var client = ctx.getBean(io.lettuce.core.cluster.RedisClusterClient.class);
              var options = (io.lettuce.core.cluster.ClusterClientOptions) client.getOptions();
              assertThat(options.getTopologyRefreshOptions().getRefreshPeriod())
                  .isEqualTo(Duration.ofSeconds(5));
              RateLimitEngine engine = ctx.getBean(RateLimitEngine.class);
              Policy open =
                  Policy.builder("open")
                      .failMode(FailMode.FAIL_OPEN)
                      .rules(List.of(RateRule.of(5, Duration.ofMinutes(1))))
                      .build();
              Policy closed =
                  Policy.builder("closed")
                      .failMode(FailMode.FAIL_CLOSED)
                      .rules(List.of(RateRule.of(5, Duration.ofMinutes(1))))
                      .build();

              assertThat(engine.evaluate(RequestContext.of("u1", "open"), open).degraded())
                  .isTrue();
              var closedDecision = engine.evaluate(RequestContext.of("u1", "closed"), closed);
              assertThat(closedDecision.allowed()).isFalse();
              assertThat(closedDecision.degraded()).isTrue();
            });
  }

  @Test
  void unknownYamlKeyFailsStartupWithV024() {
    runner
        .withPropertyValues(
            "trafficcontrol.policies.login.key=IP",
            "trafficcontrol.policies.login.on-failure=FAIL_CLOSED",
            "trafficcontrol.policies.login.rules[0].requests=5",
            "trafficcontrol.policies.login.rules[0].window=1m")
        .run(
            ctx -> {
              assertThat(ctx.getStartupFailure()).isInstanceOf(InvalidConfigurationException.class);
              assertThat(ctx.getStartupFailure().getMessage()).contains("V-024");
              assertThat(ctx.getStartupFailure().getMessage()).contains("fail-mode");
            });
  }

  @Test
  void startupValidationReportsVCodesDirectlyWithoutBeanCreationMasking() {
    assertValidationCode(
        "V-004",
        "trafficcontrol.policies.r0.rules[0].requests=0",
        "trafficcontrol.policies.r0.rules[0].window=1m");
    assertValidationCode(
        "V-006",
        "trafficcontrol.policies.w7d.rules[0].requests=5",
        "trafficcontrol.policies.w7d.rules[0].window=10d");
    assertValidationCode(
        "V-009",
        "trafficcontrol.policies.swl.algorithm=SLIDING_WINDOW_LOG",
        "trafficcontrol.policies.swl.rules[0].requests=20000",
        "trafficcontrol.policies.swl.rules[0].window=1m");
    assertValidationCode(
        "V-018", "trafficcontrol.rules[0].path=/x", "trafficcontrol.rules[0].policy=missing");
    assertValidationCode(
        "V-023",
        "trafficcontrol.policies.ad.adaptive.enabled=true",
        "trafficcontrol.policies.ad.adaptive.min-multiplier=1.5",
        "trafficcontrol.policies.ad.rules[0].requests=5",
        "trafficcontrol.policies.ad.rules[0].window=1m");
    assertValidationCode("V-025", "trafficcontrol.trusted-proxies[0]=not-a-cidr");
  }

  @Test
  void leakyBucketAliasBindsInYamlAndJacksonModule() throws Exception {
    runner
        .withPropertyValues(
            "trafficcontrol.policies.lb.key=IP",
            "trafficcontrol.policies.lb.algorithm=LEAKY_BUCKET",
            "trafficcontrol.policies.lb.rules[0].requests=5",
            "trafficcontrol.policies.lb.rules[0].window=1m")
        .run(
            ctx -> {
              assertThat(ctx).hasNotFailed();
              var registry =
                  ctx.getBean(
                      io.github.ezmanish.trafficcontrol.spring.web.policy.PolicyRegistry.class);
              var compiled = registry.getNamedPolicy("lb").orElseThrow();
              assertThat(compiled.policy().algorithm()).isEqualTo(Algorithm.GCRA);
              assertThat(compiled.policy().rules().get(0).algorithm()).isEqualTo(Algorithm.GCRA);
            });

    var mapper =
        new com.fasterxml.jackson.databind.ObjectMapper()
            .registerModule(TrafficControlAutoConfiguration.algorithmJacksonModule());
    var parsed =
        mapper.readValue(
            "{\"algorithm\":\"LEAKY_BUCKET\",\"rules\":[{\"requests\":5,\"window\":\"1m\"}]}",
            TrafficControlProperties.PolicyConfig.class);
    assertThat(parsed.getAlgorithm()).isEqualTo(Algorithm.GCRA);
  }

  @Test
  void pollSchedulerWaitsUntilStartupValidationAndIgnoresIncompatibleRedisRevision()
      throws Exception {
    var poller = new TrafficControlProperties();
    var foreignCfg = new TrafficControlProperties.PolicyConfig();
    foreignCfg.setKey(io.github.ezmanish.trafficcontrol.core.api.RateLimitKey.IP);
    foreignCfg.setPlanResolver("missingResolver");
    var r = new TrafficControlProperties.RuleConfig();
    r.setRequests(5);
    r.setWindow("1m");
    foreignCfg.setRules(List.of(r));
    var tempRegistry =
        new io.github.ezmanish.trafficcontrol.spring.web.policy.PolicyRegistry(poller);
    var foreignSnap =
        tempRegistry.compileSnapshot(5, "other", Map.of("foreign", foreignCfg), List.of());
    String json =
        new com.fasterxml.jackson.databind.ObjectMapper()
            .findAndRegisterModules()
            .writeValueAsString(
                io.github.ezmanish.trafficcontrol.spring.web.policy.update.PolicyRevision.from(
                    foreignSnap));

    @SuppressWarnings("unchecked")
    io.lettuce.core.api.StatefulRedisConnection<String, String> conn =
        Mockito.mock(io.lettuce.core.api.StatefulRedisConnection.class);
    @SuppressWarnings("unchecked")
    io.lettuce.core.api.sync.RedisCommands<String, String> cmds =
        Mockito.mock(io.lettuce.core.api.sync.RedisCommands.class);
    @SuppressWarnings("unchecked")
    io.lettuce.core.pubsub.StatefulRedisPubSubConnection<String, String> pubSubConn =
        Mockito.mock(io.lettuce.core.pubsub.StatefulRedisPubSubConnection.class);
    @SuppressWarnings("unchecked")
    io.lettuce.core.pubsub.api.sync.RedisPubSubCommands<String, String> pubSubCmds =
        Mockito.mock(io.lettuce.core.pubsub.api.sync.RedisPubSubCommands.class);

    Mockito.when(conn.isOpen()).thenReturn(true);
    Mockito.when(conn.sync()).thenReturn(cmds);
    Mockito.when(cmds.hget("tc:{sync-ns}:policies", "current")).thenReturn(json);
    Mockito.when(pubSubConn.isOpen()).thenReturn(true);
    Mockito.when(pubSubConn.sync()).thenReturn(pubSubCmds);

    var mockClient = Mockito.mock(io.lettuce.core.RedisClient.class);
    Mockito.when(mockClient.connect()).thenReturn(conn);
    Mockito.when(mockClient.connectPubSub()).thenReturn(pubSubConn);

    runner
        .withBean(io.lettuce.core.RedisClient.class, () -> mockClient)
        .withPropertyValues(
            "trafficcontrol.store=redis",
            "trafficcontrol.redis.url=redis://127.0.0.1:6379",
            "trafficcontrol.redis.namespace=sync-ns",
            "trafficcontrol.policies.local-ep.key=IP",
            "trafficcontrol.policies.local-ep.rules[0].requests=5",
            "trafficcontrol.policies.local-ep.rules[0].window=1m")
        .run(
            ctx -> {
              assertThat(ctx).hasNotFailed();
              var reg =
                  ctx.getBean(
                      io.github.ezmanish.trafficcontrol.spring.web.policy.PolicyRegistry.class);
              var scheduler =
                  ctx.getBean(
                      io.github.ezmanish.trafficcontrol.spring.web.policy.update.PolicyPollScheduler
                          .class);
              assertThat(scheduler.syncNow()).isFalse();
              assertThat(reg.getSnapshot().version()).isEqualTo(1L);
              assertThat(reg.getNamedPolicy("local-ep")).isPresent();
              assertThat(reg.getNamedPolicy("foreign")).isEmpty();
            });
  }

  private void assertValidationCode(String code, String... props) {
    runner
        .withPropertyValues(props)
        .run(
            ctx -> {
              assertThat(ctx.getStartupFailure())
                  .as("Expected InvalidConfigurationException for %s", code)
                  .isInstanceOf(InvalidConfigurationException.class);
              assertThat(ctx.getStartupFailure().getMessage()).contains(code);
            });
  }

  @Test
  void topologyRefreshHasStructuredDiagnostics() {
    runner
        .withPropertyValues("trafficcontrol.redis.topology-refresh-period=500ms")
        .run(
            ctx -> {
              assertThat(ctx.getStartupFailure())
                  .hasRootCauseInstanceOf(InvalidConfigurationException.class)
                  .hasStackTraceContaining("[V-022] trafficcontrol.redis.topology-refresh-period");
            });
  }
}
