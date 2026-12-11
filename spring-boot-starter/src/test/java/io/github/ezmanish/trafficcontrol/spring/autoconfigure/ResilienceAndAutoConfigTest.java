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
import org.junit.jupiter.api.Test;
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
            "trafficcontrol.redis.command-timeout=200ms",
            "trafficcontrol.redis.connect-timeout=200ms",
            "trafficcontrol.redis.circuit-breaker.failure-threshold=2",
            "trafficcontrol.redis.circuit-breaker.open-duration=10s")
        .run(
            ctx -> {
              assertThat(ctx).hasNotFailed();
              assertThat(ctx)
                  .hasSingleBean(io.lettuce.core.cluster.api.StatefulRedisClusterConnection.class);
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
}
